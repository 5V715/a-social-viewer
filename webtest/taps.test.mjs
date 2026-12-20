// Profile grid stays visible and post taps go straight to the post (cleanup.js), in headless Chromium.
import { chromium } from 'playwright';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';

const script = readFileSync(new URL('../app/src/main/assets/cleanup.js', import.meta.url), 'utf8');
const tiles = Array.from({ length: 9 }, (_, i) =>
  `<a class="tile" id="t${i}" href="/pascalweick/p/Cpost${i}x/" style="display:inline-block;width:120px;height:120px"><img src="" style="width:100%;height:100%"></a>`).join('');

const PROFILE = `<!doctype html><html><head></head><body style="margin:0">
  <header>pascalweick <button>Log in</button> <button>Sign up</button></header>
  <section id="wrap" style="position:relative;height:1200px">
    <div id="grid" style="position:absolute;top:0;left:0;right:0;height:900px">Log in to see more ${tiles}</div>
    <div id="shield" style="position:absolute;inset:0;background:transparent"></div>
  </section>
  <script>
    // Instagram-style interception: taps on posts open a login prompt instead of navigating.
    document.addEventListener('click', function (e) {
      if (e.target.closest('a.tile')) { e.preventDefault(); window.loginPrompt = (window.loginPrompt || 0) + 1; }
    });
  </script></body></html>`;

const browser = await chromium.launch();
const ctx = await browser.newContext({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
let failed = 0;
async function t(name, fn) {
  const page = await ctx.newPage();
  await page.route('**/*', (route) => {
    const u = new URL(route.request().url());
    route.fulfill({ contentType: 'text/html', body: u.pathname.includes('/p/') ? `<h1 id="post">${u.pathname}</h1>` : PROFILE });
  });
  try {
    await page.goto('https://www.instagram.com/pascalweick/');
    await page.evaluate(script);
    await page.waitForTimeout(500);
    await fn(page);
    console.log(`ok   ${name}`);
  } catch (e) { failed++; console.log(`FAIL ${name}: ${e.message}`); }
  await page.close();
}

await t('profile grid with "Log in" text stays visible', async (p) => {
  assert.equal(await p.isVisible('#grid'), true);
  assert.equal(await p.isVisible('#t3'), true);
});

await t('tap on intercepted post goes to the post', async (p) => {
  await p.evaluate(() => document.getElementById('shield').remove());
  await Promise.all([p.waitForURL('**/p/Cpost4x/'), p.click('#t4')]);
  assert.equal(await p.textContent('#post'), '/pascalweick/p/Cpost4x/');
});

await t('tap through an invisible layer reaches the post underneath', async (p) => {
  const box = await p.locator('#t0').boundingBox();
  const top = await p.evaluate(([x, y]) => document.elementFromPoint(x, y).id, [box.x + 60, box.y + 60]);
  assert.equal(top, 'shield', 'fixture: the layer really covers the tile');
  await Promise.all([p.waitForURL('**/p/Cpost0x/'), p.mouse.click(box.x + 60, box.y + 60)]);
});

await t('other links and buttons are untouched', async (p) => {
  await p.click('header button');
  await p.waitForTimeout(200);
  assert.equal(new URL(p.url()).pathname, '/pascalweick/');
});

await browser.close();
process.exit(failed ? 1 : 0);
