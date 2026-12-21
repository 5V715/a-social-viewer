/*
 * A Social Viewer anti-tracking shim. Injected into every page, always (independent of the overlay filter).
 * Network-level blocking happens in the app; this covers what only the page can do.
 */
(function () {
  if (window.__ivPrivacy || !document.documentElement) return;
  window.__ivPrivacy = true;

  // sendBeacon exists almost only for analytics on page hide/unload. Pretend success, send nothing.
  try {
    Object.defineProperty(navigator, 'sendBeacon', { value: function () { return true; }, configurable: true });
  } catch (e) {}

  // Hyperlink auditing: <a ping="…"> reports every click to a tracking URL.
  function stripPing(root) {
    (root.querySelectorAll ? root.querySelectorAll('a[ping],area[ping]') : []).forEach(function (a) {
      a.removeAttribute('ping');
    });
  }
  document.addEventListener('click', function (e) {
    var a = e.target && e.target.closest && e.target.closest('a[ping],area[ping]');
    if (a) a.removeAttribute('ping');
  }, true);
  stripPing(document);
  new MutationObserver(function (records) {
    records.forEach(function (r) {
      r.addedNodes.forEach(function (n) { if (n.nodeType === 1) { if (n.hasAttribute && n.hasAttribute('ping')) n.removeAttribute('ping'); stripPing(n); } });
    });
  }).observe(document.documentElement, { childList: true, subtree: true });
})();
