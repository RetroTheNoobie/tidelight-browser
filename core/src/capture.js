// Reads the page that is open, once, without changing it. The answer has one thing on each line: its first
// letter says what it is. S: a page to sign in or pay, never saved. F: somebody typed here. T: a line of text.
// L: a link, and I: a picture, both with address, tab, text.
(function () {
  function one(s) { return String(s || '').replace(/\s+/g, ' ').trim(); }
  function seen(e) { return e.getClientRects().length > 0; }
  function some(selector, test) { return Array.prototype.some.call(document.querySelectorAll(selector), test || seen); }
  if (some('input[type=password],input[autocomplete^="cc-"],input[autocomplete="one-time-code"]') ||
      some('input', function (e) { return seen(e) && /card.?num|cvv|cvc|iban/i.test(e.name + ' ' + e.id); }) ||
      some('iframe', function (e) { return seen(e) && /stripe|paypal|adyen|braintree|checkout|klarna/i.test(e.src); })) return 'S';
  if (some('input,textarea', function (e) { return e.type !== 'hidden' && typeof e.defaultValue === 'string' &&
      !/^(submit|button|reset|image|checkbox|radio|range|color)$/.test(e.type) && e.value !== e.defaultValue && e.value !== ''; }) ||
      document.activeElement && document.activeElement.isContentEditable) return 'F';
  var out = [], known = {}, n = 0;
  (document.body ? document.body.innerText : '').split('\n').forEach(function (line) {
    line = one(line);
    if (line && n++ < 20000) out.push('T' + line.slice(0, 2000));
  });
  function add(kind, url, text) {
    if (!/^https?:/.test(url) || url.length > 2000 || known[kind + url] || n++ > 24000) return;
    known[kind + url] = 1;
    out.push(kind + url + '\t' + one(text).slice(0, 300));
  }
  Array.prototype.forEach.call(document.images, function (e) { if (e.naturalWidth > 40) add('I', e.currentSrc || e.src, e.alt); });
  Array.prototype.forEach.call(document.links, function (e) { add('L', e.href, e.innerText || e.title); });
  return out.join('\n');
})()
