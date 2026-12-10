#!/usr/bin/env node
'use strict';
/*
 * NasTV web server. Zero dependencies, Node 18+.
 *
 * Why a server at all: a browser page cannot do SSDP (UDP) and cannot POST SOAP to a
 * DLNA server (no CORS headers). This process does discovery, Browse and DIDL parsing
 * on the LAN and hands the page clean JSON. It also relays remote-control commands from
 * the phone page to the TV page (player.html) over Server-Sent Events. It also lists a
 * read-only file share (a mounted folder or WebDAV); see share.js. For Files
 * playback it also streams the chosen video to the TV page. The phone only
 * sends an opaque id. See media.js.
 *
 * LAN use only. There is no login. Do not expose this port to the internet.
 */
const http = require('http');
const dgram = require('dgram');
const os = require('os');
const fs = require('fs');
const path = require('path');
const { assertLan } = require('./lan.js');
const { loadShareConfig, createShare, safeShareError } = require('./share.js');
const { handleMedia, buildFilesCommand } = require('./media.js');

const PORT = Number(process.env.PORT) || 8080;
const PUBLIC_DIR = path.join(__dirname, 'public');
const DESC_PATHS = ['/dev0/desc.xml', '/rootDesc.xml', '/DeviceDescription.xml', '/description.xml',
  '/desc.xml', '/upnpdevicedesc.xml', '/'];

/* ---------- helpers ---------- */

function unesc(s) {
  return String(s == null ? '' : s)
    .replace(/&#x([0-9a-f]+);/gi, (_, h) => String.fromCodePoint(parseInt(h, 16)))
    .replace(/&#(\d+);/g, (_, d) => String.fromCodePoint(parseInt(d, 10)))
    .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&apos;/g, "'")
    .replace(/&amp;/g, '&');
}
function esc(s) {
  return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
}
function tag(s, name) {
  const m = new RegExp('<' + name + '\\b[^>]*>([\\s\\S]*?)</' + name + '>', 'i').exec(s || '');
  return m ? m[1] : null;
}
function attrs(s) {
  const o = {};
  const re = /([\w:.-]+)\s*=\s*(["'])(.*?)\2/g;
  let m;
  while ((m = re.exec(s || ''))) o[m[1]] = unesc(m[3]);
  return o;
}

async function getText(url, ms) {
  const r = await fetch(url, { signal: AbortSignal.timeout(ms || 4000) });
  if (!r.ok) throw new Error('HTTP ' + r.status);
  return r.text();
}

/* ---------- UPnP ---------- */

async function describe(location) {
  const u = assertLan(location);
  const xml = await getText(u.href);
  const base = (tag(xml, 'URLBase') || '').trim() || u.href;
  const re = /<service>([\s\S]*?)<\/service>/gi;
  let m;
  while ((m = re.exec(xml))) {
    const st = (tag(m[1], 'serviceType') || '').trim();
    if (/:service:ContentDirectory:/i.test(st)) {
      const ctl = new URL((tag(m[1], 'controlURL') || '').trim(), base).href;
      assertLan(ctl);
      return { name: unesc((tag(xml, 'friendlyName') || u.hostname).trim()), ctl, st, host: u.hostname };
    }
  }
  return null;
}

async function probe(host, port) {
  for (const p of DESC_PATHS) {
    try {
      const d = await describe('http://' + host + ':' + port + p);
      if (d) return d;
    } catch (e) { /* try next path */ }
  }
  return null;
}

function ssdpSearch(ms) {
  const msg = Buffer.from(['M-SEARCH * HTTP/1.1', 'HOST: 239.255.255.250:1900', 'MAN: "ssdp:discover"', 'MX: 2',
    'ST: urn:schemas-upnp-org:device:MediaServer:1', '', ''].join('\r\n'));
  const addrs = [];
  for (const list of Object.values(os.networkInterfaces())) {
    for (const i of list || []) if (i.family === 'IPv4' && !i.internal) addrs.push(i.address);
  }
  return new Promise((resolve) => {
    const found = new Set();
    const socks = [];
    for (const addr of addrs) {
      const s = dgram.createSocket({ type: 'udp4', reuseAddr: true });
      socks.push(s);
      s.on('error', () => {});
      s.on('message', (buf) => {
        const m = /^location:\s*(.+)$/im.exec(buf.toString());
        if (m) found.add(m[1].trim());
      });
      s.bind(0, addr, () => {
        try { s.setMulticastInterface(addr); s.setMulticastTTL(2); s.send(msg, 1900, '239.255.255.250'); } catch (e) { /* ignore */ }
      });
    }
    setTimeout(() => {
      socks.forEach((s) => { try { s.close(); } catch (e) { /* ignore */ } });
      resolve([...found]);
    }, ms);
  });
}

async function discover() {
  const locations = await ssdpSearch(2500);
  const out = new Map();
  await Promise.all(locations.map(async (loc) => {
    try { const d = await describe(loc); if (d) out.set(d.ctl, d); } catch (e) { /* skip */ }
  }));
  return [...out.values()];
}

async function browseOnce(ctl, st, id, start, count) {
  const body = '<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" ' +
    's:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:Browse xmlns:u="' + esc(st) + '">' +
    '<ObjectID>' + esc(id) + '</ObjectID><BrowseFlag>BrowseDirectChildren</BrowseFlag><Filter>*</Filter>' +
    '<StartingIndex>' + start + '</StartingIndex><RequestedCount>' + count + '</RequestedCount>' +
    '<SortCriteria></SortCriteria></u:Browse></s:Body></s:Envelope>';
  const r = await fetch(assertLan(ctl).href, {
    method: 'POST',
    headers: { 'Content-Type': 'text/xml; charset="utf-8"', SOAPACTION: '"' + st + '#Browse"' },
    body,
    signal: AbortSignal.timeout(10000),
  });
  const text = await r.text();
  if (!r.ok) throw new Error('Browse failed: HTTP ' + r.status);
  return {
    didl: unesc(tag(text, 'Result') || ''),
    returned: parseInt(tag(text, 'NumberReturned') || '0', 10) || 0,
    total: parseInt(tag(text, 'TotalMatches') || '0', 10) || 0,
  };
}

const SUB_MIME = /(subrip|srt|x-subtitle|smi|text\/plain)/i;

function parseDidl(didl) {
  const out = [];
  const re = /<(container|item)\b([^>]*?)(?:\/>|>([\s\S]*?)<\/\1>)/g;
  let m;
  while ((m = re.exec(didl))) {
    const a = attrs(m[2]);
    const inner = m[3] || '';
    const title = unesc(tag(inner, 'dc:title') || '(untitled)');
    if (m[1] === 'container') { out.push({ type: 'dir', id: a.id, title }); continue; }
    const cls = tag(inner, 'upnp:class') || '';
    const kind = /videoItem/i.test(cls) ? 'video' : /audioItem/i.test(cls) ? 'audio' : null;
    if (!kind) continue;
    let media = null, sub = null;
    const rr = /<res\b([^>]*)>([\s\S]*?)<\/res>/g;
    let r;
    while ((r = rr.exec(inner))) {
      const ra = attrs(r[1]);
      const url = unesc(r[2]).trim();
      const mime = (ra.protocolInfo || '').split(':')[2] || '';
      if (!url) continue;
      if (/^(video|audio)\//i.test(mime)) {
        if (!media) media = { url, mime, size: Number(ra.size) || 0, duration: ra.duration || '' };
      } else if (!sub && (SUB_MIME.test(mime) || /\.(srt|sub)(\?|$)/i.test(url))) {
        sub = url;
      }
    }
    const cap = tag(inner, 'sec:CaptionInfoEx') || tag(inner, 'sec:CaptionInfo');
    if (!sub && cap && /^https?:/i.test(unesc(cap).trim())) sub = unesc(cap).trim();
    if (!media) continue;
    out.push({ type: kind, id: a.id, title, url: media.url, mime: media.mime, size: media.size,
      duration: media.duration, sub });
  }
  return out;
}

async function browse(ctl, st, id) {
  const items = [];
  let start = 0;
  for (let guard = 0; guard < 20; guard++) {
    const r = await browseOnce(ctl, st, id, start, 300);
    items.push(...parseDidl(r.didl));
    start += r.returned;
    if (!r.returned || start >= r.total) break;
  }
  return items;
}

function srtToVtt(srt) {
  const t = srt.replace(/^﻿/, '').replace(/\r\n?/g, '\n')
    .replace(/(\d{2}:\d{2}:\d{2}),(\d{3})/g, '$1.$2');
  return 'WEBVTT\n\n' + t;
}

/* ---------- remote control (phone page -> TV page) ---------- */

const clients = new Set(); // { res, role }
let playerStatus = { online: false, title: '', pos: 0, dur: 0, paused: true, ended: false, error: '' };

function sse(res, event, data) {
  res.write('event: ' + event + '\ndata: ' + JSON.stringify(data) + '\n\n');
}
function broadcast(event, data, role) {
  for (const c of clients) if (!role || c.role === role) sse(c.res, event, data);
}
function playerOnline() {
  for (const c of clients) if (c.role === 'player') return true;
  return false;
}

/* ---------- HTTP ---------- */

const MIME = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8', '.png': 'image/png', '.svg': 'image/svg+xml',
  '.json': 'application/json', '.webmanifest': 'application/manifest+json' };

function json(res, code, obj) {
  const b = JSON.stringify(obj);
  res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(b);
}
function readBody(req) {
  return new Promise((resolve, reject) => {
    let n = 0; const chunks = [];
    req.on('data', (c) => { n += c.length; if (n > 65536) { reject(new Error('too large')); req.destroy(); } else chunks.push(c); });
    req.on('end', () => { try { resolve(JSON.parse(Buffer.concat(chunks).toString() || '{}')); } catch (e) { reject(new Error('bad json')); } });
    req.on('error', reject);
  });
}

async function handleApi(req, res, u) {
  const q = u.searchParams;
  if (u.pathname === '/api/discover') return json(res, 200, { servers: await discover() });
  if (u.pathname === '/api/probe') {
    const host = q.get('host') || '', port = parseInt(q.get('port') || '0', 10);
    assertLan('http://' + host + ':' + port + '/');
    const d = await probe(host, port);
    return d ? json(res, 200, { server: d }) : json(res, 404, { error: 'No DLNA ContentDirectory found at that address' });
  }
  if (u.pathname === '/api/browse') {
    const ctl = q.get('ctl') || '';
    const st = q.get('st') || 'urn:schemas-upnp-org:service:ContentDirectory:1';
    return json(res, 200, { items: await browse(ctl, st, q.get('id') || '0') });
  }
  if (u.pathname === '/api/events') {
    const role = q.get('role') === 'player' ? 'player' : 'controller';
    res.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-cache', Connection: 'keep-alive' });
    const c = { res, role };
    clients.add(c);
    if (role === 'player') { playerStatus = { ...playerStatus, online: true }; broadcast('status', playerStatus, 'controller'); }
    sse(res, 'status', { ...playerStatus, online: playerOnline() });
    const ka = setInterval(() => res.write(': ka\n\n'), 25000);
    req.on('close', () => {
      clearInterval(ka); clients.delete(c);
      if (role === 'player' && !playerOnline()) {
        playerStatus = { ...playerStatus, online: false };
        broadcast('status', playerStatus, 'controller');
      }
    });
    return;
  }
  if (u.pathname === '/api/cmd' && req.method === 'POST') {
    const b = await readBody(req);
    const ok = ['load', 'pause', 'resume', 'toggle', 'seek', 'seekto', 'stop', 'volume'].includes(b.cmd);
    if (!ok) return json(res, 400, { error: 'unknown cmd' });
    if (b.cmd === 'load') {
      if (b.source != null && b.source !== '') {
        if (b.source !== 'files') return json(res, 400, { error: 'invalid playback request' });
        let cmd;
        try { cmd = await buildFilesCommand(b); } catch (e) {
          const msg = safeShareError(e);
          const code = msg === 'file not found' || msg === 'file share is not configured' ? 404
            : msg === 'unsupported media type' ? 415 : 400;
          return json(res, code, { error: msg });
        }
        playerStatus = { ...playerStatus, title: cmd.title, pos: 0, dur: 0, paused: false, ended: false, error: '' };
        broadcast('cmd', cmd, 'player');
        return json(res, 200, { ok: true, playerOnline: playerOnline() });
      }
      assertLan(b.url);
      if (b.sub) assertLan(b.sub);
      playerStatus = { ...playerStatus, title: String(b.title || ''), pos: 0, dur: 0, paused: false, ended: false, error: '' };
    }
    broadcast('cmd', b, 'player');
    return json(res, 200, { ok: true, playerOnline: playerOnline() });
  }
  if (u.pathname === '/api/status' && req.method === 'POST') {
    const b = await readBody(req);
    playerStatus = { ...playerStatus, online: true, pos: +b.pos || 0, dur: +b.dur || 0, paused: !!b.paused,
      ended: !!b.ended, error: String(b.error || ''), title: b.title != null ? String(b.title) : playerStatus.title };
    broadcast('status', playerStatus, 'controller');
    return json(res, 200, { ok: true });
  }
  if (u.pathname === '/api/sub') {
    const src = assertLan(q.get('u') || '');
    const txt = await getText(src.href, 8000);
    res.writeHead(200, { 'Content-Type': 'text/vtt; charset=utf-8', 'Cache-Control': 'no-store' });
    return res.end(srtToVtt(txt));
  }
  if (u.pathname === '/api/files' || u.pathname === '/api/files/raw') return handleFiles(req, res, u);
  if (u.pathname.startsWith('/api/media/')) return handleMedia(req, res, u, srtToVtt);
  return json(res, 404, { error: 'not found' });
}

// Read-only file share. Settings are loaded per request and are not logged or returned.
async function handleFiles(req, res, u) {
  if (req.method !== 'GET') return json(res, 405, { error: 'read only' });
  try {
    const share = createShare(loadShareConfig());
    if (u.pathname === '/api/files/raw') {
      if (!share.configured) return json(res, 404, { error: 'file share is not configured' });
      const img = await share.readImage(u.searchParams.get('path') || '');
      const name = String(img.name || 'image').replace(/["\r\n]/g, '');
      res.writeHead(200, {
        'Content-Type': img.mime,
        'Content-Length': img.data.length,
        'Cache-Control': 'no-store',
        'X-Content-Type-Options': 'nosniff',
        'Content-Disposition': 'inline; filename="' + name + '"',
      });
      return res.end(img.data);
    }
    const sort = u.searchParams.get('sort') || 'name';
    const descRaw = u.searchParams.get('desc');
    const desc = descRaw == null || descRaw === '' ? undefined : (descRaw === '1' || descRaw === 'true');
    return json(res, 200, await share.list(u.searchParams.get('path') || '', sort, desc));
  } catch (e) {
    return json(res, 400, { error: safeShareError(e) });
  }
}

function serveStatic(req, res, u) {
  let p = decodeURIComponent(u.pathname);
  if (p === '/') p = '/index.html';
  if (p === '/tv') p = '/player.html';
  const file = path.join(PUBLIC_DIR, path.normalize(p));
  if (!file.startsWith(PUBLIC_DIR + path.sep)) { res.writeHead(403); return res.end(); }
  fs.readFile(file, (err, data) => {
    if (err) { res.writeHead(404); return res.end('Not found'); }
    res.writeHead(200, { 'Content-Type': MIME[path.extname(file)] || 'application/octet-stream', 'Cache-Control': 'no-cache' });
    res.end(data);
  });
}

const server = http.createServer(async (req, res) => {
  try {
    const u = new URL(req.url, 'http://x');
    if (u.pathname.startsWith('/api/')) await handleApi(req, res, u);
    else serveStatic(req, res, u);
  } catch (e) {
    if (!res.headersSent) json(res, 400, { error: String(e.message || e) });
    else res.end();
  }
});

if (require.main === module) {
  server.listen(PORT, '0.0.0.0', () => {
    const ips = [];
    for (const list of Object.values(os.networkInterfaces())) {
      for (const i of list || []) if (i.family === 'IPv4' && !i.internal) ips.push(i.address);
    }
    console.log('NasTV web is running (LAN only, no login).');
    for (const ip of ips) {
      console.log('  Phone / controller : http://' + ip + ':' + PORT + '/');
      console.log('  TV browser (player): http://' + ip + ':' + PORT + '/tv');
    }
  });
}

module.exports = { server, parseDidl, srtToVtt, assertLan, describe, browse };
