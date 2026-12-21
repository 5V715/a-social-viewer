/*
 * A Social Viewer post extraction for the new-post check / feed. Loaded into the hidden WebView, then
 * called as __ivExtract(pattern). Returns the page's posts in page order as strings
 * "url\u001fthumbnail\u001ftime\u001ftext" (empty fields allowed). Also run by webtest/extract.test.mjs.
 */
window.__ivExtract = function (re) {
  var r = new RegExp(re), out = [], seen = {}, S = '\u001f';
  function clean(s) { return (s || '').replace(/[\s\u001f]+/g, ' ').trim().slice(0, 300); }
  function thumb(a) {
    var img = a.querySelector('img');
    if (img) {
      var src = img.currentSrc || img.getAttribute('src') || img.getAttribute('data-src') || '';
      if (!src || src.indexOf('data:') === 0) {
        var set = img.getAttribute('srcset') || img.getAttribute('data-srcset') || '';
        src = set.split(',')[0].trim().split(' ')[0];
      }
      if (src && src.indexOf('data:') !== 0) return new URL(src, location.href).href;
    }
    var bg = a.querySelector('[style*="background-image"]') || a;
    var m = (bg.style && bg.style.backgroundImage || '').match(/url\(["']?([^"')]+)/);
    return m ? new URL(m[1], location.href).href : '';
  }
  function time(a) {
    for (var n = a, d = 0; n && d < 6; n = n.parentElement, d++) {
      var t = n.querySelector && n.querySelector('time[datetime]');
      if (t) return t.getAttribute('datetime');
      var ts = n.getAttribute && (n.getAttribute('created-timestamp') || n.getAttribute('data-timestamp'));
      if (ts) return ts;
    }
    return '';
  }
  function text(a) {
    var img = a.querySelector('img');
    var t = (a.innerText || '').trim();
    return clean(t.length >= 3 ? t : (img && img.getAttribute('alt')) || a.getAttribute('aria-label') || '');
  }
  var links = document.querySelectorAll('a[href]');
  for (var i = 0; i < links.length && out.length < 40; i++) {
    var a = links[i], u = a.href.split('#')[0].split('?')[0];
    if (!r.test(u)) continue;
    if (seen[u] !== undefined) {
      // Same post linked twice (image + caption): fill in what the first link lacked.
      var parts = out[seen[u]].split(S);
      if (!parts[1]) parts[1] = thumb(a);
      if (!parts[2]) parts[2] = time(a);
      if (!parts[3]) parts[3] = text(a);
      out[seen[u]] = parts.join(S);
      continue;
    }
    seen[u] = out.length;
    out.push([u, thumb(a), time(a), text(a)].join(S));
  }
  return out;
};
