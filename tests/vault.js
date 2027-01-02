// Runs core/src/vault.js in real pages of Chromium. `node tests/vault.js`; needs playwright. All names and numbers are made up.
const fs = require('fs'), assert = require('assert');
let chromium;
try { ({ chromium } = require('playwright')); } catch (e) {
  if (process.env.CI) throw e;
  console.log('No playwright here, so vault.js is NOT TESTED'); process.exit(0);
}
const code = fs.readFileSync(__dirname + '/../core/src/vault.js', 'utf8').trimEnd();
const SHOP = 'https://shop.example';
const pages = {
  plain: '<form action="/in"><input name=q type=search><input name=mail type=email><input name=pw type=password><button>In</button></form>',
  leak: '<form action="http://shop.example/in"><input name=mail><input name=pw type=password></form>',
  leakbutton: '<form action="/in"><input name=mail><input name=pw type=password><button formaction="http://shop.example/x">In</button></form>',
  hidden: '<form><input name=mail><input name=pw type=password style="opacity:0"></form><div style="opacity:.01"><input type=password></div>' +
    '<input type=password style="position:absolute;left:-999px"><div style="display:none"><input type=password></div>',
  fresh: '<form><input name=mail><input type=password autocomplete=new-password name=a><input type=password autocomplete=new-password name=b></form>',
  change: '<form><input name=mail><input type=password name=old><input type=password name=a><input type=password name=b></form>',
  frame: '<iframe src="/plain"></iframe>',
  react: '<input name=mail><input name=pw type=password><script>let p=document.querySelector("[name=pw]");Object.defineProperty(p,"value",{set(){},get(){return "no"}});' +
    'p.addEventListener("input",()=>window.heard=1)</script>',
  card: '<input autocomplete=cc-number name=n><input autocomplete=cc-name name=h><select autocomplete=cc-exp-month name=m><option value="">-<option value=1>Jan<option value=7>Jul</select>' +
    '<input autocomplete=cc-exp-year name=y><input autocomplete=cc-csc name=c><input name=cvv type=password>',
  address: '<input autocomplete=name name=n><input autocomplete="shipping street-address" name=s><input autocomplete="shipping postal-code" name=z><input autocomplete="shipping address-level2" name=t>' +
    '<select autocomplete=country name=k><option>Nowhere<option>Seeland</select>'
};
(async () => {
  const browser = await chromium.launch();
  const context = await browser.newContext({ ignoreHTTPSErrors: true });
  await context.route('**/*', r => r.fulfill({ contentType: 'text/html', body: '<!doctype html><meta name=viewport content="width=device-width"><body>' + (pages[new URL(r.request().url()).pathname.slice(1)] || '') }));
  async function run(url, what, data, origin = SHOP) {
    const page = await context.newPage();
    await page.goto(url);
    const said = await page.evaluate('(' + code + ')(' + [what, origin, data || []].map(x => JSON.stringify(x)).join(',') + ')');
    const values = await page.evaluate(() => Object.fromEntries([...document.querySelectorAll('input,select')].map((e, i) => [e.name || i,
      e.tagName === 'SELECT' ? e.value : Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').get.call(e)])));
    return { said, values, page };
  }
  const login = ['sailor@mail.example', 'Tide"<\\-1'];
  let r = await run(SHOP + '/plain', 'login', login);
  assert.equal(r.said, 'done'); assert.deepEqual(r.values, { q: '', mail: login[0], pw: login[1] });
  for (const url of ['http://shop.example/plain', 'https://www.shop.example/plain', 'https://shop.example:8443/plain', 'https://evil.example/plain']) {
    r = await run(url, 'login', login);
    assert.equal(r.said, 'origin', url); assert.equal(r.values.pw, '');
  }
  r = await run('http://shop.example/plain', 'login', login, 'http://shop.example');
  assert.equal(r.said, 'http', 'even if the origin were the same'); assert.equal(r.values.pw, '');
  for (const name of ['leak', 'leakbutton']) {
    r = await run(SHOP + '/' + name, 'login', login);
    assert.equal(r.said, 'leak', name); assert.deepEqual(r.values, { mail: '', pw: '' });
  }
  r = await run(SHOP + '/hidden', 'login', login);
  assert.equal(r.said, 'none'); assert(Object.values(r.values).every(v => !v), 'a hidden field was filled');
  assert.equal((await run(SHOP + '/fresh', 'login', login)).said, 'none', 'not where a new password is made');
  const framed = await run(SHOP + '/frame', 'login', login);
  assert.equal(framed.said, 'none');
  assert.equal(await framed.page.frames()[1].evaluate('(' + code + ')("login",' + JSON.stringify(SHOP) + ',["a","b"])'), 'origin', 'never inside a frame');
  r = await run(SHOP + '/react', 'login', login);
  assert.equal(r.values.pw, login[1]); assert.equal(await r.page.evaluate('window.heard'), 1);

  assert.equal((await run(SHOP + '/plain', 'look')).said, 'login');
  assert.equal((await run(SHOP + '/card', 'look')).said, 'card');
  assert.equal((await run(SHOP + '/address', 'look')).said, 'address');
  assert.equal((await run(SHOP + '/hidden', 'look')).said, 'none');
  const page = (await run(SHOP + '/change', 'look')).page;
  const read = () => page.evaluate('(' + code + ')("read",' + JSON.stringify(SHOP) + ')');
  assert.equal(await read(), '');
  await page.fill('[name=mail]', 'me'); await page.fill('[name=old]', 'one');
  assert.deepEqual(JSON.parse(await read()), ['me', 'one']);
  await page.fill('[name=a]', 'two'); await page.fill('[name=b]', 'two');
  assert.deepEqual(JSON.parse(await read()), ['me', 'two']);

  r = await run(SHOP + '/card', 'card', ['A Sailor', '4242424242424242', '07', '2031']);
  assert.equal(r.said, 'done');
  assert.deepEqual(r.values, { n: '4242424242424242', h: 'A Sailor', m: '7', y: '2031', c: '', cvv: '' });
  r = await run(SHOP + '/address', 'address', ['A Sailor', '', 'Pier 7', '1234', 'Harbour', '', 'Seeland', '', '']);
  assert.deepEqual(r.values, { n: 'A Sailor', s: 'Pier 7', z: '1234', t: 'Harbour', k: 'Seeland' });
  await browser.close();
  console.log('The vault script works, and refuses what it must');
})().catch(e => { console.error(e); process.exit(1); });
