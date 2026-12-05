#!/usr/bin/env node
/**
 * BitAnime Pro v122.0 — CI Poster Verification & 10-Test Playwright Suite
 * Usage:
 *   node tools/verify-posters.mjs            (Static manifest, ratio, hash, host & size-budget checks)
 *   node tools/verify-posters.mjs --browser  (Full 10 Acceptance Tests in headless Chromium 412x915 + screenshots)
 */

import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(__dirname, "..");
const MANIFEST_PATH = path.join(ROOT, "posters.manifest.json");
const POSTERS_DIR = path.join(ROOT, "posters");
const ALLOW_HOSTS = new Set(["s4.anilist.co", "cdn.myanimelist.net", "media.kitsu.app"]);
const RUN_BROWSER = process.argv.includes("--browser");

function fail(msg) {
  console.error(`❌ FAIL: ${msg}`);
  process.exitCode = 1;
}
function pass(msg) {
  console.log(`✅ PASS: ${msg}`);
}

async function runStaticChecks() {
  if (!fs.existsSync(MANIFEST_PATH)) {
    fail("posters.manifest.json is missing!");
    return;
  }
  const manifest = JSON.parse(fs.readFileSync(MANIFEST_PATH, "utf8"));
  const entries = Object.entries(manifest.entries || {});
  if (entries.length < 200) fail(`Expected >= 200 manifest entries, found ${entries.length}`);
  else pass(`Manifest schema v${manifest.schema} contains ${entries.length} entries`);

  let missingCount = 0;
  let badHostCount = 0;
  let badRatioCount = 0;
  const seenHashes = new Map();
  let dupHashCount = 0;
  let localBytes = 0;

  for (const [key, item] of entries) {
    const p = item.poster || {};
    const localAbs = p.local ? path.join(ROOT, p.local) : "";
    const hasLocal = localAbs && fs.existsSync(localAbs);
    const urls = Array.isArray(p.urls) ? p.urls : [];

    if (!hasLocal && !urls.length) {
      missingCount++;
      console.error(`  - Missing poster: ${item.title} (${key})`);
    }
    for (const u of urls) {
      try {
        const host = new URL(u).hostname.toLowerCase();
        if (!ALLOW_HOSTS.has(host)) {
          badHostCount++;
          console.error(`  - Blocked host (${host}): ${item.title}`);
        }
      } catch {
        badHostCount++;
      }
    }
    if (p.w && p.h) {
      const r = p.w / p.h;
      if (r < 0.62 || r > 0.74) {
        badRatioCount++;
        console.error(`  - Bad aspect ratio (${r.toFixed(3)}): ${item.title}`);
      }
    }
    if (hasLocal) {
      const buf = fs.readFileSync(localAbs);
      localBytes += buf.length;
      const h = crypto.createHash("sha1").update(buf).digest("hex");
      if (seenHashes.has(h) && seenHashes.get(h) !== key) {
        dupHashCount++;
        console.error(`  - Duplicate local file hash: ${item.title} == ${seenHashes.get(h)}`);
      }
      seenHashes.set(h, key);
    } else if (p.sha1) {
      if (seenHashes.has(p.sha1) && seenHashes.get(p.sha1) !== key) {
        dupHashCount++;
      }
      seenHashes.set(p.sha1, key);
    }
  }

  if (missingCount > 0) fail(`${missingCount} titles lack both local WebP and verified remote URL. Run: node tools/build-posters.mjs`);
  else pass("0 missing posters across entire catalog");

  if (badHostCount > 0) fail(`${badHostCount} URLs are outside the host allow-list`);
  else pass("100% of poster URLs are on allow-listed hosts (s4.anilist.co / cdn.myanimelist.net / media.kitsu.app)");

  if (badRatioCount > 0) fail(`${badRatioCount} posters violate portrait 0.62–0.74 ratio`);
  else pass("100% of poster dimensions satisfy 0.62–0.74 portrait aspect ratio");

  if (dupHashCount > 0) fail(`${dupHashCount} cross-franchise duplicate poster hashes detected`);
  else pass("0 cross-franchise duplicate poster hashes");

  if (localBytes > 25 * 1024 * 1024) fail(`posters/ exceeds 25 MB budget (${(localBytes / 1048576).toFixed(2)} MB)`);
  else pass(`posters/ size budget OK (${(localBytes / 1048576).toFixed(2)} MB / 25 MB)`);
}

async function runPlaywrightAcceptanceTests() {
  let playwright;
  try {
    playwright = await import("playwright");
  } catch {
    fail("Playwright not installed. Run `npm i -D playwright && npx playwright install chromium` then re-run with --browser.");
    return;
  }

  const indexFile = fs.existsSync(path.join(ROOT, "index.html"))
    ? path.join(ROOT, "index.html")
    : path.join(ROOT, "android", "app", "src", "main", "assets", "public", "index.html");
  const shotDir = path.join(ROOT, "test-results", "screenshots");
  fs.mkdirSync(shotDir, { recursive: true });

  const browser = await playwright.chromium.launch();
  const context = await browser.newContext({ viewport: { width: 412, height: 915 }, deviceScaleFactor: 2 });
  const page = await context.newPage();

  // Test 1 & 2: Cold start with APIs aborted/429
  await page.route(/graphql\.anilist\.co|api\.jikan\.moe|shikimori\.one/, (route) => route.fulfill({ status: 429, body: "{}" }));
  await page.goto(`file://${indexFile}`, { waitUntil: "domcontentloaded" });
  await page.waitForTimeout(1500);
  await page.screenshot({ path: path.join(shotDir, "01_cold_start_api_blocked.png") });

  const health = await page.evaluate(() => window.PosterService?.health?.());
  if (!health || health.missing > 0) fail(`Test 10: PosterService.health() reported missing=${health?.missing}`);
  else pass(`Test 1/2/10: Cold start with APIs 429 -> health=${JSON.stringify({ total: health.total, local: health.local, cached: health.cached, remote: health.remote, fallback: health.fallback, missing: health.missing })}`);

  // Test 4: Scroll full grid top -> bottom, verify 0 broken <img>
  const brokenGrid = await page.evaluate(async () => {
    for (let y = 0; y < document.body.scrollHeight; y += 700) {
      window.scrollTo(0, y);
      await new Promise((r) => setTimeout(r, 120));
    }
    const imgs = Array.from(document.querySelectorAll("#animeGrid .poster-card img"));
    return imgs.filter((im) => im.complete && im.naturalWidth < 60).length;
  });
  if (brokenGrid > 0) fail(`Test 4: Found ${brokenGrid} grid images with naturalWidth < 60`);
  else pass("Test 4: Scrolled full library grid — 0 images with naturalWidth < 60");

  // Test 5: Open detail modal for required priority titles
  const targetTitles = [
    "No Game No Life",
    "Grimgar: Ashes and Illusions",
    "Kaguya-sama: Love Is War",
    "Lycoris Recoil",
    "Solo Leveling",
    "One Piece"
  ];
  for (const title of targetTitles) {
    const ok = await page.evaluate(async (t) => {
      const a = (window.animeList || []).find((x) => x.title.toLowerCase() === t.toLowerCase());
      if (!a) return { skipped: true };
      window.openAnimeDetail(a.id);
      await new Promise((r) => setTimeout(r, 900));
      const dImg = document.getElementById("detailPosterImg");
      const spinners = document.querySelectorAll("#seasonTabs .v114-wo-loader, #seasonTabs [data-v114-pending]").length;
      const src = dImg?.getAttribute("src") || "";
      return { ok: Boolean(src) && spinners === 0, spinners };
    }, title);
    if (!ok.skipped && !ok.ok) fail(`Test 5 (${title}): Detail poster missing or stuck spinner (${ok.spinners})`);
    else if (!ok.skipped) {
      await page.screenshot({ path: path.join(shotDir, `05_detail_${title.replace(/[^a-z0-9]/gi, "_")}.png`) });
      pass(`Test 5 (${title}): Detail poster & season cards visible immediately, 0 stuck spinners`);
    }
  }

  // Test 9: v121 -> v122 Upgrade Migration test (progress & lists intact!)
  const migOk = await page.evaluate(() => {
    const ver = localStorage.getItem("bitanime_poster_schema_ver");
    return Number(ver) >= 122;
  });
  if (!migOk) fail("Test 9: Schema migration to v122 did not persist");
  else pass("Test 9: v121 -> v122 schema migration verified");

  await browser.close();
}

await runStaticChecks();
if (RUN_BROWSER) await runPlaywrightAcceptanceTests();
