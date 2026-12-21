// Runs assets/page.js (+ extract.js, capture.js at document start) the way the app's sources do.
import { chromium } from 'playwright';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';

const asset = (n) => readFileSync(new URL(`../app/src/main/assets/${n}`, import.meta.url), 'utf8');
const capture = asset('capture.js');
const pageJs = asset('extract.js') + '\n;' + asset('page.js');
const IG_PATTERN = '/(?:p|reel)/([A-Za-z0-9_-]{5,})';
const browser = await chromium.launch();
let failed = 0;
async function t(name, fn) {
  try { await fn(); console.log(`ok   ${name}`); } catch (e) { failed++; console.log(`FAIL ${name}: ${e.message}`); }
}
async function open(url, routes) {
  const ctx = await browser.newContext({ viewport: { width: 390, height: 844 }, isMobile: true });
  await ctx.addInitScript(capture);
  const page = await ctx.newPage();
  await page.route('**/*', (r) => {
    const u = new URL(r.request().url());
    const hit = routes[u.pathname] ?? routes['*'];
    r.fulfill({ status: hit.status ?? 200, contentType: hit.type ?? 'text/html; charset=utf-8', body: hit.body });
  });
  await page.goto(url);
  return { ctx, page, poll: async (expr) => JSON.parse(await page.evaluate(`${pageJs}\n;${expr}`)) };
}

const node = (code, t, cap) => ({ node: { code, taken_at: t, caption: cap ? { text: cap } : null,
  image_versions2: { candidates: [{ url: `https://scontent.cdninstagram.com/${code}.jpg`, width: 640 }] } } });
const preloaded = JSON.stringify({ require: [['ScheduledServerJS', 'handle', null, [{ __bbox: { require: [['RelayPrefetchedStreamCache', 'next', [],
  ['adp_PolarisProfilePostsQueryRelayPreloader', { __bbox: { complete: true, result: { data: {
    xdt_api__v1__feed__user_timeline_graphql_connection: { edges: [node('DAbcdefghij', 1766138400, 'Erster Post')] } } } } }]]] } }]]] });
const later = JSON.stringify({ data: { xdt_api__v1__feed__user_timeline_graphql_connection: { edges: [node('DBbcdefghij', 1766052000, null)] } } });

const IG_PROFILE = `<!doctype html><html><head><title>Pascal Weick (@pascalweick) • Instagram photos and videos</title>
  <meta property="og:title" content="Pascal Weick (@pascalweick) • Instagram photos and videos">
  <meta property="og:image" content="https://scontent.cdninstagram.com/avatar.jpg">
  <meta property="og:description" content="1,520 Followers, 300 Following, 87 Posts - See Instagram photos and videos from Pascal Weick (@pascalweick)">
  <script type="application/json" data-sjs>${preloaded}</script>
  <script type="application/json">{"profile":{"profile_id":"1234567"}}</script></head>
  <body><main><a href="/pascalweick/p/DAbcdefghij/"><img src="https://scontent.cdninstagram.com/DAbcdefghij_t.jpg" alt="Photo"></a></main>
  <div role="dialog">Allow the use of cookies from Instagram on this browser?
    <button id="allow">Allow all cookies</button><button id="decline" onclick="window.declined=true">Decline optional cookies</button></div>
  <script>setTimeout(function(){ fetch('/graphql/query', {method:'POST'}); }, 400);</script></body></html>`;

await t('instagram profile page, logged out (API 404, data from the page)', async () => {
  const { ctx, page, poll } = await open('https://www.instagram.com/pascalweick/', {
    '*': { body: IG_PROFILE },
    '/api/v1/users/web_profile_info/': { status: 404, body: '<!DOCTYPE html><html><head><title>Page Not Found &bull; Instagram</title></head></html>' },
    '/graphql/query': { type: 'text/javascript; charset=utf-8', body: later },
  });
  const call = `window.__ivPage(${JSON.stringify(IG_PATTERN)}, window.__ivIgProfile("pascalweick", "936619743392459"))`;
  const first = await poll(call);
  assert.equal(first.og.title, 'Pascal Weick (@pascalweick) • Instagram photos and videos');
  assert.equal(first.uid, '1234567');
  assert.equal(first.consent, 'declined optional');
  assert.equal(await page.evaluate(() => window.declined), true, 'cookie prompt: essential only was clicked');
  await page.waitForTimeout(900);
  const second = await poll(call);
  assert.equal(second.res.status, 404);
  assert.match(second.res.body, /Page Not Found/);
  assert.deepEqual(second.cap.map((c) => c.split('\u001f')[0]), ['DAbcdefghij', 'DBbcdefghij']);
  assert.equal(second.links.length, 1);
  assert.equal(second.title, 'Pascal Weick (@pascalweick) • Instagram photos and videos');
  assert.ok(second.seen.some((s) => s === '200 /graphql/query'), JSON.stringify(second.seen));
  assert.equal(second.text.gone, false);
  // The API is asked exactly once, however often the app polls.
  assert.equal(await page.evaluate(() => window.__ivIgReq), 1);
  await ctx.close();
});

await t('instagram "not available" and private pages are recognised', async () => {
  const gone = await open('https://www.instagram.com/nobody/', { '*': { body: "<html><body><h2>Sorry, this page isn't available.</h2></body></html>" } });
  assert.equal((await gone.poll(`window.__ivPage("x", window.__ivIgProfile("nobody", "1"))`)).text.gone, true);
  await gone.ctx.close();
  const priv = await open('https://www.instagram.com/secret/', { '*': { body: '<html><body><h2>This account is private</h2></body></html>' } });
  assert.equal((await priv.poll(`window.__ivPage("x", window.__ivIgProfile("secret", "1"))`)).text.priv, true);
  await priv.ctx.close();
});

await t('instagram embed page: posts from contextJSON and links', async () => {
  const context = JSON.stringify({ context: { graphql_media: [
    { shortcode_media: { shortcode: 'DCbcdefghij', display_url: 'https://scontent.cdninstagram.com/c.jpg', taken_at_timestamp: 1765000000,
      edge_media_to_caption: { edges: [{ node: { text: 'Aus dem "Embed"' } }] } } }] } });
  const html = `<html><body><a class="Embed" href="https://www.instagram.com/p/DCbcdefghij/?utm_source=ig_embed"><img src="https://scontent.cdninstagram.com/c_t.jpg"></a>
    <a href="https://www.instagram.com/p/DDbcdefghij/?utm_source=ig_embed"><img src="https://scontent.cdninstagram.com/d_t.jpg"></a>
    <script>window.__additionalDataLoaded('extra', {"x":1,"contextJSON":${JSON.stringify(context)}});</script></body></html>`;
  const { ctx, poll } = await open('https://www.instagram.com/pascalweick/embed/', { '*': { body: html } });
  const call = `window.__ivPage(${JSON.stringify(IG_PATTERN)}, window.__ivIgEmbed())`;
  const r = await poll(call);
  assert.equal(r.ctx, 1);
  assert.deepEqual(r.cap.map((c) => c.split('\u001f')), [['DCbcdefghij', '1765000000', 'https://scontent.cdninstagram.com/c.jpg', 'Aus dem "Embed"']]);
  assert.deepEqual(r.links.map((l) => l.split('\u001f')[0]), ['https://www.instagram.com/p/DCbcdefghij/', 'https://www.instagram.com/p/DDbcdefghij/']);
  assert.equal((await poll(call)).cap.length, 1, 'second poll does not duplicate');
  await ctx.close();
});

await t('tiktok user detail from rehydration data', async () => {
  const data = JSON.stringify({ __DEFAULT_SCOPE__: { 'webapp.user-detail': { statusCode: 0, userInfo: { user: { uniqueId: 'user', nickname: 'User Name' }, stats: { followerCount: 5 } } } } });
  const html = `<html><head><script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">${data}</script></head>
    <body><a href="/@user/video/7450000000000000001">v</a></body></html>`;
  const { ctx, poll } = await open('https://www.tiktok.com/@user', { '*': { body: html } });
  const r = await poll(`window.__ivPage("/@[^/]+/(?:video|photo)/(\\\\d+)", window.__ivTikTokUser())`);
  assert.equal(r.user.userInfo.user.nickname, 'User Name');
  assert.equal(r.links.length, 1);
  await ctx.close();
});

await t('plain page: og tags and no extras', async () => {
  const { ctx, poll } = await open('https://www.threads.com/@zuck', { '*': { body: '<html><head><meta property="og:title" content="Zuck (@zuck)"></head><body></body></html>' } });
  const r = await poll(`window.__ivPage("x", { og: window.__ivOg() })`);
  assert.equal(r.og.title, 'Zuck (@zuck)');
  assert.deepEqual(r.cap, []);
  const bare = await poll(`window.__ivPage("x", {})`);
  assert.equal(bare.path, '/@zuck');
  await ctx.close();
});

await browser.close();
process.exit(failed ? 1 : 0);
