// Runs app/src/main/assets/privacy.js in headless Chromium.
import { chromium } from 'playwright';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';

const script = readFileSync(new URL('../app/src/main/assets/privacy.js', import.meta.url), 'utf8');
const browser = await chromium.launch();
const page = await browser.newPage();
let failed = 0;
async function t(name, fn) {
  try { await fn(); console.log(`ok   ${name}`); } catch (e) { failed++; console.log(`FAIL ${name}: ${e.message}`); }
}

const beacons = [];
await page.route('**/*', (route) => {
  if (route.request().url().includes('/beacon')) beacons.push(route.request().url());
  route.fulfill({ status: 200, contentType: 'text/html', body: '<!doctype html><html><head></head><body>' +
    '<a id="a1" href="#x" ping="https://tracker.example/ping">link</a></body></html>' });
});
await page.goto('https://site.example/');
await page.evaluate(script);

await t('sendBeacon sends nothing but reports success', async () => {
  const ok = await page.evaluate(() => navigator.sendBeacon('https://site.example/beacon', 'x'));
  await page.waitForTimeout(300);
  assert.equal(ok, true);
  assert.deepEqual(beacons, []);
});

await t('ping attributes are removed, also on links added later', async () => {
  assert.equal(await page.getAttribute('#a1', 'ping'), null);
  await page.evaluate(() => {
    const d = document.createElement('div');
    d.innerHTML = '<a id="a2" href="#y" ping="https://tracker.example/p2">late</a>';
    document.body.appendChild(d);
  });
  await page.waitForTimeout(100);
  assert.equal(await page.getAttribute('#a2', 'ping'), null);
});

await t('second injection is a no-op', async () => {
  await page.evaluate(script);
  assert.equal(await page.evaluate(() => window.__ivPrivacy), true);
});

await browser.close();
process.exit(failed ? 1 : 0);
