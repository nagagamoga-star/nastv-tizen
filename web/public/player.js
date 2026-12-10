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
      ended: v.ended, error: lastError, title: title };
    if (extra) for (var k in extra) b[k] = extra[k];
    fetch('/api/status', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(b) })
      .catch(function () { /* controller will retry on next tick */ });
  }

  function tryPlay() {
    var p = v.play();
    if (p && p.catch) p.catch(function () { tap.style.display = 'block'; });
  }

  function load(c) {
    lastError = '';
    title = c.title || '';
    startAt = Number(c.start) || 0;
    tap.style.display = 'none';
    while (v.firstChild) v.removeChild(v.firstChild);
    v.src = c.url;
    if (c.sub) {
      var tr = document.createElement('track');
      tr.kind = 'subtitles'; tr.label = 'Subtitles'; tr.srclang = 'en'; tr.default = true;
      tr.src = '/api/sub?u=' + encodeURIComponent(c.sub);
      v.appendChild(tr);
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
      case 'volume': v.volume = Math.min(1, Math.max(0, v.volume + (Number(c.delta) || 0))); break;
      case 'stop': stop(); break;
    }
  }

  v.addEventListener('loadedmetadata', function () {
    if (startAt > 0 && startAt < v.duration - 5) v.currentTime = startAt;
    startAt = 0;
  });
  ['play', 'pause', 'ended', 'seeked'].forEach(function (e) { v.addEventListener(e, function () { report(); }); });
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
