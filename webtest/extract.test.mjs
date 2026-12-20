// Runs app/src/main/assets/extract.js against synthetic profile pages in headless Chromium.
import { chromium } from 'playwright';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';

const script = readFileSync(new URL('../app/src/main/assets/extract.js', import.meta.url), 'utf8');
const S = '\u001f';
const browser = await chromium.launch();
let failed = 0;

async function run(url, html, pattern) {
  const page = await browser.newPage();
  await page.route('**/*', (r) => r.fulfill({ contentType: 'text/html', body: html }));
  await page.goto(url);
  await page.evaluate(script);
  const out = await page.evaluate((p) => window.__ivExtract(p), pattern);
  await page.close();
  return out.map((s) => s.split(S));
}
async function t(name, fn) {
  try { await fn(); console.log(`ok   ${name}`); } catch (e) { failed++; console.log(`FAIL ${name}: ${e.message}`); }
}

await t('instagram grid: thumbnails from src/srcset, alt text, duplicates merged', async () => {
  const html = `<main>
    <a href="/pascalweick/p/DAbcdefghij/?img_index=1"><img src="https://scontent.cdninstagram.com/a.jpg" alt="Photo by Pascal on a mountain"></a>
    <a href="/pascalweick/p/DAbcdefghij/">caption link</a>
    <a href="/reel/DBbcdefghij/"><img src="data:image/gif;base64,R0lGOD" srcset="https://scontent.cdninstagram.com/b.jpg 320w, https://scontent.cdninstagram.com/b2.jpg 640w"></a>
    <a href="/explore/">explore</a></main>`;
  const out = await run('https://www.instagram.com/pascalweick/', html, '/(?:p|reel)/([A-Za-z0-9_-]{5,})');
  assert.equal(out.length, 2);
  assert.deepEqual(out[0], ['https://www.instagram.com/pascalweick/p/DAbcdefghij/', 'https://scontent.cdninstagram.com/a.jpg', '', 'Photo by Pascal on a mountain']);
  assert.equal(out[1][0], 'https://www.instagram.com/reel/DBbcdefghij/');
  // The browser picks the best srcset candidate (currentSrc); either size is fine.
  assert.match(out[1][1], /^https:\/\/scontent\.cdninstagram\.com\/b2?\.jpg$/);
});

await t('reddit listing: time from created-timestamp, text from link', async () => {
  const html = `<shreddit-post created-timestamp="2026-12-19T10:00:00.000000+0000">
      <a href="/r/kotlin/comments/abc12/kotlin_23_released/">Kotlin 2.3 released</a></shreddit-post>
    <article><time datetime="2026-12-18T08:30:00Z"></time><a href="/r/kotlin/comments/def34/x/">Second post</a></article>`;
  const out = await run('https://www.reddit.com/r/kotlin/', html, '/comments/([a-z0-9]+)');
  assert.deepEqual(out.map((f) => [f[2], f[3]]), [
    ['2026-12-19T10:00:00.000000+0000', 'Kotlin 2.3 released'],
    ['2026-12-18T08:30:00Z', 'Second post'],
  ]);
});

await t('fields never contain the separator or line breaks', async () => {
  const html = `<a href="/@u/video/7300000000000000001">line one\nline two ${S} tab\there</a>`;
  const out = await run('https://www.tiktok.com/@u', html, '/@[^/]+/(?:video|photo)/(\\d+)');
  assert.equal(out[0].length, 4);
  assert.equal(out[0][3], 'line one line two tab here');
});

await browser.close();
process.exit(failed ? 1 : 0);
