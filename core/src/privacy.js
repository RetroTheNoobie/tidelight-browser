// What Tidelight changes for pages when the person chose more privacy. It runs before the scripts of the
// page, and gets an object that says what to do. Nothing of it runs on sites with an exception.
// The choice of what to change follows Gunwale's src/privacy.rs (https://github.com/Hansolox80/gunwale).
// MIT License, Copyright (c) 2026 The Gunwale Contributors. Full text in licenses/GUNWALE-LICENSE.txt.
function (want) {
  'use strict';
  var above = location.ancestorOrigins, host = location.hostname;
  if (above && above.length) try { host = new URL(above[above.length - 1]).hostname; } catch (e) {}
  if (want.off.some(function (site) { return host === site || host.endsWith('.' + site); })) return;

  function attempt(work) { try { work(); } catch (e) {} }
  function fixed(owner, name, value) {
    if (owner) attempt(function () { Object.defineProperty(owner, name, { configurable: true, enumerable: true, get: function () { return value; } }); });
  }
  // A proxy still says that it is native code, which a plain function would not.
  function around(owner, name, apply) {
    attempt(function () {
      if (owner && typeof owner[name] === 'function') owner[name] = new Proxy(owner[name], { apply: apply });
    });
  }
  function refused() { return Promise.reject(new DOMException('Not allowed', 'NotAllowedError')); }
  var nav = window.Navigator && Navigator.prototype;

  if (want.gpc) fixed(nav, 'globalPrivacyControl', true);
  if (want.dnt) fixed(nav, 'doNotTrack', '1');

  if (want.fp) {
    // The same small error each time on one site, and another one on the next site and after a restart.
    var seed = want.seed;
    for (var i = 0; i < host.length; i++) seed = Math.imul(seed ^ host.charCodeAt(i), 16777619) >>> 0;
    var noise = function (at) {
      var x = Math.imul(seed ^ at, 2654435761) >>> 0;
      return (Math.imul(x ^ (x >>> 15), 2246822519) >>> 0) / 4294967296;
    };
    var shake = function (data) {
      for (var at = 0; at < data.length; at += 4) {
        // Nothing where nothing is painted, and only on a few points.
        if (data[at + 3] && noise(at) < 0.02) data[at + (at >> 2) % 3] ^= 1;
      }
    };
    var draw = window.CanvasRenderingContext2D && CanvasRenderingContext2D.prototype, read = draw && draw.getImageData;
    var shaken = function (canvas) {
      var w = canvas.width, h = canvas.height;
      if (!w || !h || w * h > 16e6) return canvas;
      var copy = document.createElement('canvas');
      copy.width = w; copy.height = h;
      var context = copy.getContext('2d');
      context.drawImage(canvas, 0, 0);
      var data = Reflect.apply(read, context, [0, 0, w, h]);
      shake(data.data);
      context.putImageData(data, 0, 0);
      return copy;
    };
    around(draw, 'getImageData', function (get, self, args) { var data = Reflect.apply(get, self, args); shake(data.data); return data; });
    ['toDataURL', 'toBlob'].forEach(function (name) {
      around(window.HTMLCanvasElement && HTMLCanvasElement.prototype, name, function (get, self, args) {
        var from = self;
        attempt(function () { from = shaken(self); });
        return Reflect.apply(get, from, args);
      });
    });
    var heard = new WeakMap();
    around(window.AudioBuffer && AudioBuffer.prototype, 'getChannelData', function (get, self, args) {
      var data = Reflect.apply(get, self, args), done = heard.get(self) || {};
      if (!done[args[0]]) {
        done[args[0]] = true;
        heard.set(self, done);
        for (var at = 0; at < data.length; at += 97) data[at] += (noise(at) - 0.5) * 1e-6;
      }
      return data;
    });
    around(window.AnalyserNode && AnalyserNode.prototype, 'getFloatFrequencyData', function (get, self, args) {
      Reflect.apply(get, self, args);
      if (args[0]) for (var at = 0; at < args[0].length; at += 13) args[0][at] += (noise(at) - 0.5) * 1e-4;
    });
    fixed(nav, 'hardwareConcurrency', 4);
    fixed(nav, 'deviceMemory', 4);
    fixed(nav, 'maxTouchPoints', 5);
    fixed(nav, 'connection', undefined);
    fixed(window.Screen && Screen.prototype, 'colorDepth', 24);
    fixed(window.Screen && Screen.prototype, 'pixelDepth', 24);
    attempt(function () { delete nav.getBattery; });
    ['WebGLRenderingContext', 'WebGL2RenderingContext'].forEach(function (name) {
      around(window[name] && window[name].prototype, 'getParameter', function (get, self, args) {
        return args[0] === 0x9245 ? 'Google Inc.' : args[0] === 0x9246 ? 'ANGLE' : Reflect.apply(get, self, args);
      });
    });
    around(window.NavigatorUAData && NavigatorUAData.prototype, 'getHighEntropyValues', function (get, self, args) {
      return Reflect.apply(get, self, args).then(function (all) { if ('model' in all) all.model = ''; if ('platformVersion' in all) all.platformVersion = '10.0.0'; return all; });
    });
  }

  if (want.webgl) {
    ['HTMLCanvasElement', 'OffscreenCanvas'].forEach(function (name) {
      around(window[name] && window[name].prototype, 'getContext', function (get, self, args) {
        return /webgl/i.test(args[0]) ? null : Reflect.apply(get, self, args);
      });
    });
    attempt(function () { delete window.WebGLRenderingContext; delete window.WebGL2RenderingContext; });
  }
  if (want.webgpu) attempt(function () { delete nav.gpu; fixed(nav, 'gpu', undefined); });

  if (want.sensors) {
    ['DeviceMotionEvent', 'DeviceOrientationEvent', 'Accelerometer', 'LinearAccelerationSensor', 'GravitySensor', 'Gyroscope', 'Magnetometer',
      'AbsoluteOrientationSensor', 'RelativeOrientationSensor', 'AmbientLightSensor'].forEach(function (name) { attempt(function () { delete window[name]; }); });
    ['ondevicemotion', 'ondeviceorientation', 'ondeviceorientationabsolute'].forEach(function (name) { fixed(window, name, null); });
    around(EventTarget.prototype, 'addEventListener', function (add, self, args) {
      if (!/^device(motion|orientation)/.test(args[0])) return Reflect.apply(add, self, args);
    });
    ['usb', 'bluetooth', 'serial', 'hid'].forEach(function (name) { if (name in nav) fixed(nav, name, undefined); });
    attempt(function () { delete nav.getBattery; });
  }

  if (want.beacons) {
    around(nav, 'sendBeacon', function () { return true; });
    document.addEventListener('click', function (event) {
      var link = event.target && event.target.closest && event.target.closest('a[ping],area[ping]');
      if (link) link.removeAttribute('ping');
    }, true);
  }

  if (want.clipboard) {
    ['read', 'readText'].forEach(function (name) { around(window.Clipboard && Clipboard.prototype, name, refused); });
    around(window.Geolocation && Geolocation.prototype, 'getCurrentPosition', function (get, self, args) {
      if (args[1]) setTimeout(function () { args[1]({ code: 1, message: 'Not allowed', PERMISSION_DENIED: 1 }); });
    });
    around(window.Geolocation && Geolocation.prototype, 'watchPosition', function (get, self, args) {
      if (args[1]) setTimeout(function () { args[1]({ code: 1, message: 'Not allowed', PERMISSION_DENIED: 1 }); });
      return 0;
    });
  }

  if (want.webrtc) {
    // Only through the relay of a service: the other side then never sees the address of this device.
    var relay = function (args) { args = Array.prototype.slice.call(args); args[0] = Object.assign({}, args[0], { iceTransportPolicy: 'relay' }); return args; };
    attempt(function () {
      var real = window.RTCPeerConnection;
      if (!real) return;
      around(real.prototype, 'setConfiguration', function (set, self, args) { return Reflect.apply(set, self, relay(args)); });
      window.RTCPeerConnection = window.webkitRTCPeerConnection = new Proxy(real, {
        construct: function (make, args, target) { return Reflect.construct(make, relay(args), target); }
      });
    });
  }

  if (want.referrer) {
    var add = function () {
      if (!document.documentElement) return false;
      var meta = document.createElement('meta');
      meta.name = 'referrer';
      meta.content = 'same-origin';
      (document.head || document.documentElement).appendChild(meta);
      return true;
    };
    if (!add()) { var wait = new MutationObserver(function () { if (add()) wait.disconnect(); }); wait.observe(document, { childList: true }); }
  }
}
