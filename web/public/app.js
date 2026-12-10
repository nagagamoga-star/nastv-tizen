'use strict';
(function () {
  var $ = function (id) { return document.getElementById(id); };
  var cfg = { server: null, target: 'tv' };
  try { cfg = Object.assign(cfg, JSON.parse(localStorage.getItem('nastv.web') || '{}')); } catch (e) { /* ignore */ }
  function saveCfg() { try { localStorage.setItem('nastv.web', JSON.stringify(cfg)); } catch (e) { /* ignore */ } }

  var stack = [];
  var mode = 'dlna';
  var fileSort = { key: 'name', desc: false };
  var tvOnline = false;
  var nowUrl = '';
  var status = { pos: 0, dur: 0, paused: true, title: '', ended: false, error: '' };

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
    $('btnServers').className = mode === 'dlna' ? 'on' : '';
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
  function showFiles() {
    mode = 'files';
    $('servers').hidden = true;
    $('seg').hidden = true;
    $('fileSort').hidden = false;
    var v = $('lv');
    v.pause();
    v.removeAttribute('src');
    v.load();
    $('local').hidden = true;
    markMode();
    markSort();
    stack = [{ path: '', title: 'Files' }];
    renderRemote();
    load();
  }
  function showDlna() {
    mode = 'dlna';
    $('fileSort').hidden = true;
    $('folderBanner').hidden = true;
    $('folderBanner').textContent = '';
    markMode();
    renderRemote();
    if (cfg.server) {
      $('servers').hidden = true;
      stack = [{ id: '0', title: cfg.server.name }];
      load();
    } else {
      stack = [];
      $('crumb').hidden = true;
      $('seg').hidden = true;
      $('list').textContent = '';
      $('servers').hidden = false;
      scan();
    }
  }
  function loadFiles() {
    var cur = stack[stack.length - 1];
    $('crumb').hidden = false;
    $('seg').hidden = true;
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
            stack.push({ path: joinRel(cur.path, it.name), title: it.name });
            load();
          } else {
            msg(fileBlurb(it));
          }
        };
        ul.appendChild(li);
      });
    }).catch(function (e) { msg(e.message || 'Could not open the folder.'); });
  }

  /* ---- browse ---- */
  function load() {
    if (mode === 'files') { loadFiles(); return; }
    var cur = stack[stack.length - 1];
    $('crumb').hidden = false; $('seg').hidden = false;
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
          if (it.type === 'dir') { stack.push({ id: it.id, title: it.title }); load(); } else play(it);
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
  function play(it) {
    msg('');
    if (cfg.target === 'tv') {
      if (!tvOnline) { msg('No TV page is connected. Open ' + location.origin + '/tv in the TV browser, then tap the file again.'); return; }
      nowUrl = it.url;
      post('/api/cmd', { cmd: 'load', url: it.url, title: it.title, sub: it.sub || '', start: savedPos(it.url) })
        .catch(function (e) { msg('Could not reach TV: ' + e.message); });
    } else {
      var v = $('lv');
      v.textContent = '';
      v.src = it.url;
      if (it.sub) {
        var tr = document.createElement('track');
        tr.kind = 'subtitles'; tr.label = 'Subtitles'; tr.srclang = 'en'; tr.default = true;
        tr.src = '/api/sub?u=' + encodeURIComponent(it.sub);
        v.appendChild(tr);
      }
      var s = savedPos(it.url);
      v.onloadedmetadata = function () { if (s) v.currentTime = s; };
      v.onerror = function () { msg('This browser cannot play that file (format or codec).'); $('local').hidden = true; };
      v.ontimeupdate = function () { storePos(it.url, v.currentTime, v.duration); };
      $('local').hidden = false;
      v.play().catch(function () { /* user can press play */ });
    }
  }

  /* ---- live status from the TV page ---- */
  function renderRemote() {
    $('tvchip').textContent = tvOnline ? 'TV connected' : 'TV offline';
    $('tvchip').className = 'chip ' + (tvOnline ? 'on' : 'off');
    if (mode === 'files') {
      $('remote').hidden = true;
      document.body.style.paddingBottom = '20px';
      return;
    }
    var show = cfg.target === 'tv' && tvOnline && (status.title || status.dur);
    $('remote').hidden = !show;
    document.body.style.paddingBottom = show ? '170px' : '20px';
    if (!show) return;
    $('rtitle').textContent = status.error ? ('Error on TV: ' + status.error) : status.title;
    $('rpos').textContent = fmtT(status.pos);
    $('rdur').textContent = fmtT(status.dur);
    $('rplay').textContent = status.paused ? 'Play' : 'Pause';
    if (!seeking && status.dur > 0) $('rseek').value = Math.round(status.pos / status.dur * 1000);
  }
  var seeking = false;
  function connectEvents() {
    var es = new EventSource('/api/events?role=controller');
    es.addEventListener('status', function (ev) {
      var d = JSON.parse(ev.data);
      tvOnline = !!d.online;
      status = d;
      if (nowUrl) storePos(nowUrl, d.pos, d.dur);
      if (d.ended && nowUrl) { try { localStorage.removeItem('nastv.pos.' + nowUrl); } catch (e) { /* ignore */ } }
      renderRemote();
    });
    es.onerror = function () { tvOnline = false; renderRemote(); };
  }

  /* ---- wiring ---- */
  function setTarget(t) {
    cfg.target = t; saveCfg();
    Array.prototype.forEach.call(document.querySelectorAll('#seg button'), function (b) {
      b.className = b.getAttribute('data-t') === t ? 'on' : '';
    });
    renderRemote();
  }
  $('btnFiles').onclick = showFiles;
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
  Array.prototype.forEach.call(document.querySelectorAll('#seg button'), function (b) {
    b.onclick = function () { setTarget(b.getAttribute('data-t')); };
  });
  $('lclose').onclick = function () { var v = $('lv'); v.pause(); v.removeAttribute('src'); v.load(); $('local').hidden = true; };
  var cmds = {
    toggle: { cmd: 'toggle' }, stop: { cmd: 'stop' }, back10: { cmd: 'seek', delta: -10 },
    fwd30: { cmd: 'seek', delta: 30 }, vup: { cmd: 'volume', delta: 0.1 }, vdn: { cmd: 'volume', delta: -0.1 },
  };
  Array.prototype.forEach.call(document.querySelectorAll('#remote button'), function (b) {
    b.onclick = function () { post('/api/cmd', cmds[b.getAttribute('data-c')]).catch(function (e) { msg(e.message); }); };
  });
  $('rseek').onchange = function () {
    seeking = false;
    if (status.dur > 0) post('/api/cmd', { cmd: 'seekto', to: $('rseek').value / 1000 * status.dur }).catch(function () { /* ignore */ });
  };
  $('rseek').oninput = function () { seeking = true; };

  setTarget(cfg.target);
  markMode();
  connectEvents();
  if (cfg.server) { stack = [{ id: '0', title: cfg.server.name }]; load(); } else { $('servers').hidden = false; scan(); }
})();
