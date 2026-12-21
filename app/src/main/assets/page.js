/*
 * A Social Viewer page readers, run in the hidden WebView by the per-network sources (after extract.js;
 * capture.js already ran at document start). Each call returns plain data; __ivPage wraps it up as
 * the JSON string the app polls for. Also run by webtest/page.test.mjs.
 */

/** Common result: post links, captured JSON posts, and page facts for diagnostics. */
window.__ivPage = function (pattern, extra) {
  var o = extra || {};
  o.cap = window.__ivCaptured || [];
  o.links = window.__ivExtract ? window.__ivExtract(pattern) : [];
  o.path = location.pathname;
  o.title = document.title;
  o.seen = window.__ivSeen || [];
  return JSON.stringify(o);
};

/** Open Graph tags (name, picture, description): most profile pages have them. */
window.__ivOg = function () {
  function meta(p) { var m = document.querySelector('meta[property="' + p + '"]'); return (m && m.content) || ''; }
  return { title: meta('og:title'), image: meta('og:image'), description: meta('og:description') };
};

/**
 * Instagram profile page. Everything here runs at most once per page load:
 * - asks for the profile JSON from inside the page (answers when logged in; 404 logged out),
 * - picks "essential cookies only" on the EU cookie prompt so the page continues loading,
 * - scrolls once so the grid loads.
 */
window.__ivIgProfile = function (user, appId) {
  if (!window.__ivIgReq) {
    window.__ivIgReq = 1;
    try {
      var m = document.cookie.match(/(?:^|; )csrftoken=([^;]+)/);
      var claim = '0';
      try { claim = sessionStorage.getItem('www-claim-v2') || '0'; } catch (e) {}
      fetch('/api/v1/users/web_profile_info/?username=' + encodeURIComponent(user), {
        credentials: 'include',
        headers: { 'x-ig-app-id': appId, 'x-asbd-id': '129477', 'x-csrftoken': m ? m[1] : '',
                   'x-ig-www-claim': claim, 'x-requested-with': 'XMLHttpRequest' }
      }).then(function (r) { return r.text().then(function (t) { window.__ivIgRes = { status: r.status, body: t.slice(0, 3000000) }; }); })
        .catch(function (e) { window.__ivIgRes = { status: 0, body: String(e) }; });
    } catch (e) { window.__ivIgRes = { status: 0, body: String(e) }; }
  }

  var uid = '';
  try {
    var h = document.documentElement.innerHTML;
    var idMatch = h.match(/"profile_id":"(\d+)"/) || h.match(/profilePage_(\d+)/);
    uid = idMatch ? idMatch[1] : '';
  } catch (e) {}

  var body = document.body ? document.body.innerText : '';
  var text = {
    gone: /Sorry, this page isn't available|Profile isn't available|Diese Seite ist leider nicht verf|Profil ist nicht verf/i.test(body),
    priv: /This account is private|Dieses Konto ist privat/i.test(body)
  };

  if (!window.__ivConsent) {
    var bs = document.querySelectorAll('button,[role="button"]');
    for (var i = 0; i < bs.length; i++) {
      var t = (bs[i].innerText || '').trim();
      if (/^(decline optional cookies|only allow essential cookies|optionale cookies ablehnen|nur erforderliche cookies erlauben)$/i.test(t)) {
        bs[i].click();
        window.__ivConsent = 'declined optional';
        break;
      }
    }
  }

  if (!window.__ivScrolled && document.body) {
    window.__ivScrolled = 1;
    window.scrollTo(0, 900);
  }

  return { res: window.__ivIgRes || null, og: window.__ivOg(), uid: uid, text: text, consent: window.__ivConsent || '' };
};

/**
 * Instagram embed page (instagram.com/<user>/embed/): its posts sit in an escaped "contextJSON"
 * string inside a script. Feeds them to capture.js once; returns how many blocks it found.
 */
window.__ivIgEmbed = function () {
  if (!window.__ivCtx) {
    var n = 0;
    try {
      for (var i = 0; i < document.scripts.length; i++) {
        var t = document.scripts[i].textContent || '';
        var re = /"contextJSON":"((?:[^"\\]|\\.)*)"/g, m;
        while ((m = re.exec(t))) {
          try {
            if (window.__ivConsume) { window.__ivConsume(JSON.parse('"' + m[1] + '"')); n++; }
          } catch (e) {}
        }
      }
    } catch (e) {}
    window.__ivCtx = n;
  }
  return { ctx: window.__ivCtx };
};

/** TikTok profile page: the user details embedded for rehydration. */
window.__ivTikTokUser = function () {
  var user = null;
  try {
    var el = document.getElementById('__UNIVERSAL_DATA_FOR_REHYDRATION__');
    if (el) {
      var scope = JSON.parse(el.textContent).__DEFAULT_SCOPE__ || {};
      user = scope['webapp.user-detail'] || null;
    }
  } catch (e) {}
  return { user: user };
};
