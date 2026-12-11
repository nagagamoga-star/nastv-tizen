'use strict';
// Files playback tests. Temporary files and a mock WebDAV server. No real NAS and no TV.
process.env.NASTV_ALLOW_LOOPBACK = '1';
const assert = require('assert');
const fs = require('fs');
const fsp = fs.promises;
const http = require('http');
const os = require('os');
const path = require('path');
const { parseByteRange } = require('../media.js');
const { sealMediaId } = require('../mediaid.js');

function pattern(n) {
  const b = Buffer.alloc(n);
  for (let i = 0; i < n; i++) b[i] = i % 251;
  return b;
}

function listen(handler) {
  return new Promise((resolve) => {
    const s = http.createServer(handler);
    s.listen(0, '127.0.0.1', () => resolve(s));
  });
}
function close(server) {
  return new Promise((resolve) => server.close(() => resolve()));
}

async function withShare(env, fn) {
  const settings = path.join(os.tmpdir(), 'nastv-media-settings-' + process.pid + '-' + Date.now() + '.json');
  await fsp.writeFile(settings, '{}\n');
  const keys = ['NASTV_SHARE_SETTINGS', 'NASTV_SHARE_PATH', 'NASTV_SHARE_URL', 'NASTV_SHARE_USER', 'NASTV_SHARE_PASSWORD'];
  const prev = {};
  for (const k of keys) prev[k] = process.env[k];
  process.env.NASTV_SHARE_SETTINGS = settings;
  process.env.NASTV_SHARE_PATH = env.path || '';
  process.env.NASTV_SHARE_URL = env.url || '';
  process.env.NASTV_SHARE_USER = env.user || '';
  process.env.NASTV_SHARE_PASSWORD = env.password || '';
  try {
    await fn();
  } finally {
    for (const k of keys) {
      if (prev[k] == null) delete process.env[k];
      else process.env[k] = prev[k];
    }
    await fsp.rm(settings, { force: true });
  }
}

function headerBlob(res) {
  const lines = [];
  res.headers.forEach((v, k) => lines.push(k + ': ' + v));
  return lines.join('\n');
}

async function getRaw(url, headers) {
  const res = await fetch(url, { headers: headers || {} });
  const buf = Buffer.from(await res.arrayBuffer());
  return { status: res.status, headers: res.headers, buf, headerText: headerBlob(res) };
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
    wait: async (pred, ms = 3000) => {
      const end = Date.now() + ms;
      for (;;) {
        const f = events.find(pred);
        if (f) return f;
        if (Date.now() > end) throw new Error('timeout waiting for event; got ' + JSON.stringify(events));
        await new Promise((r) => { waiters.push(r); setTimeout(r, 50); });
      }
    },
  };
}

async function runMediaTests(base) {
  assert.deepStrictEqual(parseByteRange(undefined, 10), { start: 0, end: 9, partial: false, empty: false });
  assert.deepStrictEqual(parseByteRange('bytes=0-3', 10), { start: 0, end: 3, partial: true, empty: false });
  assert.deepStrictEqual(parseByteRange('bytes=4-', 10), { start: 4, end: 9, partial: true, empty: false });
  assert.deepStrictEqual(parseByteRange('bytes=-3', 10), { start: 7, end: 9, partial: true, empty: false });
  assert.deepStrictEqual(parseByteRange('bytes=-99', 10), { start: 0, end: 9, partial: true, empty: false });
  assert.deepStrictEqual(parseByteRange('bytes=2-3,8-9', 10), { start: 2, end: 3, partial: true, empty: false });
  assert.strictEqual(parseByteRange('bytes=10-11', 10).error, 416);
  assert.strictEqual(parseByteRange('bytes=5-4', 10).error, 416);
  assert.strictEqual(parseByteRange('bytes=0-0', 0).error, 416);
  assert.deepStrictEqual(parseByteRange(undefined, 0), { start: 0, end: -1, partial: false, empty: true });

  const post = (b) => fetch(base + '/api/cmd', {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(b),
  });

  await withShare({}, async () => {
    const missing = await getRaw(base + '/api/media/' + sealMediaId('clip.mp4'));
    assert.strictEqual(missing.status, 404);
    assert.strictEqual(JSON.parse(missing.buf.toString()).error, 'file share is not configured');
  });

  const root = await fsp.mkdtemp(path.join(os.tmpdir(), 'nastv-media-'));
  const outside = root + '-outside.mp4';
  const canary = Buffer.from('CANARY-BYTES-OUTSIDE');
  const video = pattern(64 * 1024);
  const nested = pattern(4096);
  await fsp.writeFile(outside, canary);
  await fsp.mkdir(path.join(root, 'Season 2'));
  await fsp.writeFile(path.join(root, 'clip.mp4'), video);
  await fsp.writeFile(path.join(root, 'clip.srt'), '1\n00:00:01,000 --> 00:00:02,000\nHello from clip\n');
  await fsp.writeFile(path.join(root, 'clip.en.srt'), '1\n00:00:03,000 --> 00:00:04,000\nEnglish line\n');
  await fsp.writeFile(path.join(root, 'other.srt'), '1\n00:00:09,000 --> 00:00:10,000\nNot this subtitle\n');
  await fsp.writeFile(path.join(root, 'clip.nfo'), '<episodedetails><title>Night Shift</title></episodedetails>');
  await fsp.writeFile(path.join(root, 'notes.txt'), 'plain-text-should-not-stream');
  await fsp.writeFile(path.join(root, 'empty.mp4'), Buffer.alloc(0));
  await fsp.writeFile(path.join(root, 'clip.mkv'), Buffer.from('not-a-real-mkv'));
  await fsp.writeFile(path.join(root, 'Season 2', 'nested.mp4'), nested);
  await fsp.writeFile(path.join(root, 'Season 2', 'nested.srt'), '1\n00:00:05,500 --> 00:00:06,000\nNested cue\n');
  await fsp.symlink(outside, path.join(root, 'escape.mp4'));
  try {
    await withShare({ path: root, url: 'http://127.0.0.1:1/unused', user: 'viewer', password: 'folder-secret' }, async () => {
      const listedRes = await fetch(base + '/api/files?sort=name&desc=0');
      const listedText = await listedRes.text();
      const listed = JSON.parse(listedText);
      const clip = listed.items.find((i) => i.name === 'clip.mp4');
      const mkv = listed.items.find((i) => i.name === 'clip.mkv');
      assert.ok(clip && /^[A-Za-z0-9_-]+$/.test(clip.id));
      assert.ok(!clip.id.includes('/') && !clip.id.includes('.'));
      assert.ok(!listedText.includes(root));
      assert.ok(!listedText.includes('folder-secret'));
      assert.ok(!listedText.includes('127.0.0.1:1'));
      const again = await (await fetch(base + '/api/files?sort=name&desc=0')).json();
      const clipAgain = again.items.find((i) => i.name === 'clip.mp4');
      assert.notStrictEqual(clipAgain.id, clip.id);

      const full = await getRaw(base + '/api/media/' + clip.id);
      assert.strictEqual(full.status, 200);
      assert.strictEqual(full.headers.get('content-type'), 'video/mp4');
      assert.strictEqual(full.headers.get('accept-ranges'), 'bytes');
      assert.strictEqual(Number(full.headers.get('content-length')), video.length);
      assert.ok(full.buf.equals(video));
      assert.strictEqual(full.headers.get('content-disposition'), 'inline; filename="clip.mp4"');
      assert.ok(!full.headerText.includes(root));
      assert.ok(!full.headerText.includes('folder-secret'));

      const head = await fetch(base + '/api/media/' + clip.id, { method: 'HEAD' });
      assert.strictEqual(head.status, 200);
      assert.strictEqual(Number(head.headers.get('content-length')), video.length);
      assert.strictEqual(Buffer.from(await head.arrayBuffer()).length, 0);

      const part = await getRaw(base + '/api/media/' + clip.id, { Range: 'bytes=0-7' });
      assert.strictEqual(part.status, 206);
      assert.strictEqual(part.headers.get('content-range'), 'bytes 0-7/' + video.length);
      assert.ok(part.buf.equals(video.subarray(0, 8)));

      const mid = await getRaw(base + '/api/media/' + clip.id, { Range: 'bytes=1000-1015' });
      assert.strictEqual(mid.status, 206);
      assert.ok(mid.buf.equals(video.subarray(1000, 1016)));

      const suffix = await getRaw(base + '/api/media/' + clip.id, { Range: 'bytes=-8' });
      assert.strictEqual(suffix.status, 206);
      assert.strictEqual(suffix.headers.get('content-range'), 'bytes ' + (video.length - 8) + '-' + (video.length - 1) + '/' + video.length);
      assert.ok(suffix.buf.equals(video.subarray(video.length - 8)));

      const open = await getRaw(base + '/api/media/' + clip.id, { Range: 'bytes=8-' });
      assert.strictEqual(open.status, 206);
      assert.ok(open.buf.equals(video.subarray(8)));

      const firstOnly = await getRaw(base + '/api/media/' + clip.id, { Range: 'bytes=2-3,8-9' });
      assert.strictEqual(firstOnly.status, 206);
      assert.ok(firstOnly.buf.equals(video.subarray(2, 4)));

      const past = await getRaw(base + '/api/media/' + clip.id, { Range: 'bytes=' + video.length + '-' + (video.length + 10) });
      assert.strictEqual(past.status, 416);
      assert.strictEqual(past.headers.get('content-range'), 'bytes */' + video.length);
      assert.strictEqual(past.buf.length, 0);

      const backwards = await getRaw(base + '/api/media/' + clip.id, { Range: 'bytes=10-5' });
      assert.strictEqual(backwards.status, 416);

      const both = await getRaw(base + '/api/media/' + clipAgain.id, { Range: 'bytes=0-3' });
      assert.strictEqual(both.status, 206);
      assert.ok(both.buf.equals(video.subarray(0, 4)));

      const queried = await getRaw(base + '/api/media/' + clip.id + '?url=' + encodeURIComponent('http://8.8.8.8/secret.mp4'));
      assert.strictEqual(queried.status, 200);
      assert.ok(queried.buf.equals(video));
      assert.ok(!queried.headerText.includes('8.8.8.8'));
      assert.ok(!queried.buf.includes(Buffer.from('8.8.8.8')));

      const nestedList = await (await fetch(base + '/api/files?path=' + encodeURIComponent('Season 2'))).json();
      const nest = nestedList.items.find((i) => i.name === 'nested.mp4');
      const nestBody = await getRaw(base + '/api/media/' + nest.id, { Range: 'bytes=0-15' });
      assert.strictEqual(nestBody.status, 206);
      assert.ok(nestBody.buf.equals(nested.subarray(0, 16)));
      assert.ok(!nestBody.headerText.includes(root));
      assert.ok(!nestBody.headerText.includes('Season 2'));

      const mkvBody = await getRaw(base + '/api/media/' + mkv.id, { Range: 'bytes=0-3' });
      assert.strictEqual(mkvBody.status, 206);
      assert.strictEqual(mkvBody.headers.get('content-type'), 'video/x-matroska');

      const emptyId = listed.items.find((i) => i.name === 'empty.mp4').id;
      const empty = await getRaw(base + '/api/media/' + emptyId);
      assert.strictEqual(empty.status, 200);
      assert.strictEqual(Number(empty.headers.get('content-length')), 0);
      const emptyRange = await getRaw(base + '/api/media/' + emptyId, { Range: 'bytes=0-0' });
      assert.strictEqual(emptyRange.status, 416);

      const sub = await getRaw(base + '/api/media/' + clip.id + '/sub');
      const sub2 = await getRaw(base + '/api/media/' + clip.id + '/sub/1');
      assert.strictEqual(sub.status, 200);
      assert.ok(sub.headers.get('content-type').includes('text/vtt'));
      const cues = sub.buf.toString() + '\n' + sub2.buf.toString();
      assert.ok(cues.startsWith('WEBVTT') || sub2.buf.toString().startsWith('WEBVTT'));
      assert.ok(cues.includes('00:00:01.000 --> 00:00:02.000'));
      assert.ok(cues.includes('Hello from clip'));
      assert.ok(cues.includes('English line'));
      assert.ok(!cues.includes('Not this subtitle'));
      const noSub = await getRaw(base + '/api/media/' + emptyId + '/sub');
      assert.strictEqual(noSub.status, 404);
      const nestSub = await (await fetch(base + '/api/media/' + nest.id + '/sub')).text();
      assert.ok(nestSub.includes('Nested cue'));
      assert.ok(!nestSub.includes(root));

      const badId = await getRaw(base + '/api/media/not-a-real-token');
      assert.strictEqual(badId.status, 400);
      assert.strictEqual(JSON.parse(badId.buf.toString()).error, 'invalid file identifier');
      const byName = await getRaw(base + '/api/media/' + encodeURIComponent('clip.mp4'));
      assert.strictEqual(byName.status, 400);
      assert.ok(!byName.buf.equals(video));
      const smashed = clip.id.slice(0, -4) + (clip.id.endsWith('aaaa') ? 'bbbb' : 'aaaa');
      const tampered = await getRaw(base + '/api/media/' + smashed);
      assert.strictEqual(tampered.status, 400);

      const outsideId = sealMediaId('../' + path.basename(outside));
      const escaped = await getRaw(base + '/api/media/' + outsideId);
      assert.strictEqual(escaped.status, 400);
      assert.strictEqual(JSON.parse(escaped.buf.toString()).error, 'path is outside the share');
      assert.ok(!escaped.buf.includes(canary));
      const dotted = await getRaw(base + '/api/media/' + sealMediaId('Season 2/../../clip.mp4'));
      assert.strictEqual(dotted.status, 400);
      assert.ok(!dotted.buf.equals(video));
      const absolute = await getRaw(base + '/api/media/' + sealMediaId(outside));
      assert.notStrictEqual(absolute.status, 200);
      assert.ok(!absolute.buf.includes(canary));
      const link = await getRaw(base + '/api/media/' + sealMediaId('escape.mp4'));
      assert.strictEqual(link.status, 404);
      assert.ok(!link.buf.includes(canary));
      const rawWalk = await fetch(base + '/api/media/..%2f..%2fetc%2fpasswd');
      assert.notStrictEqual(rawWalk.status, 200);
      const rawText = await rawWalk.text();
      assert.ok(!rawText.includes('root:x'));
      const dotWalk = await fetch(base + '/api/media/%2e%2e/%2e%2e/server.js');
      assert.notStrictEqual(dotWalk.status, 200);
      const dotText = await dotWalk.text();
      assert.ok(!dotText.includes('NasTV web server'));

      const notes = await getRaw(base + '/api/media/' + sealMediaId('notes.txt'));
      assert.strictEqual(notes.status, 415);
      assert.strictEqual(JSON.parse(notes.buf.toString()).error, 'unsupported media type');
      assert.ok(!notes.buf.includes(Buffer.from('plain-text-should-not-stream')));
      const gone = await getRaw(base + '/api/media/' + sealMediaId('gone.mp4'));
      assert.strictEqual(gone.status, 404);
      assert.strictEqual(JSON.parse(gone.buf.toString()).error, 'file not found');
      assert.strictEqual((await fetch(base + '/api/media/' + clip.id, { method: 'POST' })).status, 405);
      assert.strictEqual((await fetch(base + '/api/files/raw?path=' + encodeURIComponent('clip.mp4'))).status, 400);

      const player = sseReader(base + '/api/events?role=player');
      await player.wait((e) => e.event === 'status');
      const injected = await post({
        cmd: 'load', source: 'files', id: nest.id, start: 4, title: 'http://8.8.8.8/secret', url: 'http://127.0.0.1/nope.mp4',
      });
      const injectedText = await injected.text();
      assert.strictEqual(injected.status, 400);
      assert.ok(!injectedText.includes(root));
      assert.ok(!injectedText.includes('8.8.8.8'));
      assert.ok(!injectedText.includes('folder-secret'));

      const sent = await post({ cmd: 'load', source: 'files', id: nest.id, start: 4, title: 'http://8.8.8.8/secret' });
      const sentBody = await sent.json();
      assert.strictEqual(sent.status, 200);
      assert.strictEqual(sentBody.playerOnline, true);
      assert.ok(!JSON.stringify(sentBody).includes(root));
      const got = await player.wait((e) => e.event === 'cmd' && e.data.subMode === 'direct');
      assert.strictEqual(got.data.url, '/api/media/' + nest.id);
      assert.strictEqual(got.data.sub, '/api/media/' + nest.id + '/sub');
      assert.strictEqual(got.data.title, 'nested.mp4');
      assert.strictEqual(got.data.start, 4);
      const dumped = JSON.stringify(got.data);
      assert.ok(!dumped.includes(root));
      assert.ok(!dumped.includes('Season 2'));
      assert.ok(!dumped.includes('folder-secret'));
      assert.ok(!dumped.includes('http://'));
      assert.ok(!dumped.includes('8.8.8.8'));

      const dlna = await post({ cmd: 'load', url: 'http://127.0.0.1/in.mp4', title: 'Inside.mp4', start: 2 });
      assert.strictEqual(dlna.status, 200);
      const dlnaCmd = await player.wait((e) => e.event === 'cmd' && e.data.url === 'http://127.0.0.1/in.mp4');
      assert.strictEqual(dlnaCmd.data.title, 'Inside.mp4');
      assert.strictEqual(dlnaCmd.data.start, 2);

      const foreign = await post({ cmd: 'load', source: 'phone', url: 'http://127.0.0.1/x.mp4' });
      assert.strictEqual(foreign.status, 400);
      player.close();

      const page = await (await fetch(base + '/')).text();
      const tv = await (await fetch(base + '/tv')).text();
      assert.ok(page.includes('id="btnPlayOn"'));
      assert.ok(page.includes('Play on'));
      assert.ok(page.includes('TV browser'));
      assert.ok(page.includes('This phone'));
      assert.ok(page.includes('id="player"'));
      assert.ok(tv.includes('This screen plays the video'));
    });
  } finally {
    await fsp.rm(root, { recursive: true, force: true });
    await fsp.rm(outside, { force: true });
  }

  const password = 'dav-secret-value';
  const davVideo = pattern(8192);
  const noRange = pattern(1024);
  const seen = [];
  const dav = await listen((req, res) => {
    const port = dav.address().port;
    const expect = 'Basic ' + Buffer.from('viewer:' + password).toString('base64');
    const pathname = decodeURIComponent(new URL(req.url, 'http://127.0.0.1').pathname);
    seen.push({ method: req.method, pathname, range: req.headers.range || '', auth: req.headers.authorization || '' });
    if (req.headers.authorization !== expect) {
      res.writeHead(401);
      return res.end('denied');
    }
    const files = {
      '/dav/My Clip.mp4': davVideo,
      '/dav/My Clip.srt': Buffer.from('1\n00:00:02,000 --> 00:00:03,000\nFrom the share\n'),
      '/dav/other.srt': Buffer.from('1\n00:00:08,000 --> 00:00:09,000\nUnrelated cue\n'),
      '/dav/norange.mp4': noRange,
    };
    if (req.method === 'PROPFIND' && (pathname === '/dav' || pathname === '/dav/')) {
      let xml = '<?xml version="1.0"?><d:multistatus xmlns:d="DAV:">' +
        '<d:response><d:href>http://127.0.0.1:' + port + '/dav/</d:href><d:propstat><d:prop>' +
        '<d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>';
      for (const [p, buf] of Object.entries(files)) {
        const name = p.slice('/dav/'.length);
        xml += '<d:response><d:href>http://127.0.0.1:' + port + '/dav/' + encodeURIComponent(name) + '</d:href><d:propstat><d:prop>' +
          '<d:getcontentlength>' + buf.length + '</d:getcontentlength><d:resourcetype/></d:prop></d:propstat></d:response>';
      }
      xml += '</d:multistatus>';
      res.writeHead(207, { 'Content-Type': 'application/xml' });
      return res.end(xml);
    }
    const buf = files[pathname];
    if (!buf) {
      res.writeHead(404);
      return res.end();
    }
    const extra = {
      'X-Upstream-Secret': password,
      'X-Upstream-Url': 'http://127.0.0.1:' + port + pathname,
    };
    if (req.method === 'HEAD') {
      res.writeHead(200, Object.assign({ 'Content-Length': buf.length, 'Content-Type': 'application/octet-stream' }, extra));
      return res.end();
    }
    if (req.method === 'GET') {
      const honor = pathname !== '/dav/norange.mp4';
      const m = honor && /^bytes=(\d+)-(\d+)$/.exec(req.headers.range || '');
      if (m) {
        const start = Number(m[1]);
        const end = Number(m[2]);
        const slice = buf.subarray(start, end + 1);
        res.writeHead(206, Object.assign({
          'Content-Type': 'application/octet-stream',
          'Content-Length': slice.length,
          'Content-Range': 'bytes ' + start + '-' + end + '/' + buf.length,
        }, extra));
        return res.end(slice);
      }
      res.writeHead(200, Object.assign({
        'Content-Type': 'application/octet-stream',
        'Content-Length': buf.length,
      }, extra));
      return res.end(buf);
    }
    res.writeHead(405);
    res.end();
  });
  try {
    const url = 'http://127.0.0.1:' + dav.address().port + '/dav';
    await withShare({ url, user: 'viewer', password }, async () => {
      const listed = await (await fetch(base + '/api/files?sort=name')).json();
      const dumped = JSON.stringify(listed);
      assert.ok(!dumped.includes(password));
      assert.ok(!dumped.includes(url));
      const clip = listed.items.find((i) => i.name === 'My Clip.mp4');
      const part = await getRaw(base + '/api/media/' + clip.id, { Range: 'bytes=10-25' });
      assert.strictEqual(part.status, 206);
      assert.strictEqual(part.headers.get('content-range'), 'bytes 10-25/' + davVideo.length);
      assert.ok(part.buf.equals(davVideo.subarray(10, 26)));
      assert.strictEqual(part.headers.get('content-type'), 'video/mp4');
      assert.ok(!part.headerText.toLowerCase().includes('x-upstream'));
      assert.ok(!part.headerText.includes(password));
      assert.ok(!part.headerText.includes(url));
      assert.ok(!part.buf.includes(Buffer.from(password)));
      const upstream = seen.filter((s) => s.pathname === '/dav/My Clip.mp4' && s.method === 'GET');
      assert.ok(upstream.some((s) => s.range === 'bytes=10-25' && s.auth.startsWith('Basic ')));

      const vtt = await (await fetch(base + '/api/media/' + clip.id + '/sub')).text();
      assert.ok(vtt.startsWith('WEBVTT'));
      assert.ok(vtt.includes('00:00:02.000 --> 00:00:03.000'));
      assert.ok(vtt.includes('From the share'));
      assert.ok(!vtt.includes('Unrelated cue'));
      assert.ok(!vtt.includes(password));
      assert.ok(!vtt.includes(url));

      const plain = listed.items.find((i) => i.name === 'norange.mp4');
      const sliced = await getRaw(base + '/api/media/' + plain.id, { Range: 'bytes=4-7' });
      assert.strictEqual(sliced.status, 206);
      assert.strictEqual(sliced.headers.get('content-range'), 'bytes 4-7/' + noRange.length);
      assert.ok(sliced.buf.equals(noRange.subarray(4, 8)));
      assert.ok(seen.some((s) => s.pathname === '/dav/norange.mp4' && s.method === 'GET' && s.range === 'bytes=4-7'));
    });
  } finally {
    await close(dav);
  }

  await withShare({ url: 'http://8.8.8.8/share', user: 'viewer', password: 'public-secret' }, async () => {
    const res = await getRaw(base + '/api/media/' + sealMediaId('movie.mp4'));
    assert.strictEqual(res.status, 400);
    assert.strictEqual(JSON.parse(res.buf.toString()).error, 'address is not on a private network');
    assert.ok(!res.buf.toString().includes('public-secret'));
    assert.ok(!res.buf.toString().includes('8.8.8.8'));
    const cmd = await post({ cmd: 'load', source: 'files', id: sealMediaId('movie.mp4') });
    const text = await cmd.text();
    assert.strictEqual(cmd.status, 400);
    assert.ok(!text.includes('public-secret'));
    assert.ok(!text.includes('8.8.8.8'));
  });

  const app = await fsp.readFile(path.join(__dirname, '../public/app.js'), 'utf8');
  assert.ok(app.includes("source: 'files'"));
  assert.ok(app.includes('This phone will not play the file.'));
  assert.ok(app.includes("if (mode === 'files' || !it.url) return;"));
}

module.exports = { runMediaTests };
