// Finds the fields of a page to sign in, and fills them. It runs only when Tidelight runs it, in the main page,
// never in frames. `origin` is the one the secrets belong to: on any other page nothing is touched.
(function (what, origin, data) {
  if (window.top !== window || location.origin !== origin) return 'origin';
  var safe = location.protocol === 'https:' || /^(localhost|127\.0\.0\.1)$/.test(location.hostname);
  if (!safe) return 'http';
  function attr(e, n) { return String(Element.prototype.getAttribute.call(e, n) || ''); }
  function visible(e) {
    var r = e.getBoundingClientRect();
    if (e.disabled || r.width < 12 || r.height < 8 || r.right < 0 || r.left > innerWidth || r.bottom + scrollY < 0) return false;
    // A page may hide a field to collect what the person never meant to give.
    for (var n = e; n && n.nodeType === 1; n = n.parentNode) {
      var s = getComputedStyle(n);
      if (s.visibility === 'hidden' && n === e || s.display === 'none' || Number(s.opacity) < 0.1) return false;
    }
    return true;
  }
  function all(q) { return Array.prototype.filter.call(document.querySelectorAll(q), visible); }
  // Where the form goes. Never from https to http.
  function leaks(e) {
    var f = e.form, to = f ? [attr(f, 'action')] : [];
    if (f) Array.prototype.forEach.call(f.elements, function (b) { if (b.hasAttribute && b.hasAttribute('formaction')) to.push(attr(b, 'formaction')); });
    return to.some(function (a) {
      try { var u = new URL(a || location.href, document.baseURI); return u.protocol !== 'https:' && u.origin !== location.origin; } catch (x) { return true; }
    });
  }
  function put(e, v) {
    if (e.readOnly) return false;
    if (e.tagName === 'SELECT') {
      var o = Array.prototype.find.call(e.options, function (o) { return v.some(function (x) { return o.value.trim() === x || o.text.trim() === x; }); });
      if (!o) return false;
      e.value = o.value;
    } else {
      // The setter of the browser itself: the tools that many pages are made with replace it.
      var text = Array.isArray(v) ? v[0] : v, type = e.tagName === 'TEXTAREA' ? HTMLTextAreaElement : HTMLInputElement;
      Object.getOwnPropertyDescriptor(type.prototype, 'value').set.call(e, text);
    }
    e.dispatchEvent(new Event('input', { bubbles: true }));
    e.dispatchEvent(new Event('change', { bubbles: true }));
    return true;
  }
  function kind(e) { return (attr(e, 'autocomplete') + ' ' + attr(e, 'name') + ' ' + e.id).toLowerCase(); }

  var secrets = all('input[type=password]').filter(function (e) { return !/one-time|otp|cc-csc|cvv|cvc|csc/.test(kind(e)); });
  function user(secret) {
    var names = all('input').filter(function (e) {
      return /^(text|email|tel|)$/.test(attr(e, 'type').toLowerCase()) && e.form === secret.form &&
        e.compareDocumentPosition(secret) & Node.DOCUMENT_POSITION_FOLLOWING && !/search|captcha|one-time|otp/.test(kind(e));
    });
    return names.find(function (e) { return /username|email/.test(attr(e, 'autocomplete')); }) || names[names.length - 1];
  }
  var cards = {
    number: /cc-number|card-?_?num|cardno|ccnum/, holder: /cc-name|card-?_?holder|name-?_?on-?_?card|ccname/,
    month: /cc-exp-month|exp\w*-?_?month|ccmonth/, year: /cc-exp-year|exp\w*-?_?year|ccyear/, exp: /cc-exp\b(?!-)|expiry|expdate|exp-?_?date/
  };

  if (what === 'look') {
    var card = all('input').some(function (e) { return cards.number.test(kind(e)); });
    var address = all('input,textarea').some(function (e) { return /street-address|address-line1|postal-code/.test(attr(e, 'autocomplete')); });
    return [secrets.length ? 'login' : '', card ? 'card' : '', address ? 'address' : ''].join(' ').trim() || 'none';
  }
  if (what === 'read') {
    var full = secrets.filter(function (e) { return e.value; });
    if (!full.length) return '';
    // To change a password pages ask for the old one, and for the new one twice.
    var n = full.length, last = n > 1 && full[n - 1].value === full[n - 2].value ? full[n - 1] : full[0], name = user(secrets[0]);
    return JSON.stringify([name ? name.value : '', last.value]);
  }
  if (what === 'login') {
    var places = secrets.filter(function (e) { return !/new-password/.test(kind(e)); });
    if (!places.length) return 'none';
    if (leaks(places[0])) return 'leak';
    var who = user(places[0]);
    if (who && data[0]) put(who, data[0]);
    return put(places[0], data[1]) ? 'done' : 'none';
  }
  var done = 0, bad = false;
  function each(tests, values) {
    all('input,select,textarea').forEach(function (e) {
      var k = kind(e);
      if (/csc|cvv|cvc|security-?_?code/.test(k) || attr(e, 'type') === 'password') return;
      for (var name in tests) {
        if (!tests[name].test(k) || !values[name] || !values[name][0]) continue;
        if (leaks(e)) bad = true;
        else if (put(e, values[name])) done++;
        return;
      }
    });
  }
  if (what === 'card') {
    // holder, number, month, year
    var m = data[2], y = data[3];
    each(cards, { number: [data[1]], holder: [data[0]], month: [m, String(Number(m))], year: [y, y.slice(2)], exp: [m + '/' + y.slice(2)] });
  }
  if (what === 'address') {
    each({
      phone: /\btel\b|phone/, email: /email/, company: /organization|company/, postcode: /postal-code|postcode|zip/, city: /address-level2|city|town/,
      region: /address-level1|state|province|region/, country: /\bcountry(-name)?\b/, street: /street-address|address-line1|street/, name: /^name\b|\bfull-?_?name/
    }, { name: [data[0]], company: [data[1]], street: [data[2]], postcode: [data[3]], city: [data[4]], region: [data[5]], country: [data[6]], phone: [data[7]], email: [data[8]] });
  }
  return bad ? 'leak' : done ? 'done' : 'none';
})
