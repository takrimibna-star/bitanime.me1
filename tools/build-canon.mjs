#!/usr/bin/env node
/**
 * BitAnime Pro v134.0 — ID-LOCK CANON BUILDER  (run ONCE on your PC, needs internet)
 *
 * What it does (no guessing, everything keyed by exact AniList ID):
 *   1. Collects every anime title (CURATED_SEED in index.html + posters.manifest.json + optional app backup).
 *   2. Resolves the franchise ROOT by exact AniList ID (override file > curated list > manifest > STRICT exact-title search).
 *      Anything it cannot prove is written to canon_review.txt and is NEVER guessed.
 *   3. Walks the FULL PREQUEL/SEQUEL chain by ID (no depth cap), keeps canonical TV / ONA / big movies,
 *      sorts by real start date  ->  the Watch Order.
 *   4. Fetches the official cover of EVERY season by its own ID (AniList id_in batches)  ->  posters map.
 *   5. Writes canon.json and bakes it into index.html (the CANON_BEGIN / CANON_END markers).
 *
 * Usage:
 *   node tools/build-canon.mjs                 # normal
 *   node tools/build-canon.mjs --verify        # also HEAD-check every poster URL (slower)
 *   node tools/build-canon.mjs --backup my-backup.json   # add every title from your exported app backup
 *   node tools/build-canon.mjs --titles extra.txt        # extra titles, one per line
 * Fix a wrong/unknown title permanently:  edit tools/canon_overrides.json  {"Title": anilistId}  and re-run.
 */
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(__dirname, "..");
const API = process.env.ANILIST_URL || "https://graphql.anilist.co";
const MANIFEST = path.join(ROOT, "posters.manifest.json");
const OVERRIDES = path.join(__dirname, "canon_overrides.json");
const CACHE = path.join(__dirname, ".canon-cache.json");
const INDEXES = [
  path.join(ROOT, "index.html"),
  path.join(ROOT, "android", "app", "src", "main", "assets", "public", "index.html")
].filter((p) => fs.existsSync(p));
const args = process.argv.slice(2);
const flag = (n) => args.includes(n);
const opt = (n) => { const i = args.indexOf(n); return i >= 0 ? args[i + 1] : ""; };

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const norm = (s) => String(s || "").toLowerCase().normalize("NFD").replace(/[̀-ͯ]/g, "").replace(/[^a-z0-9]+/g, " ").trim();
const stripSeason = (s) => String(s || "").replace(/\s+(?:season\s*\d+|\d+(?:st|nd|rd|th)\s+season|part\s*\d+|cour\s*\d+|s\d+)$/i, "").trim() || String(s || "").trim();

let cache = {};
try { cache = JSON.parse(fs.readFileSync(CACHE, "utf8")); } catch (_) {}
cache.media = cache.media || {};
const saveCache = () => fs.writeFileSync(CACHE, JSON.stringify(cache));

let lastCall = 0;
async function gql(query, variables, tries = 5) {
  for (let i = 0; i < tries; i++) {
    const wait = Number(process.env.CANON_DELAY_MS ?? 750) - (Date.now() - lastCall);
    if (wait > 0) await sleep(wait);
    lastCall = Date.now();
    try {
      const res = await fetch(API, { method: "POST", headers: { "Content-Type": "application/json", Accept: "application/json" }, body: JSON.stringify({ query, variables }) });
      if (res.status === 429) { await sleep(((Number(res.headers.get("retry-after")) || 20) + i * 5) * 1000); continue; }
      if (!res.ok) { await sleep(1500 * (i + 1)); continue; }
      const j = await res.json();
      if (j.errors && !j.data) { await sleep(1500); continue; }
      return j.data;
    } catch (_) { await sleep(2000 * (i + 1)); }
  }
  return null;
}

const MEDIA_FIELDS = `id idMal type status popularity format episodes duration seasonYear startDate{year month day} averageScore
  title{english romaji} synonyms coverImage{extraLarge large}
  relations{edges{relationType node{id type format status}}}`;

async function getMedia(id) {
  if (cache.media[id]) return cache.media[id];
  const d = await gql(`query($id:Int){Media(id:$id,type:ANIME){${MEDIA_FIELDS}}}`, { id });
  const m = d?.Media;
  if (m) { cache.media[id] = m; if (Object.keys(cache.media).length % 25 === 0) saveCache(); }
  return m || null;
}

// ---------- collect titles ----------
function loadIndexText() { return INDEXES.length ? fs.readFileSync(INDEXES[0], "utf8") : ""; }
const idxText = loadIndexText();

function loadCurated() {
  const a = idxText.indexOf("const CURATED_WATCH_ORDERS = {");
  if (a < 0) return {};
  const b = idxText.indexOf("\n    };", a);
  try { return (0, eval)("(" + idxText.slice(a + "const CURATED_WATCH_ORDERS = ".length, b + 7).replace(/;\s*$/, "") + ")"); } catch (e) { console.warn("could not parse curated list:", e.message); return {}; }
}
const curated = loadCurated();
const manifest = JSON.parse(fs.readFileSync(MANIFEST, "utf8"));
const overrides = fs.existsSync(OVERRIDES) ? JSON.parse(fs.readFileSync(OVERRIDES, "utf8")) : {};
const overrideByNorm = new Map(Object.entries(overrides).filter(([k]) => !k.startsWith("_")).map(([k, v]) => [norm(k), Number(v)]));

const titles = new Map(); // norm -> {title, alias, rootId}
const addTitle = (t, alias = "", rootId = 0) => {
  const n = norm(t); if (!n) return;
  const cur = titles.get(n) || { title: t, alias: "", rootId: 0 };
  if (alias && !cur.alias) cur.alias = alias;
  if (rootId && !cur.rootId) cur.rootId = rootId;
  titles.set(n, cur);
};
for (const m of idxText.matchAll(/\{\s*title:\s*"([^"]+)"\s*,\s*cat:/g)) addTitle(m[1]);
for (const e of Object.values(manifest.entries || {})) addTitle(e.title, e.alias || "", Number(e.seasons?.[0]?.anilistId || e.anilistId) || 0);
if (opt("--titles") && fs.existsSync(opt("--titles"))) for (const l of fs.readFileSync(opt("--titles"), "utf8").split(/\r?\n/)) l.trim() && addTitle(l.trim());
if (opt("--backup") && fs.existsSync(opt("--backup"))) {
  try {
    const b = JSON.parse(fs.readFileSync(opt("--backup"), "utf8"));
    const arr = b.animeList || b.anime || b.data?.animeList || (Array.isArray(b) ? b : []);
    for (const a of arr) a?.title && addTitle(a.title, "", Number(a.seasons?.[0]?.anilistId || a.anilistId) || 0);
  } catch (e) { console.warn("backup read failed:", e.message); }
}
console.log(`titles to process: ${titles.size}   curated franchises: ${Object.keys(curated).length}`);

// ---------- root resolution (strict) ----------
async function strictSearch(term) {
  const d = await gql(`query($s:String){Page(perPage:10){media(search:$s,type:ANIME,format_in:[TV,MOVIE,ONA],sort:[SEARCH_MATCH],isAdult:false){id idMal popularity format status startDate{year} title{english romaji} synonyms}}}`, { s: term });
  const want = norm(term);
  const hits = (d?.Page?.media || []).filter((m) => [m.title?.english, m.title?.romaji, ...(m.synonyms || [])].some((t) => norm(t) === want));
  hits.sort((a, b) => (Number(a.startDate?.year) || 9999) - (Number(b.startDate?.year) || 9999) || b.popularity - a.popularity);
  return hits[0]?.id || 0;
}
async function resolveRoot(n, rec) {
  if (overrideByNorm.has(n)) return { id: overrideByNorm.get(n), how: "override" };
  const cKey = Object.keys(curated).find((k) => k === n || k === stripSeason(n));
  if (cKey && curated[cKey][0]?.anilistId) return { id: Number(curated[cKey][0].anilistId), how: "curated" };
  if (rec.rootId) return { id: rec.rootId, how: "manifest" };
  for (const term of [rec.title, rec.alias, stripSeason(rec.title)].filter(Boolean)) {
    const id = await strictSearch(term);
    if (id) return { id, how: "exact-title" };
  }
  return { id: 0, how: "" };
}

// ---------- canonical walk ----------
const junk = /(one\s*piece\s*log|fish-?man\s*island\s*saga|fan\s*letter|remaster|edited|special\s*edition|recap|summary|digest|soushuuhen|mini\s*anime|chibi|petit|break\s*time|gekijou|kage-)/i;
const todayKey = (() => { const d = new Date(); return d.getFullYear() * 10000 + (d.getMonth() + 1) * 100 + d.getDate(); })();
const dateKey = (m) => (Number(m.startDate?.year) || 9999) * 10000 + (Number(m.startDate?.month) || 12) * 100 + (Number(m.startDate?.day) || 31);
const released = (m) => (m.status === "FINISHED" || m.status === "RELEASING") || (m.status !== "NOT_YET_RELEASED" && m.status !== "CANCELLED" && dateKey(m) <= todayKey);

async function walk(rootId) {
  const seen = new Map(); const queue = [rootId];
  while (queue.length && seen.size < 60) {
    const id = queue.shift(); if (seen.has(id)) continue;
    const m = await getMedia(id); if (!m) { seen.set(id, null); continue; }
    seen.set(id, m);
    for (const e of m.relations?.edges || []) {
      if ((e.relationType === "PREQUEL" || e.relationType === "SEQUEL") && e.node?.type === "ANIME" && !seen.has(e.node.id)) queue.push(e.node.id);
    }
  }
  const root = seen.get(rootId);
  const rootFmt = root?.format || "TV";
  const keep = [...seen.values()].filter((m) => {
    if (!m) return false;
    if (m.id === rootId) return true;
    if (!released(m) || junk.test(`${m.title?.english || ""} ${m.title?.romaji || ""}`)) return false;
    const dur = Number(m.duration) || 0, eps = Number(m.episodes) || 0;
    if (m.format === "TV") return !(dur > 0 && dur < 10);
    if (m.format === "ONA") return eps >= 6 && (dur === 0 || dur >= 18);
    if (m.format === "MOVIE") return rootFmt !== "TV" ? (dur === 0 || dur >= 40) : (dur === 0 || dur >= 55);
    return false;
  });
  keep.sort((a, b) => dateKey(a) - dateKey(b) || a.id - b.id);
  return keep.filter((m, i) => keep.findIndex((x) => x.id === m.id) === i);
}

const toEntry = (m, idx, total, baseTitle) => {
  const label = m.title?.english || m.title?.romaji || baseTitle;
  const yr = Number(m.startDate?.year || m.seasonYear) || "";
  return {
    name: idx === 0 ? (m.format === "MOVIE" ? "Movie" : "Season 1") : label,
    label,
    romaji: m.title?.romaji || "",
    format: m.format || "TV",
    episodes: Number(m.episodes) || (m.format === "MOVIE" ? 1 : 12),
    year: yr,
    score: m.averageScore ? (m.averageScore / 10).toFixed(1) : "",
    relation: idx === 0 ? "START HERE" : (m.status === "RELEASING" ? "AIRING" : "SEQUEL"),
    malId: Number(m.idMal) || 0,
    anilistId: m.id,
    poster: m.coverImage?.extraLarge || m.coverImage?.large || "",
    langs: ["Japanese Sub", "English Dub", ...(Number(yr) >= 2019 ? ["Hindi Dub"] : [])]
  };
};

// ---------- main ----------
const franchises = {}; const posterIds = new Set(); const review = []; const report = [];
for (const list of Object.values(curated)) for (const s of list) s.anilistId && posterIds.add(Number(s.anilistId));
for (const e of Object.values(manifest.entries || {})) for (const s of e.seasons || []) s.anilistId && posterIds.add(Number(s.anilistId));

let i = 0;
const LIMIT = Number(opt("--limit")) || Infinity;
for (const [n, rec] of titles) {
  i++; if (i > LIMIT) break;
  const key = Object.keys(curated).find((k) => k === n || k === stripSeason(n));
  if (key) { report.push(`${rec.title}: curated order kept (ids -> posters)`); continue; } // curated order wins; posters still come by ID
  const { id, how } = await resolveRoot(n, rec);
  if (!id) { review.push(`${rec.title}   <- no exact AniList match. Add  "${rec.title}": <anilistId>  to tools/canon_overrides.json`); continue; }
  const nodes = await walk(id);
  if (!nodes.length) { review.push(`${rec.title}   <- walk from id ${id} returned nothing`); continue; }
  const list = nodes.map((m, idx) => toEntry(m, idx, nodes.length, rec.title));
  nodes.forEach((m) => posterIds.add(m.id));
  franchises[n] = list;
  if (rec.alias) franchises[norm(rec.alias)] = list;
  const sn = stripSeason(n); if (sn !== n && !franchises[sn]) franchises[sn] = list;
  report.push(`${rec.title}: root ${id} (${how}) -> ${list.length} entries: ${list.map((x) => `${x.year}:${x.anilistId}`).join(", ")}`);
  process.stdout.write(`\r[${i}/${titles.size}] ${rec.title.slice(0, 40).padEnd(40)}`);
}
saveCache();

console.log("\nfetching official posters by exact ID …");
const posters = {};
const ids = [...posterIds];
for (let k = 0; k < ids.length; k += 50) {
  const batch = ids.slice(k, k + 50);
  const d = await gql(`query($ids:[Int],$n:Int){Page(page:1,perPage:$n){media(id_in:$ids,type:ANIME){id coverImage{extraLarge large}}}}`, { ids: batch, n: batch.length });
  for (const m of d?.Page?.media || []) { const u = m.coverImage?.extraLarge || m.coverImage?.large; if (u) posters[m.id] = u; }
}
if (flag("--verify")) {
  let bad = 0;
  for (const [id, u] of Object.entries(posters)) {
    try { const r = await fetch(u, { method: "HEAD" }); if (!r.ok) { delete posters[id]; bad++; review.push(`poster ${id} -> HTTP ${r.status} (removed)`); } } catch (_) { delete posters[id]; bad++; }
  }
  console.log(`verified, removed ${bad} bad poster URLs`);
}

const canon = { version: Date.now(), generatedAt: new Date().toISOString(), posters, franchises };
fs.writeFileSync(path.join(ROOT, "canon.json"), JSON.stringify(canon));
fs.writeFileSync(path.join(ROOT, "canon_report.txt"), report.join("\n") + "\n");
fs.writeFileSync(path.join(ROOT, "canon_review.txt"), review.length ? review.join("\n") + "\n" : "ALL TITLES RESOLVED\n");
const payload = "/*CANON_BEGIN*/window.BITANIME_CANON=" + JSON.stringify(canon).replace(/<\/script/gi, "<\\/script") + ";/*CANON_END*/";
for (const p of INDEXES) {
  let h = fs.readFileSync(p, "utf8");
  const a = h.indexOf("/*CANON_BEGIN*/"), b = h.indexOf("/*CANON_END*/");
  if (a < 0 || b < 0) { console.warn("markers not found in", p); continue; }
  h = h.slice(0, a) + payload + h.slice(b + "/*CANON_END*/".length);
  fs.writeFileSync(p, h);
  console.log("baked ->", path.relative(ROOT, p));
}
console.log(`DONE  franchises:${Object.keys(franchises).length}  posters:${Object.keys(posters).length}  needs-review:${review.length}  (see canon_review.txt)`);
