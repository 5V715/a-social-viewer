/*
 * A Social Viewer page filter. Injected into every page (repeatedly; guarded by window.__iv).
 *
 * Hides app-install banners, "open in app" / login / sign-up / cookie / promo overlays and the
 * dimmed backdrops behind them, then re-enables scrolling and removes content blur.
 * Never touches anything that contains a <video> or a lot of text (that is content, not an overlay).
 */
(function () {
  // Too early (no document yet): bail without setting the guard so a later injection runs.
  if (window.__iv || !document.documentElement) return;
  window.__iv = { hidden: 0, sweeps: 0 };

  var HIDE = 'data-iv-hidden';

  // Words that make a floating element a nag rather than content (English + German).
  var NAG = new RegExp([
    '\\b(open|use|get|continue|watch|view|see|switch to|try)\\b[^.\\n]{0,40}\\b(app|instagram|tiktok|reddit|threads|pinterest|facebook|x)\\b',
    'download( the)? app', 'install( the)? app', 'get the app', '\\bin(stall)? app\\b', 'app store', 'google play',
    'log ?in', 'sign ?up', 'sign in', 'create (an |new )?account', 'join (now|today|reddit|tiktok|pinterest)',
    'not now', 'see more (posts|videos|photos|from)', '\\bmore from\\b', 'never miss', 'cookies?', 'premium', 'upgrade',
    'free trial', 'continue watching', 'keep watching', 'watch (more|the full|this)', 'to (see|view|watch) (more|the full|all)',
    'get the full experience', 'see (photos|videos|posts) from', 'mehr von', 'weiter ansehen', 'weiterschauen',
    'melde dich an', 'um (mehr|alle|weitere)',
    'app (öffnen|herunterladen|installieren|laden|nutzen)', '(in der|zur) app', 'anmelden', 'registrieren',
    'konto erstellen', 'jetzt nicht', 'mehr (beiträge|videos)'
  ].join('|'), 'i');

  var CSS = [
    // Generic app-promo / smart-banner patterns used across sites.
    '[class*="OpenInApp" i]', '[class*="open-in-app" i]', '[class*="open_in_app" i]',
    '[class*="AppBanner" i]', '[class*="app-banner" i]', '[class*="smart-banner" i]', '[class*="smartbanner" i]',
    '[class*="AppInstall" i]', '[class*="app-install" i]', '[class*="download-app" i]', '[class*="DownloadApp" i]',
    '[class*="xpromo" i]', '[data-testid="BottomBar"]', '[id*="xpromo" i]', '[bundlename*="xpromo" i]', '[class*="upsell" i]',
    'a[href^="intent:"]', 'a[href*="play.google.com/store"]', 'a[href*="apps.apple.com"]',
    'a[href*="onelink.me"]', 'a[href*=".app.link"]', 'a[href*="app.adjust.com"]'
  ].join(',') + '{display:none!important}' +
    'html[data-iv-unlock],html[data-iv-unlock] body{overflow-y:auto!important;overscroll-behavior-y:auto!important;touch-action:auto!important;pointer-events:auto!important}';

  function addStyle() {
    if (!document.head || document.getElementById('iv-style')) return;
    var s = document.createElement('style');
    s.id = 'iv-style';
    s.textContent = CSS;
    document.head.appendChild(s);
  }

  // Cookie banners: pick the "essential only" choice when offered, so the site closes its own banner
  // and lifts its own scroll lock (the most private choice; nothing optional is accepted).
  var COOKIES = /cookie/i;
  var DECLINE = /^(refuse non-essential cookies|reject (all|all cookies|non-essential( cookies)?|optional( cookies)?)|decline (all|optional|non-essential)( cookies)?|only (allow )?(essential|necessary)( cookies)?|use (only )?(essential|necessary) cookies( only)?|necessary only|essential only|nur (notwendige|erforderliche|essenzielle)( cookies)?( (erlauben|zulassen|akzeptieren|verwenden))?|(alle )?ablehnen|optionale cookies ablehnen|nicht notwendige cookies ablehnen)$/i;
  function declineCookies(el) {
    if (el.hasAttribute('data-iv-declined') || !COOKIES.test(el.innerText || '')) return false;
    var btns = el.querySelectorAll('button,[role="button"],a,input[type="button"],input[type="submit"]');
    for (var i = 0; i < btns.length; i++) {
      var t = ((btns[i].innerText || btns[i].value || '') + '').trim().replace(/\s+/g, ' ');
      if (DECLINE.test(t)) { el.setAttribute('data-iv-declined', ''); btns[i].click(); return true; }
    }
    return false;
  }

  /**
   * Modal nag dialogs: close them the page's own way first (a close button, else Escape), because
   * a merely hidden modal keeps its scroll lock, tap block (body pointer-events) and gesture
   * blocking listeners (e.g. the "See this post in the app" dialog on x.com). Returns true if a
   * close was attempted.
   */
  var CLOSE = /^(close|dismiss|schließen|schliessen|not now|jetzt nicht|maybe later|später|no,? thanks|nein,? danke|×|✕)$/i;
  function closeDialog(el) {
    if (el.hasAttribute('data-iv-closing')) return false;
    var modal = el.getAttribute('aria-modal') === 'true' || el.getAttribute('role') === 'dialog' ||
      el.getAttribute('role') === 'alertdialog' || el.tagName === 'DIALOG' || el.hasAttribute('data-state');
    if (!modal) return false;
    el.setAttribute('data-iv-closing', '');
    var btns = el.querySelectorAll('button,[role="button"]');
    for (var i = 0; i < btns.length; i++) {
      var label = (btns[i].getAttribute('aria-label') || btns[i].innerText || '').trim();
      if (CLOSE.test(label)) { btns[i].click(); return true; }
    }
    if (el.tagName === 'DIALOG' && el.close) { try { el.close(); return true; } catch (e) {} }
    var esc = { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true };
    (el.contains(document.activeElement) ? document.activeElement : el).dispatchEvent(new KeyboardEvent('keydown', esc));
    document.dispatchEvent(new KeyboardEvent('keydown', esc));
    return true;
  }

  /**
   * Empty full-screen layers next to a removed overlay (a transparent "mask" that catches taps
   * and scrolling, e.g. on x.com). Checked among the siblings of the overlay and of its parents.
   */
  function hideMasks(el) {
    for (var n = el, depth = 0; n && n.parentElement && n !== document.body && depth < 3; n = n.parentElement, depth++) {
      var sibs = n.parentElement.children;
      for (var i = 0; i < sibs.length; i++) {
        var m = sibs[i];
        if (m === n || m.hasAttribute(HIDE) || m === document.body) continue;
        var cs = getComputedStyle(m);
        if (cs.position !== 'absolute' && cs.position !== 'fixed') continue;
        if (!coversViewport(m.getBoundingClientRect()) || (m.innerText || '').trim().length > 0) continue;
        if (cs.backgroundImage !== 'none' || m.querySelector('img,video,canvas,picture,iframe,svg,a[href]')) continue;
        hide(m);
      }
    }
  }

  function hide(el) {
    if (!el || el === document.body || el === document.documentElement || el.hasAttribute(HIDE)) return;
    el.setAttribute(HIDE, '');
    el.style.setProperty('display', 'none', 'important');
    window.__iv.hidden++;
    hideMasks(el);
  }

  // Links to single posts on any supported site (Instagram, TikTok, X, Threads, Reddit, Pinterest).
  var POST_LINK = /\/(?:p|reel|tv)\/[\w-]{5,}|\/(?:video|photo)\/\d+|\/status\/\d+|\/post\/[\w-]+|\/comments\/[a-z0-9]+|\/pin\/\d+/;

  function postLinks(el) {
    var n = 0, links = el.querySelectorAll('a[href]');
    for (var i = 0; i < links.length; i++) if (POST_LINK.test(links[i].pathname)) n++;
    return n;
  }

  /** A search/text box without a password field is a tool (e.g. a viewer's search), not a nag. */
  function hasSearchBox(el) {
    return !!el.querySelector('input[type="search"],input[type="text"],input[type="url"],input:not([type])') &&
      !el.querySelector('input[type="password"]');
  }

  /** Floating elements: video, lots of text, a search box or a whole grid of posts is content. */
  function isContent(el) {
    if (el.querySelector('video') || hasSearchBox(el)) return true;
    var text = (el.innerText || '').trim();
    return text.length > 600 || postLinks(el) >= 6;
  }

  /** In-page elements are content as soon as they hold any post link or a few images. */
  function isInPageContent(el) {
    return !!el.querySelector('video') || postLinks(el) > 0 || el.querySelectorAll('img').length >= 2 || hasSearchBox(el);
  }

  function coversViewport(r) {
    return r.width >= innerWidth * 0.8 && r.height >= innerHeight * 0.8;
  }

  function isFloating(el, cs) {
    return cs.position === 'fixed' || cs.position === 'sticky' ||
      el.getAttribute('role') === 'dialog' || el.getAttribute('role') === 'alertdialog' ||
      el.getAttribute('aria-modal') === 'true' || el.tagName === 'DIALOG';
  }

  function isTransparentBg(cs) {
    var m = cs.backgroundColor.match(/rgba?\(([^)]+)\)/);
    if (!m) return true;
    var parts = m[1].split(',');
    return parts.length === 4 && parseFloat(parts[3]) < 1;
  }

  /**
   * Overlays positioned inside a player or post (position:absolute) rather than over the page:
   * hidden only when they carry nag wording, cover a sizeable area and hold no video themselves.
   */
  function judgeAbsolute(el, cs) {
    if (el.hasAttribute(HIDE) || cs.display === 'none' || isInPageContent(el)) return false;
    var r = el.getBoundingClientRect();
    if (r.width * r.height < innerWidth * innerHeight * 0.15) return false;
    var text = (el.innerText || '').trim();
    if (!text || text.length > 300 || !NAG.test(text)) return false;
    hide(el);
    return true;
  }

  /** Decide for one floating element; returns true if hidden. */
  function judge(el) {
    if (el.hasAttribute(HIDE)) return true;
    var cs = getComputedStyle(el);
    if (!isFloating(el, cs) || cs.display === 'none') return false;
    if (isContent(el)) return false;
    var text = (el.innerText || '').trim();
    var r = el.getBoundingClientRect();
    if (text && NAG.test(text)) {
      // Closed the page's own way where possible (lifts its locks), and hidden right away regardless.
      if (!declineCookies(el)) closeDialog(el);
      hide(el); return true;
    }
    // Empty dimmed / blurred backdrop over the page.
    if (coversViewport(r) && text.length < 20 && !el.querySelector('img,canvas,picture') &&
        (isTransparentBg(cs) || cs.backdropFilter !== 'none')) {
      hide(el); return true;
    }
    return false;
  }

  function sweep() {
    window.__iv.sweeps++;
    addStyle();
    if (!document.body) return;
    var candidates = new Set();
    // Anything the page declares as a dialog.
    document.querySelectorAll('[role="dialog"],[role="alertdialog"],[aria-modal="true"],dialog')
      .forEach(function (d) { candidates.add(d); });
    // Every fixed / sticky element (banners, sheets, modals, toasts). Debounced, so a full scan is fine.
    var all = document.body.getElementsByTagName('*');
    for (var i = 0; i < all.length; i++) {
      var el = all[i];
      if (el.hasAttribute(HIDE)) continue;
      var cs = getComputedStyle(el);
      if (cs.position === 'fixed' || cs.position === 'sticky') candidates.add(el);
      else if (cs.position === 'absolute') judgeAbsolute(el, cs);
    }
    candidates.forEach(judge);
    // Only undo scroll locks once we removed something: some feeds lock body scroll on purpose.
    if (window.__iv.hidden > 0) unlock();
  }

  /** Undo the scroll lock and blur a removed modal leaves behind. */
  function unlock() {
    [document.documentElement, document.body].forEach(function (el) {
      var cs = getComputedStyle(el);
      if (cs.overflow === 'hidden' || cs.overflowY === 'hidden' || cs.overflowY === 'clip') {
        el.style.setProperty('overflow', 'auto', 'important');
        // Pages re-apply their lock with plain inline styles (which replace ours); a stylesheet rule
        // with !important keeps winning over those.
        document.documentElement.setAttribute('data-iv-unlock', '');
      }
      // Modal libraries switch off taps outside the dialog this way.
      if (cs.pointerEvents === 'none') document.documentElement.setAttribute('data-iv-unlock', '');
      if (el === document.body && cs.position === 'fixed') {
        el.style.setProperty('position', 'static', 'important');
        el.style.removeProperty('top');
      }
    });
    // Content blurred behind a removed wall: anything large enough to be page content, not a backdrop image.
    var all = document.body.getElementsByTagName('*');
    for (var i = 0; i < all.length; i++) {
      var n = all[i], f = getComputedStyle(n).filter;
      if (!f || f.indexOf('blur') === -1 || n.hasAttribute(HIDE)) continue;
      if ((n.innerText || '').trim().length > 0 || n.querySelector('a,article,img')) {
        n.style.setProperty('filter', 'none', 'important');
      }
    }
  }

  /*
   * Logged out, sites intercept taps on posts to show a login prompt (which this filter hides, so the
   * tap seems to do nothing), or lay an invisible layer over the grid. Go straight to the post instead:
   * runs in the capture phase on window, before any page handler.
   */
  window.addEventListener('click', function (e) {
    if (!e.isTrusted) return; // only real taps; page-generated clicks are left alone
    if (e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
    var a = e.target && e.target.closest ? e.target.closest('a[href]') : null;
    if (!a || !POST_LINK.test(a.pathname)) {
      // Something on top swallowed the tap: look for a post link underneath.
      a = null;
      var stack = document.elementsFromPoint(e.clientX, e.clientY) || [];
      for (var i = 0; i < stack.length && !a; i++) {
        var c = stack[i].closest ? stack[i].closest('a[href]') : null;
        if (c && POST_LINK.test(c.pathname)) a = c;
      }
    }
    if (!a || a.hostname !== location.hostname) return;
    e.preventDefault();
    e.stopImmediatePropagation();
    location.assign(a.href);
  }, true);

  // Pages open popups and redirect via JS too; neuter the most common ones.
  var origOpen = window.open;
  window.open = function (url) {
    if (url && /^(intent|market|snssdk|instagram|fb|twitter|reddit|pinterest|barcelona):/i.test(String(url))) return null;
    return origOpen.apply(window, arguments);
  };

  var timer = null;
  function schedule() {
    if (timer) return;
    timer = setTimeout(function () { timer = null; try { sweep(); } catch (e) {} }, 300);
  }

  window.__iv.sweep = sweep;

  /**
   * Debug report for "Report overlay": every floating or large positioned element with its
   * decision, so missed overlays can be fixed. Text is truncated; no form values are included.
   */
  window.__iv.report = function () {
    var out = [], all = document.body ? document.body.getElementsByTagName('*') : [];
    for (var i = 0; i < all.length && out.length < 40; i++) {
      var el = all[i], cs = getComputedStyle(el), r = el.getBoundingClientRect();
      var big = r.width >= innerWidth * 0.6 && r.height >= innerHeight * 0.3;
      var floating = isFloating(el, cs);
      var positioned = (cs.position === 'absolute' && big && parseInt(cs.zIndex || '0', 10) > 0);
      if (!floating && !positioned) continue;
      var text = (el.innerText || '').trim().replace(/\s+/g, ' ');
      out.push({
        tag: el.tagName.toLowerCase(), id: el.id || undefined,
        cls: (typeof el.className === 'string' ? el.className : '').slice(0, 120) || undefined,
        role: el.getAttribute('role') || undefined, ariaModal: el.getAttribute('aria-modal') || undefined,
        pos: cs.position, z: cs.zIndex, display: cs.display,
        rect: [Math.round(r.x), Math.round(r.y), Math.round(r.width), Math.round(r.height)],
        bg: cs.backgroundColor, hidden: el.hasAttribute(HIDE), video: !!el.querySelector('video'),
        textLen: text.length, text: text.slice(0, 160),
        html: el.outerHTML.replace(/\s+/g, ' ').slice(0, 300)
      });
    }
    return JSON.stringify({ url: location.href.split('?')[0], vw: innerWidth, vh: innerHeight,
      hiddenCount: window.__iv.hidden, bodyOverflow: getComputedStyle(document.body).overflowY, elements: out }, null, 1);
  };
  schedule();
  document.addEventListener('DOMContentLoaded', schedule);
  window.addEventListener('load', schedule);
  window.addEventListener('scroll', schedule, { passive: true });
  new MutationObserver(schedule).observe(document.documentElement, {
    childList: true, subtree: true, attributes: true, attributeFilter: ['style', 'class', 'role', 'aria-modal', 'open']
  });
})();
