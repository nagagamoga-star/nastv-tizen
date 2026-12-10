/* NasTV: browse a NAS DLNA/UPnP media server and play files on the Samsung TV itself.
 * The TV's own player (AVPlay) fetches the stream straight from the NAS.
 * Phone not needed. Drive it with the TV remote. */
(function () {
  'use strict';

  var CD = 'urn:schemas-upnp-org:service:ContentDirectory:1';
  var K = { LEFT: 37, UP: 38, RIGHT: 39, DOWN: 40, ENTER: 13, BACK: 10009, ESC: 27,
            PLAY: 415, PAUSE: 19, PLAYPAUSE: 10252, STOP: 413, FF: 417, RW: 412 };

  var $ = function (id) { return document.getElementById(id); };
  var state = { mode: 'settings', ctl: null, stack: [], items: [], sel: 0,
                playing: null, focusIdx: 0, osdTimer: null, toastTimer: null, lastSave: 0 };

  function load(k, d) { try { var v = localStorage.getItem(k); return v ? JSON.parse(v) : d; } catch (e) { return d; } }
  function save(k, v) { try { localStorage.setItem(k, JSON.stringify(v)); } catch (e) {} }
  var cfg = load('nastv.cfg', { host: '', port: '9000', desc: '' });

  /* ---------- helpers ---------- */
  function esc(s) { return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'); }
  function fmtTime(ms) {
    var s = Math.max(0, Math.floor(ms / 1000)), h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), r = s % 60;
    function p(n) { return n < 10 ? '0' + n : '' + n; }
    return (h ? h + ':' + p(m) : m) + ':' + p(r);
  }
  function fmtSize(b) {
    b = Number(b); if (!b) return '';
    if (b > 1073741824) return (b / 1073741824).toFixed(1) + ' GB';
    return Math.round(b / 1048576) + ' MB';
  }
  function toast(msg, ms) {
    var t = $('toast'); t.textContent = msg; t.classList.remove('hidden');
    clearTimeout(state.toastTimer);
    state.toastTimer = setTimeout(function () { t.classList.add('hidden'); }, ms || 4000);
  }
  function xhr(method, url, headers, body, cb) {
    var x = new XMLHttpRequest();
    x.open(method, url, true);
    x.timeout = 10000;
    for (var h in headers) { if (headers.hasOwnProperty(h)) x.setRequestHeader(h, headers[h]); }
    x.onload = function () {
      cb(x.status >= 200 && x.status < 300 ? null : new Error('HTTP ' + x.status), x.responseText);
    };
    x.onerror = x.ontimeout = function () { cb(new Error('Cannot reach ' + url)); };
    x.send(body || null);
  }
  function parseXml(text) { return new DOMParser().parseFromString(text, 'text/xml'); }
  function txt(node, tag) { var n = node.getElementsByTagName(tag)[0]; return n ? n.textContent : ''; }

  /* ---------- UPnP discovery (find the ContentDirectory control URL) ---------- */
  function discover(cb) {
    var origin = 'http://' + cfg.host + ':' + cfg.port;
    var paths = cfg.desc ? [cfg.desc] :
      ['/dev0/desc.xml', '/rootDesc.xml', '/DeviceDescription.xml', '/description.xml',
       '/desc.xml', '/upnpdevicedesc.xml', '/'];
    var i = 0;
    (function next() {
      if (i >= paths.length) { cb(new Error('No UPnP description found at ' + origin + '. Check the IP, port and that DLNA is on.')); return; }
      var url = /^https?:/.test(paths[i]) ? paths[i] : origin + paths[i];
      i++;
      xhr('GET', url, {}, null, function (err, text) {
        if (err || !text || text.indexOf('ContentDirectory') < 0) { next(); return; }
        try {
          var doc = parseXml(text), svcs = doc.getElementsByTagName('service');
          for (var s = 0; s < svcs.length; s++) {
            if (txt(svcs[s], 'serviceType').indexOf('ContentDirectory') >= 0) {
              var ctl = new URL(txt(svcs[s], 'controlURL'), url).href;
              cb(null, ctl); return;
            }
          }
        } catch (e) {}
        next();
      });
    })();
  }

  /* ---------- ContentDirectory Browse ---------- */
  function browseOnce(id, start, cb) {
    var body = '<?xml version="1.0"?>' +
      '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">' +
      '<s:Body><u:Browse xmlns:u="' + CD + '"><ObjectID>' + esc(id) + '</ObjectID>' +
      '<BrowseFlag>BrowseDirectChildren</BrowseFlag><Filter>*</Filter>' +
      '<StartingIndex>' + start + '</StartingIndex><RequestedCount>300</RequestedCount>' +
      '<SortCriteria></SortCriteria></u:Browse></s:Body></s:Envelope>';
    xhr('POST', state.ctl, { 'Content-Type': 'text/xml; charset="utf-8"', 'SOAPACTION': '"' + CD + '#Browse"' }, body,
      function (err, text) {
        if (err) { cb(err); return; }
        try {
          var doc = parseXml(text);
          var didl = parseXml(txt(doc, 'Result'));
          var total = parseInt(txt(doc, 'TotalMatches'), 10) || 0;
          var returned = parseInt(txt(doc, 'NumberReturned'), 10) || 0;
          var out = [], nodes = didl.documentElement.childNodes;
          for (var n = 0; n < nodes.length; n++) {
            var el = nodes[n];
            if (el.nodeType !== 1) continue;
            var title = txt(el, 'dc:title') || '(no title)';
            if (el.nodeName === 'container') {
              out.push({ type: 'dir', id: el.getAttribute('id'), title: title });
            } else if (el.nodeName === 'item') {
              var res = el.getElementsByTagName('res'), video = null, sub = null;
              for (var r = 0; r < res.length; r++) {
                var pi = res[r].getAttribute('protocolInfo') || '';
                if (!video && /video\//i.test(pi)) video = res[r];
                else if (!sub && /srt|subrip|smi|subtitle|text\/plain/i.test(pi)) sub = res[r];
              }
              var cap = txt(el, 'sec:CaptionInfoEx') || txt(el, 'sec:CaptionInfo');
              if (video) {
                out.push({ type: 'file', id: el.getAttribute('id'), title: title,
                           url: video.textContent, size: video.getAttribute('size'),
                           sub: sub ? sub.textContent : (cap || null) });
              }
            }
          }
          cb(null, out, total, returned);
        } catch (e) { cb(new Error('Could not read the NAS reply: ' + e.message)); }
      });
  }
  function browseAll(id, cb) {
    var all = [];
    (function page(start) {
      browseOnce(id, start, function (err, out, total, returned) {
        if (err) { cb(err); return; }
        all = all.concat(out);
        var next = start + returned;
        if (returned > 0 && next < total && next < 3000) page(next);
        else cb(null, all);
      });
    })(0);
  }

  /* ---------- screens ---------- */
  function show(mode) {
    state.mode = mode;
    $('settings').classList.toggle('hidden', mode !== 'settings');
    $('browser').classList.toggle('hidden', mode !== 'browser');
    document.body.classList.toggle('play', mode === 'play');
    if (mode !== 'play') $('osd').classList.add('hidden');
  }
  var fields = ['host', 'port', 'desc', 'connect'];
  function focusField(i) {
    state.focusIdx = (i + fields.length) % fields.length;
    $(fields[state.focusIdx]).focus();
  }
  function connect() {
    cfg.host = $('host').value.trim(); cfg.port = $('port').value.trim() || '9000'; cfg.desc = $('desc').value.trim();
    if (!cfg.host) { $('msg').textContent = 'Enter the NAS IP address first.'; return; }
    save('nastv.cfg', cfg);
    $('msg').style.color = '#9aa0a6'; $('msg').textContent = 'Looking for the media server...';
    discover(function (err, ctl) {
      if (err) { $('msg').style.color = '#ffb4a9'; $('msg').textContent = err.message; return; }
      state.ctl = ctl; state.stack = [];
      openDir('0', 'Media');
    });
  }
  function openDir(id, name, restoreSel, isBack) {
    toast('Loading...', 8000);
    browseAll(id, function (err, items) {
      $('toast').classList.add('hidden');
      if (err) { toast(err.message, 6000); if (state.mode !== 'browser') show('settings'); return; }
      items.sort(function (a, b) {
        if (a.type !== b.type) return a.type === 'dir' ? -1 : 1;
        return a.title.toLowerCase() < b.title.toLowerCase() ? -1 : 1;
      });
      if (!isBack) state.stack.push({ id: id, name: name, sel: 0 });
      state.items = items; state.sel = restoreSel || 0;
      show('browser'); renderList();
    });
  }
  function renderList() {
    var list = $('list'); list.innerHTML = '';
    $('crumb').textContent = state.stack.map(function (s) { return s.name; }).join(' / ');
    if (!state.items.length) { list.innerHTML = '<div class="row">(nothing here)</div>'; return; }
    var pageSize = 11, first = Math.max(0, Math.min(state.sel - 5, state.items.length - pageSize));
    for (var i = first; i < Math.min(state.items.length, first + pageSize); i++) {
      var it = state.items[i], row = document.createElement('div');
      row.className = 'row' + (i === state.sel ? ' sel' : '');
      var meta = it.type === 'dir' ? '' : fmtSize(it.size);
      row.innerHTML = (it.type === 'dir' ? '▸ ' : '') + esc(it.title) + (meta ? '<span class="meta">' + meta + '</span>' : '');
      list.appendChild(row);
    }
  }
  function back() {
    if (state.stack.length > 1) {
      state.stack.pop();
      var cur = state.stack[state.stack.length - 1];
      openDir(cur.id, cur.name, cur.sel || 0, true);
    } else {
      show('settings'); focusField(3);
    }
  }

  /* ---------- playback (Samsung AVPlay, falls back to <video> for PC testing) ---------- */
  var hasAv = !!(window.webapis && window.webapis.avplay);
  var videoEl = null;

  function play(item) {
    state.playing = item; show('play');
    var resume = load('nastv.pos.' + item.url, 0);
    if (hasAv) {
      var av = webapis.avplay;
      try { av.stop(); av.close(); } catch (e) {}
      try {
        av.open(item.url);
        av.setDisplayRect(0, 0, 1920, 1080);
        av.setListener({
          oncurrentplaytime: function (ms) { updateOsd(ms); persist(ms); },
          onstreamcompleted: function () { save('nastv.pos.' + item.url, 0); stopPlayback(); },
          onerror: function (e) { toast('Playback error: ' + e, 7000); },
          onbufferingstart: function () { toast('Buffering...', 2000); },
          onbufferingcomplete: function () { $('toast').classList.add('hidden'); }
        });
        if (/^https?:/.test(item.sub || '')) { try { av.setExternalSubtitlePath(item.sub); } catch (e) {} }
        av.prepareAsync(function () {
          if (resume > 10000) { try { av.seekTo(resume); } catch (e) {} }
          av.play(); showOsd(item.title);
        }, function (e) { toast('Could not start: ' + e, 8000); stopPlayback(); });
      } catch (e) { toast('Player error: ' + e.message, 8000); stopPlayback(); }
    } else {
      videoEl = document.createElement('video');
      videoEl.src = item.url; videoEl.autoplay = true;
      videoEl.style.cssText = 'position:absolute;left:0;top:0;width:1920px;height:1080px;background:#000';
      videoEl.ontimeupdate = function () { updateOsd(videoEl.currentTime * 1000); persist(videoEl.currentTime * 1000); };
      videoEl.onended = stopPlayback;
      document.body.appendChild(videoEl); showOsd(item.title);
    }
  }
  function duration() {
    try { return hasAv ? webapis.avplay.getDuration() : (videoEl ? videoEl.duration * 1000 : 0); } catch (e) { return 0; }
  }
  function updateOsd(ms) {
    var d = duration();
    $('osd-fill').style.width = d ? Math.min(100, ms / d * 100) + '%' : '0';
    $('osd-time').textContent = fmtTime(ms) + ' / ' + fmtTime(d);
  }
  function persist(ms) {
    var now = Date.now();
    if (state.playing && now - state.lastSave > 10000) { state.lastSave = now; save('nastv.pos.' + state.playing.url, Math.floor(ms)); }
  }
  function showOsd(title) {
    if (title) $('osd-title').textContent = title;
    $('osd').classList.remove('hidden');
    clearTimeout(state.osdTimer);
    state.osdTimer = setTimeout(function () { $('osd').classList.add('hidden'); }, 5000);
  }
  function togglePause() {
    try {
      if (hasAv) { var s = webapis.avplay.getState(); if (s === 'PLAYING') webapis.avplay.pause(); else webapis.avplay.play(); }
      else if (videoEl) { if (videoEl.paused) videoEl.play(); else videoEl.pause(); }
    } catch (e) {}
    showOsd();
  }
  function skip(ms) {
    try {
      if (hasAv) { if (ms > 0) webapis.avplay.jumpForward(ms); else webapis.avplay.jumpBackward(-ms); }
      else if (videoEl) videoEl.currentTime += ms / 1000;
    } catch (e) {}
    showOsd();
  }
  function stopPlayback() {
    try { if (hasAv) { webapis.avplay.stop(); webapis.avplay.close(); } } catch (e) {}
    if (videoEl) { videoEl.pause(); videoEl.remove(); videoEl = null; }
    state.playing = null; show('browser'); renderList();
  }

  /* ---------- remote control ---------- */
  document.addEventListener('keydown', function (e) {
    var k = e.keyCode;
    if (state.mode === 'play') {
      if (k === K.BACK || k === K.STOP || k === K.ESC) { stopPlayback(); e.preventDefault(); }
      else if (k === K.ENTER || k === K.PLAYPAUSE || k === K.PLAY || k === K.PAUSE) { togglePause(); e.preventDefault(); }
      else if (k === K.RIGHT || k === K.FF) { skip(30000); e.preventDefault(); }
      else if (k === K.LEFT || k === K.RW) { skip(-10000); e.preventDefault(); }
      else if (k === K.UP || k === K.DOWN) { showOsd(); e.preventDefault(); }
      return;
    }
    if (state.mode === 'browser') {
      if (k === K.DOWN) { state.sel = Math.min(state.items.length - 1, state.sel + 1); renderList(); e.preventDefault(); }
      else if (k === K.UP) { state.sel = Math.max(0, state.sel - 1); renderList(); e.preventDefault(); }
      else if (k === K.RIGHT) { state.sel = Math.min(state.items.length - 1, state.sel + 8); renderList(); e.preventDefault(); }
      else if (k === K.LEFT) { state.sel = Math.max(0, state.sel - 8); renderList(); e.preventDefault(); }
      else if (k === K.ENTER) {
        var it = state.items[state.sel];
        if (it) {
          if (it.type === 'dir') { state.stack[state.stack.length - 1].sel = state.sel; openDir(it.id, it.title); }
          else play(it);
        }
        e.preventDefault();
      }
      else if (k === K.BACK || k === K.ESC) { back(); e.preventDefault(); }
      return;
    }
    /* settings */
    if (k === K.DOWN) { focusField(state.focusIdx + 1); e.preventDefault(); }
    else if (k === K.UP) { focusField(state.focusIdx - 1); e.preventDefault(); }
    else if (k === K.ENTER && state.focusIdx === 3) { connect(); e.preventDefault(); }
    else if (k === K.BACK) {
      try { if (window.tizen) tizen.application.getCurrentApplication().exit(); } catch (x) {}
    }
  });

  /* ---------- start ---------- */
  try {
    if (window.tizen && tizen.tvinputdevice) {
      ['MediaPlay', 'MediaPause', 'MediaPlayPause', 'MediaStop', 'MediaFastForward', 'MediaRewind'].forEach(function (n) {
        try { tizen.tvinputdevice.registerKey(n); } catch (e) {}
      });
    }
  } catch (e) {}
  $('host').value = cfg.host; $('port').value = cfg.port; $('desc').value = cfg.desc;
  show('settings'); focusField(cfg.host ? 3 : 0);
  if (cfg.host) { $('msg').style.color = '#9aa0a6'; $('msg').textContent = 'Press OK on Connect to reconnect to ' + cfg.host + '.'; }

  /* QA bridge: lets nastv-qa.js reload the current folder after a network retry. */
  window.NasTV = {
    reloadCurrent: function () {
      var cur = state.stack[state.stack.length - 1];
      if (cur) openDir(cur.id, cur.name, cur.sel || 0, true);
    }
  };
})();
