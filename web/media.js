'use strict';
/*
 * HTTP delivery for a file the Files browser already listed.
 * The TV requests /api/media/<id> on this server. The id is an opaque token.
 * Nothing here accepts a URL, a filesystem path, or a WebDAV credential from the client.
 */
const { loadShareConfig, createShare, safeShareError } = require('./share.js');
const { openMediaId } = require('./mediaid.js');

const STATUS = {
  'file not found': 404,
  'file share is not configured': 404,
  'unsupported media type': 415,
};

function json(res, code, obj) {
  const b = JSON.stringify(obj);
  res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(b);
}

function fail(res, e) {
  if (res.headersSent || res.writableEnded) return;
  const msg = safeShareError(e);
  json(res, STATUS[msg] || 400, { error: msg });
}

function contentDisposition(name) {
  const base = String(name || 'video').replace(/[\r\n"]/g, '');
  const safe = base.replace(/[^\w.\- ()[\]]+/g, '_').slice(0, 180) || 'video';
  return 'inline; filename="' + safe + '"';
}

/*
 * One range only. A multi-range header is answered with its first range.
 * multipart/byteranges is not produced. An unsatisfiable range is an error
 * so the caller can send 416.
 */
function parseByteRange(header, size) {
  const total = Number(size);
  if (!Number.isFinite(total) || total < 0 || !Number.isSafeInteger(total)) return { error: 416 };
  if (header == null || header === '') {
    if (total === 0) return { start: 0, end: -1, partial: false, empty: true };
    return { start: 0, end: total - 1, partial: false, empty: false };
  }
  const raw = String(header).trim();
  const eq = raw.indexOf('=');
  if (eq < 0 || raw.slice(0, eq).trim().toLowerCase() !== 'bytes') return { error: 416 };
  const spec = raw.slice(eq + 1).split(',')[0].trim();
  const m = /^(\d*)-(\d*)$/.exec(spec);
  if (!m || (m[1] === '' && m[2] === '')) return { error: 416 };
  if (total === 0) return { error: 416 };
  let start;
  let end;
  if (m[1] === '') {
    const suffix = Number(m[2]);
    if (!Number.isSafeInteger(suffix) || suffix <= 0) return { error: 416 };
    if (suffix >= total) { start = 0; end = total - 1; }
    else { start = total - suffix; end = total - 1; }
  } else {
    start = Number(m[1]);
    end = m[2] === '' ? total - 1 : Number(m[2]);
    if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end)) return { error: 416 };
    if (start < 0 || start >= total || start > end) return { error: 416 };
    if (end >= total) end = total - 1;
  }
  return { start, end, partial: true, empty: false };
}

function parseMediaPath(pathname) {
  const m = /^\/api\/media\/([^/]+)(?:\/(sub|caption)(\.srt)?(?:\/(\d+))?)?$/.exec(pathname || '');
  if (!m) return null;
  let id = m[1];
  try { id = decodeURIComponent(id); } catch (e) { return null; }
  return {
    id,
    sub: m[2] === 'sub',
    caption: m[2] === 'caption',
    index: m[4] == null ? 0 : Number(m[4]),
  };
}

async function buildFilesCommand(body) {
  const b = body || {};
  if (b.url || b.sub || b.subs) throw new Error('invalid playback request');
  const token = String(b.id || '');
  const rel = openMediaId(token);
  const share = createShare(loadShareConfig());
  const info = await share.lookupVideo(rel);
  const rawStart = b.startAt != null && b.startAt !== '' ? b.startAt : b.start;
  let start = Number(rawStart);
  if (!Number.isFinite(start) || start < 0) start = 0;
  const subs = info.subs.slice(0, 8).map((_, i) => ({
    url: '/api/media/' + token + (i === 0 ? '/sub' : '/sub/' + i),
    label: i === 0 ? 'Subtitles' : 'Subtitles ' + (i + 1),
  }));
  const cmd = {
    cmd: 'load',
    url: '/api/media/' + token,
    subMode: 'direct',
    title: info.title,
    start,
    startAt: start,
  };
  if (subs.length) {
    cmd.subs = subs;
    cmd.sub = subs[0].url;
  }
  return cmd;
}

async function handleMedia(req, res, u, srtToVtt) {
  if (req.method !== 'GET' && req.method !== 'HEAD') return json(res, 405, { error: 'read only' });
  const parsed = parseMediaPath(u.pathname);
  if (!parsed) return json(res, 400, { error: 'invalid file identifier' });
  const ac = new AbortController();
  let stream = null;
  const onClose = () => {
    if (!res.writableFinished) {
      ac.abort();
      if (stream && !stream.destroyed) stream.destroy();
    }
  };
  res.on('close', onClose);
  try {
    const rel = openMediaId(parsed.id);
    const share = createShare(loadShareConfig());
    if (parsed.sub || parsed.caption) {
      const text = await share.readSubtitle(rel, parsed.index);
      // The TV browser wants WebVTT. A DLNA renderer (Samsung CaptionInfoEx)
      // wants the sidecar .srt itself, so /caption.srt is not converted.
      const body = parsed.caption ? String(text || '').replace(/^﻿/, '') : srtToVtt(text);
      const type = parsed.caption ? 'application/x-subrip; charset=utf-8' : 'text/vtt; charset=utf-8';
      res.writeHead(200, {
        'Content-Type': type,
        'Content-Length': Buffer.byteLength(body),
        'Cache-Control': 'no-store',
        'X-Content-Type-Options': 'nosniff',
      });
      if (req.method === 'HEAD') return res.end();
      return res.end(body);
    }
    const info = await share.lookupVideo(rel);
    const range = parseByteRange(req.headers.range, info.size);
    if (range.error) {
      res.writeHead(416, {
        'Content-Type': info.mime,
        'Accept-Ranges': 'bytes',
        'Content-Range': 'bytes */' + info.size,
        'X-Content-Type-Options': 'nosniff',
      });
      return res.end();
    }
    const len = range.empty ? 0 : (range.end - range.start + 1);
    const headers = {
      'Content-Type': info.mime,
      'Content-Length': String(len),
      'Accept-Ranges': 'bytes',
      'Cache-Control': 'private',
      'X-Content-Type-Options': 'nosniff',
      'Content-Disposition': contentDisposition(info.name),
    };
    if (range.partial) headers['Content-Range'] = 'bytes ' + range.start + '-' + range.end + '/' + info.size;
    if (req.method === 'HEAD' || range.empty) {
      res.writeHead(range.partial ? 206 : 200, headers);
      return res.end();
    }
    try {
      stream = await share.openVideo(rel, range.start, range.end, ac.signal);
    } catch (e) {
      if (ac.signal.aborted || res.writableEnded) return;
      throw e;
    }
    if (ac.signal.aborted || res.writableEnded || res.headersSent) {
      if (stream && !stream.destroyed) stream.destroy();
      return;
    }
    res.writeHead(range.partial ? 206 : 200, headers);
    stream.on('error', () => { if (!res.destroyed) res.destroy(); });
    stream.pipe(res);
  } catch (e) {
    if (ac.signal.aborted || res.headersSent || res.writableEnded) return;
    fail(res, e);
  }
}

module.exports = { handleMedia, buildFilesCommand, parseByteRange, parseMediaPath, contentDisposition };
