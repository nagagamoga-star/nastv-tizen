'use strict';
// Filename parsing, Movies/Shows grouping, resume thresholds, and startAt.
const assert = require('assert');
const fs = require('fs');
const fsp = fs.promises;
const os = require('os');
const path = require('path');
const { parseName, mergeMeta, groupLibrary, isJunk } = require('../parse.js');
const progress = require('../progress.js');

function meta(name, dir, sidecar, folderShow) {
  return mergeMeta(parseName(name, dir || ''), sidecar || null, folderShow || '');
}

async function runLibraryTests() {
  const matrix = parseName('The.Matrix.1999.1080p.BluRay.x264.mkv');
  assert.strictEqual(matrix.junk, false);
  assert.strictEqual(matrix.title, 'The Matrix');
  assert.strictEqual(matrix.year, 1999);
  assert.strictEqual(matrix.show, '');

  const inception = parseName('Inception (2010).mkv');
  assert.strictEqual(inception.title, 'Inception');
  assert.strictEqual(inception.year, 2010);

  const dune = parseName('Dune.Part.Two.2024.WEB-DL.x265.mkv');
  assert.strictEqual(dune.title, 'Dune Part Two');
  assert.strictEqual(dune.year, 2024);

  const se = parseName('Show.Name.S01E02.1080p.WEB-DL.mkv');
  assert.strictEqual(se.show, 'Show Name');
  assert.strictEqual(se.season, 1);
  assert.strictEqual(se.episode, 2);

  const byX = parseName('Show Name 1x02.mkv');
  assert.strictEqual(byX.show, 'Show Name');
  assert.strictEqual(byX.season, 1);
  assert.strictEqual(byX.episode, 2);

  const words = parseName('Show Name - Season 1 Episode 2.mkv');
  assert.strictEqual(words.show, 'Show Name');
  assert.strictEqual(words.season, 1);
  assert.strictEqual(words.episode, 2);

  const nested = parseName('Episode 2.mkv', 'Show Name/Season 1');
  assert.strictEqual(nested.show, 'Show Name');
  assert.strictEqual(nested.season, 1);
  assert.strictEqual(nested.episode, 2);

  const specialCode = parseName('Show.Name.S00E01.mkv');
  assert.strictEqual(specialCode.season, 0);
  assert.strictEqual(specialCode.episode, 1);
  assert.strictEqual(specialCode.show, 'Show Name');

  const specials = parseName('Christmas Special.mkv', 'Show Name/Specials');
  assert.strictEqual(specials.season, 0);
  assert.strictEqual(specials.show, 'Show Name');
  assert.strictEqual(specials.title, 'Christmas Special');

  assert.strictEqual(parseName('clip.sample.mkv').junk, true);
  assert.strictEqual(parseName('sample.mkv').junk, true);
  assert.strictEqual(isJunk('$RECYCLE.BIN/movie.mkv'), true);
  assert.strictEqual(isJunk('@eaDir/thumb.mp4'), true);
  assert.strictEqual(isJunk('.Trash/gone.mkv'), true);
  assert.strictEqual(isJunk('System Volume Information/x.mkv'), true);
  assert.strictEqual(parseName('The.Sampler.2020.mkv').junk, false);

  const sided = meta('Show.Name.S01E02.1080p.WEB-DL.mkv', '', {
    title: 'The Pilot', season: 9, episode: 4, show: 'Sidecar Show',
  });
  assert.strictEqual(sided.title, 'The Pilot');
  assert.strictEqual(sided.season, 9);
  assert.strictEqual(sided.episode, 4);
  assert.strictEqual(sided.show, 'Sidecar Show');

  const folderWins = meta('Show.Name.S01E02.mkv', 'Folder Name/Season 1', null, 'Example Show');
  assert.strictEqual(folderWins.show, 'Example Show');
  assert.strictEqual(folderWins.season, 1);
  assert.strictEqual(folderWins.episode, 2);

  const grouped = groupLibrary([
    { name: 'The.Matrix.1999.1080p.BluRay.x264.mkv', path: 'Movies/The.Matrix.1999.1080p.BluRay.x264.mkv', id: 'm1', meta: meta('The.Matrix.1999.1080p.BluRay.x264.mkv') },
    { name: 'Inception (2010).mkv', path: 'Movies/Inception (2010).mkv', id: 'm2', meta: meta('Inception (2010).mkv') },
    { name: 'Show.Name.S01E02.mkv', path: 'Shows/Show Name/Show.Name.S01E02.mkv', id: 'e2', meta: meta('Show.Name.S01E02.mkv') },
    { name: 'Show Name 1x03.mkv', path: 'Shows/Show Name/Show Name 1x03.mkv', id: 'e3', meta: meta('Show Name 1x03.mkv') },
    { name: 'Episode 1.mkv', path: 'Shows/Show Name/Season 2/Episode 1.mkv', id: 'e4', meta: meta('Episode 1.mkv', 'Shows/Show Name/Season 2') },
    { name: 'Show.Name.S00E01.mkv', path: 'Shows/Show Name/Specials/Show.Name.S00E01.mkv', id: 'sp', meta: meta('Show.Name.S00E01.mkv', 'Shows/Show Name/Specials') },
    { name: 'clip.sample.mkv', path: 'clip.sample.mkv', id: 'no', meta: meta('clip.sample.mkv') },
    { name: 'hidden.mkv', path: '$RECYCLE.BIN/hidden.mkv', id: 'bin', meta: parseName('hidden.mkv', '$RECYCLE.BIN') },
  ]);
  assert.deepStrictEqual(grouped.movies.map((m) => m.title + (m.year ? ' ' + m.year : '')), ['Inception 2010', 'The Matrix 1999']);
  assert.strictEqual(grouped.shows.length, 1);
  assert.strictEqual(grouped.shows[0].title, 'Show Name');
  assert.deepStrictEqual(grouped.shows[0].seasons.map((s) => s.label), ['Specials', 'Season 1', 'Season 2']);
  const season1 = grouped.shows[0].seasons[1];
  assert.deepStrictEqual(season1.episodes.map((e) => e.episode), [2, 3]);
  assert.strictEqual(grouped.shows[0].seasons[0].episodes[0].episode, 1);
  assert.ok(!JSON.stringify(grouped).includes('sample'));
  assert.ok(!JSON.stringify(grouped).includes('RECYCLE'));

  const early = progress.note({ title: 'Clip', source: 'files', ref: 'Clip.mkv' }, 20, 1000, 1);
  assert.strictEqual(early.watched, false);
  assert.strictEqual(progress.inProgress(early), false);
  const mid = progress.note(early, 31, 1000, 2);
  assert.strictEqual(mid.watched, false);
  assert.strictEqual(progress.inProgress(mid), true);
  assert.strictEqual(progress.stoppedAt(90), 'Stopped at 1:30');
  assert.strictEqual(progress.stoppedAt(3661), 'Stopped at 1:01:01');
  const done = progress.note(mid, 900, 1000, 3);
  assert.strictEqual(done.watched, true);
  assert.strictEqual(progress.inProgress(done), false);
  const edge = progress.note(mid, 90, 100, 4);
  assert.strictEqual(edge.watched, true);
  const unmarked = progress.mark(done, false, 5);
  assert.strictEqual(unmarked.watched, false);
  const again = progress.mark(unmarked, true, 6);
  assert.strictEqual(again.watched, true);

  const older = progress.note({ title: 'Older', source: 'dlna', ref: 'id-1', url: 'http://192.168.1.10/a.mp4' }, 40, 200, 10);
  const newer = progress.note({ title: 'Newer', source: 'files', ref: 'Movies/A.mkv' }, 50, 200, 20);
  const ordered = progress.continueWatching([older, edge, newer, early]);
  assert.deepStrictEqual(ordered.map((e) => e.title), ['Newer', 'Older']);
  assert.strictEqual(ordered[0].url, '');
  assert.strictEqual(older.url, 'http://192.168.1.10/a.mp4');
  assert.strictEqual(progress.keyFor('files', 'Movies/A.mkv'), progress.keyFor('files', 'Movies/A.mkv'));
  assert.notStrictEqual(progress.keyFor('files', 'Movies/A.mkv'), progress.keyFor('files', 'Movies/B.mkv'));
  assert.ok(progress.keyFor('dlna', 'id-1').startsWith('dlna:'));

  const load = progress.filesLoad({ id: 'tok', target: 'tv', startAt: 125 });
  assert.deepStrictEqual(load, { cmd: 'load', source: 'files', id: 'tok', target: 'tv', startAt: 125, start: 125 });
  assert.strictEqual(progress.filesLoad({ id: 'tok', target: 'dlna', startAt: 0 }).startAt, 0);
  assert.throws(() => progress.filesLoad({ id: 'tok', target: 'tv', startAt: 4, url: 'http://192.168.1.10/x.mp4' }), /invalid playback request/);
  assert.throws(() => progress.filesLoad({ id: 'http://192.168.1.10/x.mp4', target: 'dlna', startAt: 4 }), /invalid playback request/);
  assert.throws(() => progress.filesLoad({ id: 'tok', target: 'phone', startAt: 4 }), /files cannot play on this phone/);
  assert.ok(!JSON.stringify(progress.filesLoad({ id: 'tok', target: 'tv', startAt: 4 })).includes('http://'));
}

async function runLibraryHttp(base) {
  const root = await fsp.mkdtemp(path.join(os.tmpdir(), 'nastv-library-'));
  const settings = path.join(os.tmpdir(), 'nastv-library-settings-' + process.pid + '.json');
  await fsp.writeFile(settings, '{}\n');
  await fsp.mkdir(path.join(root, 'Movies'), { recursive: true });
  await fsp.mkdir(path.join(root, 'Shows', 'Show Name', 'Season 1'), { recursive: true });
  await fsp.mkdir(path.join(root, 'Shows', 'Show Name', 'Specials'), { recursive: true });
  await fsp.mkdir(path.join(root, '$RECYCLE.BIN'), { recursive: true });
  await fsp.mkdir(path.join(root, '@eaDir'), { recursive: true });
  await fsp.writeFile(path.join(root, 'Movies', 'The.Matrix.1999.1080p.BluRay.x264.mkv'), 'matrix');
  await fsp.writeFile(path.join(root, 'Movies', 'Inception (2010).mkv'), 'dream');
  await fsp.writeFile(path.join(root, 'Shows', 'Show Name', 'tvshow.nfo'), '<tvshow><title>Example Show</title></tvshow>');
  await fsp.writeFile(path.join(root, 'Shows', 'Show Name', 'Season 1', 'Show.Name.S01E02.1080p.WEB-DL.mkv'), 'ep');
  await fsp.writeFile(path.join(root, 'Shows', 'Show Name', 'Season 1', 'Show.Name.S01E02.1080p.WEB-DL.nfo'),
    '<episodedetails><title>The Pilot</title><season>9</season><episode>4</episode></episodedetails>');
  await fsp.writeFile(path.join(root, 'Shows', 'Show Name', 'Specials', 'Show.Name.S00E01.mkv'), 'sp');
  await fsp.writeFile(path.join(root, 'clip.sample.mkv'), 'sample');
  await fsp.writeFile(path.join(root, '$RECYCLE.BIN', 'hidden.mkv'), 'bin');
  await fsp.writeFile(path.join(root, '@eaDir', 'thumb.mp4'), 'thumb');
  const keys = ['NASTV_SHARE_SETTINGS', 'NASTV_SHARE_PATH', 'NASTV_SHARE_URL', 'NASTV_SHARE_USER', 'NASTV_SHARE_PASSWORD'];
  const prev = {};
  for (const k of keys) prev[k] = process.env[k];
  process.env.NASTV_SHARE_SETTINGS = settings;
  process.env.NASTV_SHARE_PATH = root;
  process.env.NASTV_SHARE_URL = '';
  process.env.NASTV_SHARE_USER = '';
  process.env.NASTV_SHARE_PASSWORD = '';
  const events = [];
  const waiters = [];
  const ctl = new AbortController();
  const reader = fetch(base + '/api/events?role=player', { signal: ctl.signal }).then(async (r) => {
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
  async function wait(pred) {
    const end = Date.now() + 3000;
    for (;;) {
      const found = events.find(pred);
      if (found) return found;
      if (Date.now() > end) throw new Error('timeout waiting for event');
      await new Promise((r) => { waiters.push(r); setTimeout(r, 50); });
    }
  }
  try {
    await wait((e) => e.event === 'status');
    const listed = await (await fetch(base + '/api/files?path=Movies&sort=name&desc=0')).json();
    const matrix = listed.items.find((i) => i.name.indexOf('Matrix') >= 0);
    assert.strictEqual(matrix.info.title, 'The Matrix');
    assert.strictEqual(matrix.info.year, 1999);
    const lib = await (await fetch(base + '/api/library?refresh=1')).json();
    const dumped = JSON.stringify(lib);
    assert.ok(!dumped.includes(root));
    assert.ok(!dumped.includes('sample'));
    assert.ok(!dumped.includes('RECYCLE'));
    assert.ok(!dumped.includes('@eaDir'));
    assert.deepStrictEqual(lib.movies.map((m) => m.title).sort(), ['Inception', 'The Matrix']);
    assert.strictEqual(lib.shows.length, 1);
    assert.strictEqual(lib.shows[0].title, 'Example Show');
    const seasons = lib.shows[0].seasons;
    const specials = seasons.find((s) => s.season === 0);
    const overridden = seasons.find((s) => s.season === 9);
    assert.ok(specials && specials.episodes.length === 1);
    assert.ok(overridden);
    assert.strictEqual(overridden.episodes[0].title, 'The Pilot');
    assert.strictEqual(overridden.episodes[0].episode, 4);
    const cached = await (await fetch(base + '/api/library')).json();
    assert.strictEqual(cached.shows[0].title, 'Example Show');

    const id = overridden.episodes[0].id;
    const rejected = await fetch(base + '/api/cmd', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ cmd: 'load', source: 'files', id: id, target: 'tv', startAt: 125, url: 'http://192.168.1.10/nope.mp4' }),
    });
    assert.strictEqual(rejected.status, 400);
    const rejectedText = await rejected.text();
    assert.ok(!rejectedText.includes(root));
    assert.ok(!rejectedText.includes('192.168.1.10'));

    const sent = await fetch(base + '/api/cmd', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ cmd: 'load', source: 'files', id: id, target: 'tv', startAt: 125 }),
    });
    assert.strictEqual(sent.status, 200);
    const got = await wait((e) => e.event === 'cmd' && e.data && e.data.startAt === 125);
    assert.strictEqual(got.data.cmd, 'load');
    assert.strictEqual(got.data.start, 125);
    assert.strictEqual(got.data.startAt, 125);
    assert.strictEqual(got.data.url, '/api/media/' + id);
    const cmdDump = JSON.stringify(got.data);
    assert.ok(!cmdDump.includes(root));
    assert.ok(!cmdDump.includes('http://'));
    assert.ok(!cmdDump.includes('Show Name'));
  } finally {
    ctl.abort();
    for (const k of keys) {
      if (prev[k] == null) delete process.env[k];
      else process.env[k] = prev[k];
    }
    await fsp.rm(root, { recursive: true, force: true });
    await fsp.rm(settings, { force: true });
  }
}

module.exports = { runLibraryTests, runLibraryHttp };
