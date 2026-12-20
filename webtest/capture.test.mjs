// Runs app/src/main/assets/capture.js at document start (as the app does) in headless Chromium.
import { chromium } from 'playwright';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';

const capture = readFileSync(new URL('../app/src/main/assets/capture.js', import.meta.url), 'utf8');
const S = '\u001f';
const browser = await chromium.launch();
let failed = 0;
async function t(name, fn) {
  try { await fn(); console.log(`ok   ${name}`); } catch (e) { failed++; console.log(`FAIL ${name}: ${e.message}`); }
}

async function load(url, pageScript, routes) {
  const ctx = await browser.newContext();
  await ctx.addInitScript(capture);
  const page = await ctx.newPage();
  await page.route('**/*', (r) => {
    const u = new URL(r.request().url());
    const hit = routes[u.pathname];
    if (hit) return r.fulfill({ contentType: hit.type || 'application/json', body: hit.body });
    return r.fulfill({ contentType: 'text/html', body: `<!doctype html><html><head>${pageScript}</head><body></body></html>` });
  });
  await page.goto(url);
  await page.waitForTimeout(600);
  const res = { page, ctx, captured: (await page.evaluate(() => window.__ivCaptured)).map((s) => s.split(S)) };
  return res;
}

const igJson = JSON.stringify({ data: { xdt_api__v1__feed__user_timeline_graphql_connection: { edges: [
  { node: { code: 'DAbcdefghij', taken_at: 1766138400, caption: { text: 'Gipfel  erreicht\n🏔' },
    image_versions2: { candidates: [{ url: 'https://scontent.cdninstagram.com/big.jpg' }, { url: 'https://scontent.cdninstagram.com/small.jpg' }] } } },
  { node: { code: 'DBbcdefghij', taken_at: 1766052000, caption: null,
    carousel_media: [{ image_versions2: { candidates: [{ url: 'https://scontent.cdninstagram.com/c1.jpg' }] } }] } },
  { node: { code: 'notapost', user: { username: 'x' } } },
] } } });

await t('instagram graphql via fetch: ids, times, thumbnails, captions', async () => {
  const { captured, ctx } = await load('https://www.instagram.com/pascalweick/',
    `<script>window.got = fetch('/graphql/query', {method:'POST'}).then(r => r.json())</script>`,
    { '/graphql/query': { body: igJson } });
  assert.deepEqual(captured, [
    ['DAbcdefghij', '1766138400', 'https://scontent.cdninstagram.com/small.jpg', 'Gipfel erreicht 🏔'],
    ['DBbcdefghij', '1766052000', 'https://scontent.cdninstagram.com/c1.jpg', ''],
  ]);
  await ctx.close();
});

await t('page still gets the untouched response', async () => {
  const { page, ctx } = await load('https://www.instagram.com/pascalweick/',
    `<script>window.got = fetch('/graphql/query').then(r => r.json())</script>`, { '/graphql/query': { body: igJson } });
  const n = await page.evaluate(async () => (await window.got).data.xdt_api__v1__feed__user_timeline_graphql_connection.edges.length);
  assert.equal(n, 3);
  await ctx.close();
});

await t('tiktok item_list via XHR', async () => {
  const body = JSON.stringify({ itemList: [
    { id: '7450000000000000001', createTime: 1766100000, desc: 'Berlin bei Nacht', video: { cover: 'https://p16-sign.tiktokcdn-eu.com/cover.jpg' } },
    { id: '7450000000000000002', createTime: 1766000000, desc: 'Foto', imagePost: { cover: { imageURL: { urlList: ['https://p16-sign.tiktokcdn-eu.com/photo.jpg'] } } } },
    { id: '7450000000000000003', createTime: 1765000000, imagePost: { cover: {} } },
  ] });
  const { captured, ctx } = await load('https://www.tiktok.com/@user',
    `<script>var x = new XMLHttpRequest(); x.open('GET', '/api/post/item_list/'); x.send();</script>`,
    { '/api/post/item_list/': { body } });
  assert.deepEqual(captured.map((c) => [c[0], c[1], c[2]]), [
    ['7450000000000000001', '1766100000', 'https://p16-sign.tiktokcdn-eu.com/cover.jpg'],
    ['7450000000000000002', '1766000000', 'https://p16-sign.tiktokcdn-eu.com/photo.jpg'],
    ['7450000000000000003', '1765000000', ''],
  ]);
  await ctx.close();
});

await t('reddit listing embedded in the HTML', async () => {
  const listing = JSON.stringify({ data: { children: [{ data: { name: 't3_abc12', created_utc: 1766138400.0,
    title: 'Kotlin 2.3 released', preview: { images: [{ source: { url: 'https://preview.redd.it/a.jpg?w=1&amp;s=2' } }] } } }] } });
  const { captured, ctx } = await load('https://www.reddit.com/r/kotlin/',
    `<script type="application/json">${listing}</script>`, {});
  assert.deepEqual(captured, [['abc12', '1766138400', 'https://preview.redd.it/a.jpg?w=1&s=2', 'Kotlin 2.3 released']]);
  await ctx.close();
});

await t('non-JSON and broken responses are ignored', async () => {
  const { captured, page, ctx } = await load('https://www.instagram.com/x/',
    `<script>fetch('/a'); fetch('/b'); window.ok = true;</script>`,
    { '/a': { body: '{broken' }, '/b': { type: 'text/html', body: '<html>{"code":"DAbcdefghij","taken_at":1}</html>' } });
  assert.deepEqual(captured, []);
  assert.equal(await page.evaluate(() => window.ok), true);
  await ctx.close();
});

await browser.close();
process.exit(failed ? 1 : 0);
