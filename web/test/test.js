'use strict';
// Self-contained test: mock DLNA server + the NasTV web server, all on loopback.
process.env.NASTV_ALLOW_LOOPBACK = '1';
const assert = require('assert');
const http = require('http');
const { server, parseDidl, srtToVtt, startSsdpResponder, NASTV_ST } = require('../server.js');
const { runShareTests, runShareHttp } = require('./share.test.js');
const { runMediaTests } = require('./media.test.js');
const { runLibraryTests, runLibraryHttp } = require('./library.test.js');

function esc(s) { return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;'); }

const ROOT = '<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns:sec="http://www.sec.co.kr/">' +
  '<container id="1" parentID="0" restricted="1"><dc:title>Movies &amp; Shows</dc:title><upnp:class>object.container.storageFolder</upnp:class></container>' +
  '<item id="2" parentID="0" restricted="1"><dc:title>Zebra.mkv</dc:title><upnp:class>object.item.videoItem</upnp:class>' +
  '<res protocolInfo="http-get:*:video/x-matroska:*" size="2147483648">http://127.0.0.1:__NAS__/m/zebra.mkv?a=1&amp;b=2</res>' +
  '<res protocolInfo="http-get:*:application/x-subrip:*">http://127.0.0.1:__NAS__/s/zebra.srt</res></item>' +
  '<item id="3" parentID="0" restricted="1"><dc:title>Photo.jpg</dc:title><upnp:class>object.item.imageItem.photo</upnp:class>' +
  '<res protocolInfo="http-get:*:image/jpeg:*">http://127.0.0.1:__NAS__/p.jpg</res></item>' +
  '<item id="4" parentID="0" restricted="1"><dc:title>Song.mp3</dc:title><upnp:class>object.item.audioItem.musicTrack</upnp:class>' +
  '<res protocolInfo="http-get:*:audio/mpeg:*">http://127.0.0.1:__NAS__/a.mp3</res></item></DIDL-Lite>';
const SUB = '<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">' +
  '<item id="5" parentID="1" restricted="1"><dc:title>Inside.mp4</dc:title><upnp:class>object.item.videoItem.movie</upnp:class>' +
  '<res protocolInfo="http-get:*:video/mp4:*">http://127.0.0.1:__NAS__/in.mp4</res></item></DIDL-Lite>';

function startNas() {
  return new Promise((resolve) => {
    const s = http.createServer((req, res) => {
      const port = s.address().port;
      if (req.url === '/dev0/desc.xml') {
        res.writeHead(200, { 'Content-Type': 'text/xml' });
        return res.end('<?xml version="1.0"?><root><device><friendlyName>Mock NAS</friendlyName><serviceList><service>' +
          '<serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType><controlURL>/ctl/CD</controlURL></service></serviceList></device></root>');
      }
      if (req.url === '/ctl/CD' && req.method === 'POST') {
        let b = ''; req.on('data', (c) => { b += c; });
        req.on('end', () => {
          const id = /<ObjectID>(.*?)<\/ObjectID>/.exec(b)[1];
          const didl = (id === '1' ? SUB : ROOT).split('__NAS__').join(port);
          const n = (didl.match(/<(item|container) /g) || []).length;
          res.writeHead(200, { 'Content-Type': 'text/xml' });
          res.end('<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:BrowseResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1">' +
            '<Result>' + esc(didl) + '</Result><NumberReturned>' + n + '</NumberReturned><TotalMatches>' + n + '</TotalMatches><UpdateID>1</UpdateID></u:BrowseResponse></s:Body></s:Envelope>');
        });
        return;
      }
      if (req.url === '/s/zebra.srt') { res.writeHead(200); return res.end('1\n00:00:01,000 --> 00:00:02,500\nHello\n'); }
      res.writeHead(404); res.end();
    });
    s.listen(0, '127.0.0.1', () => resolve(s));
  });
}

function sseReader(url) {
  const events = [];
  const waiters = [];
  const ctl = new AbortController();
  fetch(url, { signal: ctl.signal }).then(async (r) => {
    const rd = r.body.getReader(); const dec = new TextDecoder(); let buf = '';
    for (;;) {
      const { value, done } = await rd.read();
      if (done) break;
      buf += dec.decode(value, { stream: true });
      let i;
      while ((i = buf.indexOf('\n\n')) >= 0) {
        const block = buf.slice(0, i); buf = buf.slice(i + 2);
        const ev = /^event: (.*)$/m.exec(block), d = /^data: (.*)$/m.exec(block);
        if (ev && d) { events.push({ event: ev[1], data: JSON.parse(d[1]) }); waiters.splice(0).forEach((w) => w()); }
      }
    }
  }).catch(() => {});
  return {
    close: () => ctl.abort(),
    wait: async (pred, ms = 3000) => {
      const end = Date.now() + ms;
      for (;;) {
        const f = events.find(pred);
        if (f) return f;
        if (Date.now() > end) throw new Error('timeout waiting for event; got ' + JSON.stringify(events));
        await new Promise((r) => { waiters.push(r); setTimeout(r, 100); });
      }
    },
  };
}

(async () => {
  await runShareTests();
  await runLibraryTests();

  // unit: parser and subtitle conversion
  const items = parseDidl(ROOT.split('__NAS__').join('1'));
  assert.deepStrictEqual(items.map((i) => i.type + ':' + i.title), ['dir:Movies & Shows', 'video:Zebra.mkv', 'audio:Song.mp3']);
  assert.strictEqual(items[1].url, 'http://127.0.0.1:1/m/zebra.mkv?a=1&b=2');
  assert.strictEqual(items[1].sub, 'http://127.0.0.1:1/s/zebra.srt');
  assert.strictEqual(items[1].size, 2147483648);
  assert.strictEqual(srtToVtt('1\n00:00:01,000 --> 00:00:02,500\nHi'), 'WEBVTT\n\n1\n00:00:01.000 --> 00:00:02.500\nHi');

  const nas = await startNas();
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const base = 'http://127.0.0.1:' + server.address().port;
  const j = async (p, o) => { const r = await fetch(base + p, o); return { status: r.status, body: await r.json() }; };

  // probe + browse
  const pr = await j('/api/probe?host=127.0.0.1&port=' + nas.address().port);
  assert.strictEqual(pr.status, 200);
  assert.strictEqual(pr.body.server.name, 'Mock NAS');
  const s = pr.body.server;
  const q = '&ctl=' + encodeURIComponent(s.ctl) + '&st=' + encodeURIComponent(s.st);
  const root = await j('/api/browse?id=0' + q);
  assert.strictEqual(root.body.items.length, 3);
  const sub = await j('/api/browse?id=1' + q);
  assert.deepStrictEqual(sub.body.items.map((i) => i.title), ['Inside.mp4']);

  // subtitle proxy
  const vtt = await (await fetch(base + '/api/sub?u=' + encodeURIComponent(root.body.items[1].sub))).text();
  assert.ok(vtt.startsWith('WEBVTT') && vtt.includes('00:00:01.000 --> 00:00:02.500'));

  // SSRF guard (public address must be refused even with loopback allowed)
  const bad = await j('/api/browse?id=0&ctl=' + encodeURIComponent('http://8.8.8.8/ctl'));
  assert.strictEqual(bad.status, 400);
  const bad2 = await j('/api/probe?host=example.com&port=80');
  assert.strictEqual(bad2.status, 400);

  // static + path traversal
  assert.strictEqual((await fetch(base + '/')).status, 200);
  assert.strictEqual((await fetch(base + '/tv')).status, 200);
  assert.notStrictEqual((await fetch(base + '/..%2Fserver.js')).status, 200);

  // remote control relay
  const player = sseReader(base + '/api/events?role=player');
  const ctrl = sseReader(base + '/api/events?role=controller');
  await ctrl.wait((e) => e.event === 'status' && e.data.online === true);
  const post = (p, b) => j(p, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(b) });
  const r1 = await post('/api/cmd', { cmd: 'load', url: root.body.items[1].url, title: 'Zebra.mkv', start: 12 });
  assert.strictEqual(r1.body.playerOnline, true);
  const got = await player.wait((e) => e.event === 'cmd' && e.data.cmd === 'load');
  assert.strictEqual(got.data.start, 12);
  await post('/api/status', { pos: 15, dur: 100, paused: false, title: 'Zebra.mkv' });
  const st = await ctrl.wait((e) => e.event === 'status' && e.data.pos === 15);
  assert.strictEqual(st.data.dur, 100);
  assert.strictEqual((await post('/api/cmd', { cmd: 'rm -rf' })).status, 400);
  assert.strictEqual((await post('/api/cmd', { cmd: 'load', url: 'http://8.8.8.8/x.mp4' })).status, 400);
  player.close();
  await ctrl.wait((e) => e.event === 'status' && e.data.online === false);
  ctrl.close();

  // phone-app discovery: /api/hello and the SSDP responder
  assert.strictEqual((await j('/api/hello')).body.app, 'nastv');
  {
    const dgram = require('dgram');
    const resp = startSsdpResponder(8123, 0);
    await new Promise((r) => resp.once('listening', r));
    const ask = (st) => new Promise((resolve) => {
      const c = dgram.createSocket('udp4');
      let got = null;
      c.on('message', (m) => { got = m.toString(); });
      c.send(Buffer.from('M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: "ssdp:discover"\r\nMX: 1\r\nST: ' + st + '\r\n\r\n'),
        resp.address().port, '127.0.0.1');
      setTimeout(() => { c.close(); resolve(got); }, 400);
    });
    const hit = await ask(NASTV_ST);
    assert.ok(hit && /^LOCATION: http:\/\/\d+\.\d+\.\d+\.\d+:8123\/$/m.test(hit), 'ssdp reply: ' + hit);
    assert.strictEqual(await ask('urn:schemas-upnp-org:device:MediaServer:1'), null);
    resp.close();
  }

  await runShareHttp(base);
  await runLibraryHttp(base);
  await runMediaTests(base);

  const { spawnSync } = require('child_process');
  const cast = spawnSync(process.execPath, ['--test', '--test-timeout', '60000', require('path').join(__dirname, 'cast.test.js')], {
    stdio: 'inherit',
    env: process.env,
  });
  if (cast.status !== 0) {
    console.error('CAST TESTS FAILED');
    process.exit(cast.status || 1);
  }

  console.log('ALL WEB TESTS PASSED');
  process.exit(0);
})().catch((e) => { console.error('TEST FAILED:', e); process.exit(1); });
