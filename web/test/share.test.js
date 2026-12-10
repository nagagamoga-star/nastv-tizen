'use strict';
// File-share tests. No real NAS: a temporary folder and a mock WebDAV server.
process.env.NASTV_ALLOW_LOOPBACK = '1';
const assert = require('assert');
const fs = require('fs');
const fsp = fs.promises;
const http = require('http');
const os = require('os');
const path = require('path');
const {
  createShare, loadShareConfig, naturalCompare, subsFor, parseSidecar, resolveRel,
} = require('../share.js');

const GIF = Buffer.from('R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7', 'base64');

function bannedWords() {
  return [
    'Link' + 'Station',
    'Buff' + 'alo',
    'LS' + '210',
    '192.168.0.' + '111',
    '192.168.0.' + '50',
  ];
}

async function walk(dir, out) {
  const entries = await fsp.readdir(dir, { withFileTypes: true });
  for (const ent of entries) {
    if (ent.name === '.git' || ent.name === 'node_modules' || ent.name === 'share.settings.json') continue;
    const full = path.join(dir, ent.name);
    if (ent.isDirectory()) await walk(full, out);
    else if (ent.isFile()) out.push(full);
  }
}

async function assertNoPersonalHardware(repoRoot) {
  const skipExt = new Set(['.png', '.jpg', '.jpeg', '.gif', '.webp', '.ico', '.woff', '.woff2']);
  const files = [];
  await walk(repoRoot, files);
  const words = bannedWords();
  for (const file of files) {
    if (skipExt.has(path.extname(file).toLowerCase())) continue;
    const text = await fsp.readFile(file, 'utf8').catch(() => null);
    if (text == null) continue;
    const lower = text.toLowerCase();
    for (const word of words) {
      if (lower.includes(word.toLowerCase())) {
        throw new Error('personal hardware detail still in ' + path.relative(repoRoot, file));
      }
    }
    const ips = text.match(/192\.168\.\d{1,3}\.\d{1,3}/g) || [];
    for (const ip of ips) {
      if (ip !== '192.168.1.10') throw new Error('unexpected LAN address in ' + path.relative(repoRoot, file));
    }
  }
  const ignore = await fsp.readFile(path.join(repoRoot, '.gitignore'), 'utf8');
  assert.ok(ignore.includes('web/share.settings.json'));
}

async function makeFixture() {
  const root = await fsp.mkdtemp(path.join(os.tmpdir(), 'nastv-share-'));
  const season2 = path.join(root, 'Season 2');
  const season10 = path.join(root, 'Season 10');
  await fsp.mkdir(season2);
  await fsp.mkdir(season10);
  async function write(rel, body, sec) {
    const abs = path.join(root, rel);
    await fsp.mkdir(path.dirname(abs), { recursive: true });
    await fsp.writeFile(abs, body);
    if (sec != null) await fsp.utimes(abs, sec, sec);
  }
  await write('Episode 2.mkv', 'small', 10);
  await write('Episode 10.mkv', 'x'.repeat(100), 20);
  await write('Episode 2.en.srt', '1\n00:00:01,000 --> 00:00:02,000\nHi\n', 11);
  await write('Other.srt', 'nope', 11);
  await write('Episode 2.nfo', '<episodedetails><title><![CDATA[The Pilot]]></title><season>1</season><episode>2</episode><plot>Hello there</plot></episodedetails>');
  await write('Episode 2.jpg', GIF, 12);
  await write('poster.jpg', GIF, 12);
  await write('tvshow.nfo', '<tvshow><title>Example Show</title></tvshow>');
  await write('notes.txt', 'hello', 3);
  await write(path.join('Season 2', 'inside.txt'), 'in', 8);
  await write('Empty/.keep', '', 1);
  await fsp.rm(path.join(root, 'Empty', '.keep'));
  await fsp.symlink('/etc/hostname', path.join(root, 'leak.gif'));
  await fsp.utimes(season2, 5, 5);
  await fsp.utimes(season10, 50, 50);
  return root;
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

async function runShareTests() {
  assert.ok(naturalCompare('Episode 2', 'Episode 10') < 0);
  assert.ok(naturalCompare('S01E02', 'S01E10') < 0);
  assert.ok(naturalCompare('S01E10', 'S01E02') > 0);
  assert.deepStrictEqual(
    subsFor('Show.mkv', ['Show.srt', 'Show.en.srt', 'Other.srt', 'Show.nfo']),
    ['Show.srt', 'Show.en.srt'],
  );
  assert.deepStrictEqual(parseSidecar('a.json', '{"title":"Hi","season":1,"episode":3,"year":1999}'),
    { title: 'Hi', season: 1, episode: 3, year: 1999 });
  assert.throws(() => resolveRel('../x'), /outside/);
  assert.throws(() => resolveRel('a/../../b'), /outside/);

  const pkg = require('../package.json');
  assert.ok(!pkg.dependencies && !pkg.optionalDependencies);
  await assertNoPersonalHardware(path.join(__dirname, '..', '..'));

  const root = await makeFixture();
  const secret = 'folder-secret-value';
  try {
    const share = createShare({ path: root, url: 'http://8.8.8.8/unused', user: 'someone', password: secret });
    const named = await share.list('', 'name', false);
    assert.strictEqual(named.configured, true);
    assert.strictEqual(named.path, '');
    assert.strictEqual(named.info.title, 'Example Show');
    assert.strictEqual(named.poster, 'poster.jpg');
    const names = named.items.map((i) => i.name);
    assert.ok(!names.includes('leak.gif'));
    assert.deepStrictEqual(names.filter((n) => n.startsWith('Season')), ['Season 2', 'Season 10']);
    const ep2 = named.items.find((i) => i.name === 'Episode 2.mkv');
    const ep10 = named.items.find((i) => i.name === 'Episode 10.mkv');
    assert.ok(names.indexOf('Episode 2.mkv') < names.indexOf('Episode 10.mkv'));
    assert.deepStrictEqual(ep2.subs, ['Episode 2.en.srt']);
    assert.strictEqual(ep10.subs, undefined);
    assert.strictEqual(ep2.poster, 'Episode 2.jpg');
    assert.strictEqual(ep10.poster, 'poster.jpg');
    assert.deepStrictEqual(ep2.info, { title: 'The Pilot', plot: 'Hello there', season: 1, episode: 2 });
    const dumped = JSON.stringify(named);
    assert.ok(!dumped.includes(root));
    assert.ok(!dumped.includes(secret));
    assert.ok(!dumped.includes('8.8.8.8'));

    const bySize = await share.list('', 'size', true);
    const sizeNames = bySize.items.map((i) => i.name);
    assert.ok(sizeNames.indexOf('Season 2') < sizeNames.indexOf('Episode 10.mkv'));
    assert.ok(sizeNames.indexOf('Episode 10.mkv') < sizeNames.indexOf('Episode 2.mkv'));

    const byDate = await share.list('', 'date', true);
    const dateNames = byDate.items.map((i) => i.name);
    assert.ok(dateNames.indexOf('Season 10') < dateNames.indexOf('Season 2'));
    assert.ok(dateNames.indexOf('Episode 10.mkv') < dateNames.indexOf('Episode 2.mkv'));

    const inside = await share.list('Season 2', 'name', false);
    assert.deepStrictEqual(inside.items.map((i) => i.name), ['inside.txt']);
    const empty = await share.list('Empty', 'name', false);
    assert.deepStrictEqual(empty.items, []);
    await assert.rejects(() => share.list('..'), /outside/);
    await assert.rejects(() => share.list('Season 2/../../etc'), /outside/);
    await assert.rejects(() => share.list('notes.txt'), /Not a folder/);

    const img = await share.readImage('poster.jpg');
    assert.strictEqual(img.mime, 'image/jpeg');
    assert.ok(img.data.equals(GIF));
    await assert.rejects(() => share.readImage('../poster.jpg'), /outside/);
    await assert.rejects(() => share.readImage('notes.txt'), /Not an image/);
    await assert.rejects(() => share.readImage('leak.gif'), /Could not read the file/);

    const blank = createShare({});
    assert.strictEqual((await blank.list('')).configured, false);
  } finally {
    await fsp.rm(root, { recursive: true, force: true });
  }

  const dav = await listen((req, res) => {
    const expect = 'Basic ' + Buffer.from('viewer:dav-secret').toString('base64');
    if (req.headers.authorization !== expect) {
      res.writeHead(401);
      return res.end('denied');
    }
    const port = dav.address().port;
    const pathname = decodeURIComponent(new URL(req.url, 'http://127.0.0.1').pathname);
    if (req.method === 'PROPFIND' && (pathname === '/dav' || pathname === '/dav/')) {
      const xml = '<?xml version="1.0"?><d:multistatus xmlns:d="DAV:">' +
        '<d:response><d:href>http://127.0.0.1:' + port + '/dav/</d:href><d:propstat><d:prop>' +
        '<d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>' +
        '<d:response><d:href>http://127.0.0.1:' + port + '/dav/Episode%202.mkv</d:href><d:propstat><d:prop>' +
        '<d:getcontentlength>12</d:getcontentlength><d:getlastmodified>Thu, 01 Jan 1970 00:00:10 GMT</d:getlastmodified>' +
        '<d:resourcetype/></d:prop></d:propstat></d:response>' +
        '<d:response><d:href>Episode%2010.mkv</d:href><d:propstat><d:prop>' +
        '<d:getcontentlength>40</d:getcontentlength><d:resourcetype/></d:prop></d:propstat></d:response>' +
        '<d:response><d:href>http://127.0.0.1:' + port + '/dav/A%20%26%20B.mkv</d:href><d:propstat><d:prop>' +
        '<d:getcontentlength>3</d:getcontentlength><d:resourcetype/></d:prop></d:propstat></d:response>' +
        '<d:response><d:href>http://127.0.0.1:' + port + '/dav/Episode%202.nfo</d:href><d:propstat><d:prop>' +
        '<d:getcontentlength>80</d:getcontentlength><d:resourcetype/></d:prop></d:propstat></d:response>' +
        '<d:response><d:href>http://127.0.0.1:' + port + '/dav/Season%202/</d:href><d:propstat><d:prop>' +
        '<d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>' +
        '<d:response><d:href>http://127.0.0.1:' + port + '/dav/Season%202/skip.txt</d:href><d:propstat><d:prop>' +
        '<d:resourcetype/></d:prop></d:propstat></d:response>' +
        '</d:multistatus>';
      res.writeHead(207, { 'Content-Type': 'application/xml' });
      return res.end(xml);
    }
    if (req.method === 'GET' && pathname === '/dav/Episode 2.nfo') {
      res.writeHead(200, { 'Content-Type': 'application/xml' });
      return res.end('<episodedetails><title>Pilot</title><season>1</season><episode>2</episode></episodedetails>');
    }
    res.writeHead(404);
    res.end();
  });
  try {
    const url = 'http://127.0.0.1:' + dav.address().port + '/dav';
    const logs = [];
    const orig = {};
    for (const key of ['log', 'info', 'warn', 'error', 'debug']) {
      orig[key] = console[key];
      console[key] = (...args) => { logs.push(args.map(String).join(' ')); };
    }
    try {
      const missing = createShare({ url, user: '', password: '' });
      await assert.rejects(() => missing.list(''), (e) => e.message === 'Could not read the share');
      const share = createShare({ url, user: 'viewer', password: 'dav-secret' });
      const listed = await share.list('', 'name', false);
      const names = listed.items.map((i) => i.type + ':' + i.name);
      assert.deepStrictEqual(names, [
        'dir:Season 2',
        'file:A & B.mkv',
        'file:Episode 2.mkv',
        'file:Episode 2.nfo',
        'file:Episode 10.mkv',
      ]);
      const ep2 = listed.items.find((i) => i.name === 'Episode 2.mkv');
      assert.deepStrictEqual(ep2.info, { title: 'Pilot', season: 1, episode: 2 });
      const dumped = JSON.stringify(listed) + logs.join('\n');
      assert.ok(!dumped.includes('dav-secret'));
      assert.ok(!dumped.includes(url));
    } finally {
      for (const key of Object.keys(orig)) console[key] = orig[key];
    }
  } finally {
    await close(dav);
  }

  const redir = await listen((req, res) => {
    res.writeHead(302, { Location: 'http://8.8.8.8/secret-path' });
    res.end();
  });
  try {
    const share = createShare({ url: 'http://127.0.0.1:' + redir.address().port + '/dav' });
    await assert.rejects(() => share.list(''), (e) => e.message === 'Could not read the share' && !/8\.8\.8\.8|secret-path/.test(e.message));
  } finally {
    await close(redir);
  }

  const badFile = path.join(os.tmpdir(), 'nastv-bad-settings-' + process.pid + '.json');
  await fsp.writeFile(badFile, '{ "password": "super-secret-pw", ');
  const prevSettings = process.env.NASTV_SHARE_SETTINGS;
  process.env.NASTV_SHARE_SETTINGS = badFile;
  try {
    const cfg = loadShareConfig();
    assert.strictEqual(cfg.invalid, true);
    assert.strictEqual(cfg.password, '');
    const listed = await createShare(cfg).list('');
    assert.strictEqual(listed.configured, false);
    assert.strictEqual(listed.error, 'Share settings could not be read');
    assert.ok(!JSON.stringify(listed).includes('super-secret-pw'));
  } finally {
    if (prevSettings == null) delete process.env.NASTV_SHARE_SETTINGS;
    else process.env.NASTV_SHARE_SETTINGS = prevSettings;
    await fsp.rm(badFile, { force: true });
  }
}

async function runShareHttp(base) {
  const unconfigured = await (await fetch(base + '/api/files')).json();
  assert.strictEqual(unconfigured.configured, false);
  assert.strictEqual((await fetch(base + '/api/files', { method: 'POST' })).status, 405);
  assert.strictEqual((await fetch(base + '/api/files', { method: 'DELETE' })).status, 405);
  assert.strictEqual((await fetch(base + '/api/files/raw?path=poster.jpg', { method: 'PUT' })).status, 405);

  const root = await makeFixture();
  const settings = path.join(os.tmpdir(), 'nastv-http-settings-' + process.pid + '.json');
  await fsp.writeFile(settings, '{}\n');
  const prev = {
    settings: process.env.NASTV_SHARE_SETTINGS,
    path: process.env.NASTV_SHARE_PATH,
    url: process.env.NASTV_SHARE_URL,
    user: process.env.NASTV_SHARE_USER,
    password: process.env.NASTV_SHARE_PASSWORD,
  };
  process.env.NASTV_SHARE_SETTINGS = settings;
  process.env.NASTV_SHARE_PATH = root;
  process.env.NASTV_SHARE_URL = 'http://8.8.8.8/should-not-be-used';
  process.env.NASTV_SHARE_USER = 'viewer';
  process.env.NASTV_SHARE_PASSWORD = 'http-secret-value';
  const logs = [];
  const orig = {};
  for (const key of ['log', 'info', 'warn', 'error', 'debug']) {
    orig[key] = console[key];
    console[key] = (...args) => { logs.push(args.map(String).join(' ')); };
  }
  try {
    const res = await fetch(base + '/api/files?sort=name&desc=0');
    const text = await res.text();
    const body = JSON.parse(text);
    assert.strictEqual(res.status, 200);
    assert.strictEqual(body.configured, true);
    assert.ok(body.items.some((i) => i.name === 'Episode 2.mkv' && i.subs[0] === 'Episode 2.en.srt'));
    const raw = await fetch(base + '/api/files/raw?path=' + encodeURIComponent('poster.jpg'));
    assert.strictEqual(raw.headers.get('content-type'), 'image/jpeg');
    assert.ok(Buffer.from(await raw.arrayBuffer()).equals(GIF));
    const escaped = await fetch(base + '/api/files/raw?path=' + encodeURIComponent('../../server.js'));
    const escapedText = await escaped.text();
    assert.strictEqual(escaped.status, 400);
    assert.strictEqual(JSON.parse(escapedText).error, 'path is outside the share');
    const page = await (await fetch(base + '/')).text();
    assert.ok(page.includes('id="btnFiles"'));
    const blob = text + escapedText + page + logs.join('\n');
    assert.ok(!blob.includes(root));
    assert.ok(!blob.includes('http-secret-value'));
    assert.ok(!blob.includes('8.8.8.8'));
    for (const word of bannedWords()) assert.ok(!page.toLowerCase().includes(word.toLowerCase()));
  } finally {
    for (const key of Object.keys(orig)) console[key] = orig[key];
    for (const [env, key] of [
      ['NASTV_SHARE_SETTINGS', 'settings'],
      ['NASTV_SHARE_PATH', 'path'],
      ['NASTV_SHARE_URL', 'url'],
      ['NASTV_SHARE_USER', 'user'],
      ['NASTV_SHARE_PASSWORD', 'password'],
    ]) {
      if (prev[key] == null) delete process.env[env];
      else process.env[env] = prev[key];
    }
    await fsp.rm(root, { recursive: true, force: true });
    await fsp.rm(settings, { force: true });
  }
}

module.exports = { runShareTests, runShareHttp };
