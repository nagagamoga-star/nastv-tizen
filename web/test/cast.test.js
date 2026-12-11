'use strict';
// DLNA renderer, Play on ranking, and the CLI. No real television.
process.env.NASTV_ALLOW_LOOPBACK = '1';
const assert = require('assert');
const fs = require('fs');
const fsp = fs.promises;
const http = require('http');
const os = require('os');
const path = require('path');
const { spawn, spawnSync } = require('child_process');
const { describe, it, before, after } = require('node:test');
const { server, parseDescription, ssdpSearchMessage } = require('../server.js');
const { didlLite, protocolInfo, formatRelTime, parseRelTime } = require('../renderer.js');
const { remember, rankOutputs, HISTORY } = require('../public/rank.js');

function unescapeXml(s) {
  return String(s)
    .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"')
    .replace(/&apos;/g, "'").replace(/&amp;/g, '&');
}

const RENDERER_XML = function (port) {
  return '<?xml version="1.0"?><root><URLBase>http://127.0.0.1:' + port + '/</URLBase><device>' +
    '<friendlyName>Living Room TV</friendlyName>' +
    '<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><serviceList>' +
    '<service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>' +
    '<controlURL>/upnp/control/AVTransport1</controlURL></service>' +
    '<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>' +
    '<controlURL>control/RenderingControl1</controlURL></service>' +
    '<service><serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType>' +
    '<controlURL>/ctl/CD</controlURL></service>' +
    '</serviceList></device></root>';
};

function startRenderer() {
  const actions = [];
  const state = { transport: 'NO_MEDIA_PRESENT', pos: 0, vol: 40, uri: '', meta: '' };
  const s = http.createServer((req, res) => {
    const port = s.address().port;
    if (req.method === 'GET' && (req.url === '/dev0/desc.xml' || req.url === '/desc.xml')) {
      res.writeHead(200, { 'Content-Type': 'text/xml' });
      return res.end(RENDERER_XML(port));
    }
    if (req.method === 'POST' && (req.url === '/upnp/control/AVTransport1' || req.url === '/control/RenderingControl1')) {
      let b = '';
      req.on('data', (c) => { b += c; });
      req.on('end', () => {
        const action = String(req.headers.soapaction || '').replace(/"/g, '').split('#').pop();
        actions.push({ action, body: b, url: req.url });
        let inner = '';
        if (action === 'SetAVTransportURI') {
          state.transport = 'STOPPED';
          state.uri = (/<CurrentURI>([\s\S]*?)<\/CurrentURI>/.exec(b) || [])[1] || '';
          state.meta = (/<CurrentURIMetaData>([\s\S]*?)<\/CurrentURIMetaData>/.exec(b) || [])[1] || '';
          inner = '<u:SetAVTransportURIResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"/>';
        } else if (action === 'Play') {
          state.transport = 'PLAYING';
          if (!state.pos) state.pos = 12;
          inner = '<u:PlayResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"/>';
        } else if (action === 'Pause') {
          state.transport = 'PAUSED_PLAYBACK';
          inner = '<u:PauseResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"/>';
        } else if (action === 'Stop') {
          state.transport = 'STOPPED';
          state.pos = 0;
          inner = '<u:StopResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"/>';
        } else if (action === 'Seek') {
          const target = (/<Target>([\s\S]*?)<\/Target>/.exec(b) || [])[1] || '0';
          state.pos = parseRelTime(unescapeXml(target));
          inner = '<u:SeekResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"/>';
        } else if (action === 'GetPositionInfo') {
          inner = '<u:GetPositionInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">' +
            '<TrackDuration>' + formatRelTime(600) + '</TrackDuration>' +
            '<RelTime>' + formatRelTime(state.pos) + '</RelTime>' +
            '<TrackURI>' + state.uri + '</TrackURI></u:GetPositionInfoResponse>';
        } else if (action === 'GetTransportInfo') {
          inner = '<u:GetTransportInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">' +
            '<CurrentTransportState>' + state.transport + '</CurrentTransportState>' +
            '<CurrentTransportStatus>OK</CurrentTransportStatus></u:GetTransportInfoResponse>';
        } else if (action === 'SetVolume') {
          state.vol = Number((/<DesiredVolume>(\d+)<\/DesiredVolume>/.exec(b) || [])[1] || 0);
          inner = '<u:SetVolumeResponse xmlns:u="urn:schemas-upnp-org:service:RenderingControl:1"/>';
        } else if (action === 'GetVolume') {
          inner = '<u:GetVolumeResponse xmlns:u="urn:schemas-upnp-org:service:RenderingControl:1"><CurrentVolume>' +
            state.vol + '</CurrentVolume></u:GetVolumeResponse>';
        } else {
          res.writeHead(500); return res.end('unknown');
        }
        res.writeHead(200, { 'Content-Type': 'text/xml' });
        res.end('<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>' +
          inner + '</s:Body></s:Envelope>');
      });
      return;
    }
    res.writeHead(404); res.end();
  });
  return new Promise((resolve) => {
    s.listen(0, '127.0.0.1', () => resolve({
      server: s,
      port: s.address().port,
      actions,
      state,
    }));
  });
}

function sseReader(url) {
  const events = [];
  const waiters = [];
  const ctl = new AbortController();
  fetch(url, { signal: ctl.signal }).then(async (r) => {
    const rd = r.body.getReader();
    const dec = new TextDecoder();
    let buf = '';
    for (;;) {
      const { value, done } = await rd.read();
      if (done) break;
      buf += dec.decode(value, { stream: true });
      let i;
      while ((i = buf.indexOf('\n\n')) >= 0) {
        const block = buf.slice(0, i);
        buf = buf.slice(i + 2);
        const ev = /^event: (.*)$/m.exec(block);
        const d = /^data: (.*)$/m.exec(block);
        if (ev && d) {
          events.push({ event: ev[1], data: JSON.parse(d[1]) });
          waiters.splice(0).forEach((w) => w());
        }
      }
    }
  }).catch(() => {});
  return {
    close: () => ctl.abort(),
    wait: async (pred, ms = 4000) => {
      const end = Date.now() + ms;
      for (;;) {
        const found = events.find(pred);
        if (found) return found;
        if (Date.now() > end) throw new Error('timeout waiting for event; got ' + JSON.stringify(events.map((e) => e.data)));
        await new Promise((r) => { waiters.push(r); setTimeout(r, 40); });
      }
    },
  };
}

async function withShare(dir, fn) {
  const settings = path.join(os.tmpdir(), 'nastv-cast-settings-' + process.pid + '.json');
  await fsp.writeFile(settings, '{}\n');
  const keys = ['NASTV_SHARE_SETTINGS', 'NASTV_SHARE_PATH', 'NASTV_SHARE_URL', 'NASTV_SHARE_USER', 'NASTV_SHARE_PASSWORD'];
  const prev = {};
  for (const k of keys) prev[k] = process.env[k];
  process.env.NASTV_SHARE_SETTINGS = settings;
  process.env.NASTV_SHARE_PATH = dir;
  process.env.NASTV_SHARE_URL = '';
  process.env.NASTV_SHARE_USER = '';
  process.env.NASTV_SHARE_PASSWORD = 'folder-secret';
  try { await fn(); } finally {
    for (const k of keys) {
      if (prev[k] == null) delete process.env[k];
      else process.env[k] = prev[k];
    }
    await fsp.rm(settings, { force: true });
  }
}

function cli(args, base) {
  return spawnSync(process.execPath, [path.join(__dirname, '../nastv.js')].concat(args), {
    encoding: 'utf8',
    env: Object.assign({}, process.env, { NASTV_URL: base || 'http://127.0.0.1:9', NASTV_ALLOW_LOOPBACK: '1' }),
  });
}

// The server under test shares this process. spawnSync would block it, so the
// CLI child would wait forever for a reply. An async child lets the server run.
function cliAsync(args, base) {
  return new Promise((resolve) => {
    const child = spawn(process.execPath, [path.join(__dirname, '../nastv.js')].concat(args), {
      env: Object.assign({}, process.env, { NASTV_URL: base, NASTV_ALLOW_LOOPBACK: '1' }),
    });
    let stdout = '';
    let stderr = '';
    child.stdout.on('data', (c) => { stdout += c; });
    child.stderr.on('data', (c) => { stderr += c; });
    child.on('close', (status) => resolve({ status, stdout, stderr }));
  });
}

describe('protocol and ranking', () => {
  it('builds a renderer search and a server search', () => {
    const msg = ssdpSearchMessage('urn:schemas-upnp-org:device:MediaRenderer:1');
    assert.ok(msg.includes('M-SEARCH * HTTP/1.1'));
    assert.ok(msg.includes('HOST: 239.255.255.250:1900'));
    assert.ok(msg.includes('ST: urn:schemas-upnp-org:device:MediaRenderer:1'));
    const serverMsg = ssdpSearchMessage('urn:schemas-upnp-org:device:MediaServer:1');
    assert.ok(serverMsg.includes('ST: urn:schemas-upnp-org:device:MediaServer:1'));
    assert.ok(!serverMsg.includes('MediaRenderer'));
  });

  it('reads AVTransport and RenderingControl control URLs', () => {
    const parsed = parseDescription(RENDERER_XML(9), 'http://127.0.0.1:9/dev0/desc.xml');
    assert.strictEqual(parsed.renderer.name, 'Living Room TV');
    assert.strictEqual(parsed.renderer.host, '127.0.0.1');
    assert.strictEqual(parsed.renderer.av, 'http://127.0.0.1:9/upnp/control/AVTransport1');
    assert.strictEqual(parsed.renderer.rc, 'http://127.0.0.1:9/control/RenderingControl1');
    assert.strictEqual(parsed.server.ctl, 'http://127.0.0.1:9/ctl/CD');
    assert.strictEqual(parseDescription('<root><device><friendlyName>Shelf</friendlyName><serviceList>' +
      '<service><serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType>' +
      '<controlURL>/ctl</controlURL></service></serviceList></device></root>',
      'http://127.0.0.1:9/desc.xml').renderer, null);
    assert.throws(() => parseDescription('<root></root>', 'http://8.8.8.8/desc.xml'), /private/);
  });

  it('writes DIDL-Lite with protocolInfo and a sidecar caption', () => {
    const xml = didlLite({
      title: 'A & B <show>',
      url: 'http://192.168.1.10:8080/api/media/abc',
      mime: 'video/mp4',
      captionUrl: 'http://192.168.1.10:8080/api/media/abc/caption.srt',
      kind: 'video',
    });
    assert.ok(xml.includes('A &amp; B &lt;show&gt;'));
    assert.ok(!xml.includes('A & B'));
    assert.ok(xml.includes('sec:CaptionInfoEx sec:type="srt"'));
    assert.ok(xml.includes('DLNA.ORG_OP=01'));
    assert.ok(protocolInfo('video/mp4', 'video').startsWith('http-get:*:video/mp4:'));
    assert.ok(protocolInfo('not a mime', 'audio').includes('audio/mpeg'));
    assert.strictEqual(formatRelTime(90), '00:01:30');
    assert.strictEqual(formatRelTime(3661), '01:01:01');
    assert.strictEqual(parseRelTime('00:10:00'), 600);
    assert.strictEqual(parseRelTime('NOT_IMPLEMENTED'), 0);
  });

  it('keeps the active output first, then frequent and recent choices', () => {
    const items = [{ id: 'tv' }, { id: 'dlna:a' }, { id: 'phone' }, { id: 'dlna:b' }];
    assert.deepStrictEqual(rankOutputs(items, [], 'tv').map((i) => i.id), ['tv', 'dlna:a', 'phone', 'dlna:b']);
    const ranked = rankOutputs(items, ['dlna:a', 'dlna:a', 'dlna:a', 'phone', 'dlna:b'], 'dlna:b');
    assert.strictEqual(ranked[0].id, 'dlna:b');
    assert.strictEqual(ranked[1].id, 'dlna:a');
    const tie = rankOutputs(items, ['dlna:a', 'phone'], 'tv');
    assert.deepStrictEqual(tie.map((i) => i.id), ['tv', 'phone', 'dlna:a', 'dlna:b']);
    let hist = [];
    for (let n = 0; n < 40; n++) hist = remember(hist, n % 2 ? 'tv' : 'phone');
    assert.strictEqual(hist.length, HISTORY);
    assert.strictEqual(hist.length, 32);
    assert.strictEqual(hist[hist.length - 1], 'tv');
  });

  it('rejects a bad CLI verb before it talks to a server', () => {
    const help = cli([]);
    assert.strictEqual(help.status, 1);
    assert.ok((help.stderr || '').includes('seek'));
    const badVol = cli(['volume', '101']);
    assert.strictEqual(badVol.status, 1);
    const badSeek = cli(['seek', 'later']);
    assert.strictEqual(badSeek.status, 1);
  });
});

describe('media renderer', () => {
  let mock;
  let base;
  before(async () => {
    mock = await startRenderer();
    await new Promise((resolve, reject) => {
      server.once('error', reject);
      server.listen(0, '127.0.0.1', resolve);
    });
    base = 'http://127.0.0.1:' + server.address().port;
  });
  after(async () => {
    await fetch(base + '/api/output', {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ kind: 'tv' }),
    }).catch(() => {});
    await new Promise((resolve) => mock.server.close(() => resolve()));
    await new Promise((resolve) => server.close(() => resolve()));
  });

  it('casts a Files id and refuses a phone-supplied URL', { timeout: 30000 }, async () => {
    const probed = await (await fetch(base + '/api/probe-renderer?host=127.0.0.1&port=' + mock.port)).json();
    assert.strictEqual(probed.renderer.name, 'Living Room TV');
    assert.strictEqual(probed.renderer.av, 'http://127.0.0.1:' + mock.port + '/upnp/control/AVTransport1');
    assert.strictEqual(probed.renderer.rc, 'http://127.0.0.1:' + mock.port + '/control/RenderingControl1');
    const asServer = await fetch(base + '/api/probe?host=127.0.0.1&port=' + mock.port);
    assert.strictEqual(asServer.status, 200);

    const offLan = await fetch(base + '/api/output', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ kind: 'dlna', name: 'Living Room TV', av: 'http://8.8.8.8/av', rc: 'http://8.8.8.8/rc' }),
    });
    assert.strictEqual(offLan.status, 400);
    assert.ok(!(await offLan.text()).includes('8.8.8.8'));

    const chosen = await fetch(base + '/api/output', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        kind: 'dlna', name: probed.renderer.name, av: probed.renderer.av, rc: probed.renderer.rc,
        avType: probed.renderer.avType, rcType: probed.renderer.rcType,
      }),
    });
    assert.strictEqual(chosen.status, 200);
    const before = mock.actions.length;

    const root = await fsp.mkdtemp(path.join(os.tmpdir(), 'nastv-cast-'));
    const video = Buffer.from('cast-video-bytes');
    await fsp.writeFile(path.join(root, 'clip.mp4'), video);
    await fsp.writeFile(path.join(root, 'clip.srt'), '1\n00:00:01,000 --> 00:00:02,000\nHello from clip\n');
    await fsp.writeFile(path.join(root, 'clip.nfo'), '<episodedetails><title>Night Shift</title></episodedetails>');
    try {
      await withShare(root, async () => {
        const listed = await (await fetch(base + '/api/files?sort=name')).json();
        const clip = listed.items.find((i) => i.name === 'clip.mp4');
        assert.ok(clip && clip.id);
        const postCmd = (body) => fetch(base + '/api/cmd', {
          method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
        });
        const injected = await postCmd({
          cmd: 'load', source: 'files', id: clip.id, target: 'dlna', url: 'http://127.0.0.1/phone-picked.mp4',
        });
        assert.strictEqual(injected.status, 400);
        const asUrl = await postCmd({ cmd: 'load', source: 'files', id: clip.id, target: 'http://192.168.1.10/av' });
        assert.strictEqual(asUrl.status, 400);
        const asPath = await postCmd({ cmd: 'load', source: 'files', id: clip.id, target: 'dlna', path: root });
        assert.strictEqual(asPath.status, 400);
        const onPhone = await postCmd({ cmd: 'load', source: 'files', id: clip.id, target: 'phone' });
        assert.strictEqual(onPhone.status, 400);
        assert.strictEqual((await onPhone.json()).error, 'files cannot play on this phone');
        assert.strictEqual(mock.actions.length, before);

        const ctrl = sseReader(base + '/api/events?role=controller');
        const sent = await postCmd({ cmd: 'load', source: 'files', id: clip.id, target: 'dlna', start: 0 });
        const sentBody = await sent.json();
        assert.strictEqual(sent.status, 200);
        assert.strictEqual(sentBody.output, 'dlna');
        assert.ok(!JSON.stringify(sentBody).includes(root));
        assert.ok(!JSON.stringify(sentBody).includes('/api/media/'));

        const setUri = mock.actions.find((a) => a.action === 'SetAVTransportURI');
        assert.ok(setUri);
        const plain = unescapeXml(setUri.body);
        const mediaUrl = 'http://127.0.0.1:' + server.address().port + '/api/media/' + clip.id;
        assert.ok(plain.includes('<CurrentURI>' + mediaUrl + '</CurrentURI>'));
        assert.ok(plain.includes('protocolInfo="http-get:*:video/mp4:DLNA.ORG_OP=01'));
        assert.ok(plain.includes('Night Shift'));
        assert.ok(plain.includes('<sec:CaptionInfoEx sec:type="srt">' + mediaUrl + '/caption.srt</sec:CaptionInfoEx>'));
        assert.ok(!plain.includes('<Unit>REL_TIME</Unit>'));
        assert.ok(!plain.includes(root));
        assert.ok(!plain.includes('folder-secret'));
        assert.ok(!plain.includes('phone-picked'));
        assert.ok(mock.actions.some((a) => a.action === 'Play'));

        const media = await fetch(mediaUrl);
        assert.strictEqual(media.status, 200);
        assert.ok(Buffer.from(await media.arrayBuffer()).equals(video));
        const caption = await (await fetch(mediaUrl + '/caption.srt')).text();
        assert.ok(caption.includes('00:00:01,000'));
        assert.ok(!caption.startsWith('WEBVTT'));

        const playing = await ctrl.wait((e) => e.event === 'status' && e.data.output === 'dlna' && e.data.pos === 12);
        assert.strictEqual(playing.data.title, 'Night Shift');
        assert.strictEqual(playing.data.outputName, 'Living Room TV');
        assert.strictEqual(playing.data.dur, 600);

        const sought = await postCmd({ cmd: 'seekto', to: 90 });
        assert.strictEqual(sought.status, 200);
        const seek = mock.actions.find((a) => a.action === 'Seek');
        assert.ok(seek.body.includes('<Unit>REL_TIME</Unit>'));
        assert.ok(seek.body.includes('<Target>00:01:30</Target>'));
        await ctrl.wait((e) => e.event === 'status' && e.data.pos === 90);

        const vol = await postCmd({ cmd: 'volume', level: 30 });
        assert.strictEqual(vol.status, 200);
        const setVol = mock.actions.find((a) => a.action === 'SetVolume');
        assert.ok(setVol.body.includes('<Channel>Master</Channel>'));
        assert.ok(setVol.body.includes('<DesiredVolume>30</DesiredVolume>'));
        await ctrl.wait((e) => e.event === 'status' && e.data.volume === 30);

        assert.strictEqual((await postCmd({ cmd: 'pause' })).status, 200);
        assert.ok(mock.actions.some((a) => a.action === 'Pause'));

        const now = await cliAsync(['now-playing'], base);
        assert.strictEqual(now.status, 0, now.stderr);
        assert.ok(now.stdout.includes('Night Shift'));
        assert.ok(now.stdout.includes('Living Room TV'));

        const tooLoud = await cliAsync(['volume', '101'], base);
        assert.strictEqual(tooLoud.status, 1);
        assert.strictEqual(mock.state.vol, 30);

        const jumped = await cliAsync(['seek', '+10'], base);
        assert.strictEqual(jumped.status, 0, jumped.stderr);
        assert.ok(mock.actions.some((a) => a.action === 'Seek' && a.body.includes('<Target>00:01:40</Target>')));
        assert.strictEqual((await cliAsync(['pause'], base)).status, 0);
        assert.strictEqual((await cliAsync(['play-pause'], base)).status, 0);
        assert.strictEqual((await cliAsync(['stop'], base)).status, 0);
        assert.ok(mock.actions.some((a) => a.action === 'Stop'));
        const quiet = await cliAsync(['now-playing'], base);
        assert.strictEqual(quiet.status, 0, quiet.stderr);
        assert.ok(quiet.stdout.includes('Nothing playing'));

        const remote = await postCmd({
          cmd: 'load', url: 'http://127.0.0.1:' + mock.port + '/in.mp4', title: 'Inside.mp4',
          mime: 'video/mp4', target: 'dlna',
        });
        assert.strictEqual(remote.status, 200);
        const again = mock.actions.filter((a) => a.action === 'SetAVTransportURI').pop();
        assert.ok(unescapeXml(again.body).includes('http://127.0.0.1:' + mock.port + '/in.mp4'));
        assert.ok(!unescapeXml(again.body).includes('/api/media/'));

        const pub = await postCmd({ cmd: 'load', url: 'http://8.8.8.8/x.mp4', title: 'nope', target: 'dlna' });
        const pubText = await pub.text();
        assert.strictEqual(pub.status, 400);
        assert.ok(!pubText.includes('8.8.8.8'));
        ctrl.close();
      });
    } finally {
      await fsp.rm(root, { recursive: true, force: true });
    }

    const scan = await cliAsync(['devices'], base);
    assert.strictEqual(scan.status, 0, scan.stderr);
    assert.ok(scan.stdout.includes('Servers'));
    assert.ok(scan.stdout.includes('Renderers'));

    const app = await fsp.readFile(path.join(__dirname, '../public/app.js'), 'utf8');
    const page = await fsp.readFile(path.join(__dirname, '../public/index.html'), 'utf8');
    assert.ok(app.includes('NastvRank.rankOutputs'));
    assert.ok(app.includes('NastvRank.remember'));
    assert.ok(app.includes("source: 'files'"));
    assert.ok(app.includes('This phone will not play the file.'));
    assert.ok(app.includes("if (mode === 'files' || !it.url) return;"));
    assert.ok(app.includes("e.code === 'Space'"));
    assert.ok(page.includes('id="btnPlayOn"'));
    assert.ok(page.includes('TV browser'));
  });
});
