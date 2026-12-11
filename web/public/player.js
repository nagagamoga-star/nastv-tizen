'use strict';
(function () {
  var v = document.getElementById('v');
  var info = document.getElementById('info');
  var tap = document.getElementById('tap');
  var title = '';
  var lastError = '';
  var startAt = 0;

  document.getElementById('addr').textContent = location.origin + '/';

  function report(extra) {
    var b = { pos: v.currentTime || 0, dur: isFinite(v.duration) ? v.duration : 0, paused: v.paused,
      ended: v.ended, error: lastError, title: title, volume: Math.round((v.volume || 0) * 100) };
    if (extra) for (var k in extra) b[k] = extra[k];
    fetch('/api/status', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(b) })
      .catch(function () { /* controller will retry on next tick */ });
  }

  function tryPlay() {
    var p = v.play();
    if (p && p.catch) p.catch(function () { tap.style.display = 'block'; });
  }

  function directUrl(u) {
    return typeof u === 'string' && /^\/api\/media\/[A-Za-z0-9_-]+$/.test(u);
  }
  function directSub(u) {
    return typeof u === 'string' && /^\/api\/media\/[A-Za-z0-9_-]+\/sub(?:\/\d+)?$/.test(u);
  }
  function addTrack(src, label, on) {
    var tr = document.createElement('track');
    tr.kind = 'subtitles';
    tr.label = label || 'Subtitles';
    tr.srclang = 'en';
    tr.default = !!on;
    tr.src = src;
    v.appendChild(tr);
  }
  function rejectLoad(reason) {
    lastError = reason;
    v.removeAttribute('src');
    v.load();
    info.style.display = 'flex';
    document.getElementById('line1').textContent = 'Cannot play this file: ' + lastError;
    report();
  }
  function load(c) {
    lastError = '';
    title = c.title || '';
    var rawStart = c.startAt != null && c.startAt !== '' ? c.startAt : c.start;
    startAt = Number(rawStart) || 0;
    tap.style.display = 'none';
    while (v.firstChild) v.removeChild(v.firstChild);
    if (c.subMode === 'direct') {
      if (!directUrl(c.url)) return rejectLoad('rejected playback address');
      v.src = c.url;
      var list = c.subs && c.subs.length ? c.subs : (c.sub ? [{ url: c.sub, label: 'Subtitles' }] : []);
      list.forEach(function (s, i) {
        if (directSub(s.url)) addTrack(s.url, s.label, i === 0);
      });
    } else {
      v.src = c.url;
      if (c.sub) addTrack('/api/sub?u=' + encodeURIComponent(c.sub), 'Subtitles', true);
    }
    info.style.display = 'none';
    tryPlay();
    report({ pos: 0, dur: 0, paused: false, ended: false });
  }

  function stop() {
    v.pause(); v.removeAttribute('src'); v.load();
    info.style.display = 'flex';
    document.getElementById('line1').textContent = 'NasTV player';
    title = '';
    report({ pos: 0, dur: 0, paused: true, title: '' });
  }

  function onCmd(c) {
    switch (c.cmd) {
      case 'load': load(c); break;
      case 'pause': v.pause(); break;
      case 'resume': tryPlay(); break;
      case 'toggle': if (v.paused) tryPlay(); else v.pause(); break;
      case 'seek': v.currentTime = Math.max(0, (v.currentTime || 0) + (Number(c.delta) || 0)); break;
      case 'seekto': v.currentTime = Math.max(0, Number(c.to) || 0); break;
      case 'volume':
        if (c.level != null) v.volume = Math.min(1, Math.max(0, Number(c.level) / 100));
        else v.volume = Math.min(1, Math.max(0, v.volume + (Number(c.delta) || 0)));
        break;
      case 'stop': stop(); break;
    }
  }

  v.addEventListener('loadedmetadata', function () {
    if (startAt > 0 && startAt < (v.duration || 0) - 5) v.currentTime = startAt;
    startAt = 0;
    if (v.textTracks && v.textTracks.length) v.textTracks[0].mode = 'showing';
    report();
  });
  ['play', 'pause', 'ended', 'seeked', 'durationchange', 'volumechange'].forEach(function (e) { v.addEventListener(e, function () { report(); }); });
  v.addEventListener('error', function () {
    var codes = { 1: 'aborted', 2: 'network error', 3: 'decode error', 4: 'format or codec not supported by this TV browser' };
    lastError = codes[v.error && v.error.code] || 'playback error';
    info.style.display = 'flex';
    document.getElementById('line1').textContent = 'Cannot play this file: ' + lastError;
    report();
  });
  setInterval(function () { if (title) report(); }, 1000);

  // TV remote / keyboard
  document.addEventListener('keydown', function (e) {
    var k = e.keyCode;
    if (k === 13 || k === 32 || k === 415 || k === 10252) { tap.style.display = 'none'; if (v.paused) tryPlay(); else v.pause(); }
    else if (k === 19) v.pause();
    else if (k === 37 || k === 412) onCmd({ cmd: 'seek', delta: -10 });
    else if (k === 39 || k === 417) onCmd({ cmd: 'seek', delta: 30 });
    else if (k === 27 || k === 10009 || k === 413) stop();
  });

  var es = new EventSource('/api/events?role=player');
  es.addEventListener('cmd', function (ev) { onCmd(JSON.parse(ev.data)); });
  es.onerror = function () { /* EventSource reconnects by itself */ };
})();
