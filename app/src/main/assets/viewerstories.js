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

  // The "Stories" tab, if the page has a tab bar. Re-checked on every poll: it is clicked (at most 3 times,
  // 1.5 s apart) until it is the active one, because many viewers show "Posts" first and render the tabs
  // only after the search. Media count as stories only once the tab is really active.
  function findTab() {
    var tabs = document.querySelectorAll('[role="tab"],button,a,li,span');
    for (var i = 0; i < tabs.length; i++) {
      var t = tabs[i];
      if (t.children.length > 2 || !STORIES.test(own(t)) || !visible(t)) continue;
      return t;
    }
    return null;
  }
  function isActive(t) {
    return t.getAttribute('aria-selected') === 'true' || t.getAttribute('aria-current') === 'true' ||
      /(^|[\s_-])(active|selected|current)\b/i.test(t.className || '');
  }
  var tabEl = findTab(), tab = '';
  if (tabEl) {
    var isTab = tabEl.getAttribute('role') === 'tab' ||
      /tab/i.test((tabEl.className || '') + ' ' + ((tabEl.parentElement && tabEl.parentElement.className) || ''));
    if (!isTab) tab = 'heading';
    else if (isActive(tabEl)) tab = 'active';
    else {
      var st = window.__ivStoryTab || (window.__ivStoryTab = { clicks: 0, at: 0 });
      if (st.clicks < 3 && Date.now() - st.at > 1500) { tabEl.click(); st.clicks++; st.at = Date.now(); }
      tab = 'clicked';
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

  var DL_TEXT = /^(download|herunterladen|save|speichern|download (video|photo|image|story|hd))$/i;
  var anchors = Array.prototype.filter.call(document.querySelectorAll('a[href]'), function (a) {
    return a.href.indexOf('javascript:') !== 0 && visible(a) && (a.hasAttribute('download') || DL_TEXT.test(own(a)));
  });
  function dlCount(n) { var c = 0; for (var i = 0; i < anchors.length; i++) if (n.contains(anchors[i])) c++; return c; }
  /** The card around a download button: the largest ancestor holding media and no other download button. */
  function cardOf(a) {
    var card = null;
    for (var n = a.parentElement; n && n !== document.body; n = n.parentElement) {
      if (dlCount(n) > 1 || (card && n.querySelector('form,h1,h2'))) break;
      if (n.querySelector('img,video')) card = n;
      if (card && n.tagName === 'LI') break;
    }
    return card;
  }
  function round(img) {
    var r = img.getBoundingClientRect(), rad = getComputedStyle(img).borderTopLeftRadius || '0';
    var radius = rad.indexOf('%') > 0 ? parseFloat(rad) / 100 * r.width : (parseFloat(rad) || 0);
    return r.width > 0 && radius >= r.width * 0.4;
  }
  function decoded(u) { try { return decodeURIComponent(u); } catch (e) { return u; } }

  var cards = [];
  anchors.forEach(function (a) {
    var card = cardOf(a);
    if (!card || cards.indexOf(card) >= 0) return;
    cards.push(card);
    var vid = card.querySelector('video'), best = null, area = 0;
    Array.prototype.forEach.call(card.querySelectorAll('img'), function (img) {
      var r = img.getBoundingClientRect(), ar = Math.max(r.width * r.height, (img.naturalWidth || 0) * (img.naturalHeight || 0));
      if (!round(img) && ar > area) { best = img; area = ar; }
    });
    var preview = vid ? (vid.getAttribute('poster') || '') : best ? (best.currentSrc || best.getAttribute('src') || best.getAttribute('data-src') || '') : '';
    var classes = (card.className || '') + ' ' + Array.prototype.map.call(card.querySelectorAll('[class]'), function (e) { return e.className; }).join(' ');
    var isVideo = !!vid || /\.(mp4|m3u8|mov)\b|[?&](type|kind|ext)=(video|mp4)\b|\/video\//i.test(decoded(a.href)) ||
      /(^|[\s_-])(video|play|player)([\s_-]|$)/i.test(classes) || /^download (video|hd)$/i.test(own(a));
    var src = vid ? (vid.currentSrc || vid.getAttribute('src') || '') : '';
    var dl = abs(a.href);
    // A video's preview is just a picture: play the download link. Images show the preview (it renders
    // without the download's attachment headers); the download link stays as fallback.
    if (isVideo && (!src || src.indexOf('blob:') === 0)) src = dl;
    if (!isVideo) src = preview || dl;
    src = abs(src);
    if (!src || seen[src]) return;
    seen[src] = 1;
    items.push({ type: isVideo ? 'video' : 'image', src: src, thumb: preview ? abs(preview) : '', dl: dl,
      section: tab === 'active' ? 'Stories' : sectionOf(card), card: 1 });
  });

  // Without result cards: loose media on the page (videos, large images), grouped by section.
  // Pages that use result cards: loose media only count with an explicit section label (see StorySource).
  if (cards.length) window.__ivCardsSeen = true;
  function inCard(el) { for (var i = 0; i < cards.length; i++) if (cards[i].contains(el)) return true; return false; }
  var videos = document.querySelectorAll('video');
  for (var v = 0; v < videos.length; v++) {
    var vid = videos[v], source = vid.querySelector('source');
    if (inCard(vid)) continue;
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
    if (img.closest('video') || inCard(img)) continue;
    add('image', img.currentSrc || img.getAttribute('src') || img.getAttribute('data-src'), '', img);
  }

  var body = own(document.body || document.documentElement).slice(0, 20000);
  return {
    filled: filled,
    tab: tab,
    cards: !!window.__ivCardsSeen,
    items: items.slice(0, 60),
    // While the Stories tab is still being switched to, the page's "none" text may belong to another tab.
    none: tab !== 'clicked' && /no (active |current |new )?stor(y|ies)|(hasn'?t|has not|did not|didn'?t) (posted |shared )?(any )?stor|keine (aktuellen |neuen )?stor|0 stor(y|ies)/i.test(body),
    priv: /(this )?account is private|private account|privates? konto|konto ist privat/i.test(body),
    missing: /user (was )?not found|no (such )?(user|account)|account (does not|doesn'?t) exist|nutzer nicht gefunden|kein konto/i.test(body),
    limited: /too many requests|rate limit|try again later|captcha|verify you are human|später erneut/i.test(body),
    sections: Array.prototype.slice.call(document.querySelectorAll('h1,h2,h3,h4,[role="tab"]'), 0, 12).map(own).filter(function (s) { return s && s.length < 40; })
  };
};
