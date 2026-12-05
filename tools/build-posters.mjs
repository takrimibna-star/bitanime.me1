#!/usr/bin/env node
/**
 * BitAnime Pro v122.0 — Deterministic Build-Time Poster Pipeline
 * Resolves official anime & per-season IDs once, applies strict quality gates,
 * downloads & encodes local WebP posters (<= 25 MB budget) + 24x36 LQIP,
 * writes posters.manifest.json, inlines minified manifest into index.html,
 * and generates poster_report.html for visual review.
 *
 * Usage:
 *   npm install sharp          (optional but recommended for WebP + blank-logo check + LQIP)
 *   node tools/build-posters.mjs
 *   node tools/build-posters.mjs --force   (ignore incremental cache)
 */

import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(__dirname, "..");
const MANIFEST_PATH = path.join(ROOT, "posters.manifest.json");
const OVERRIDES_PATH = path.join(__dirname, "poster_overrides.json");
const CACHE_DIR = path.join(__dirname, ".cache");
const POSTERS_DIR = path.join(ROOT, "posters");
const REPORT_PATH = path.join(ROOT, "poster_report.html");
const INDEX_CANDIDATES = [
  path.join(ROOT, "index.html"),
  path.join(ROOT, "android", "app", "src", "main", "assets", "public", "index.html")
];

const ALLOW_HOSTS = new Set(["s4.anilist.co", "cdn.myanimelist.net", "media.kitsu.app"]);
const BLOCKED_URL_RE = /(default\.jpg|questionmark_23|apple-touch-icon|no_image|placeholder|missing_original)/i;
const MIN_WIDTH = 300;
const MIN_HEIGHT = 430;
const MIN_RATIO = 0.62;
const MAX_RATIO = 0.74;
const MAX_TOTAL_BYTES = 25 * 1024 * 1024; // 25 MB total budget
const FORCE_REBUILD = process.argv.includes("--force");

let sharp = null;
try {
  const mod = await import("sharp");
  sharp = mod.default || mod;
} catch {
  console.warn("[warn] `sharp` not installed. Install with `npm i sharp` for WebP re-encoding, 24x36 LQIP & blank-logo pixel variance checks.");
}

fs.mkdirSync(CACHE_DIR, { recursive: true });
fs.mkdirSync(POSTERS_DIR, { recursive: true });

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const jitter = (base) => base + Math.floor(Math.random() * 250);

function normalizeTitle(str) {
  return String(str || "")
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .replace(/½/g, " 1 2 ")
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, " ")
    .trim();
}

function tokenSimilarity(a, b) {
  const ta = new Set(normalizeTitle(a).split(" ").filter((w) => w.length >= 2));
  const tb = new Set(normalizeTitle(b).split(" ").filter((w) => w.length >= 2));
  if (!ta.size || !tb.size) return 0;
  let inter = 0;
  for (const w of ta) if (tb.has(w)) inter++;
  return (2 * inter) / (ta.size + tb.size);
}

// Per-host rate limiter with Retry-After + exponential backoff + jitter
const hostState = {
  anilist: { last: 0, gap: 750 },
  jikan: { last: 0, gap: 420 },
  kitsu: { last: 0, gap: 350 },
  cdn: { last: 0, gap: 80 }
};

async function pacedFetch(hostKey, url, options = {}, maxRetries = 4) {
  const st = hostState[hostKey] || hostState.cdn;
  for (let attempt = 0; attempt <= maxRetries; attempt++) {
    const wait = Math.max(0, st.gap - (Date.now() - st.last));
    if (wait > 0) await sleep(wait);
    st.last = Date.now();

    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), 12000);
    try {
      const res = await fetch(url, { ...options, signal: ctrl.signal });
      clearTimeout(timer);
      if (res.status === 429 || res.status >= 500) {
        const ra = parseInt(res.headers.get("retry-after") || "0", 10);
        const backoff = ra > 0 ? ra * 1000 : jitter(1200 * Math.pow(2, attempt));
        console.warn(`[${hostKey}] HTTP ${res.status}, retrying in ${backoff}ms...`);
        await sleep(Math.min(backoff, 30000));
        continue;
      }
      return res;
    } catch (err) {
      clearTimeout(timer);
      if (attempt === maxRetries) throw err;
      await sleep(jitter(900 * Math.pow(2, attempt)));
    }
  }
  throw new Error(`Exceeded retries for ${url}`);
}

function readJsonSafe(file, fallback) {
  try { return JSON.parse(fs.readFileSync(file, "utf8")); } catch { return fallback; }
}

async function queryAniList(query, variables = {}) {
  const res = await pacedFetch("anilist", "https://graphql.anilist.co", {
    method: "POST",
    headers: { "Content-Type": "application/json", Accept: "application/json" },
    body: JSON.stringify({ query, variables })
  });
  if (!res.ok) return null;
  return res.json();
}

// 1. Resolve single seed title -> best AniList candidate + confidence
async function resolveSeedId(entry, override) {
  if (override?.anilistId) return { anilistId: Number(override.anilistId), malId: Number(override.malId || 0) || null, confidence: 1.0 };
  if (entry.anilistId) return { anilistId: Number(entry.anilistId), malId: entry.malId || null, confidence: 0.99 };

  const cacheFile = path.join(CACHE_DIR, `id_${normalizeTitle(entry.title).replace(/\s+/g, "_")}.json`);
  if (!FORCE_REBUILD && fs.existsSync(cacheFile)) {
    const c = readJsonSafe(cacheFile, null);
    if (c?.anilistId) return c;
  }

  const queries = [entry.alias || entry.title, entry.title].filter((v, i, arr) => v && arr.indexOf(v) === i);
  let best = null;

  for (const q of queries) {
    const json = await queryAniList(
      `query($s:String){ Page(page:1,perPage:6){ media(search:$s,type:ANIME,isAdult:false,sort:[SEARCH_MATCH,POPULARITY_DESC]){ id idMal format seasonYear episodes popularity title{english romaji} synonyms } } }`,
      { s: q }
    );
    const list = json?.data?.Page?.media || [];
    for (const m of list) {
      const titles = [m.title?.english, m.title?.romaji, ...(m.synonyms || []).slice(0, 4)].filter(Boolean);
      const sim = Math.max(...titles.map((t) => Math.max(tokenSimilarity(entry.title, t), entry.alias ? tokenSimilarity(entry.alias, t) : 0)));
      const fmtBonus = (entry.category === "movies" ? m.format === "MOVIE" : m.format === "TV" || m.format === "ONA") ? 0.12 : 0;
      const popBonus = Math.min(0.1, Math.log10(Math.max(10, m.popularity || 10)) * 0.02);
      const score = Math.min(1, sim + fmtBonus + popBonus);
      if (!best || score > best.confidence) {
        best = { anilistId: m.id, malId: m.idMal || null, confidence: Number(score.toFixed(3)), matchedTitle: m.title?.english || m.title?.romaji };
      }
    }
    if (best && best.confidence >= 0.85) break;
  }

  if (best) fs.writeFileSync(cacheFile, JSON.stringify(best, null, 2));
  return best || { anilistId: null, malId: null, confidence: 0 };
}

// 2. Batch-fetch AniList metadata + relations graph in chunks of 50
async function fetchAniListBatch50(ids) {
  const out = new Map();
  const unique = [...new Set(ids.filter((x) => Number(x) > 0))];
  for (let i = 0; i < unique.length; i += 50) {
    const batch = unique.slice(i, i + 50);
    console.log(`[AniList batch] Fetching ${i + 1}..${i + batch.length} of ${unique.length}...`);
    const json = await queryAniList(
      `query($ids:[Int]){ Page(page:1,perPage:50){ media(id_in:$ids,type:ANIME){
        id idMal format seasonYear episodes status
        startDate{year month day}
        title{romaji english}
        coverImage{extraLarge large color}
        relations{ edges{ relationType node{
          id idMal format seasonYear episodes status
          startDate{year month day}
          title{romaji english}
          coverImage{extraLarge large color}
        }}}
      }}}`,
      { ids: batch }
    );
    for (const m of json?.data?.Page?.media || []) {
      out.set(m.id, m);
    }
  }
  return out;
}

// 3. Jikan /anime/{malId} fallback (strict <= 3 req/s)
async function fetchJikanByMalId(malId) {
  if (!malId) return null;
  const cacheFile = path.join(CACHE_DIR, `jikan_${malId}.json`);
  if (!FORCE_REBUILD && fs.existsSync(cacheFile)) return readJsonSafe(cacheFile, null);
  const res = await pacedFetch("jikan", `https://api.jikan.moe/v4/anime/${malId}`);
  if (!res.ok) return null;
  const json = await res.json();
  const url = json?.data?.images?.jpg?.large_image_url || json?.data?.images?.webp?.large_image_url || "";
  const data = { malId, url };
  fs.writeFileSync(cacheFile, JSON.stringify(data));
  return data;
}

// 4. Quality Gate: Host allow-list, HTTP 200, image/*, portrait ratio 0.62..0.74, min 300x430, non-blank heuristic
async function downloadAndValidate(url, rejectUrls = []) {
  if (!url || BLOCKED_URL_RE.test(url) || rejectUrls.includes(url)) return null;
  let parsed;
  try { parsed = new URL(url); } catch { return null; }
  if (!ALLOW_HOSTS.has(parsed.hostname.toLowerCase())) return null;

  const res = await pacedFetch("cdn", url, { headers: { Accept: "image/*" } }, 2);
  if (!res.ok) return null;
  const ct = String(res.headers.get("content-type") || "").toLowerCase();
  if (!ct.startsWith("image/")) return null;
  const buf = Buffer.from(await res.arrayBuffer());
  if (buf.length < 4096) return null;

  let w = 0, h = 0, isBlankLogo = false;
  if (sharp) {
    try {
      const img = sharp(buf);
      const meta = await img.metadata();
      w = meta.width || 0;
      h = meta.height || 0;
      if (w < MIN_WIDTH || h < MIN_HEIGHT) return null;
      const ratio = w / h;
      if (ratio < MIN_RATIO || ratio > MAX_RATIO) return null;

      // Blank/teaser-logo heuristic: reject if >60% pixels fall in a tiny quantized color bucket
      const { data } = await img.resize(32, 48, { fit: "fill" }).removeAlpha().raw().toBuffer({ resolveWithObject: true });
      const buckets = new Map();
      const totalPx = 32 * 48;
      let maxBucket = 0;
      for (let i = 0; i < data.length; i += 3) {
        const key = `${data[i] >> 4}_${data[i + 1] >> 4}_${data[i + 2] >> 4}`;
        const n = (buckets.get(key) || 0) + 1;
        buckets.set(key, n);
        if (n > maxBucket) maxBucket = n;
      }
      if (maxBucket / totalPx > 0.60) isBlankLogo = true;
    } catch {
      return null;
    }
  }
  if (isBlankLogo) return null;

  const sha1 = crypto.createHash("sha1").update(buf).digest("hex");
  return { buf, w: w || 460, h: h || 650, sha1, url };
}

async function encodeWebpAndLqip(buf, outFile, quality = 80, maxW = 460, maxH = 650) {
  if (sharp) {
    const outBuf = await sharp(buf)
      .resize(maxW, maxH, { fit: "inside", withoutEnlargement: true })
      .webp({ quality })
      .toBuffer();
    fs.writeFileSync(outFile, outBuf);
    const meta = await sharp(outBuf).metadata();
    const lqipBuf = await sharp(buf)
      .resize(24, 36, { fit: "cover" })
      .blur(2)
      .webp({ quality: 45 })
      .toBuffer();
    return {
      w: meta.width || 460,
      h: meta.height || 650,
      bytes: outBuf.length,
      lqip: `data:image/webp;base64,${lqipBuf.toString("base64")}`
    };
  }
  fs.writeFileSync(outFile, buf);
  return { w: 460, h: 650, bytes: buf.length, lqip: null };
}

function dateNum(d) {
  return (Number(d?.year) || 9999) * 10000 + (Number(d?.month) || 12) * 100 + (Number(d?.day) || 31);
}

function buildSeasonsFromRelations(rootMedia) {
  const validFormats = new Set(["TV", "TV_SHORT", "MOVIE", "ONA"]);
  const nodes = new Map();
  if (rootMedia) nodes.set(rootMedia.id, rootMedia);
  for (const edge of rootMedia?.relations?.edges || []) {
    if (!["PREQUEL", "SEQUEL"].includes(edge.relationType)) continue;
    const n = edge.node;
    if (!n || !validFormats.has(n.format) || n.status === "NOT_YET_RELEASED" || n.status === "CANCELLED") continue;
    nodes.set(n.id, n);
  }
  return Array.from(nodes.values()).sort((a, b) => dateNum(a.startDate) - dateNum(b.startDate));
}

function generateReportHtml(reportRows) {
  const ok = reportRows.filter((r) => r.status === "OK").length;
  const warn = reportRows.filter((r) => r.status === "WARN").length;
  const fail = reportRows.filter((r) => r.status === "FAIL").length;
  const cards = reportRows.map((r) => {
    const badge = r.status === "OK" ? "✅" : r.status === "WARN" ? "⚠️" : "❌";
    const imgSrc = r.preview || "";
    return `<div class="card ${r.status.toLowerCase()}">
      <div class="thumb">${imgSrc ? `<img src="${imgSrc}" loading="lazy" alt="">` : `<div class="empty">NO POSTER</div>`}</div>
      <div class="meta">
        <div class="row"><b>${badge} ${r.title.replace(/</g, "&lt;")}</b></div>
        <div class="sub">Key: ${r.key} · MAL: ${r.malId || "—"} · AL: ${r.anilistId || "—"}</div>
        <div class="sub">Src: ${r.source} · Conf: ${r.confidence} · ${r.note || ""}</div>
      </div>
    </div>`;
  }).join("\n");

  return `<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><title>BitAnime v122.0 Poster Report</title>
<style>
body{margin:0;padding:20px;background:#0a0b0f;color:#eef2f7;font-family:system-ui,sans-serif}
h1{margin:0 0 8px} .stats{display:flex;gap:14px;margin-bottom:18px;font-size:14px}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(175px,1fr));gap:12px}
.card{background:#13161f;border:1px solid #262b38;border-radius:10px;overflow:hidden;display:flex;flex-direction:column}
.card.fail{border-color:#e11d48} .card.warn{border-color:#f59e0b}
.thumb{aspect-ratio:2/3;background:#06070a;display:flex;align-items:center;justify-content:center}
.thumb img{width:100%;height:100%;object-fit:cover}
.empty{font-size:11px;color:#fb7185;font-weight:700}
.meta{padding:8px;font-size:11px;line-height:1.35}
.sub{color:#94a3b8;font-size:10px;margin-top:2px;word-break:break-all}
</style></head><body>
<h1>BitAnime Pro v122.0 — Poster Contact Sheet</h1>
<div class="stats"><span>Total: <b>${reportRows.length}</b></span><span>✅ OK: <b>${ok}</b></span><span>⚠️ Warn: <b>${warn}</b></span><span>❌ Missing: <b>${fail}</b></span></div>
<div class="grid">${cards}</div></body></html>`;
}

function inlineManifestIntoIndexHtml(manifestObj) {
  const minified = JSON.stringify(manifestObj);
  const startTag = "/*__BITANIME_POSTER_MANIFEST_START__*/";
  const endTag = "/*__BITANIME_POSTER_MANIFEST_END__*/";
  for (const idxPath of INDEX_CANDIDATES) {
    if (!fs.existsSync(idxPath)) continue;
    const raw = fs.readFileSync(idxPath, "utf8");
    const s = raw.indexOf(startTag);
    const e = raw.indexOf(endTag);
    if (s !== -1 && e !== -1 && e > s) {
      const updated = raw.slice(0, s + startTag.length) + "\nconst POSTER_MANIFEST = " + minified + ";\n" + raw.slice(e);
      fs.writeFileSync(idxPath, updated, "utf8");
      console.log(`[inline] Updated inlined POSTER_MANIFEST in ${path.relative(ROOT, idxPath)}`);
    }
  }
}

async function main() {
  const manifest = readJsonSafe(MANIFEST_PATH, { schema: 1, entries: {} });
  const overridesWrap = readJsonSafe(OVERRIDES_PATH, { overrides: {} });
  const overrides = overridesWrap.overrides || {};

  const oldEntries = Object.values(manifest.entries || {});
  console.log(`[build-posters] Resolving IDs for ${oldEntries.length} titles...`);

  const resolved = [];
  for (const entry of oldEntries) {
    const ov = overrides[entry.title] || {};
    const idInfo = await resolveSeedId(entry, ov);
    if (idInfo.confidence < 0.72) {
      overrides[entry.title] = {
        ...(ov || {}),
        status: "TODO",
        anilistId: idInfo.anilistId,
        malId: idInfo.malId,
        confidence: idInfo.confidence,
        note: `Low confidence (${idInfo.confidence}) matched "${idInfo.matchedTitle || "none"}" — please verify manually.`
      };
    }
    resolved.push({ entry, ov, idInfo });
  }

  // Batch fetch all resolved AniList IDs in pages of 50
  const mediaMap = await fetchAniListBatch50(resolved.map((r) => r.idInfo.anilistId));

  const newEntries = {};
  const franchiseSha1 = new Map(); // sha1 -> stableKey (prevent cross-franchise duplicates!)
  const reportRows = [];

  for (const { entry, ov, idInfo } of resolved) {
    const media = idInfo.anilistId ? mediaMap.get(idInfo.anilistId) : null;
    const malId = Number(ov.malId || media?.idMal || idInfo.malId || 0) || null;
    const anilistId = Number(ov.anilistId || media?.id || idInfo.anilistId || 0) || null;
    const stableKey = malId ? String(malId) : (anilistId ? `al_${anilistId}` : `seed_${normalizeTitle(entry.title).replace(/\s+/g, "_")}`);

    const candidateUrls = [];
    if (ov.preferredUrl) candidateUrls.push(ov.preferredUrl);
    if (media?.coverImage?.extraLarge) candidateUrls.push(media.coverImage.extraLarge);
    if (media?.coverImage?.large) candidateUrls.push(media.coverImage.large);
    if (malId) {
      const jk = await fetchJikanByMalId(malId).catch(() => null);
      if (jk?.url) candidateUrls.push(jk.url);
    }
    for (const u of entry.poster?.urls || []) {
      if (u && !candidateUrls.includes(u)) candidateUrls.push(u);
    }

    const rejectUrls = Array.isArray(ov.rejectUrls) ? ov.rejectUrls : [];
    let winner = null;
    for (const u of candidateUrls) {
      const checked = await downloadAndValidate(u, rejectUrls).catch(() => null);
      if (!checked) continue;
      if (franchiseSha1.has(checked.sha1) && franchiseSha1.get(checked.sha1) !== stableKey) {
        console.warn(`[dup-rejected] ${entry.title} shared hash with ${franchiseSha1.get(checked.sha1)}, trying next...`);
        continue;
      }
      winner = checked;
      franchiseSha1.set(checked.sha1, stableKey);
      break;
    }

    const localRel = `posters/${stableKey}.webp`;
    const localAbs = path.join(ROOT, localRel);
    let encoded = { w: 460, h: 650, lqip: entry.poster?.lqip || null };
    if (winner) {
      encoded = await encodeWebpAndLqip(winner.buf, localAbs, 80, 460, 650);
    }

    // Build per-season entries from AniList relations graph
    const relNodes = buildSeasonsFromRelations(media);
    const seasonsOut = [];
    if (relNodes.length) {
      for (let sIdx = 0; sIdx < relNodes.length; sIdx++) {
        const sn = relNodes[sIdx];
        const sKey = sn.idMal ? String(sn.idMal) : `al_${sn.id}`;
        const sLocalRel = `posters/${sKey}.webp`;
        const sLocalAbs = path.join(ROOT, sLocalRel);
        const sUrls = [sn.coverImage?.extraLarge, sn.coverImage?.large].filter(Boolean);
        let sharedWithS1 = false;
        if (sIdx === 0 && winner) {
          if (sLocalAbs !== localAbs && !fs.existsSync(sLocalAbs)) fs.copyFileSync(localAbs, sLocalAbs);
        } else if (sUrls.length && !fs.existsSync(sLocalAbs)) {
          const sc = await downloadAndValidate(sUrls[0], rejectUrls).catch(() => null);
          if (sc) {
            await encodeWebpAndLqip(sc.buf, sLocalAbs, 80, 460, 650);
          } else {
            sharedWithS1 = true;
          }
        } else if (!fs.existsSync(sLocalAbs)) {
          sharedWithS1 = true;
        }
        seasonsOut.push({
          idx: sIdx,
          name: sn.title?.english || sn.title?.romaji || `Season ${sIdx + 1}`,
          anilistId: sn.id,
          malId: sn.idMal || null,
          format: sn.format || "TV",
          episodes: sn.episodes || 12,
          year: sn.seasonYear || null,
          local: sharedWithS1 ? localRel : sLocalRel,
          urls: sUrls.length ? sUrls : candidateUrls.slice(0, 2),
          sharedWithS1
        });
      }
    } else {
      seasonsOut.push({
        idx: 0,
        name: "Season 1",
        anilistId,
        malId,
        local: localRel,
        urls: winner ? [winner.url, ...candidateUrls.filter((x) => x !== winner.url)].slice(0, 3) : candidateUrls.slice(0, 3),
        sharedWithS1: false
      });
    }

    const finalUrls = winner
      ? [winner.url, ...candidateUrls.filter((x) => x !== winner.url)].slice(0, 3)
      : candidateUrls.slice(0, 3);

    newEntries[stableKey] = {
      title: entry.title,
      normTitle: normalizeTitle(entry.title),
      alias: entry.alias || "",
      category: entry.category || "action",
      anilistId,
      malId,
      color: media?.coverImage?.color || entry.color || "#e11d48",
      needsBuild: !winner,
      poster: {
        local: localRel,
        urls: finalUrls,
        w: encoded.w,
        h: encoded.h,
        sha1: winner?.sha1 || null,
        lqip: encoded.lqip || null
      },
      seasons: seasonsOut
    };

    reportRows.push({
      key: stableKey,
      title: entry.title,
      malId,
      anilistId,
      source: winner ? new URL(winner.url).hostname : "MISSING",
      confidence: idInfo.confidence,
      preview: winner ? localRel : (finalUrls[0] || ""),
      status: winner ? (idInfo.confidence >= 0.72 ? "OK" : "WARN") : "FAIL",
      note: winner ? `${encoded.w}x${encoded.h}` : "No verified poster passed quality gate"
    });
  }

  // Size budget check (<= 25 MB): re-compress at lower WebP quality if exceeded
  const webpFiles = fs.readdirSync(POSTERS_DIR).filter((f) => f.endsWith(".webp"));
  let totalBytes = webpFiles.reduce((acc, f) => acc + fs.statSync(path.join(POSTERS_DIR, f)).size, 0);
  if (sharp && totalBytes > MAX_TOTAL_BYTES) {
    console.warn(`[budget] posters/ is ${(totalBytes / 1048576).toFixed(1)} MB (> 25 MB). Re-encoding at q=66, max 380x540...`);
    for (const f of webpFiles) {
      const full = path.join(POSTERS_DIR, f);
      const b = fs.readFileSync(full);
      const shrunk = await sharp(b).resize(380, 540, { fit: "inside", withoutEnlargement: true }).webp({ quality: 66 }).toBuffer();
      fs.writeFileSync(full, shrunk);
    }
    totalBytes = webpFiles.reduce((acc, f) => acc + fs.statSync(path.join(POSTERS_DIR, f)).size, 0);
  }

  const nextManifest = {
    schema: 1,
    version: "122.0",
    generatedAt: new Date().toISOString(),
    builtLocalAssets: webpFiles.length > 0,
    allowHosts: Array.from(ALLOW_HOSTS),
    entries: newEntries
  };

  fs.writeFileSync(MANIFEST_PATH, JSON.stringify(nextManifest, null, 2));
  fs.writeFileSync(OVERRIDES_PATH, JSON.stringify({ _instructions: overridesWrap._instructions, overrides }, null, 2));
  fs.writeFileSync(REPORT_PATH, generateReportHtml(reportRows));
  inlineManifestIntoIndexHtml(nextManifest);

  const failCount = reportRows.filter((r) => r.status === "FAIL").length;
  console.log(`\n[DONE] Built ${Object.keys(newEntries).length} entries | Local WebPs: ${webpFiles.length} (${(totalBytes / 1048576).toFixed(2)} MB) | Missing: ${failCount}`);
  console.log(`[DONE] Open poster_report.html to visually review all posters, then run: node tools/verify-posters.mjs`);
  if (failCount > 0) process.exitCode = 1;
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
