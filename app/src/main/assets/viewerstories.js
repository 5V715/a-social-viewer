/*
 * A Social Viewer: reads Instagram stories from a story viewer site's result page in the hidden
 * WebView (after viewerfill.js typed the username in). Generic, because viewer sites differ and change:
 * - media (videos, large images) are grouped by the section label above them ("Stories", "Posts", …),
 * - a "Stories" tab is clicked once if it isn't the active one,
 * - "no stories" / "private" / "not found" messages are recognised.
 * Returns plain data; the app polls it until it settles. Also run by webtest/viewerstories.test.mjs.
 */
window.__ivViewerStories = function (username, fill) {
  var filled = fill ? (window.__ivFill ? window.__ivFill(username) : 'no-filler') : 'not needed';

  var SECTION = /^(stor(y|ies|ys)|posts?|beiträge|reels?|highlights?|igtv|videos?)(\s*\(?\d+\)?)?$/i;
  var STORIES = /^stor(y|ies|ys)(\s*\(?\d+\)?)?$/i;

  function own(el) { return (el.innerText || el.textContent || '').trim().replace(/\s+/g, ' '); }
  function visible(el) {
    var r = el.getBoundingClientRect(), cs = getComputedStyle(el);
    return r.width > 0 && r.height > 0 && cs.display !== 'none' && cs.visibility !== 'hidden';
  }

  // Click the "Stories" tab once if a tab bar exists and it isn't active.
  if (!window.__ivStoryTab) {
    var tabs = document.querySelectorAll('[role="tab"],button,a,li,span');
    for (var i = 0; i < tabs.length; i++) {
      var t = tabs[i];
      if (t.children.length > 2 || !STORIES.test(own(t)) || !visible(t)) continue;
      var active = t.getAttribute('aria-selected') === 'true' || /\b(active|selected|current)\b/i.test(t.className || '');
      var isTab = t.getAttribute('role') === 'tab' || /tab/i.test((t.className || '') + ' ' + ((t.parentElement && t.parentElement.className) || ''));
      if (isTab && !active) { t.click(); window.__ivStoryTab = 'clicked'; }
      else window.__ivStoryTab = isTab ? 'active' : 'heading';
      break;
    }
  }

  /** Section label for a media element: nearest short heading-like text above it. */
  function sectionOf(el) {
    for (var n = el, depth = 0; n && n !== document.body && depth < 12; n = n.parentElement, depth++) {
      for (var s = n.previousElementSibling, k = 0; s && k < 4; s = s.previousElementSibling, k++) {
        var txt = own(s);
        if (txt.length > 0 && txt.length < 30 && SECTION.test(txt)) return txt;
        var h = s.querySelector && s.querySelector('h1,h2,h3,h4,[role="tab"][aria-selected="true"]');
        if (h && SECTION.test(own(h))) return own(h);
      }
      var label = n.getAttribute && (n.getAttribute('aria-label') || n.getAttribute('data-type') || n.id || '');
      if (label && /stor(y|ies)/i.test(label)) return 'Stories';
      if (label && /post|reel|highlight/i.test(label)) return label;
    }
    return '';
  }

  function abs(u) { try { return new URL(u, location.href).href; } catch (e) { return ''; } }

  function downloadLink(el) {
    for (var n = el, d = 0; n && d < 5; n = n.parentElement, d++) {
      var a = n.querySelector && n.querySelector('a[download],a[href*=".mp4"],a[href*=".jpg"],a[href*="download"],a[href*="dl="]');
      if (a && a.href && a.href.indexOf('javascript:') !== 0) return a.href;
    }
    return '';
  }

  var items = [], seen = {};
  function add(type, src, thumb, el) {
    src = abs(src);
    if (!src || src.indexOf('data:') === 0 || src.indexOf('blob:') === 0 || seen[src]) return;
    seen[src] = 1;
    items.push({ type: type, src: src, thumb: thumb ? abs(thumb) : '', dl: downloadLink(el), section: sectionOf(el) });
  }

  var videos = document.querySelectorAll('video');
  for (var v = 0; v < videos.length; v++) {
    var vid = videos[v], source = vid.querySelector('source');
    add('video', vid.currentSrc || vid.getAttribute('src') || (source && source.getAttribute('src')), vid.getAttribute('poster'), vid);
  }
  var imgs = document.images;
  for (var m = 0; m < imgs.length; m++) {
    var img = imgs[m], r = img.getBoundingClientRect();
    var w = Math.max(img.naturalWidth || 0, r.width), h = Math.max(img.naturalHeight || 0, r.height);
    if (w < 150 || h < 150) continue;                                  // icons, logos
    var rad = getComputedStyle(img).borderTopLeftRadius || '0';
    var radius = rad.indexOf('%') > 0 ? parseFloat(rad) / 100 * r.width : (parseFloat(rad) || 0);
    if (r.width > 0 && radius >= r.width * 0.4) continue;             // round profile picture
    if (img.closest('video')) continue;
    add('image', img.currentSrc || img.getAttribute('src') || img.getAttribute('data-src'), '', img);
  }

  var body = own(document.body || document.documentElement).slice(0, 20000);
  return {
    filled: filled,
    tab: window.__ivStoryTab || '',
    items: items.slice(0, 60),
    none: /no (active |current |new )?stor(y|ies)|(hasn'?t|has not|did not|didn'?t) (posted |shared )?(any )?stor|keine (aktuellen |neuen )?stor|0 stor(y|ies)/i.test(body),
    priv: /(this )?account is private|private account|privates? konto|konto ist privat/i.test(body),
    missing: /user (was )?not found|no (such )?(user|account)|account (does not|doesn'?t) exist|nutzer nicht gefunden|kein konto/i.test(body),
    limited: /too many requests|rate limit|try again later|captcha|verify you are human|später erneut/i.test(body),
    sections: Array.prototype.slice.call(document.querySelectorAll('h1,h2,h3,h4,[role="tab"]'), 0, 12).map(own).filter(function (s) { return s && s.length < 40; })
  };
};
