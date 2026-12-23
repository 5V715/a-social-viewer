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
  assert.equal(r2.tab, 'active');
  assert.equal((await read(false)).tab, 'active', 'not clicked again');
});

// Layout C: storiesig.info as reported from the app (Dec 2026): search form; after the search a tab bar
// POSTS | STORIES | HIGHLIGHTS | REELS with POSTS active; each tab shows ul.profile-media-list cards with a
// preview <img> and a.download-btn → media.storiesig.info/get?…; no <video>; big feature images below.
const enc = (u) => encodeURIComponent(u);
// Each result is its own div.output-component with a small header (avatar, not round) and a one-item list.
const card = (preview, media) => `<div class="output-component"><div class="output-profile"><img src="https://media.storiesig.info/get?uri=${enc('https://cdn.ig/avatar-small.jpg')}" width="40" height="40"><b>tagesschau</b></div><ul class="profile-media-list"><li class="profile-media-list__item"><div class="media-content"><img src="https://media.storiesig.info/get?uri=${enc(preview)}" width="120" height="200"></div>` +
  `<a class="download-btn button button--filled button__download" href="https://media.storiesig.info/get?__sig=abc&uri=${enc(media)}">Download</a></li></ul></div>`;
const storiesig = `<!doctype html><body>
  <nav><a class="nav-link" href="https://storiesig.info/en8mm/story-downloader/">Instagram Story Downloader</a></nav>
  <h1>Instagram Story Viewer — Watch Stories Anonymously for Free</h1>
  <form class="search-form" method="get"><input type="text" class="search search-form__input" placeholder="@username or link"><button type="submit" class="search-form__button">Search</button></form>
  <div id="out"></div>
  <section class="features"><div class="feature"><img src="https://storiesig.info/img/feature1.jpg" width="600" height="400"><a class="feature__title-link" href="https://storiesig.info/en/reels/">Reels Viewer</a></div></section>
  <script>
    var lists = {
      POSTS: '${card('https://cdn.ig/p1.jpg', 'https://cdn.ig/p1.jpg')}${card('https://cdn.ig/p2.jpg', 'https://cdn.ig/p2.jpg')}',
      STORIES: '${card('https://cdn.ig/s1.jpg', 'https://cdn.ig/s1.mp4')}${card('https://cdn.ig/s2.jpg', 'https://cdn.ig/s2.jpg')}${card('https://cdn.ig/s3.jpg', 'https://cdn.ig/s3.mp4')}',
    };
    function show(name) {
      document.querySelectorAll('.tabs-component__button').forEach(function (b) {
        b.className = 'tabs-component__button' + (b.textContent === name ? ' tabs-component__button--active' : '');
      });
      document.getElementById('list').innerHTML = '';
      setTimeout(function () { document.getElementById('list').innerHTML = lists[name] || ''; }, 200);
    }
    document.querySelector('.search-form').addEventListener('submit', function (e) {
      e.preventDefault();
      setTimeout(function () {
        document.getElementById('out').innerHTML = '<div class="output-component"><div class="output-profile"><img src="https://media.storiesig.info/get?uri=${enc('https://cdn.ig/avatar.jpg')}" width="150" height="150" style="border-radius:50%"><b>tagesschau</b></div>' +
          '<div class="tabs-component">' + ['POSTS', 'STORIES', 'HIGHLIGHTS', 'REELS'].map(function (n) { return '<button type="button" class="tabs-component__button">' + n + '</button>'; }).join('') + '</div>' +
          '</div><div id="list"></div>';
        document.querySelectorAll('.tabs-component__button').forEach(function (b) { b.onclick = function () { show(b.textContent); }; });
        show('POSTS');
      }, 300);
    });
  </script></body>`;

await t('storiesig.info: switches to STORIES, reads one story per card, ignores posts and feature images', storiesig, async (page, read) => {
  const first = await read();
  assert.equal(first.filled, 'submitted');
  await page.waitForTimeout(700);
  const r1 = await read();                   // results with POSTS active: tab gets clicked, nothing counted as stories
  assert.equal(r1.tab, 'clicked');
  assert.ok(!r1.items.some((i) => i.section === 'Stories'), 'posts are not stories');
  assert.equal(r1.none, false);
  await page.waitForTimeout(400);
  const r = await read();
  assert.equal(r.tab, 'active');
  assert.deepEqual(r.items.filter((i) => i.card).map((i) => [i.type, i.section, decodeURIComponent(i.src).split('uri=')[1]]), [
    ['video', 'Stories', 'https://cdn.ig/s1.mp4'],
    ['image', 'Stories', 'https://cdn.ig/s2.jpg'],
    ['video', 'Stories', 'https://cdn.ig/s3.mp4'],
  ]);
  assert.ok(r.items[0].thumb.includes(enc('https://cdn.ig/s1.jpg')), 'video keeps its preview as thumbnail');
  assert.ok(!r.items.some((i) => i.section === 'Stories' && /feature|avatar/.test(i.src)), 'no feature images or avatar');
  assert.equal(r.cards, true);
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
