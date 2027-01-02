// Takes the ads out of YouTube's videos. They come from the same servers as the videos, so no list can
// stop them; but with each video YouTube sends what tells its player which ads to show, and this takes
// that part out before the page reads it. It sends nothing, and ends at once on every other site.
//
// Adapted from Gunwale's src/video_ads.rs (https://github.com/Hansolox80/gunwale).
// MIT License, Copyright (c) 2026 The Gunwale Contributors. Full text in licenses/GUNWALE-LICENSE.txt.
function (paused) {
  'use strict';
  var host = location.hostname;
  if (!host) try { host = new URL(self.origin).hostname; } catch (e) { return; }
  if (!/^(www\.|m\.|music\.)?youtube(-nocookie)?\.com$/.test(host)) return;
  var above = location.ancestorOrigins, top = host;
  if (above && above.length) try { top = new URL(above[above.length - 1]).hostname; } catch (e) {}
  if (paused.some(function (site) { return top === site || top.endsWith('.' + site); })) return;

  function strip(video) {
    if (!video || typeof video !== 'object') return;
    // YouTube also sends samples where these are no lists, to see whether they arrive unchanged.
    ['adPlacements', 'adSlots', 'playerAds'].forEach(function (list) { if (Array.isArray(video[list])) delete video[list]; });
    if (typeof video.adBreakHeartbeatParams === 'string') delete video.adBreakHeartbeatParams;
  }
  function ahead(way) {
    ['watchEndpoint', 'reelWatchEndpoint'].forEach(function (kind) {
      var to = way && way[kind];
      if (to && to.unserializedPrefetchData) strip(to.unserializedPrefetchData.playerResponse);
    });
  }
  function isAd(entry) {
    var reel = entry && entry.command && entry.command.reelWatchEndpoint;
    return !!(reel && reel.adClientParams && reel.adClientParams.isAd === true);
  }
  function clean(data) {
    try {
      if (Array.isArray(data)) data.forEach(function (part) { if (part && part.playerResponse) clean(part); });
      else if (data && typeof data === 'object') {
        strip(data);
        strip(data.playerResponse);
        ahead(data.endpoint);
        if (Array.isArray(data.entries)) {
          if (data.entries.some(isAd)) data.entries = data.entries.filter(function (entry) { return !isAd(entry); });
          data.entries.forEach(function (entry) { ahead(entry && entry.command); });
        }
      }
    } catch (e) {}
    return data;
  }
  ['ytInitialPlayerResponse', 'ytInitialReelWatchSequenceResponse'].forEach(function (name) {
    var value;
    Object.defineProperty(window, name, {
      configurable: true, enumerable: true, get: function () { return value; }, set: function (data) { value = clean(data); }
    });
  });
  JSON.parse = new Proxy(JSON.parse, { apply: function (parse, self, args) { return clean(Reflect.apply(parse, self, args)); } });
  Response.prototype.json = new Proxy(Response.prototype.json, {
    apply: function (json, self, args) { return Reflect.apply(json, self, args).then(clean); }
  });
  var asked = XMLHttpRequest.prototype, answer = Object.getOwnPropertyDescriptor(asked, 'response'), read = answer.get;
  answer.get = function () { var data = read.call(this); return this.responseType === 'json' ? clean(data) : data; };
  Object.defineProperty(asked, 'response', answer);
}
