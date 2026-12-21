/*
 * A Social Viewer "Report page structure" debug action: a compact summary of a page's forms, inputs,
 * buttons, media and link patterns, so support for a site (e.g. a story viewer) can be built without
 * guessing. Values typed into inputs and cookies are never included.
 */
window.__ivPageReport = function () {
  function short(s, n) { return (s == null ? '' : String(s)).replace(/\s+/g, ' ').trim().slice(0, n || 80); }
  function host(u) { try { return new URL(u, location.href).host; } catch (e) { return ''; } }
  function shape(u) {
    // Path with ids/usernames generalised, to show patterns without dumping every link.
    try {
      var x = new URL(u, location.href);
      return x.host + x.pathname.replace(/\/\d{3,}/g, '/<num>').replace(/\/[A-Za-z0-9_-]{20,}/g, '/<id>');
    } catch (e) { return ''; }
  }
  function count(list) {
    var m = {};
    list.forEach(function (k) { if (k) m[k] = (m[k] || 0) + 1; });
    return Object.keys(m).sort(function (a, b) { return m[b] - m[a]; }).slice(0, 25)
      .map(function (k) { return m[k] + '× ' + k; });
  }

  var forms = Array.prototype.map.call(document.forms, function (f) {
    return { action: short(f.getAttribute('action'), 120), method: f.method, id: f.id, cls: short(f.className, 60) };
  });
  var inputs = Array.prototype.slice.call(document.querySelectorAll('input,textarea,select'), 0, 30).map(function (el) {
    return { tag: el.tagName.toLowerCase(), type: el.type, name: el.name, id: el.id,
      placeholder: short(el.placeholder), cls: short(el.className, 60), inForm: !!el.form };
  });
  var buttons = Array.prototype.slice.call(document.querySelectorAll('button,input[type=submit],[role=button]'), 0, 30).map(function (b) {
    return { text: short(b.innerText || b.value || b.getAttribute('aria-label'), 40), type: b.type, id: b.id, cls: short(b.className, 60) };
  });
  var imgs = Array.prototype.map.call(document.images, function (i) { return i.currentSrc || i.src; });
  var videos = Array.prototype.map.call(document.querySelectorAll('video,video source'), function (v) { return v.currentSrc || v.src; });
  var links = Array.prototype.map.call(document.querySelectorAll('a[href]'), function (a) { return a.href; });
  var downloads = Array.prototype.slice.call(document.querySelectorAll('a[download],a[href*=".mp4"],a[href*=".jpg"],a[href*="download"]'), 0, 10)
    .map(function (a) { return { text: short(a.innerText, 40), shape: shape(a.href), cls: short(a.className, 60) }; });
  var headings = Array.prototype.slice.call(document.querySelectorAll('h1,h2,h3,[role=tab]'), 0, 20)
    .map(function (h) { return short(h.innerText, 60); });

  // Containers that repeat (result cards): class names used by 3+ siblings that contain media.
  var cards = {};
  Array.prototype.forEach.call(document.querySelectorAll('img,video'), function (m) {
    for (var n = m.parentElement, d = 0; n && d < 5; n = n.parentElement, d++) {
      if (n.className && typeof n.className === 'string') { cards[n.tagName.toLowerCase() + '.' + n.className.split(/\s+/)[0]] = (cards[n.tagName.toLowerCase() + '.' + n.className.split(/\s+/)[0]] || 0) + 1; }
    }
  });
  var repeated = Object.keys(cards).filter(function (k) { return cards[k] >= 3; }).slice(0, 15)
    .map(function (k) { return cards[k] + '× ' + k; });

  return JSON.stringify({
    url: location.origin + location.pathname, title: short(document.title, 100),
    forms: forms, inputs: inputs, buttons: buttons, headings: headings,
    images: { count: imgs.length, hosts: count(imgs.map(host)) },
    videos: { count: videos.length, hosts: count(videos.map(host)) },
    links: { count: links.length, patterns: count(links.map(shape)) },
    downloads: downloads, repeatedContainers: repeated
  }, null, 1);
};
