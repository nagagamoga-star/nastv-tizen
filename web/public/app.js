'use strict';
(function () {
  var $ = function (id) { return document.getElementById(id); };
  var cfg = { server: null };
  try { cfg = Object.assign(cfg, JSON.parse(localStorage.getItem('nastv.web') || '{}')); } catch (e) { /* ignore */ }

  var output = { id: 'tv', kind: 'tv', name: 'TV browser' };
  if (cfg.output && cfg.output.kind) output = cfg.output;
  else if (cfg.target === 'local') output = { id: 'phone', kind: 'phone', name: 'This phone' };

  var history = [];
  try {
    var savedHist = JSON.parse(localStorage.getItem('nastv.outputs') || '[]');
    if (Array.isArray(savedHist)) history = savedHist;
  } catch (e) { /* ignore */ }

  function saveCfg() {
    cfg.output = {
      id: output.id, kind: output.kind, name: output.name,
      av: output.av || '', rc: output.rc || '', avType: output.avType || '', rcType: output.rcType || '',
    };
    try { localStorage.setItem('nastv.web', JSON.stringify(cfg)); } catch (e) { /* ignore */ }
  }
  function saveHistory() {
    try { localStorage.setItem('nastv.outputs', JSON.stringify(history)); } catch (e) { /* ignore */ }
  }

  var stack = [];
  var mode = 'dlna';
  var fileSort = { key: 'name', desc: false };
  var tvOnline = false;
  var nowUrl = '';
  var selectedFile = null;
  var lastDlna = null;
  var phonePlaying = false;
  var renderers = [];
  var refreshing = false;
  var seeking = false;
  var volumeHoldUntil = 0;
  var transportHoldUntil = 0;
  var outputRevSeen = -1;
  var sheetOpen = false;
  var status = { pos: 0, dur: 0, paused: true, title: '', ended: false, error: '', volume: null, transport: '' };
  var progress = {};
  try { progress = JSON.parse(localStorage.getItem('nastv.progress') || '{}') || {}; } catch (e) { progress = {}; }
  var library = null;
  var playing = null;
  var resumeJob = null;

  var ICONS = {
    tv: '<svg viewBox="0 0 24 24" aria-hidden="true"><rect x="3" y="5" width="18" height="12" rx="2" fill="none" stroke="currentColor" stroke-width="1.6"/><path d="M8 20h8M12 17v3" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"/></svg>',
    dlna: '<svg viewBox="0 0 24 24" aria-hidden="true"><rect x="3" y="6" width="18" height="12" rx="2" fill="none" stroke="currentColor" stroke-width="1.6"/><path d="M8 10.5c2.2 1.6 5.8 1.6 8 0M9.5 13.2c1.4 1 3.6 1 5 0" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"/></svg>',
    phone: '<svg viewBox="0 0 24 24" aria-hidden="true"><rect x="8" y="3" width="8" height="18" rx="2" fill="none" stroke="currentColor" stroke-width="1.6"/><path d="M11 18h2" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"/></svg>',
  };

  function msg(t) { $('msg').textContent = t || ''; }
  function fmtT(s) {
    s = Math.max(0, Math.floor(s || 0));
    var h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), x = s % 60;
    return (h ? h + ':' + (m < 10 ? '0' : '') : '') + m + ':' + (x < 10 ? '0' : '') + x;
  }
  function fmtSize(b) {
    if (!b) return '';
    if (b >= 1e9) return (b / 1e9).toFixed(1) + ' GB';
    if (b >= 1e6) return (b >= 1e7 ? Math.round(b / 1e6) : (b / 1e6).toFixed(1)) + ' MB';
    if (b >= 1e3) return Math.round(b / 1e3) + ' KB';
    return b + ' B';
  }
  function joinRel(dir, name) { return dir ? dir + '/' + name : name; }
  function pad2(n) { n = String(n); return n.length < 2 ? '0' + n : n; }
  function api(url, opts) {
    return fetch(url, opts).then(function (r) {
      return r.json().catch(function () { return {}; }).then(function (j) {
        if (!r.ok) throw new Error(j.error || ('HTTP ' + r.status));
        return j;
      });
    });
  }
  function post(url, body) {
    return api(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  }
  function blankStatus() {
    return { pos: 0, dur: 0, paused: true, title: '', ended: false, error: '', volume: status.volume, transport: 'STOPPED' };
  }

  /* ---- servers ---- */
  function renderServers(list) {
    var ul = $('serverList');
    ul.textContent = '';
    list.forEach(function (s) {
      var li = document.createElement('li');
      var t = document.createElement('span'); t.className = 't'; t.textContent = s.name;
      var m = document.createElement('span'); m.className = 'm'; m.textContent = s.host;
      li.appendChild(t); li.appendChild(m);
      li.onclick = function () { selectServer(s); };
      ul.appendChild(li);
    });
  }
  function scan() {
    $('scanState').textContent = 'Scanning...';
    api('/api/discover').then(function (j) {
      $('scanState').textContent = j.servers.length ? '' : 'None found. Enter the NAS IP below.';
      renderServers(j.servers);
    }).catch(function (e) { $('scanState').textContent = 'Scan failed: ' + e.message; });
  }
  function selectServer(s) {
    cfg.server = s; saveCfg();
    $('servers').hidden = true;
    stack = [{ id: '0', title: s.name }];
    load();
  }
  function connectManual(host, port) {
    var ports = port ? [port] : ['9000', '50001', '8200'];
    msg('Looking for a media server...');
    var i = 0;
    (function next() {
      if (i >= ports.length) { msg('No DLNA server found at ' + host + '. Check the IP and that DLNA is enabled on the NAS.'); return; }
      api('/api/probe?host=' + encodeURIComponent(host) + '&port=' + encodeURIComponent(ports[i++]))
        .then(function (j) { msg(''); selectServer(j.server); })
        .catch(function (e) { if (/private|only|bad/.test(e.message)) msg(e.message); else next(); });
    })();
  }

  /* ---- file share (read only) ---- */
  function markMode() {
    $('btnFiles').className = mode === 'files' ? 'on' : '';
    $('btnMovies').className = mode === 'movies' ? 'on' : '';
    $('btnShows').className = mode === 'shows' ? 'on' : '';
    $('btnServers').className = mode === 'dlna' ? 'on' : '';
  }
  function saveProgress() {
    try { localStorage.setItem('nastv.progress', JSON.stringify(progress)); } catch (e) { /* ignore */ }
  }
  function entryFor(source, ref) {
    return progress[NastvProgress.keyFor(source, ref)] || null;
  }
  function legacyPos(source, ref, legacyKey) {
    var entry = entryFor(source, ref);
    if (entry) return entry;
    var old = savedPos(legacyKey);
    if (!(old > 0)) return null;
    return { positionSec: old, durationSec: 0, watched: false, title: '', source: source, ref: ref, url: '' };
  }
  function remember(source, ref, title, url, pos, dur) {
    var key = NastvProgress.keyFor(source, ref);
    var prev = progress[key] || { title: title, source: source, ref: ref, url: '' };
    prev.title = title || prev.title || '';
    prev.source = source;
    prev.ref = ref;
    prev.url = source === 'dlna' ? (url || prev.url || '') : '';
    var next = NastvProgress.note(prev, pos, dur, Date.now());
    next.title = prev.title;
    next.source = source;
    next.ref = ref;
    next.url = prev.url;
    progress[key] = next;
    saveProgress();
    renderContinue();
  }
  function recordPlaying(pos, dur) {
    if (!playing) return;
    if ((Number(pos) || 0) < 1 && playing.startAt > NastvProgress.CONTINUE_AFTER && Date.now() - playing.startedAt < 8000) return;
    remember(playing.source, playing.ref, playing.title, playing.url, pos, dur);
  }
  function renderContinue() {
    var rows = NastvProgress.continueWatching(Object.keys(progress).map(function (k) { return progress[k]; }));
    var row = $('continueRow');
    row.textContent = '';
    if (!rows.length) { $('continue').hidden = true; return; }
    $('continue').hidden = false;
    rows.forEach(function (entry) {
      var b = document.createElement('button');
      b.type = 'button';
      var name = document.createElement('span');
      name.textContent = entry.title || 'Video';
      var sub = document.createElement('small');
      sub.textContent = NastvProgress.stoppedAt(entry.positionSec);
      b.appendChild(name);
      b.appendChild(sub);
      b.onclick = function () { openResume(entry, function (at) { resumeEntry(entry, at); }); };
      row.appendChild(b);
    });
  }
  function openResume(entry, play) {
    resumeJob = { entry: entry, play: play };
    $('askTitle').textContent = entry.title || 'Continue';
    $('askStopped').textContent = NastvProgress.stoppedAt(entry.positionSec);
    $('askResume').textContent = 'Resume (' + NastvProgress.clock(entry.positionSec) + ')';
    $('askWatched').textContent = entry.watched ? 'Mark unwatched' : 'Mark watched';
    $('ask').hidden = false;
  }
  function closeResume() { $('ask').hidden = true; resumeJob = null; }
  function consider(source, ref, title, legacyKey, play) {
    var entry = legacyPos(source, ref, legacyKey);
    if (entry && (NastvProgress.inProgress(entry) || entry.watched)) {
      if (!entry.title) entry.title = title;
      openResume(entry, play);
      return;
    }
    play(entry && !entry.watched ? entry.positionSec : 0);
  }
  function splitPath(path) {
    var slash = String(path || '').lastIndexOf('/');
    if (slash < 0) return { dir: '', name: path || '' };
    return { dir: path.slice(0, slash), name: path.slice(slash + 1) };
  }
  function findLibraryId(path) {
    if (!library) return '';
    var i;
    var movies = library.movies || [];
    for (i = 0; i < movies.length; i++) if (movies[i].path === path && movies[i].id) return movies[i].id;
    var shows = library.shows || [];
    for (i = 0; i < shows.length; i++) {
      var seasons = shows[i].seasons || [];
      for (var s = 0; s < seasons.length; s++) {
        var eps = seasons[s].episodes || [];
        for (var e = 0; e < eps.length; e++) if (eps[e].path === path && eps[e].id) return eps[e].id;
      }
    }
    return '';
  }
  function resolveFileId(dir, name) {
    var path = joinRel(dir, name);
    var known = findLibraryId(path);
    if (known) return Promise.resolve(known);
    return api('/api/files?path=' + encodeURIComponent(dir) + '&sort=name&desc=0').then(function (j) {
      var items = j.items || [];
      for (var i = 0; i < items.length; i++) if (items[i].name === name && items[i].id) return items[i].id;
      return '';
    });
  }
  function resumeEntry(entry, startAt) {
    if (entry.source === 'dlna') {
      if (!entry.url) { msg('Play that item from the server list again.'); return; }
      beginDlna({ id: entry.ref, url: entry.url, title: entry.title || '', type: 'video' }, startAt);
      return;
    }
    var parts = splitPath(entry.ref);
    resolveFileId(parts.dir, parts.name).then(function (id) {
      if (!id) { msg('That file is not in the share anymore.'); return; }
      sendFile({ id: id, name: parts.name, dir: parts.dir, info: { title: entry.title || '' } }, startAt);
    }).catch(function (e) { msg(e.message || 'Could not open the file.'); });
  }
  function markSort() {
    Array.prototype.forEach.call(document.querySelectorAll('#fileSort button'), function (b) {
      b.className = b.getAttribute('data-s') === fileSort.key ? 'on' : '';
    });
  }
  function fileBlurb(it) {
    var bits = [it.name];
    if (it.info && it.info.title) bits.push(it.info.title);
    if (it.info && it.info.season != null && it.info.episode != null) {
      bits.push('S' + pad2(it.info.season) + 'E' + pad2(it.info.episode));
    }
    if (it.subs && it.subs.length) bits.push('Subtitles: ' + it.subs.join(', '));
    if (it.info && it.info.plot) bits.push(it.info.plot);
    return bits.join(' — ');
  }
  function silenceLocal() {
    var v = $('lv');
    v.pause();
    v.removeAttribute('src');
    while (v.firstChild) v.removeChild(v.firstChild);
    v.load();
    $('local').hidden = true;
    phonePlaying = false;
  }
  function showFiles() {
    mode = 'files';
    selectedFile = null;
    $('servers').hidden = true;
    $('fileSort').hidden = false;
    if (output.kind === 'phone') silenceLocal();
    markMode();
    markSort();
    stack = [{ path: '', title: 'Files' }];
    renderPlayer();
    if (sheetOpen) renderSheet();
    load();
  }
  function showDlna() {
    mode = 'dlna';
    selectedFile = null;
    $('fileSort').hidden = true;
    $('folderBanner').hidden = true;
    $('folderBanner').textContent = '';
    markMode();
    renderPlayer();
    if (sheetOpen) renderSheet();
    if (cfg.server) {
      $('servers').hidden = true;
      stack = [{ id: '0', title: cfg.server.name }];
      load();
    } else {
      stack = [];
      $('crumb').hidden = true;
      $('list').textContent = '';
      $('servers').hidden = false;
      scan();
    }
  }
  function loadFiles() {
    var cur = stack[stack.length - 1];
    selectedFile = null;
    $('crumb').hidden = false;
    $('fileSort').hidden = false;
    $('path').textContent = stack.map(function (s) { return s.title; }).join(' / ');
    $('btnBack').disabled = stack.length < 2;
    $('list').textContent = '';
    $('folderBanner').hidden = true;
    $('folderBanner').textContent = '';
    msg('Loading...');
    var q = '/api/files?path=' + encodeURIComponent(cur.path || '') + '&sort=' + encodeURIComponent(fileSort.key) +
      '&desc=' + (fileSort.desc ? '1' : '0');
    api(q).then(function (j) {
      if (!j.configured) {
        msg(j.error || 'The file share is not configured on this server.');
        return;
      }
      msg(j.items && j.items.length ? '' : 'This folder is empty.');
      if ((j.info && j.info.title) || j.poster) {
        $('folderBanner').hidden = false;
        if (j.poster) {
          var img = document.createElement('img');
          img.alt = '';
          img.src = '/api/files/raw?path=' + encodeURIComponent(joinRel(cur.path, j.poster));
          img.onerror = function () { img.remove(); };
          $('folderBanner').appendChild(img);
        }
        if (j.info && j.info.title) {
          var label = document.createElement('span');
          label.textContent = j.info.title;
          $('folderBanner').appendChild(label);
        }
      }
      var ul = $('list');
      (j.items || []).forEach(function (it) {
        var li = document.createElement('li');
        if (it.type === 'dir') li.className = 'dir';
        if (it.poster) {
          var p = document.createElement('img');
          p.className = 'poster';
          p.alt = '';
          p.src = '/api/files/raw?path=' + encodeURIComponent(joinRel(cur.path, it.poster));
          p.onerror = function () { p.remove(); };
          li.appendChild(p);
        }
        var t = document.createElement('span');
        t.className = 't';
        t.textContent = it.name;
        li.appendChild(t);
        var meta = [];
        if (it.info && it.info.season != null && it.info.episode != null) {
          meta.push('S' + pad2(it.info.season) + 'E' + pad2(it.info.episode));
        }
        if (it.subs && it.subs.length) meta.push('SRT');
        if (it.type !== 'dir' && it.size) meta.push(fmtSize(it.size));
        if (meta.length) {
          var m = document.createElement('span');
          m.className = 'm';
          m.textContent = meta.join('  ');
          li.appendChild(m);
        }
        li.onclick = function () {
          if (it.type === 'dir') {
            selectedFile = null;
            stack.push({ path: joinRel(cur.path, it.name), title: it.name });
            load();
          } else if (it.kind === 'video' && it.id) {
            Array.prototype.forEach.call(ul.children, function (el) { el.classList.remove('sel'); });
            li.classList.add('sel');
            selectedFile = { id: it.id, name: it.name, kind: it.kind, dir: cur.path || '', info: it.info || null };
            msg('');
            var file = selectedFile;
            var ref = joinRel(file.dir, file.name);
            var label = file.info && file.info.title ? file.info.title : file.name;
            consider('files', ref, label, 'files:' + ref, function (at) { sendFile(file, at); });
          } else {
            selectedFile = null;
            msg(fileBlurb(it));
          }
        };
        ul.appendChild(li);
      });
    }).catch(function (e) { msg(e.message || 'Could not open the folder.'); });
  }

  /* ---- browse ---- */
  function showLibrary(which) {
    mode = which;
    selectedFile = null;
    $('servers').hidden = true;
    $('fileSort').hidden = true;
    $('folderBanner').hidden = true;
    if (output.kind === 'phone') silenceLocal();
    markMode();
    stack = [{ view: which, title: which === 'movies' ? 'Movies' : 'Shows' }];
    renderPlayer();
    if (sheetOpen) renderSheet();
    library = null;
    msg('Loading...');
    renderContinue();
    api('/api/library?refresh=1').then(function (j) {
      library = j;
      if (mode === which) renderLibrary();
    }).catch(function (e) { msg(e.message || 'Could not read the library.'); });
  }
  function renderLibrary() {
    renderContinue();
    var cur = stack[stack.length - 1] || { view: mode, title: '' };
    $('crumb').hidden = false;
    $('fileSort').hidden = true;
    $('folderBanner').hidden = true;
    $('servers').hidden = true;
    $('path').textContent = stack.map(function (s) { return s.title; }).join(' / ');
    $('btnBack').disabled = stack.length < 2;
    $('list').textContent = '';
    if (!library) return;
    if (!library.configured) {
      msg(library.error || 'The file share is not configured on this server.');
      return;
    }
    if (cur.view === 'movies') fillMovies(library.movies || []);
    else if (cur.view === 'shows') fillShows(library.shows || []);
    else if (cur.view === 'show') fillSeasons((library.shows || [])[cur.show]);
    else if (cur.view === 'season') {
      var show = (library.shows || [])[cur.show];
      fillEpisodes(show && show.seasons ? show.seasons[cur.season] : null);
    }
  }
  function addRow(title, meta, onClick, dir) {
    var li = document.createElement('li');
    if (dir) li.className = 'dir';
    var t = document.createElement('span');
    t.className = 't';
    t.textContent = title;
    li.appendChild(t);
    if (meta) {
      var m = document.createElement('span');
      m.className = 'm';
      m.textContent = meta;
      li.appendChild(m);
    }
    li.onclick = onClick;
    $('list').appendChild(li);
    return li;
  }
  function playLibraryItem(item) {
    var file = {
      id: item.id,
      name: splitPath(item.path || item.name).name,
      dir: splitPath(item.path || item.name).dir,
      info: { title: item.title || '' },
    };
    var ref = item.path || joinRel(file.dir, file.name);
    consider('files', ref, item.title || file.name, 'files:' + ref, function (at) { sendFile(file, at); });
  }
  function fillMovies(movies) {
    msg(movies.length ? '' : 'No movies in the share.');
    movies.forEach(function (movie) {
      var meta = movie.year ? String(movie.year) : '';
      addRow(movie.title || movie.name, meta, function () { playLibraryItem(movie); }, false);
    });
  }
  function fillShows(shows) {
    msg(shows.length ? '' : 'No shows in the share.');
    shows.forEach(function (show, index) {
      addRow(show.title, '', function () {
        stack.push({ view: 'show', show: index, title: show.title });
        renderLibrary();
      }, true);
    });
  }
  function fillSeasons(show) {
    var seasons = show && show.seasons ? show.seasons : [];
    msg(seasons.length ? '' : 'No seasons.');
    seasons.forEach(function (season, index) {
      addRow(season.label || ('Season ' + season.season), '', function () {
        stack.push({ view: 'season', show: stack[stack.length - 1].show, season: index, title: season.label || ('Season ' + season.season) });
        renderLibrary();
      }, true);
    });
  }
  function fillEpisodes(season) {
    var episodes = season && season.episodes ? season.episodes : [];
    msg(episodes.length ? '' : 'No episodes.');
    episodes.forEach(function (ep) {
      var meta = ep.episode != null ? ('E' + pad2(ep.episode)) : '';
      addRow(ep.title || ep.name, meta, function () { playLibraryItem(ep); }, false);
    });
  }
  function load() {
    renderContinue();
    if (mode === 'files') { loadFiles(); return; }
    if (mode === 'movies' || mode === 'shows') { renderLibrary(); return; }
    var cur = stack[stack.length - 1];
    $('crumb').hidden = false;
    $('fileSort').hidden = true;
    $('folderBanner').hidden = true;
    $('path').textContent = stack.map(function (s) { return s.title; }).join(' / ');
    $('btnBack').disabled = stack.length < 2;
    $('list').textContent = '';
    msg('Loading...');
    api('/api/browse?ctl=' + encodeURIComponent(cfg.server.ctl) + '&st=' + encodeURIComponent(cfg.server.st || '') +
      '&id=' + encodeURIComponent(cur.id)).then(function (j) {
      msg(j.items.length ? '' : 'Nothing playable in this folder.');
      var ul = $('list');
      j.items.forEach(function (it) {
        var li = document.createElement('li');
        li.className = it.type === 'dir' ? 'dir' : '';
        var t = document.createElement('span'); t.className = 't'; t.textContent = it.title;
        li.appendChild(t);
        if (it.type !== 'dir') {
          var m = document.createElement('span'); m.className = 'm'; m.textContent = fmtSize(it.size);
          li.appendChild(m);
        }
        li.onclick = function () {
          if (it.type === 'dir') { stack.push({ id: it.id, title: it.title }); load(); }
          else consider('dlna', it.id || it.url, it.title || '', it.url, function (at) { play(it, at); });
        };
        ul.appendChild(li);
      });
    }).catch(function (e) { msg('Browse failed: ' + e.message); });
  }

  /* ---- play ---- */
  function savedPos(url) {
    try { return Number(localStorage.getItem('nastv.pos.' + url)) || 0; } catch (e) { return 0; }
  }
  function storePos(url, pos, dur) {
    try {
      if (!url) return;
      if (dur > 0 && (pos < 10 || pos > dur - 30)) localStorage.removeItem('nastv.pos.' + url);
      else localStorage.setItem('nastv.pos.' + url, String(Math.floor(pos)));
    } catch (e) { /* ignore */ }
  }
  function ensureOutput() {
    if (output.kind === 'phone') return Promise.resolve();
    if (output.kind === 'dlna') {
      return post('/api/output', {
        kind: 'dlna', name: output.name, av: output.av, rc: output.rc || '',
        avType: output.avType || '', rcType: output.rcType || '',
      });
    }
    return post('/api/output', { kind: 'tv' });
  }
  function sendFile(file, startAt) {
    if (!file || !file.id) return;
    if (output.kind === 'phone') {
      msg('This phone will not play the file.');
      return;
    }
    silenceLocal();
    if (output.kind === 'tv' && !tvOnline) {
      msg('No TV page is connected. Open ' + location.origin + '/tv in the TV browser. This phone will not play the file.');
      return;
    }
    var ref = joinRel(file.dir, file.name);
    var key = 'files:' + ref;
    var at = Number(startAt);
    if (!isFinite(at) || at < 0) at = 0;
    var title = file.info && file.info.title ? file.info.title : file.name;
    nowUrl = key;
    playing = { source: 'files', ref: ref, title: title, url: '', startedAt: Date.now(), startAt: at };
    status.title = title;
    status.paused = false;
    status.error = '';
    status.pos = at;
    transportHoldUntil = Date.now() + 1500;
    renderPlayer();
    msg('');
    var body = NastvProgress.filesLoad({ id: file.id, target: output.kind, startAt: at });
    ensureOutput().then(function () {
      return post('/api/cmd', body);
    }).then(function (j) {
      if (output.kind === 'tv' && j && j.playerOnline === false) {
        nowUrl = '';
        playing = null;
        status.title = '';
        renderPlayer();
        msg('The TV page is not open. Open ' + location.origin + '/tv in the TV browser. This phone will not play the file.');
      }
    }).catch(function (e) {
      nowUrl = '';
      playing = null;
      msg(e.message || 'Could not start playback.');
    });
  }
  function startLocal(it, at) {
    var v = $('lv');
    v.textContent = '';
    v.src = it.url;
    if (it.sub) {
      var tr = document.createElement('track');
      tr.kind = 'subtitles'; tr.label = 'Subtitles'; tr.srclang = 'en'; tr.default = true;
      tr.src = '/api/sub?u=' + encodeURIComponent(it.sub);
      v.appendChild(tr);
    }
    var s = at != null ? Number(at) : savedPos(it.url);
    if (!isFinite(s) || s < 0) s = 0;
    playing = { source: 'dlna', ref: it.id || it.url, title: it.title || '', url: it.url, startedAt: Date.now(), startAt: s };
    v.onloadedmetadata = function () { if (s) v.currentTime = s; renderFromLocal(); };
    v.onerror = function () { msg('This browser cannot play that file (format or codec).'); $('local').hidden = true; phonePlaying = false; };
    v.ontimeupdate = function () {
      storePos(it.url, v.currentTime, v.duration);
      recordPlaying(v.currentTime, v.duration);
      renderFromLocal();
    };
    v.onplay = renderFromLocal;
    v.onpause = renderFromLocal;
    $('local').hidden = false;
    phonePlaying = true;
    status.title = it.title || '';
    status.paused = false;
    status.error = '';
    renderPlayer();
    v.play().catch(function () { /* the bar still has play */ });
  }
  function renderFromLocal() {
    if (output.kind !== 'phone') return;
    var v = $('lv');
    status.title = status.title || '';
    status.pos = v.currentTime || 0;
    status.dur = isFinite(v.duration) ? v.duration : 0;
    status.paused = v.paused;
    status.volume = Math.round((v.volume || 0) * 100);
    renderPlayer();
  }
  // DLNA only. A Files video never reaches this function, and it never uses the phone as the screen.
  function play(it, startAt) {
    if (mode === 'files' || !it.url) return;
    beginDlna(it, startAt);
  }
  function beginDlna(it, startAt) {
    if (!it.url) return;
    msg('');
    lastDlna = it;
    nowUrl = it.url;
    var at = startAt != null ? Number(startAt) : savedPos(it.url);
    if (!isFinite(at) || at < 0) at = 0;
    if (output.kind === 'phone') {
      startLocal(it, at);
      post('/api/output', {
        kind: 'phone', url: it.url, title: it.title || '', sub: it.sub || '',
        mime: it.mime || '', mediaKind: it.type || 'video', start: at,
      }).catch(function () { /* the phone is already playing */ });
      return;
    }
    silenceLocal();
    if (output.kind === 'tv' && !tvOnline) {
      msg('No TV page is connected. Open ' + location.origin + '/tv in the TV browser, then tap the file again.');
      return;
    }
    status.title = it.title || '';
    status.paused = false;
    status.error = '';
    status.pos = at;
    playing = { source: 'dlna', ref: it.id || it.url, title: it.title || '', url: it.url, startedAt: Date.now(), startAt: at };
    transportHoldUntil = Date.now() + 1500;
    renderPlayer();
    ensureOutput().then(function () {
      return post('/api/cmd', {
        cmd: 'load', url: it.url, title: it.title || '', sub: it.sub || '', mime: it.mime || '',
        mediaKind: it.type || 'video', start: at, startAt: at, target: output.kind,
      });
    }).catch(function (e) { msg(e.message || 'Could not start playback.'); });
  }

  /* ---- player bar ---- */
  function outputItems() {
    var items = [{
      id: 'tv', kind: 'tv', name: 'TV browser',
      status: tvOnline ? 'Online' : 'Offline', live: tvOnline && output.kind === 'tv',
    }];
    var seen = false;
    renderers.forEach(function (r) {
      var on = output.kind === 'dlna' && output.av === r.av;
      if (on) seen = true;
      var line = 'Available';
      if (on && status.transport === 'PLAYING') line = 'Playing';
      else if (on && status.transport === 'PAUSED_PLAYBACK') line = 'Paused';
      else if (on && status.error) line = 'Unreachable';
      items.push({
        id: 'dlna:' + r.av, kind: 'dlna', name: r.name || 'DLNA renderer',
        av: r.av, rc: r.rc || '', avType: r.avType || '', rcType: r.rcType || '',
        status: line, live: on && !status.paused,
      });
    });
    if (output.kind === 'dlna' && output.av && !seen) {
      items.push({
        id: output.id || ('dlna:' + output.av), kind: 'dlna', name: output.name || 'DLNA renderer',
        av: output.av, rc: output.rc || '', avType: output.avType || '', rcType: output.rcType || '',
        status: 'Not seen on the last scan', live: false,
      });
    }
    items.push({
      id: 'phone', kind: 'phone', name: 'This phone',
      status: mode === 'files' ? 'Files play on a TV, not on this phone' : 'DLNA in this browser',
      disabled: mode === 'files', live: output.kind === 'phone' && phonePlaying,
    });
    var activeId = output.id || output.kind;
    if (output.kind === 'dlna' && output.av) activeId = 'dlna:' + output.av;
    return NastvRank.rankOutputs(items, history, activeId);
  }
  function renderPlayer() {
    var title = status.error ? status.error : (status.title || 'Nothing playing');
    $('nowTitle').textContent = title;
    var state = 'Choose a video';
    if (status.error) state = 'Check the screen';
    else if (status.title) state = status.paused ? 'Paused' : 'Playing';
    else if (output.kind === 'tv' && !tvOnline) state = 'TV browser offline';
    else state = 'Ready';
    $('nowState').textContent = state;
    var pulsing = !!status.title && !status.paused && !status.error;
    $('nowDot').hidden = !pulsing;
    $('outDot').hidden = !(output.kind === 'dlna' || (output.kind === 'tv' && tvOnline) || (output.kind === 'phone' && phonePlaying));
    $('playOnName').textContent = output.name || 'TV browser';
    var playing = !!status.title && !status.paused;
    $('btnPlay').classList.toggle('is-playing', playing);
    $('btnPlay').setAttribute('aria-label', playing ? 'Pause' : 'Play');
    $('rpos').textContent = fmtT(status.pos);
    $('rdur').textContent = fmtT(status.dur);
    if (!seeking && status.dur > 0) $('rseek').value = String(Math.round(status.pos / status.dur * 1000));
    else if (!seeking && !status.dur) $('rseek').value = '0';
    if (Date.now() >= volumeHoldUntil && document.activeElement !== $('rvol')) {
      $('rvol').value = String(status.volume == null ? 50 : status.volume);
    }
  }
  function renderSheet() {
    var ul = $('outList');
    ul.textContent = '';
    outputItems().forEach(function (item) {
      var li = document.createElement('li');
      var btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'out-row' + (item.id === currentId() ? ' active' : '') + (item.disabled ? ' disabled' : '');
      if (item.disabled) btn.setAttribute('aria-disabled', 'true');
      var ico = document.createElement('span');
      ico.className = 'ico';
      ico.innerHTML = ICONS[item.kind] || ICONS.tv;
      var copy = document.createElement('span');
      copy.className = 'out-copy';
      var name = document.createElement('span');
      name.className = 'out-name';
      name.textContent = item.name;
      var sub = document.createElement('span');
      sub.className = 'out-status';
      sub.textContent = item.status || '';
      copy.appendChild(name);
      copy.appendChild(sub);
      var mark = document.createElement('span');
      mark.className = 'mark';
      if (item.id === currentId()) {
        var dot = document.createElement('span');
        dot.className = 'dot';
        mark.appendChild(dot);
      }
      btn.appendChild(ico);
      btn.appendChild(copy);
      btn.appendChild(mark);
      btn.onclick = function () { chooseOutput(item); };
      li.appendChild(btn);
      ul.appendChild(li);
    });
  }
  function currentId() {
    if (output.kind === 'dlna' && output.av) return 'dlna:' + output.av;
    return output.id || output.kind;
  }
  function chooseOutput(item) {
    if (item.disabled) {
      msg('This phone will not play the file.');
      return;
    }
    var prev = output;
    output = item;
    history = NastvRank.remember(history, item.id);
    saveHistory();
    saveCfg();
    renderPlayer();
    closeSheet();
    if (item.kind === 'phone') {
      var phoneBody = { kind: 'phone' };
      if (lastDlna && mode !== 'files') {
        startLocal(lastDlna);
        phoneBody = {
          kind: 'phone', url: lastDlna.url, title: lastDlna.title || '', sub: lastDlna.sub || '',
          mime: lastDlna.mime || '', mediaKind: lastDlna.type || 'video', start: status.pos || savedPos(lastDlna.url),
        };
      }
      post('/api/output', phoneBody).catch(function (e) {
        silenceLocal();
        output = prev;
        saveCfg();
        renderPlayer();
        msg(e.message || 'This phone will not play the file.');
      });
      return;
    }
    silenceLocal();
    var body = item.kind === 'dlna' ? {
      kind: 'dlna', name: item.name, av: item.av, rc: item.rc || '', avType: item.avType || '', rcType: item.rcType || '',
    } : { kind: 'tv' };
    post('/api/output', body).catch(function (e) {
      output = prev;
      saveCfg();
      renderPlayer();
      msg(e.message || 'Could not switch output.');
    });
  }
  function openSheet() {
    sheetOpen = true;
    $('sheet').hidden = false;
    $('btnPlayOn').setAttribute('aria-expanded', 'true');
    renderSheet();
    refreshRenderers();
  }
  function closeSheet() {
    sheetOpen = false;
    $('sheet').hidden = true;
    $('btnPlayOn').setAttribute('aria-expanded', 'false');
  }
  function refreshRenderers() {
    if (refreshing) return;
    refreshing = true;
    $('btnRefresh').classList.add('spin');
    $('sheetMsg').textContent = '';
    api('/api/renderers').then(function (j) {
      renderers = j.renderers || [];
      if (sheetOpen) renderSheet();
    }).catch(function (e) {
      $('sheetMsg').textContent = e.message || 'Refresh failed. The list is unchanged.';
    }).then(function () {
      refreshing = false;
      $('btnRefresh').classList.remove('spin');
    });
  }

  function seekTo(to) {
    to = Math.max(0, Number(to) || 0);
    if (output.kind === 'phone') {
      var v = $('lv');
      if (!v.getAttribute('src') && !v.src) return;
      try { v.currentTime = to; } catch (e) { /* ignore */ }
      renderFromLocal();
      return;
    }
    status.pos = to;
    transportHoldUntil = Date.now() + 1500;
    renderPlayer();
    post('/api/cmd', { cmd: 'seekto', to: to }).catch(function (e) { msg(e.message); });
  }
  function seekBy(delta) { seekTo((status.pos || 0) + delta); }
  function togglePlay() {
    if (output.kind === 'phone') {
      var v = $('lv');
      if (!v.src) return;
      if (v.paused) v.play().catch(function () { /* ignore */ });
      else v.pause();
      renderFromLocal();
      return;
    }
    if (!status.title && selectedFile && mode === 'files') {
      var again = selectedFile;
      var againRef = joinRel(again.dir, again.name);
      consider('files', againRef, again.info && again.info.title ? again.info.title : again.name, 'files:' + againRef, function (at) { sendFile(again, at); });
      return;
    }
    status.paused = !status.paused;
    transportHoldUntil = Date.now() + 1500;
    renderPlayer();
    post('/api/cmd', { cmd: 'toggle' }).catch(function (e) { msg(e.message); });
  }
  function stopPlayback() {
    if (output.kind === 'phone') {
      silenceLocal();
      status = blankStatus();
      renderPlayer();
      post('/api/cmd', { cmd: 'stop' }).catch(function () { /* ignore */ });
      return;
    }
    status = blankStatus();
    nowUrl = '';
    playing = null;
    transportHoldUntil = Date.now() + 1500;
    renderPlayer();
    post('/api/cmd', { cmd: 'stop' }).catch(function (e) { msg(e.message); });
  }
  function commitVolume(level) {
    level = Math.max(0, Math.min(100, Math.round(Number(level) || 0)));
    status.volume = level;
    volumeHoldUntil = Date.now() + 6000;
    renderPlayer();
    if (output.kind === 'phone') {
      $('lv').volume = level / 100;
      return;
    }
    post('/api/cmd', { cmd: 'volume', level: level }).catch(function (e) { msg(e.message); });
  }

  function connectEvents() {
    var es = new EventSource('/api/events?role=controller');
    es.addEventListener('status', function (ev) {
      var d = JSON.parse(ev.data);
      var was = tvOnline;
      tvOnline = !!d.online;
      if (mode === 'files' && was && !tvOnline && output.kind === 'tv') {
        msg('TV player disconnected. This phone will not play the file.');
      }
      if (sheetOpen && was !== tvOnline) renderSheet();
      if (typeof d.outputRev === 'number') {
        if (outputRevSeen >= 0 && d.outputRev !== outputRevSeen && output.kind !== 'phone') adoptOutput(d);
        outputRevSeen = d.outputRev;
      }
      if (output.kind === 'phone' && phonePlaying) { renderPlayer(); return; }
      if (output.kind === 'phone') { renderPlayer(); return; }
      if (Date.now() < volumeHoldUntil || d.volume == null) d.volume = status.volume;
      if (seeking || Date.now() < transportHoldUntil) {
        d.pos = status.pos;
        d.paused = status.paused;
        if (status.title) d.title = status.title;
      }
      status = d;
      if (d.outputName && output.kind === d.output && d.output === 'dlna') output.name = d.outputName;
      if (nowUrl) storePos(nowUrl, d.pos, d.dur);
      recordPlaying(d.pos, d.dur);
      if (d.ended && playing) {
        var endedKey = NastvProgress.keyFor(playing.source, playing.ref);
        if (progress[endedKey]) progress[endedKey] = NastvProgress.mark(progress[endedKey], true, Date.now());
        saveProgress();
        renderContinue();
      }
      if (d.ended && nowUrl) { try { localStorage.removeItem('nastv.pos.' + nowUrl); } catch (e) { /* ignore */ } }
      renderPlayer();
    });
    es.onerror = function () {
      if (tvOnline && mode === 'files' && output.kind === 'tv') msg('TV player disconnected. This phone will not play the file.');
      tvOnline = false;
      renderPlayer();
    };
  }
  function adoptOutput(d) {
    if (d.output === 'tv') output = { id: 'tv', kind: 'tv', name: 'TV browser' };
    else if (d.output === 'phone') output = { id: 'phone', kind: 'phone', name: 'This phone' };
    else if (d.output === 'dlna') {
      var found = null;
      for (var i = 0; i < renderers.length; i++) if (renderers[i].av === d.outputKey) found = renderers[i];
      if (found) {
        output = {
          id: 'dlna:' + found.av, kind: 'dlna', name: found.name, av: found.av, rc: found.rc || '',
          avType: found.avType || '', rcType: found.rcType || '',
        };
      } else if (d.outputKey) {
        output = { id: 'dlna:' + d.outputKey, kind: 'dlna', name: d.outputName || 'DLNA renderer', av: d.outputKey, rc: '', avType: '', rcType: '' };
      }
    }
    saveCfg();
  }

  /* ---- wiring ---- */
  $('btnFiles').onclick = showFiles;
  $('btnMovies').onclick = function () { showLibrary('movies'); };
  $('btnShows').onclick = function () { showLibrary('shows'); };
  $('btnServers').onclick = function () {
    if (mode !== 'dlna') { showDlna(); return; }
    $('servers').hidden = !$('servers').hidden;
    if (!$('servers').hidden) scan();
  };
  Array.prototype.forEach.call(document.querySelectorAll('#fileSort button'), function (b) {
    b.onclick = function () {
      var key = b.getAttribute('data-s');
      if (fileSort.key === key) fileSort.desc = !fileSort.desc;
      else { fileSort.key = key; fileSort.desc = key !== 'name'; }
      markSort();
      if (mode === 'files') load();
    };
  });
  $('btnScan').onclick = scan;
  $('manual').onsubmit = function (e) {
    e.preventDefault();
    var h = $('mhost').value.trim();
    if (h) connectManual(h, $('mport').value.trim());
  };
  $('btnBack').onclick = function () { if (stack.length > 1) { stack.pop(); load(); } };
  $('lclose').onclick = function () { silenceLocal(); status = blankStatus(); renderPlayer(); };
  $('btnBack10').onclick = function () { seekBy(-10); };
  $('btnFwd30').onclick = function () { seekBy(30); };
  $('btnPlay').onclick = togglePlay;
  $('btnStop').onclick = stopPlayback;
  $('btnPlayOn').onclick = function () { if (sheetOpen) closeSheet(); else openSheet(); };
  $('btnRefresh').onclick = function (e) { e.stopPropagation(); refreshRenderers(); };
  $('btnVol').onclick = function () {
    var box = $('volBox');
    var open = box.classList.toggle('open');
    $('btnVol').setAttribute('aria-expanded', open ? 'true' : 'false');
  };
  $('rseek').oninput = function () {
    seeking = true;
    if (status.dur > 0) $('rpos').textContent = fmtT($('rseek').value / 1000 * status.dur);
  };
  $('rseek').onchange = function () {
    seeking = false;
    if (status.dur > 0) seekTo($('rseek').value / 1000 * status.dur);
  };
  $('rvol').onpointerdown = function () { volumeHoldUntil = Date.now() + 6000; };
  $('rvol').oninput = function () { volumeHoldUntil = Date.now() + 6000; status.volume = Number($('rvol').value); };
  $('rvol').onchange = function () { commitVolume($('rvol').value); };
  $('sheet').onclick = function (e) { if (e.target === $('sheet')) closeSheet(); };
  $('keys').onclick = function (e) { if (e.target === $('keys')) $('keys').hidden = true; };
  $('btnKeysClose').onclick = function () { $('keys').hidden = true; };
  $('askResume').onclick = function () {
    var job = resumeJob;
    closeResume();
    if (job) job.play(job.entry.positionSec || 0);
  };
  $('askStart').onclick = function () {
    var job = resumeJob;
    closeResume();
    if (job) job.play(0);
  };
  $('askWatched').onclick = function () {
    var job = resumeJob;
    if (!job) return;
    var key = NastvProgress.keyFor(job.entry.source, job.entry.ref);
    var current = progress[key] || job.entry;
    current.title = current.title || job.entry.title || '';
    current.source = job.entry.source;
    current.ref = job.entry.ref;
    progress[key] = NastvProgress.mark(current, !current.watched, Date.now());
    saveProgress();
    renderContinue();
    closeResume();
  };
  $('ask').onclick = function (e) { if (e.target === $('ask')) closeResume(); };
  $('ask').querySelector('.sheet-card').onclick = function (e) { e.stopPropagation(); };
  $('sheet').querySelector('.sheet-card').onclick = function (e) { e.stopPropagation(); };

  document.addEventListener('keydown', function (e) {
    if (e.metaKey || e.ctrlKey || e.altKey) return;
    var t = e.target;
    var tag = t && t.tagName;
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || (t && t.isContentEditable)) return;
    if (t && t.closest && t.closest('button, a') && (e.key === ' ' || e.key === 'Enter')) return;
    if (e.key === '?') {
      $('keys').hidden = !$('keys').hidden;
      e.preventDefault();
      return;
    }
    if (e.key === 'Escape') {
      if (!$('ask').hidden) { closeResume(); e.preventDefault(); return; }
      if (!$('sheet').hidden) { closeSheet(); e.preventDefault(); return; }
      if (!$('keys').hidden) { $('keys').hidden = true; e.preventDefault(); return; }
      stopPlayback();
      e.preventDefault();
      return;
    }
    if (e.key === ' ' || e.code === 'Space') { togglePlay(); e.preventDefault(); return; }
    if (e.key === 'ArrowLeft') { seekBy(-10); e.preventDefault(); return; }
    if (e.key === 'ArrowRight') { seekBy(30); e.preventDefault(); return; }
    if (e.key === 'ArrowUp') { commitVolume((status.volume == null ? 50 : status.volume) + 5); e.preventDefault(); return; }
    if (e.key === 'ArrowDown') { commitVolume((status.volume == null ? 50 : status.volume) - 5); e.preventDefault(); return; }
  });

  saveCfg();
  markMode();
  renderContinue();
  renderPlayer();
  connectEvents();
  if (cfg.server) { stack = [{ id: '0', title: cfg.server.name }]; load(); } else { $('servers').hidden = false; scan(); }
})();
