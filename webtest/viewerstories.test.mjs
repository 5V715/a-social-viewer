// viewerstories.js (+ viewerfill.js) against synthetic story-viewer result pages in headless Chromium.
import { chromium } from 'playwright';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';

const asset = (n) => readFileSync(new URL(`../app/src/main/assets/${n}`, import.meta.url), 'utf8');
const js = asset('viewerfill.js') + '\n;' + asset('viewerstories.js');
const browser = await chromium.launch();
let failed = 0;
async function t(name, html, fn) {
  const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
  try {
    await page.route('**/*', (r) => {
      const u = r.request().url();
      if (/\.(jpg|png)(\?|$)/.test(u)) {
        // 1x1 PNG scaled by the page; natural size comes from width/height attributes in the fixtures
        return r.fulfill({ contentType: 'image/png', body: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==', 'base64') });
      }
      return r.fulfill({ contentType: 'text/html; charset=utf-8', body: html });
    });
    await page.goto('https://viewer.example/');
    await page.evaluate(js);
    await fn(page, (fill = true) => page.evaluate(([f]) => window.__ivViewerStories('pascalweick', f), [fill]));
    console.log(`ok   ${name}`);
  } catch (e) { failed++; console.log(`FAIL ${name}: ${e.message}`); }
  await page.close();
}

const big = (src, extra = '') => `<img src="${src}" width="300" height="500" ${extra}>`;

// Layout A: search form, results rendered on submit with "Stories" and "Posts" headings.
const sections = `<!doctype html><body>
  <form id="f"><input id="q" placeholder="Instagram username"><button type="submit">Search</button></form>
  <div id="out"></div>
  <script>
    document.getElementById('f').addEventListener('submit', function (e) {
      e.preventDefault();
      setTimeout(function () {
        document.getElementById('out').innerHTML =
          '<div class="profile"><img src="https://cdn.viewer.example/avatar.jpg" width="200" height="200" style="border-radius:50%"><b>pascalweick</b></div>' +
          '<h2>Stories</h2><div class="grid">' +
            '<div class="card"><video src="https://cdn.viewer.example/s1.mp4?sig=1" poster="https://cdn.viewer.example/s1.jpg"></video><a href="https://cdn.viewer.example/dl/s1.mp4" download>Download</a></div>' +
            '<div class="card">${big('https://cdn.viewer.example/s2.jpg?sig=2')}<a href="https://cdn.viewer.example/dl/s2.jpg">Download</a></div>' +
          '</div><h2>Posts</h2><div class="grid"><div class="card">${big('https://cdn.viewer.example/p1.jpg')}</div></div>';
      }, 300);
    });
  </script></body>`;

await t('fills the form, then finds stories by section, skips avatar and posts', sections, async (page, read) => {
  const first = await read();
  assert.equal(first.filled, 'submitted');
  assert.equal(first.items.length, 0);
  await page.waitForTimeout(600);
  const r = await read();
  const stories = r.items.filter((i) => /stor/i.test(i.section));
  assert.deepEqual(stories.map((i) => [i.type, i.src, i.dl]), [
    ['video', 'https://cdn.viewer.example/s1.mp4?sig=1', 'https://cdn.viewer.example/dl/s1.mp4'],
    ['image', 'https://cdn.viewer.example/s2.jpg?sig=2', 'https://cdn.viewer.example/dl/s2.jpg'],
  ]);
  assert.equal(stories[0].thumb, 'https://cdn.viewer.example/s1.jpg');
  assert.deepEqual(r.items.filter((i) => /post/i.test(i.section)).map((i) => i.src), ['https://cdn.viewer.example/p1.jpg']);
  assert.ok(!r.items.some((i) => i.src.includes('avatar')), 'round profile picture skipped');
  assert.equal(r.none, false);
});

// Layout B: tabs; Posts active by default, Stories tab must be clicked.
const tabs = `<!doctype html><body>
  <div class="tabs"><button role="tab" aria-selected="true" id="tp">Posts</button><button role="tab" aria-selected="false" id="ts">Stories (2)</button></div>
  <section id="panel" aria-label="posts">${big('https://cdn.viewer.example/p1.jpg')}</section>
  <script>
    document.getElementById('ts').onclick = function () {
      this.setAttribute('aria-selected', 'true'); document.getElementById('tp').setAttribute('aria-selected', 'false');
      var p = document.getElementById('panel'); p.setAttribute('aria-label', 'stories');
      p.innerHTML = '${big('https://cdn.viewer.example/s1.jpg')}${big('https://cdn.viewer.example/s2.jpg')}';
    };
  </script></body>`;

await t('clicks the Stories tab once and reads its panel', tabs, async (page, read) => {
  const r1 = await read(false);
  assert.equal(r1.tab, 'clicked');
  const r2 = await read(false);
  const stories = r2.items.filter((i) => /stor/i.test(i.section)).map((i) => i.src);
  assert.deepEqual(stories, ['https://cdn.viewer.example/s1.jpg', 'https://cdn.viewer.example/s2.jpg']);
  assert.equal((await read(false)).tab, 'clicked', 'not clicked again');
});

await t('recognises "no stories", private and not found', `<body><h2>Stories</h2><p>pascalweick has no active stories right now.</p></body>`, async (page, read) => {
  const r = await read(false);
  assert.equal(r.none, true);
  assert.equal(r.items.length, 0);
});
await t('private account message', `<body><p>This account is private</p></body>`, async (page, read) => {
  assert.equal((await read(false)).priv, true);
});
await t('rate limit / captcha message', `<body><p>Too many requests, please try again later.</p></body>`, async (page, read) => {
  assert.equal((await read(false)).limited, true);
});

await browser.close();
process.exit(failed ? 1 : 0);
