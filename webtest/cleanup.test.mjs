// Runs app/src/main/assets/cleanup.js against synthetic pages in headless Chromium.
// Usage: node webtest/cleanup.test.mjs   (needs the `playwright` package and its Chromium)
import { chromium } from 'playwright';
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';

const script = readFileSync(new URL('../app/src/main/assets/cleanup.js', import.meta.url), 'utf8');

const FEED = Array.from({ length: 30 }, (_, i) => `<article style="height:300px">Post ${i}</article>`).join('');

// x.com (Dec 2026, from "Report overlay"): a modal dialog "See this post in the app" (data-state=open,
// aria-modal) that, while open, locks scrolling, sets body pointer-events:none and cancels wheel and
// touchmove on the document. It closes on Escape, which lifts all of that.
const radixDialog = (closesOnEscape) => `<main id="m">${FEED}</main>
  <div id="dlg" role="dialog" aria-modal="true" data-state="open" class="group fixed inset-0 z-50 flex touch-none"
       style="position:fixed;inset:0;display:flex;align-items:center;justify-content:center">
    <div style="background:#fff;padding:20px">See this post in the app<p>Use the app to view all comments and discover more posts.</p><a href="#">Open X</a></div></div>
  <style id="lock">body[data-scroll-locked]{overflow:hidden!important}</style>
  <script>
    function block(e) { if (!e.target.closest || !e.target.closest('#dlg')) e.preventDefault(); }
    document.body.setAttribute('data-scroll-locked', '1'); document.body.style.pointerEvents = 'none';
    document.addEventListener('wheel', block, { passive: false }); document.addEventListener('touchmove', block, { passive: false });
    window.ivClosed = false;
    if (${closesOnEscape}) document.addEventListener('keydown', function (e) {
      if (e.key !== 'Escape' || window.ivClosed) return;
      window.ivClosed = true; document.getElementById('dlg').remove(); document.body.removeAttribute('data-scroll-locked');
      document.body.style.pointerEvents = ''; document.removeEventListener('wheel', block); document.removeEventListener('touchmove', block);
    });
  </script>`;
const scrollable = async (p) => {
  assert.notEqual(await p.$eval('body', (e) => getComputedStyle(e).overflowY), 'hidden', 'body not scroll-locked');
  assert.notEqual(await p.$eval('body', (e) => getComputedStyle(e).pointerEvents), 'none', 'taps not blocked');
};

const cases = {
  'instagram login wall': {
    html: `<style>body{overflow:hidden}</style>
      <main id="content" style="filter:blur(6px)">${FEED}</main>
      <div id="backdrop" style="position:fixed;inset:0;background:rgba(0,0,0,.6)"></div>
      <div id="modal" role="dialog" style="position:fixed;top:30%;left:10%;right:10%;background:#fff">
        Log in to continue <button>Log in</button> <button>Not now</button></div>`,
    hidden: ['#modal', '#backdrop'], visible: ['#content'],
    check: async (p) => {
      assert.notEqual(await p.$eval('body', (b) => getComputedStyle(b).overflowY), 'hidden', 'scroll unlocked');
      assert.equal(await p.$eval('#content', (e) => getComputedStyle(e).filter), 'none', 'blur removed');
    },
  },
  'open in app banner + bottom sign-up bar': {
    html: `<nav id="nav" style="position:fixed;top:0;left:0;right:0;height:50px;background:#fff">Home Search Reels Profile</nav>
      <main>${FEED}</main>
      <div id="banner" style="position:fixed;bottom:0;left:0;right:0;height:60px;background:#fff">Watch this on the TikTok app <a href="intent://x">Open</a></div>
      <div id="bar" style="position:sticky;bottom:80px;height:40px">Sign up to see more</div>`,
    hidden: ['#banner', '#bar'], visible: ['#nav'],
  },
  'video player with login hint stays': {
    html: `<div id="player" style="position:fixed;inset:0;background:#000">
        <video src="" style="width:100%;height:100%"></video><span>Log in to follow</span></div>`,
    hidden: [], visible: ['#player'],
  },
  'cookie dialog and promo sheet (de)': {
    html: `<main>${FEED}</main>
      <div id="cookie" aria-modal="true" style="position:fixed;bottom:0;left:0;right:0;background:#fff">Cookies von Instagram erlauben?</div>
      <div id="promo" style="position:fixed;bottom:100px;left:0;right:0;background:#fff">App öffnen für das beste Erlebnis</div>`,
    hidden: ['#cookie', '#promo'], visible: [],
  },
  // x.com logged out: a layer with a transparent full-screen mask and a cookie sheet; html scroll
  // locked by an inline style that the page re-applies.
  'x.com cookie sheet without decline button: sheet and mask hidden, scroll stays unlocked': {
    html: `<div id="react-root"><main id="m">${FEED}</main></div>
      <div id="layers">
        <div id="mask" style="position:absolute;top:0;left:0;width:100%;height:100vh;z-index:5"></div>
        <div id="sheet" style="position:fixed;left:0;right:0;bottom:0;background:#fff;z-index:6">
          Did someone say … cookies? X and its partners use cookies. <button>Accept all cookies</button></div></div>
      <script>document.documentElement.style.overflow = 'hidden';
        setTimeout(function () { document.documentElement.style.overflow = 'hidden'; }, 900);</script>`,
    hidden: ['#mask'], visible: ['#m'],
    check: async (p) => {
      await p.waitForTimeout(1200);
      assert.notEqual(await p.$eval('html', (e) => getComputedStyle(e).overflowY), 'hidden', 'html lock re-applied by page is overridden');
      assert.equal(await p.evaluate(() => document.elementFromPoint(195, 400).closest('#m') !== null), true, 'taps reach the content');
      assert.equal(await p.isVisible('#sheet'), false, 'cookie sheet hidden');
    },
  },
  'cookie banner with "Refuse non-essential cookies": declined, site closes it itself': {
    html: `<main id="m">${FEED}</main>
      <div id="sheet" role="dialog" style="position:fixed;left:0;right:0;bottom:0;background:#fff">
        Did someone say … cookies? <button id="acc">Accept all cookies</button>
        <button id="ref">Refuse non-essential cookies</button></div>
      <script>document.documentElement.style.overflow = 'hidden'; window.choice = '';
        document.getElementById('acc').onclick = function () { window.choice = 'accept'; };
        document.getElementById('ref').onclick = function () { window.choice = 'refuse';
          document.getElementById('sheet').remove(); document.documentElement.style.overflow = ''; };</script>`,
    hidden: [], visible: ['#m'],
    check: async (p) => {
      assert.equal(await p.evaluate(() => window.choice), 'refuse');
      assert.equal(await p.$('#sheet'), null, 'site removed its banner');
      assert.notEqual(await p.$eval('html', (e) => getComputedStyle(e).overflowY), 'hidden');
    },
  },
  'x.com "See this post in the app" modal: closed with Escape, page lifts its own lock': {
    html: radixDialog(true), hidden: [], visible: ['#m'],
    after: async (p) => { await p.waitForTimeout(500); },
    check: async (p) => {
      assert.equal(await p.evaluate(() => window.ivClosed), true, 'closed the page\'s own way');
      assert.equal(await p.$('#dlg'), null);
      assert.equal(await p.evaluate(() => !new WheelEvent('wheel', { cancelable: true, bubbles: true }).defaultPrevented &&
        document.querySelector('#m').dispatchEvent(new WheelEvent('wheel', { cancelable: true, bubbles: true }))), true, 'wheel not cancelled');
      await scrollable(p);
    },
  },
  'modal that ignores Escape: hidden, tap block and scroll lock overridden': {
    html: radixDialog(false), hidden: ['#dlg'], visible: ['#m'],
    after: async (p) => { await p.waitForTimeout(900); },
    check: scrollable,
  },
  'long content dialog stays': {
    html: `<main>${FEED}</main><div id="post" role="dialog" style="position:fixed;inset:5%;background:#fff;overflow:auto">
      ${'Caption text with log in mention. '.repeat(40)}</div>`,
    hidden: [], visible: ['#post'],
  },
  'class-based promos (reddit xpromo, smart banner)': {
    html: `<main id="m">${FEED}</main><div id="x" class="xpromo-bottom-sheet">Reddit is better</div>
      <div id="s" class="SmartBanner_root__abc">Get it</div>`,
    hidden: ['#x', '#s'], visible: ['#m'],
  },
  'sticky content header stays': {
    html: `<main><h2 id="h" style="position:sticky;top:0;background:#fff">Trending now</h2>${FEED}</main>`,
    hidden: [], visible: ['#h'],
  },
  'no sweep loop when idle': {
    html: `<style>body{overflow:hidden}</style><main id="content" style="filter:blur(4px)">${FEED}</main>
      <div id="modal" role="dialog" style="position:fixed;inset:30% 10%;background:#fff">Log in</div>`,
    after: async (p) => {
      const before = await p.evaluate(() => window.__iv.sweeps);
      await p.waitForTimeout(2000);
      const after = await p.evaluate(() => window.__iv.sweeps);
      assert.ok(after - before <= 1, `sweeps kept running while idle: ${after - before}`);
    },
    hidden: ['#modal'], visible: ['#content'],
  },
  'instagram reel: absolute "continue watching" overlay inside fixed player': {
    html: `<div id="player" style="position:fixed;inset:0;background:#000">
        <video id="v" style="width:100%;height:100%"></video>
        <div id="caption" style="position:absolute;left:0;right:0;bottom:60px;height:200px;color:#fff">natgeo · Original audio</div>
        <div id="cw" style="position:absolute;inset:0;background:rgba(0,0,0,.5);color:#fff">
          Continue watching on Instagram <button>Log in</button></div></div>`,
    hidden: ['#cw'], visible: ['#player', '#v', '#caption'],
  },
  'instagram post: "see more from" dialog with avatar, no login words': {
    html: `<main id="m">${FEED}</main>
      <div id="sheet" role="dialog" style="position:fixed;left:0;right:0;bottom:0;height:300px;background:#fff">
        <img src="data:image/gif;base64,R0lGODlhAQABAAAAACw=" alt=""> See more from natgeo</div>`,
    hidden: ['#sheet'], visible: ['#m'],
  },
  'german absolute promo over post grid, blur removed': {
    html: `<style>body{overflow:hidden}</style>
      <section style="position:relative">
        <div id="grid" style="filter:blur(8px)"><a href="/p/X/">post</a>${FEED}</div>
        <div id="promo" style="position:absolute;top:0;left:0;right:0;height:600px">Mehr von natgeo ansehen – melde dich an</div>
      </section>`,
    hidden: ['#promo'], visible: ['#grid'],
    check: async (p) => {
      assert.equal(await p.$eval('#grid', (e) => getComputedStyle(e).filter), 'none', 'blur removed');
    },
  },
  'small absolute content labels stay': {
    html: `<article style="position:relative;height:400px"><img src="" style="width:100%;height:100%">
        <span id="tag" style="position:absolute;bottom:8px;left:8px">Log in to like · 2 days ago</span></article>${FEED}`,
    hidden: [], visible: ['#tag'],
  },
  'viewer search box in a nag-worded hero stays; login modal with password goes': {
    html: `<div id="hero" style="position:fixed;top:0;left:0;right:0;height:300px;background:#fff">
        View Instagram stories anonymously <input id="q" placeholder="Username"><button>Download</button></div>
      <div id="login" role="dialog" style="position:fixed;inset:40% 10%;background:#fff">Log in
        <input name="username"><input type="password" name="password"></div>`,
    hidden: ['#login'], visible: ['#hero', '#q'],
  },
  'report lists floating elements with decisions': {
    html: `<main>${FEED}</main><div id="modal" role="dialog" style="position:fixed;inset:30% 10%;background:#fff">Log in</div>
      <nav id="nav" style="position:fixed;top:0;height:40px;width:100%">Home</nav>`,
    after: async (p) => {
      const rep = JSON.parse(await p.evaluate(() => window.__iv.report()));
      const modal = rep.elements.find((e) => e.id === 'modal');
      const nav = rep.elements.find((e) => e.id === 'nav');
      assert.ok(modal && modal.hidden === true, 'modal reported as hidden');
      assert.ok(nav && nav.hidden === false, 'nav reported as kept');
      assert.ok(rep.hiddenCount >= 1);
    },
    hidden: ['#modal'], visible: ['#nav'],
  },
  'late modal after scrolling (SPA)': {
    html: `<main id="m">${FEED}</main>`,
    after: async (p) => {
      await p.evaluate(() => {
        const d = document.createElement('div');
        d.id = 'late';
        d.setAttribute('role', 'dialog');
        d.style.cssText = 'position:fixed;inset:20% 10%;background:#fff';
        d.textContent = 'Sign up for TikTok';
        document.body.appendChild(d);
      });
      await p.waitForTimeout(500);
    },
    hidden: ['#late'], visible: ['#m'],
  },
};

const browser = await chromium.launch();
const ctx = await browser.newContext({ viewport: { width: 390, height: 844 }, isMobile: true });
let failed = 0;
for (const [name, c] of Object.entries(cases)) {
  const page = await ctx.newPage();
  try {
    await page.setContent(`<!doctype html><html><head></head><body style="margin:0">${c.html}</body></html>`);
    await page.evaluate(script);
    await page.waitForTimeout(400);
    if (c.after) await c.after(page);
    for (const sel of c.hidden) assert.equal(await page.isVisible(sel), false, `${sel} should be hidden`);
    for (const sel of c.visible) assert.equal(await page.isVisible(sel), true, `${sel} should stay visible`);
    if (c.check) await c.check(page);
    console.log(`ok   ${name}`);
  } catch (e) {
    failed++;
    console.log(`FAIL ${name}: ${e.message}`);
  }
  await page.close();
}
await browser.close();
process.exit(failed ? 1 : 0);
