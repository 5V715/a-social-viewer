// viewerfill.js (story viewer search automation) and pagereport.js in headless Chromium.
import { chromium } from 'playwright';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';

const fill = readFileSync(new URL('../app/src/main/assets/viewerfill.js', import.meta.url), 'utf8');
const report = readFileSync(new URL('../app/src/main/assets/pagereport.js', import.meta.url), 'utf8');
const browser = await chromium.launch();
let failed = 0;
async function t(name, html, fn) {
  const page = await browser.newPage();
  try {
    await page.route('**/*', (r) => r.fulfill({ contentType: 'text/html', body: html }));
    await page.goto('https://viewer.example/');
    await page.evaluate(fill);
    await page.evaluate(report);
    await fn(page);
    console.log(`ok   ${name}`);
  } catch (e) { failed++; console.log(`FAIL ${name}: ${e.message}`); }
  await page.close();
}

// A "React-like" page: state only changes through input events, results render on submit.
const reactish = `<!doctype html><body>
  <nav><input type="text" id="other" placeholder="Newsletter e-mail"></nav>
  <form id="f"><input id="q" placeholder="Enter Instagram username" autocomplete="off"><button type="submit">Search</button></form>
  <div id="results"></div>
  <script>
    var state = '';
    document.getElementById('q').addEventListener('input', function (e) { state = e.target.value; });
    document.getElementById('f').addEventListener('submit', function (e) {
      e.preventDefault();
      document.getElementById('results').innerHTML = '<h2>Stories</h2><div class="story"><img src="https://cdn.viewer.example/s1.jpg"></div>' +
        '<div class="story"><img src="https://cdn.viewer.example/s2.jpg"></div><div class="story"><video src="https://cdn.viewer.example/v.mp4"></video></div>' +
        '<p id="who">' + state + '</p>';
    });
  </script></body>`;

await t('fills the username box (not the newsletter one) and submits', reactish, async (p) => {
  assert.equal(await p.evaluate(() => window.__ivFill('pascalweick')), 'submitted');
  await p.waitForSelector('#who');
  assert.equal(await p.textContent('#who'), 'pascalweick');
  assert.equal(await p.inputValue('#other'), '');
  assert.equal(await p.evaluate(() => window.__ivFill('again')), 'submitted'); // no second submit
  assert.equal(await p.textContent('#who'), 'pascalweick');
});

await t('reports no-input until the form exists', `<!doctype html><body><div id="app"></div>
  <script>setTimeout(function(){ document.getElementById('app').innerHTML =
    '<div><input type="search" placeholder="@username"><a role="button" onclick="document.title=\\'go:\\'+document.querySelector(\\'input\\').value">Anzeigen</a></div>'; }, 300)</script></body>`,
  async (p) => {
    assert.equal(await p.evaluate(() => window.__ivFill('natgeo')), 'no-input');
    await p.waitForTimeout(400);
    assert.equal(await p.evaluate(() => window.__ivFill('natgeo')), 'submitted');
    assert.equal(await p.title(), 'go:natgeo');
  });

await t('page report summarises structure without typed values', reactish, async (p) => {
  await p.fill('#other', 'secret@example.com');
  await p.evaluate(() => window.__ivFill('pascalweick'));
  await p.waitForSelector('#who');
  const r = JSON.parse(await p.evaluate(() => window.__ivPageReport()));
  assert.equal(r.forms.length, 1);
  assert.equal(r.inputs.find((i) => i.id === 'q').placeholder, 'Enter Instagram username');
  assert.ok(r.images.hosts.includes('2× cdn.viewer.example'), JSON.stringify(r.images));
  assert.equal(r.videos.count, 1);
  assert.ok(r.repeatedContainers.some((c) => c.includes('div.story')), JSON.stringify(r.repeatedContainers));
  assert.ok(!JSON.stringify(r).includes('secret@example.com'), 'typed values never reported');
});

await browser.close();
process.exit(failed ? 1 : 0);
