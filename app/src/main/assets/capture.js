/*
 * A Social Viewer JSON capture for the feed check. Runs at document start in the hidden checker WebView only.
 *
 * Profiles load their posts as JSON (Instagram/Threads GraphQL, TikTok item_list, Reddit listings) or
 * embed it in the HTML. Instead of making requests of its own, this reads the responses the page
 * fetches anyway and keeps post details (id, time, thumbnail, text) in window.__ivCaptured as strings
 * "id\u001ftime\u001fthumbnail\u001ftext". Nothing leaves the device.
 */
(function () {
  if (window.__ivCaptured) return;
  var S = '\u001f', out = [], seen = {}, MAX = 200;
  window.__ivCaptured = out;
  // For diagnostics: the data requests the page made ("status path"), newest last. Paths only, no queries.
  var requests = [];
  window.__ivSeen = requests;
  function note(status, url) {
    try {
      var u = new URL(url, location.href);
      var entry = status + ' ' + (u.host === location.host ? '' : u.host) + u.pathname.slice(0, 70);
      if (requests[requests.length - 1] !== entry) requests.push(entry);
      if (requests.length > 30) requests.shift();
    } catch (e) {}
  }

  function clean(s) { return (s == null ? '' : String(s)).replace(/[\s\u001f]+/g, ' ').trim().slice(0, 300); }
  function first(a) { return a && a.length ? a[0] : null; }
  function https(u) { return typeof u === 'string' && u.indexOf('https://') === 0 ? u : ''; }
  /** Safe nested lookup: get(o, 'a', 'b', 0) → o.a.b[0] or undefined. */
  function get(o) {
    for (var i = 1; i < arguments.length && o != null; i++) o = o[arguments[i]];
    return o;
  }

  /** One post-like object → [id, time(s|ms|iso), thumb, text], or null. Schemas drift; check shapes. */
  function asPost(o) {
    // Instagram / Threads (GraphQL and REST): code|shortcode + taken_at|taken_at_timestamp
    var code = typeof o.code === 'string' ? o.code : (typeof o.shortcode === 'string' ? o.shortcode : null);
    if (code && /^[A-Za-z0-9_-]{5,}$/.test(code) && (o.taken_at || o.taken_at_timestamp || o.display_url || o.image_versions2)) {
      var cands = o.image_versions2 && o.image_versions2.candidates;
      var cap = o.caption && typeof o.caption === 'object' ? o.caption.text
        : (o.edge_media_to_caption && first(o.edge_media_to_caption.edges) || { node: {} }).node.text;
      var thumb = https(o.thumbnail_src) || https(o.display_url) || https(cands && (cands[cands.length > 1 ? 1 : 0] || {}).url);
      if (!thumb && o.carousel_media && o.carousel_media[0]) {
        var cc = o.carousel_media[0].image_versions2 && o.carousel_media[0].image_versions2.candidates;
        thumb = https(cc && cc[0] && cc[0].url);
      }
      return [code, o.taken_at || o.taken_at_timestamp || '', thumb, cap || o.accessibility_caption || ''];
    }
    // TikTok item: 19-digit id + createTime
    if (typeof o.id === 'string' && /^\d{15,20}$/.test(o.id) && o.createTime) {
      var v = o.video || {};
      return [o.id, o.createTime, https(v.cover) || https(v.originCover) || https(v.dynamicCover) ||
        https(get(o, 'imagePost', 'cover', 'imageURL', 'urlList', 0)), o.desc || ''];
    }
    // Reddit listing child: name t3_<id> + created_utc
    if (typeof o.name === 'string' && /^t3_[a-z0-9]+$/.test(o.name) && o.created_utc) {
      var prev = o.preview && first(o.preview.images);
      var pu = prev && prev.source && prev.source.url ? prev.source.url.replace(/&amp;/g, '&') : '';
      return [o.name.slice(3), o.created_utc, https(pu) || https(o.thumbnail), o.title || ''];
    }
    return null;
  }

  function walk(node, depth) {
    if (!node || typeof node !== 'object' || depth > 40 || out.length >= MAX) return;
    if (Array.isArray(node)) { for (var i = 0; i < node.length; i++) walk(node[i], depth + 1); return; }
    var p = null;
    try { p = asPost(node); } catch (e) {}
    if (p && !seen[p[0]]) {
      seen[p[0]] = 1;
      out.push([p[0], clean(p[1]), p[2], clean(p[3])].join(S));
    }
    for (var k in node) if (Object.prototype.hasOwnProperty.call(node, k)) walk(node[k], depth + 1);
  }

  function consume(text) {
    if (!text || text.length > 8e6) return;
    // Some endpoints prefix JSON with "for (;;);" or send several JSON documents separated by newlines.
    text = String(text).replace(/^for \(;;\);/, '').trim();
    if (text.charAt(0) !== '{' && text.charAt(0) !== '[') return;
    try { walk(JSON.parse(text), 0); return; } catch (e) {}
    text.split('\n').forEach(function (line) { try { walk(JSON.parse(line), 0); } catch (e) {} });
  }

  // Lets a source feed in JSON it found elsewhere on the page (e.g. Instagram's embed contextJSON).
  window.__ivConsume = consume;

  // fetch(): read a clone of JSON-looking responses, hand the original back untouched.
  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function () {
      return origFetch.apply(this, arguments).then(function (res) {
        try {
          var ct = res.headers.get('content-type') || '';
          if (/json|javascript|text\/plain/.test(ct)) {
            note(res.status, res.url);
            res.clone().text().then(consume, function () {});
          }
        } catch (e) {}
        return res;
      });
    };
  }

  // XMLHttpRequest: listen for load on every request.
  var origSend = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.send = function () {
    this.addEventListener('load', function () {
      try {
        var ct = this.getResponseHeader('content-type') || '';
        if (/json|javascript|text\/plain/.test(ct)) note(this.status, this.responseURL);
        if (this.responseType === '' || this.responseType === 'text') consume(this.responseText);
        else if (this.responseType === 'json') walk(this.response, 0);
      } catch (e) {}
    });
    return origSend.apply(this, arguments);
  };

  // JSON embedded in the HTML (TikTok rehydration data, Next.js, Instagram/Threads preloaded queries).
  function scanScripts() {
    var scripts = document.querySelectorAll('script[type="application/json"],script[type="application/ld+json"],script#__NEXT_DATA__');
    for (var i = 0; i < scripts.length; i++) {
      if (scripts[i].__ivDone) continue;
      scripts[i].__ivDone = true;
      consume((scripts[i].textContent || '').trim());
    }
  }
  document.addEventListener('DOMContentLoaded', scanScripts);
  window.addEventListener('load', scanScripts);
  if (document.readyState !== 'loading') scanScripts();
})();
