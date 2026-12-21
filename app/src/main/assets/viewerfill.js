/*
 * A Social Viewer story viewer helper: types a username into a viewer site's search box and submits it.
 * Called as __ivFill("username") from the app, repeatedly until it returns "submitted" (sites render
 * their form late). Generic on purpose: viewer sites change often and none is hard-coded.
 */
window.__ivFill = function (username) {
  if (window.__ivFilled) return 'submitted';

  function visible(el) {
    var r = el.getBoundingClientRect(), cs = getComputedStyle(el);
    return r.width > 0 && r.height > 0 && cs.visibility !== 'hidden' && cs.display !== 'none';
  }

  // The search box: prefer inputs that look like they want a username or profile link.
  var inputs = Array.prototype.filter.call(
    document.querySelectorAll('input[type="text"],input[type="search"],input[type="url"],input:not([type])'),
    function (el) { return visible(el) && !el.disabled && !el.readOnly; });
  if (!inputs.length) return 'no-input';
  var hint = /user|name|profil|account|insta|link|url|@|such|search/i;
  var input = inputs.filter(function (el) {
    return hint.test([el.name, el.id, el.placeholder, el.getAttribute('aria-label'), el.className].join(' '));
  })[0] || inputs[0];

  // Set the value so frameworks (React, Vue) notice: native setter + input/change events.
  var setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
  input.focus();
  setter.call(input, username);
  input.dispatchEvent(new Event('input', { bubbles: true }));
  input.dispatchEvent(new Event('change', { bubbles: true }));

  // Submit: the form's submit button, else a nearby button that says search/download/view, else Enter.
  var form = input.form;
  var buttonText = /search|download|view|show|go|get|such|anzeigen|laden|herunterladen|ansehen|submit/i;
  var scope = form || input.closest('div,section,main,body');
  var buttons = Array.prototype.filter.call(
    scope.querySelectorAll('button,input[type="submit"],[role="button"]'), visible);
  var button = buttons.filter(function (b) { return b.type === 'submit' && form; })[0] ||
    buttons.filter(function (b) { return buttonText.test(b.innerText || b.value || b.getAttribute('aria-label') || ''); })[0] ||
    buttons[0];

  window.__ivFilled = true;
  if (button) {
    button.click();
  } else if (form && form.requestSubmit) {
    form.requestSubmit();
  } else {
    ['keydown', 'keypress', 'keyup'].forEach(function (type) {
      input.dispatchEvent(new KeyboardEvent(type, { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
    });
  }
  return 'submitted';
};
