// Runs core/src/youtube.js against a small stand-in for a page. `node tests/youtube.js`
const fs = require('fs'), vm = require('vm'), assert = require('assert');
const code = fs.readFileSync(__dirname + '/../core/src/youtube.js', 'utf8');
function page(host, paused) {
  const box = { location: { hostname: host, ancestorOrigins: [] }, URL };
  box.window = box.self = box;
  vm.createContext(box);
  vm.runInContext('function Response(t){this.t=t} Response.prototype.json=function(){return Promise.resolve(this.t)};' +
    'function XMLHttpRequest(){} Object.defineProperty(XMLHttpRequest.prototype,"response",{configurable:true,get(){return this.r}});', box);
  vm.runInContext('(' + code.trimEnd() + ')(' + JSON.stringify(paused) + ');', box);
  return box;
}
const video = '{"adPlacements":[1],"playerAds":[2],"videoDetails":{"title":"x"}}';
const on = page('m.youtube.com', []);
assert.deepEqual(JSON.parse(vm.runInContext(`JSON.stringify(JSON.parse('${video}'))`, on)), { videoDetails: { title: 'x' } });
vm.runInContext(`ytInitialPlayerResponse = {adSlots:[1],a:2}`, on);
assert.equal(vm.runInContext('JSON.stringify(ytInitialPlayerResponse)', on), '{"a":2}');
assert.equal(vm.runInContext(`JSON.stringify(JSON.parse('{"adPlacements":true}'))`, on), '{"adPlacements":true}');
for (const box of [page('example.com', []), page('m.youtube.com', ['youtube.com'])]) {
  assert.ok(vm.runInContext(`JSON.stringify(JSON.parse('${video}'))`, box).includes('adPlacements'));
}
console.log('The YouTube script works');
