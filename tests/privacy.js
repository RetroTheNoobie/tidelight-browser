// Runs core/src/privacy.js in a real page of Chromium. `node tests/privacy.js`; needs playwright.
const fs = require('fs'), assert = require('assert'), http = require('http');
let chromium;
try { ({ chromium } = require('playwright')); } catch (e) { console.log('No playwright here, so privacy.js is NOT TESTED'); process.exit(0); }
const code = fs.readFileSync(__dirname + '/../core/src/privacy.js', 'utf8').trimEnd();
const all = { off: [], seed: 7, gpc: 1, dnt: 1, fp: 1, webgpu: 1, sensors: 1, beacons: 1, clipboard: 1, webrtc: 1, referrer: 1 };
(async () => {
  const seen = [];
  const server = http.createServer((q, r) => { seen.push([q.url, q.headers.referer]); r.setHeader('content-type', 'text/html'); r.end('<title>t</title><body>hi'); }).listen(0);
  const at = 'http://localhost:' + server.address().port;
  const browser = await chromium.launch();
  async function look(want) {
    const page = await browser.newPage();
    const errors = [];
    page.on('pageerror', e => errors.push(String(e)));
    await page.addInitScript('(' + code + ')(' + JSON.stringify(want) + ');');
    await page.goto(at + '/x');
    const found = await page.evaluate(async () => {
      const c = document.createElement('canvas'); c.width = c.height = 120;
      const g = c.getContext('2d'); g.fillStyle = '#486'; g.fillRect(0, 0, 120, 120); g.fillText('tide', 9, 9);
      const gl = document.createElement('canvas').getContext('webgl');
      const info = gl && gl.getExtension('WEBGL_debug_renderer_info');
      const pc = new RTCPeerConnection();
      return {
        cores: navigator.hardwareConcurrency, gpc: navigator.globalPrivacyControl, dnt: navigator.doNotTrack, one: c.toDataURL(), two: c.toDataURL(),
        gl: !!gl, vendor: info && gl.getParameter(info.UNMASKED_VENDOR_WEBGL), battery: typeof navigator.getBattery, motion: typeof DeviceMotionEvent,
        beacon: navigator.sendBeacon('/beacon', 'x'), relay: pc.getConfiguration().iceTransportPolicy,
        native: String(HTMLCanvasElement.prototype.toDataURL), referrer: (document.querySelector('meta[name=referrer]') || {}).content,
        place: await new Promise(done => navigator.geolocation.getCurrentPosition(() => done('given'), e => done(e.code))),
      };
    });
    assert.deepEqual(errors, []);
    await page.waitForTimeout(200);
    await page.close();
    return found;
  }
  const on = await look(all), other = await look({ ...all, seed: 8 }), none = await look({ off: [], seed: 7 });
  const beacons = () => seen.filter(s => s[0] === '/beacon').length;
  assert.deepEqual([on.cores, on.gpc, on.dnt, on.battery, on.motion, on.beacon, on.relay, on.referrer, on.place], [4, true, '1', 'undefined', 'undefined', true, 'relay', 'same-origin', 1]);
  assert.ok(on.one === on.two && on.one !== none.one && on.one !== other.one, 'the picture of a canvas');
  assert.ok(on.native.includes('[native code]'));
  if (on.vendor) assert.equal(on.vendor, 'Google Inc.');
  assert.ok(none.gpc === undefined && none.relay === 'all' && none.referrer === undefined && none.motion === 'function');
  assert.equal(beacons(), 1, 'only the page without protection sent one');
  const off = await look({ ...all, off: ['localhost'] });
  assert.ok(off.gpc === undefined && off.one === none.one, 'an exception turns all of it off');
  assert.equal((await look({ off: [], seed: 7, webgl: 1 })).gl, false);
  await browser.close();
  server.close();
  console.log('The privacy script works');
})().catch(e => { console.error(e); process.exit(1); });
