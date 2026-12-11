'use strict';
/*
 * Continue watching, kept on the phone. The TV only receives startAt.
 * A Files item is keyed by a hash of its share-relative path. A DLNA item
 * is keyed by its id. Nothing here is a media URL the phone could play.
 */
(function (root, factory) {
  var api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.NastvProgress = api;
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  var CONTINUE_AFTER = 30;
  var WATCHED_RATIO = 0.9;
  var URL_KEYS = ['url', 'sub', 'subs', 'path', 'uri', 'src', 'location', 'av', 'rc', 'currentURI'];

  function hash(s) {
    var h = 2166136261;
    var str = String(s || '');
    for (var i = 0; i < str.length; i++) {
      h ^= str.charCodeAt(i);
      h = Math.imul(h, 16777619);
    }
    return (h >>> 0).toString(16);
  }

  function keyFor(source, id) {
    return String(source || '') + ':' + hash(id);
  }

  function note(prev, positionSec, durationSec, now) {
    var pos = Number(positionSec);
    var dur = Number(durationSec);
    if (!isFinite(pos) || pos < 0) pos = 0;
    if (!isFinite(dur) || dur < 0) dur = 0;
    var watched = !!(prev && prev.watched);
    if (dur > 0 && pos / dur >= WATCHED_RATIO) watched = true;
    return {
      positionSec: Math.floor(pos),
      durationSec: dur > 0 ? Math.floor(dur) : ((prev && prev.durationSec) || 0),
      updatedAt: now || 0,
      watched: watched,
      title: (prev && prev.title) || '',
      source: (prev && prev.source) || '',
      ref: (prev && prev.ref) || '',
      url: (prev && prev.source === 'dlna' && prev.url) || '',
    };
  }

  function inProgress(entry) {
    if (!entry || entry.watched) return false;
    var pos = Number(entry.positionSec) || 0;
    var dur = Number(entry.durationSec) || 0;
    if (pos <= CONTINUE_AFTER) return false;
    if (dur > 0 && pos / dur >= WATCHED_RATIO) return false;
    return true;
  }

  function continueWatching(entries) {
    var list = [];
    var src = entries || [];
    for (var i = 0; i < src.length; i++) if (inProgress(src[i])) list.push(src[i]);
    list.sort(function (a, b) {
      var d = (b.updatedAt || 0) - (a.updatedAt || 0);
      if (d) return d;
      return String(a.title || '').toLowerCase() < String(b.title || '').toLowerCase() ? -1 : 1;
    });
    return list;
  }

  function mark(entry, watched, now) {
    var next = note(entry, entry && entry.positionSec, entry && entry.durationSec, now);
    next.watched = !!watched;
    if (entry) {
      next.title = entry.title || '';
      next.source = entry.source || '';
      next.ref = entry.ref || '';
      next.url = entry.source === 'dlna' ? (entry.url || '') : '';
    }
    return next;
  }

  function clock(seconds) {
    var s = Math.floor(Math.max(0, Number(seconds) || 0));
    var h = Math.floor(s / 3600);
    s -= h * 3600;
    var m = Math.floor(s / 60);
    var sec = s - m * 60;
    var pad = function (n) { return n < 10 ? '0' + n : String(n); };
    if (h > 0) return h + ':' + pad(m) + ':' + pad(sec);
    return m + ':' + pad(sec);
  }

  function stoppedAt(seconds) {
    return 'Stopped at ' + clock(seconds);
  }

  function filesLoad(body) {
    var b = body || {};
    for (var i = 0; i < URL_KEYS.length; i++) {
      if (b[URL_KEYS[i]]) throw new Error('invalid playback request');
    }
    var target = b.target;
    if (target === 'phone' || target === 'local') throw new Error('files cannot play on this phone');
    if (target !== 'tv' && target !== 'dlna') throw new Error('invalid playback request');
    if (/^[a-z][a-z0-9+.-]*:\/\//i.test(String(b.id || ''))) throw new Error('invalid playback request');
    if (!b.id) throw new Error('invalid playback request');
    var startAt = Number(b.startAt);
    if (!isFinite(startAt) || startAt < 0) startAt = 0;
    return {
      cmd: 'load',
      source: 'files',
      id: String(b.id),
      target: target,
      startAt: startAt,
      start: startAt,
    };
  }

  return {
    CONTINUE_AFTER: CONTINUE_AFTER,
    WATCHED_RATIO: WATCHED_RATIO,
    hash: hash,
    keyFor: keyFor,
    note: note,
    inProgress: inProgress,
    continueWatching: continueWatching,
    mark: mark,
    clock: clock,
    stoppedAt: stoppedAt,
    filesLoad: filesLoad,
  };
});
