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
 * sends an opaque id. See media.js. A DLNA MediaRenderer is a third screen:
 * the server builds the media address and sends SOAP itself. See renderer.js.
 *
 * LAN use only. There is no login. Do not expose this port to the internet.
 */
const http = require('http');
const dgram = require('dgram');
const os = require('os');
const fs = require('fs');
const path = require('path');
const { assertLan } = require('./lan.js');
const { loadShareConfig, createShare, safeShareError, PUBLIC_ERRORS } = require('./share.js');
const { handleMedia, buildFilesCommand } = require('./media.js');
const { openMediaId } = require('./mediaid.js');
const renderer = require('./renderer.js');

const PORT = Number(process.env.PORT) || 8080;
const PUBLIC_DIR = path.join(__dirname, 'public');
const DESC_PATHS = ['/dev0/desc.xml', '/rootDesc.xml', '/DeviceDescription.xml', '/description.xml',
  '/desc.xml', '/upnpdevicedesc.xml', '/'];
const ST_MEDIA_SERVER = 'urn:schemas-upnp-org:device:MediaServer:1';
const ST_MEDIA_RENDERER = 'urn:schemas-upnp-org:device:MediaRenderer:1';
const FILES_URL_KEYS = ['url', 'sub', 'subs', 'av', 'rc', 'src', 'path', 'location', 'uri', 'currentURI'];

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

/*
 * One description document can advertise a media server, a renderer, or both.
 * ContentDirectory is the library. AVTransport and RenderingControl are the
 * screen. Control URLs are resolved against URLBase and refused unless they
 * are private IPv4, same as every other fetch this process makes.
 */
function parseDescription(xml, location) {
  const u = assertLan(location);
  const base = unesc((tag(xml, 'URLBase') || '').trim()) || u.href;
  const name = unesc((tag(xml, 'friendlyName') || u.hostname).trim()) || u.hostname;
  const services = [];
  const re = /<service>([\s\S]*?)<\/service>/gi;
  let m;
  while ((m = re.exec(xml))) {
    const block = m[1];
    const st = unesc((tag(block, 'serviceType') || '').trim());
    const ctlRaw = unesc((tag(block, 'controlURL') || '').trim());
    if (!st || !ctlRaw) continue;
    let ctl;
    try { ctl = new URL(ctlRaw, base).href; } catch (e) { continue; }
    assertLan(ctl);
    services.push({ st, ctl });
  }
  const find = (pattern) => services.find((s) => pattern.test(s.st));
  const cd = find(/:service:ContentDirectory:/i);
  const av = find(/:service:AVTransport:/i);
  const rc = find(/:service:RenderingControl:/i);
  return {
    name,
    host: u.hostname,
    server: cd ? { name, ctl: cd.ctl, st: cd.st, host: u.hostname } : null,
    renderer: av ? {
      name,
      host: u.hostname,
      av: av.ctl,
      avType: av.st,
      rc: rc ? rc.ctl : '',
      rcType: rc ? rc.st : '',
    } : null,
  };
}

async function describe(location) {
  const u = assertLan(location);
  const xml = await getText(u.href);
  return parseDescription(xml, u.href).server;
}

async function describeRenderer(location) {
  const u = assertLan(location);
  const xml = await getText(u.href);
  return parseDescription(xml, u.href).renderer;
}

async function probe(host, port) {
  return probePaths(host, port, describe);
}

async function probeRenderer(host, port) {
  return probePaths(host, port, describeRenderer);
}

async function probePaths(host, port, read) {
  for (const p of DESC_PATHS) {
    try {
      const d = await read('http://' + host + ':' + port + p);
      if (d) return d;
    } catch (e) { /* try next path */ }
  }
  return null;
}

function ssdpSearchMessage(st) {
  return ['M-SEARCH * HTTP/1.1', 'HOST: 239.255.255.250:1900', 'MAN: "ssdp:discover"', 'MX: 2',
    'ST: ' + st, '', ''].join('\r\n');
}

function ssdpSearch(st, ms) {
  const msg = Buffer.from(ssdpSearchMessage(st));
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

async function discoverWhere(st, pick) {
  const locations = await ssdpSearch(st, 2500);
  const out = new Map();
  await Promise.all(locations.map(async (loc) => {
    try {
      const xml = await getText(assertLan(loc).href);
      const d = pick(parseDescription(xml, loc));
      if (d) out.set(d.ctl || d.av, d);
    } catch (e) { /* skip a device that will not describe itself */ }
  }));
  return [...out.values()];
}

async function discover() {
  return discoverWhere(ST_MEDIA_SERVER, (parsed) => parsed.server);
}

async function discoverRenderers() {
  return discoverWhere(ST_MEDIA_RENDERER, (parsed) => parsed.renderer);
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

/* ---------- remote control (phone page -> TV page or DLNA renderer) ---------- */

const RENDERER_ERRORS = new Set([
  'choose a DLNA renderer first',
  'bad renderer service',
  'invalid playback request',
  'renderer unreachable',
  'renderer rejected the request',
  'renderer has no volume control',
  'bad volume',
  'files cannot play on this phone',
  'playback is on this phone',
  'unknown output',
  'no LAN address',
  'server is not listening',
]);

const clients = new Set(); // { res, role }
let active = { kind: 'tv', name: 'TV browser' };
let outputRev = 0;
let session = null;
let tvPlayback = { title: '', pos: 0, dur: 0, paused: true, ended: false, error: '', volume: null };
let dlnaPlayback = { title: '', pos: 0, dur: 0, paused: true, ended: false, error: '', volume: null, transport: '' };
let pollTimer = null;
let pollBusy = false;
let pollToken = 0;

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
function outputLabel() {
  if (active.kind === 'dlna') return active.name || 'DLNA renderer';
  if (active.kind === 'phone') return 'This phone';
  return 'TV browser';
}
function viewStatus() {
  const src = active.kind === 'dlna' ? dlnaPlayback : tvPlayback;
  return {
    online: playerOnline(),
    title: src.title || '',
    pos: +src.pos || 0,
    dur: +src.dur || 0,
    paused: src.paused !== false,
    ended: !!src.ended,
    error: String(src.error || ''),
    volume: src.volume == null ? null : src.volume,
    transport: src.transport || '',
    output: active.kind,
    outputName: outputLabel(),
    outputKey: active.kind === 'dlna' ? active.av : active.kind,
    outputRev,
  };
}
function publicError(e) {
  const msg = String(e && e.message || '');
  if (PUBLIC_ERRORS.has(msg) || RENDERER_ERRORS.has(msg)) return msg;
  if (msg.startsWith('renderer rejected ')) return msg;
  return 'renderer request failed';
}
function errorCode(msg) {
  if (msg === 'file not found' || msg === 'file share is not configured') return 404;
  if (msg === 'unsupported media type') return 415;
  if (msg === 'playback is on this phone') return 409;
  if (msg === 'renderer unreachable' || msg.startsWith('renderer rejected')) return 502;
  return 400;
}

/*
 * The renderer has to open the file itself. When this process is bound to a
 * single address (the tests bind loopback), advertise that. On 0.0.0.0, pick
 * a private IPv4 on the same subnet as the television when we can.
 */
function lanIPv4s() {
  const ips = [];
  for (const list of Object.values(os.networkInterfaces())) {
    for (const i of list || []) {
      if (!i || i.family !== 'IPv4' || i.internal) continue;
      ips.push(i.address);
    }
  }
  return ips;
}
function advertiseHost(peerHost) {
  const addr = server.address();
  const bound = addr && typeof addr === 'object' ? addr.address : '';
  if (bound && bound !== '0.0.0.0' && bound !== '::') return bound;
  const ips = lanIPv4s();
  const parts = String(peerHost || '').split('.');
  if (parts.length === 4) {
    const prefix = parts.slice(0, 3).join('.') + '.';
    const same = ips.find((ip) => ip.startsWith(prefix));
    if (same) return same;
  }
  if (ips.length) return ips[0];
  if (process.env.NASTV_ALLOW_LOOPBACK === '1') return '127.0.0.1';
  throw new Error('no LAN address');
}
function originFor(peerHost) {
  const addr = server.address();
  const port = addr && addr.port;
  if (!port) throw new Error('server is not listening');
  return 'http://' + advertiseHost(peerHost) + ':' + port;
}

function stopPoll() {
  pollToken++;
  if (pollTimer) clearInterval(pollTimer);
  pollTimer = null;
}
function startPoll() {
  stopPoll();
  if (active.kind !== 'dlna') return;
  const token = ++pollToken;
  const device = active;
  const tick = async () => {
    if (token !== pollToken || active !== device) return;
    if (pollBusy) return;
    pollBusy = true;
    try {
      const pos = await renderer.getPositionInfo(device);
      const tr = await renderer.getTransportInfo(device);
      let volume = dlnaPlayback.volume;
      if (device.rc) {
        try { volume = await renderer.getVolume(device); } catch (e) { /* keep the last value */ }
      }
      if (token !== pollToken || active !== device) return;
      const state = tr.state || '';
      dlnaPlayback = {
        title: (session && session.title) || dlnaPlayback.title || '',
        pos: pos.pos,
        dur: pos.dur,
        paused: state !== 'PLAYING' && state !== 'TRANSITIONING',
        ended: state === 'STOPPED' && pos.dur > 0 && pos.pos >= Math.max(0, pos.dur - 1.5),
        error: '',
        volume,
        transport: state,
      };
      if (session) session.pos = pos.pos;
      broadcast('status', viewStatus(), 'controller');
    } catch (e) {
      if (token !== pollToken || active !== device) return;
      dlnaPlayback = Object.assign({}, dlnaPlayback, { error: 'renderer unreachable', paused: true, transport: 'ERROR' });
      broadcast('status', viewStatus(), 'controller');
    } finally {
      pollBusy = false;
    }
  };
  tick();
  pollTimer = setInterval(tick, 1000);
}
async function quietStopRenderer() {
  const device = active.kind === 'dlna' ? active : null;
  stopPoll();
  if (device) await renderer.stop(device).catch(() => {});
}
function normalizeRenderer(body) {
  const b = body || {};
  const avType = String(b.avType || 'urn:schemas-upnp-org:service:AVTransport:1');
  const rcType = String(b.rcType || 'urn:schemas-upnp-org:service:RenderingControl:1');
  if (!/^urn:schemas-upnp-org:service:AVTransport:\d+$/.test(avType)) throw new Error('bad renderer service');
  if (b.rc && !/^urn:schemas-upnp-org:service:RenderingControl:\d+$/.test(rcType)) throw new Error('bad renderer service');
  const av = assertLan(b.av).href;
  const rc = b.rc ? assertLan(b.rc).href : '';
  let name = String(b.name || 'DLNA renderer').replace(/[\u0000-\u001f]+/g, ' ').trim().slice(0, 80);
  if (!name) name = 'DLNA renderer';
  return { kind: 'dlna', name, av, rc, avType, rcType };
}
function sharedTarget(b) {
  const raw = b.target == null || b.target === '' ? active.kind : b.target;
  if (raw === 'local' || raw === 'phone') return 'phone';
  if (raw === 'dlna' || raw === 'tv') return raw;
  return null;
}
function filesUrlError(b) {
  for (const key of FILES_URL_KEYS) if (b[key]) return 'invalid playback request';
  if (/^[a-z][a-z0-9+.-]*:\/\//i.test(String(b.target || ''))) return 'invalid playback request';
  return '';
}
function startSeconds(value) {
  const n = Number(value);
  return Number.isFinite(n) && n > 0 ? n : 0;
}

async function renderCast(device, item) {
  await renderer.stop(device).catch(() => {});
  await renderer.setAVTransportURI(device, item);
  await renderer.play(device);
  if (item.start > 1) await renderer.seek(device, item.start);
  dlnaPlayback = {
    title: item.title || '',
    pos: item.start || 0,
    dur: dlnaPlayback.dur || 0,
    paused: false,
    ended: false,
    error: '',
    volume: dlnaPlayback.volume,
    transport: 'PLAYING',
  };
  broadcast('status', viewStatus(), 'controller');
  startPoll();
}
async function castFilesToRenderer(sess, startAt) {
  const info = await createShare(loadShareConfig()).lookupVideo(openMediaId(sess.id));
  const origin = originFor(new URL(active.av).hostname);
  const mediaUrl = origin + '/api/media/' + sess.id;
  const captionUrl = info.subs.length ? origin + '/api/media/' + sess.id + '/caption.srt' : '';
  const start = startAt == null ? startSeconds(sess.start) : startSeconds(startAt);
  sess.title = info.title;
  sess.mime = info.mime;
  sess.pos = start;
  sess.start = start;
  await renderCast(active, {
    url: mediaUrl,
    title: info.title,
    mime: info.mime,
    captionUrl,
    kind: 'video',
    start,
  });
}
async function playSessionOnTv(sess) {
  const start = startSeconds(sess.pos != null ? sess.pos : sess.start);
  if (sess.source === 'files') {
    const cmd = await buildFilesCommand({ cmd: 'load', source: 'files', id: sess.id, start });
    sess.title = cmd.title;
    tvPlayback = Object.assign({}, tvPlayback, { title: cmd.title, pos: 0, dur: 0, paused: false, ended: false, error: '' });
    broadcast('cmd', cmd, 'player');
  } else if (sess.url) {
    assertLan(sess.url);
    if (sess.sub) assertLan(sess.sub);
    tvPlayback = Object.assign({}, tvPlayback, { title: sess.title || '', pos: 0, dur: 0, paused: false, ended: false, error: '' });
    broadcast('cmd', { cmd: 'load', url: sess.url, title: sess.title || '', sub: sess.sub || '', start }, 'player');
  }
  broadcast('status', viewStatus(), 'controller');
}
async function playSessionOnRenderer(sess) {
  const start = startSeconds(sess.pos != null ? sess.pos : sess.start);
  if (sess.source === 'files') return castFilesToRenderer(sess, start);
  await renderCast(active, {
    url: sess.url,
    title: sess.title,
    mime: sess.mime,
    captionUrl: sess.sub || '',
    kind: sess.kind || 'video',
    start,
  });
}
async function setOutput(body) {
  const b = body || {};
  const kind = b.kind === 'local' ? 'phone' : b.kind;
  if (kind === 'phone') {
    if (session && session.source === 'files') throw new Error('files cannot play on this phone');
    if (b.url) {
      assertLan(b.url);
      if (b.sub) assertLan(b.sub);
      const start = startSeconds(b.start);
      session = {
        source: 'dlna', url: String(b.url), title: String(b.title || '').slice(0, 180),
        sub: b.sub ? String(b.sub) : '', mime: String(b.mime || ''),
        kind: b.mediaKind === 'audio' ? 'audio' : 'video', pos: start, start,
      };
    }
    const local = session && session.source === 'dlna' ? {
      url: session.url, title: session.title, sub: session.sub || '', mime: session.mime || '',
      kind: session.kind || 'video', start: session.pos || 0,
    } : null;
    await quietStopRenderer();
    if (playerOnline()) broadcast('cmd', { cmd: 'stop' }, 'player');
    active = { kind: 'phone', name: 'This phone' };
    outputRev++;
    tvPlayback = {
      title: session ? session.title : '',
      pos: session ? session.pos : 0,
      dur: 0, paused: !session, ended: false, error: '', volume: tvPlayback.volume,
    };
    broadcast('status', viewStatus(), 'controller');
    return { local };
  }
  if (kind === 'tv') {
    const prev = active.kind;
    await quietStopRenderer();
    active = { kind: 'tv', name: 'TV browser' };
    outputRev++;
    if (session && prev !== 'tv') await playSessionOnTv(session);
    else broadcast('status', viewStatus(), 'controller');
    return {};
  }
  if (kind === 'dlna') {
    const next = normalizeRenderer(b);
    const same = active.kind === 'dlna' && active.av === next.av;
    if (active.kind === 'dlna' && !same) await renderer.stop(active).catch(() => {});
    if (!same && (active.kind === 'tv' || active.kind === 'phone') && session && playerOnline()) {
      broadcast('cmd', { cmd: 'stop' }, 'player');
    }
    active = next;
    outputRev++;
    if (session && !same) await playSessionOnRenderer(session);
    else if (session && same) {
      startPoll();
      broadcast('status', viewStatus(), 'controller');
    } else {
      stopPoll();
      broadcast('status', viewStatus(), 'controller');
    }
    return {};
  }
  throw new Error('unknown output');
}
async function rendererTransport(b) {
  const device = active;
  if (b.cmd === 'pause') {
    await renderer.pause(device);
    dlnaPlayback.paused = true;
    dlnaPlayback.transport = 'PAUSED_PLAYBACK';
  } else if (b.cmd === 'resume') {
    await renderer.play(device);
    dlnaPlayback.paused = false;
    dlnaPlayback.ended = false;
    dlnaPlayback.transport = 'PLAYING';
  } else if (b.cmd === 'toggle') {
    const st = await renderer.getTransportInfo(device);
    if (st.state === 'PLAYING' || st.state === 'TRANSITIONING') {
      await renderer.pause(device);
      dlnaPlayback.paused = true;
      dlnaPlayback.transport = 'PAUSED_PLAYBACK';
    } else {
      await renderer.play(device);
      dlnaPlayback.paused = false;
      dlnaPlayback.ended = false;
      dlnaPlayback.transport = 'PLAYING';
    }
  } else if (b.cmd === 'stop') {
    await renderer.stop(device);
    session = null;
    dlnaPlayback = {
      title: '', pos: 0, dur: 0, paused: true, ended: false, error: '',
      volume: dlnaPlayback.volume, transport: 'STOPPED',
    };
  } else if (b.cmd === 'seek' || b.cmd === 'seekto') {
    let to = b.cmd === 'seekto' ? Number(b.to) : (Number(dlnaPlayback.pos) || 0) + Number(b.delta || 0);
    if (!Number.isFinite(to) || to < 0) to = 0;
    await renderer.seek(device, to);
    dlnaPlayback.pos = to;
    dlnaPlayback.paused = false;
    if (session) session.pos = to;
  } else if (b.cmd === 'volume') {
    let level;
    if (b.level != null && b.level !== '') level = Number(b.level);
    else if (b.delta != null) level = (dlnaPlayback.volume == null ? 50 : dlnaPlayback.volume) + Number(b.delta) * 100;
    else throw new Error('bad volume');
    dlnaPlayback.volume = await renderer.setVolume(device, level);
  }
  broadcast('status', viewStatus(), 'controller');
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
  if (u.pathname === '/api/hello') return json(res, 200, { app: 'nastv', port: PORT });
  if (u.pathname === '/api/discover') return json(res, 200, { servers: await discover() });
  if (u.pathname === '/api/renderers') return json(res, 200, { renderers: await discoverRenderers() });
  if (u.pathname === '/api/probe') {
    const host = q.get('host') || '', port = parseInt(q.get('port') || '0', 10);
    assertLan('http://' + host + ':' + port + '/');
    const d = await probe(host, port);
    return d ? json(res, 200, { server: d }) : json(res, 404, { error: 'No DLNA ContentDirectory found at that address' });
  }
  if (u.pathname === '/api/probe-renderer') {
    const host = q.get('host') || '', port = parseInt(q.get('port') || '0', 10);
    assertLan('http://' + host + ':' + port + '/');
    const d = await probeRenderer(host, port);
    return d ? json(res, 200, { renderer: d }) : json(res, 404, { error: 'No DLNA MediaRenderer found at that address' });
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
    if (role === 'player') broadcast('status', viewStatus(), 'controller');
    sse(res, 'status', viewStatus());
    const ka = setInterval(() => res.write(': ka\n\n'), 25000);
    req.on('close', () => {
      clearInterval(ka); clients.delete(c);
      if (role === 'player' && !playerOnline()) broadcast('status', viewStatus(), 'controller');
    });
    return;
  }
  if (u.pathname === '/api/output' && req.method === 'POST') {
    const b = await readBody(req);
    try {
      const result = await setOutput(b);
      return json(res, 200, Object.assign({ ok: true, output: active.kind, outputName: outputLabel(), outputRev }, result));
    } catch (e) {
      const msg = publicError(e);
      return json(res, errorCode(msg), { error: msg });
    }
  }
  if (u.pathname === '/api/cmd' && req.method === 'POST') return handleCmd(res, await readBody(req));
  if (u.pathname === '/api/status' && req.method === 'GET') return json(res, 200, viewStatus());
  if (u.pathname === '/api/status' && req.method === 'POST') {
    const b = await readBody(req);
    let volume = tvPlayback.volume;
    if (b.volume != null && b.volume !== '') {
      const n = Math.round(Number(b.volume));
      if (Number.isFinite(n)) volume = Math.max(0, Math.min(100, n));
    }
    tvPlayback = {
      title: b.title != null ? String(b.title) : tvPlayback.title,
      pos: +b.pos || 0,
      dur: +b.dur || 0,
      paused: !!b.paused,
      ended: !!b.ended,
      error: String(b.error || ''),
      volume,
    };
    if (session && active.kind !== 'dlna') session.pos = tvPlayback.pos;
    if (active.kind !== 'dlna') broadcast('status', viewStatus(), 'controller');
    return json(res, 200, { ok: true });
  }
  if (u.pathname === '/api/sub') {
    const src = assertLan(q.get('u') || '');
    const txt = await getText(src.href, 8000);
    res.writeHead(200, { 'Content-Type': 'text/vtt; charset=utf-8', 'Cache-Control': 'no-store' });
    return res.end(srtToVtt(txt));
  }
  if (u.pathname === '/api/files' || u.pathname === '/api/files/raw') return handleFiles(req, res, u);
  if (u.pathname === '/api/library') return handleLibrary(req, res, u);
  if (u.pathname.startsWith('/api/media/')) return handleMedia(req, res, u, srtToVtt);
  return json(res, 404, { error: 'not found' });
}

async function handleCmd(res, b) {
  const ok = ['load', 'pause', 'resume', 'toggle', 'seek', 'seekto', 'stop', 'volume'].includes(b.cmd);
  if (!ok) return json(res, 400, { error: 'unknown cmd' });
  try {
    if (b.cmd === 'load') return await handleLoad(res, b);
    if (active.kind === 'dlna') {
      await rendererTransport(b);
      return json(res, 200, { ok: true, playerOnline: playerOnline(), output: 'dlna' });
    }
    if (active.kind === 'phone') {
      if (b.cmd === 'stop') {
        session = null;
        tvPlayback = { title: '', pos: 0, dur: 0, paused: true, ended: false, error: '', volume: tvPlayback.volume };
        broadcast('status', viewStatus(), 'controller');
        return json(res, 200, { ok: true, playerOnline: playerOnline(), output: 'phone' });
      }
      return json(res, 409, { error: 'playback is on this phone' });
    }
    if (b.cmd === 'stop') {
      session = null;
      tvPlayback = Object.assign({}, tvPlayback, { title: '', pos: 0, dur: 0, paused: true, ended: false, error: '' });
    }
    broadcast('cmd', b, 'player');
    broadcast('status', viewStatus(), 'controller');
    return json(res, 200, { ok: true, playerOnline: playerOnline(), output: 'tv' });
  } catch (e) {
    const msg = publicError(e);
    return json(res, errorCode(msg), { error: msg });
  }
}

async function handleLoad(res, b) {
  if (b.source != null && b.source !== '') {
    if (b.source !== 'files') return json(res, 400, { error: 'invalid playback request' });
    const rejected = filesUrlError(b);
    if (rejected) return json(res, 400, { error: rejected });
    const target = sharedTarget(b);
    if (!target) return json(res, 400, { error: 'invalid playback request' });
    if (target === 'phone') return json(res, 400, { error: 'files cannot play on this phone' });
    let cmd;
    try { cmd = await buildFilesCommand(b); } catch (e) {
      const msg = safeShareError(e);
      return json(res, errorCode(msg), { error: msg });
    }
    const next = { source: 'files', id: String(b.id || ''), title: cmd.title, pos: cmd.start, start: cmd.start };
    if (target === 'dlna') {
      if (active.kind !== 'dlna') return json(res, 400, { error: 'choose a DLNA renderer first' });
      session = next;
      try { await castFilesToRenderer(session); }
      catch (e) { session = null; throw e; }
      return json(res, 200, { ok: true, playerOnline: playerOnline(), output: 'dlna' });
    }
    await quietStopRenderer();
    if (active.kind !== 'tv') {
      active = { kind: 'tv', name: 'TV browser' };
      outputRev++;
    }
    session = next;
    tvPlayback = Object.assign({}, tvPlayback, { title: cmd.title, pos: 0, dur: 0, paused: false, ended: false, error: '' });
    broadcast('status', viewStatus(), 'controller');
    broadcast('cmd', cmd, 'player');
    return json(res, 200, { ok: true, playerOnline: playerOnline(), output: 'tv' });
  }
  const target = sharedTarget(b);
  if (!target) return json(res, 400, { error: 'invalid playback request' });
  assertLan(b.url);
  if (b.sub) assertLan(b.sub);
  const start = startSeconds(b.start);
  const next = {
    source: 'dlna', url: String(b.url), title: String(b.title || '').slice(0, 180),
    sub: b.sub ? String(b.sub) : '', mime: String(b.mime || ''),
    kind: b.mediaKind === 'audio' ? 'audio' : 'video', pos: start, start,
  };
  if (target === 'phone') {
    session = next;
    await quietStopRenderer();
    if (playerOnline()) broadcast('cmd', { cmd: 'stop' }, 'player');
    active = { kind: 'phone', name: 'This phone' };
    outputRev++;
    tvPlayback = { title: next.title, pos: start, dur: 0, paused: false, ended: false, error: '', volume: tvPlayback.volume };
    broadcast('status', viewStatus(), 'controller');
    return json(res, 200, { ok: true, playerOnline: playerOnline(), output: 'phone' });
  }
  if (target === 'dlna') {
    if (active.kind !== 'dlna') return json(res, 400, { error: 'choose a DLNA renderer first' });
    session = next;
    try {
      await renderCast(active, {
        url: next.url, title: next.title, mime: next.mime, captionUrl: next.sub,
        kind: next.kind, start,
      });
    } catch (e) { session = null; throw e; }
    return json(res, 200, { ok: true, playerOnline: playerOnline(), output: 'dlna' });
  }
  await quietStopRenderer();
  if (active.kind !== 'tv') {
    active = { kind: 'tv', name: 'TV browser' };
    outputRev++;
  }
  session = next;
  tvPlayback = Object.assign({}, tvPlayback, { title: next.title, pos: 0, dur: 0, paused: false, ended: false, error: '' });
  broadcast('status', viewStatus(), 'controller');
  broadcast('cmd', { cmd: 'load', url: next.url, title: next.title, sub: next.sub, start: b.start }, 'player');
  return json(res, 200, { ok: true, playerOnline: playerOnline(), output: 'tv' });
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

async function handleLibrary(req, res, u) {
  if (req.method !== 'GET') return json(res, 405, { error: 'read only' });
  try {
    const share = createShare(loadShareConfig());
    const refresh = u.searchParams.get('refresh') === '1';
    return json(res, 200, await share.library({ refresh }));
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

/* ---------- let the phone app find this server ---------- */

const NASTV_ST = 'urn:nastv:service:web:1';

function localIpFor(remote) {
  const m = /^(\d+\.\d+\.\d+)\.\d+$/.exec(remote || '');
  let first = null;
  for (const list of Object.values(os.networkInterfaces())) {
    for (const i of list || []) {
      if (i.family !== 'IPv4' || i.internal) continue;
      if (!first) first = i.address;
      if (m && i.address.startsWith(m[1] + '.')) return i.address;
    }
  }
  return first;
}

function ssdpReply(msg, rinfo, port) {
  const text = msg.toString();
  if (!/^M-SEARCH /i.test(text)) return null;
  const st = (/^st:\s*(.+)$/im.exec(text) || [])[1];
  if (!st || (st.trim() !== NASTV_ST && st.trim() !== 'ssdp:all')) return null;
  const ip = localIpFor(rinfo.address) || '127.0.0.1';
  return Buffer.from(['HTTP/1.1 200 OK', 'CACHE-CONTROL: max-age=120', 'EXT:',
    'LOCATION: http://' + ip + ':' + port + '/', 'SERVER: NasTV/1.0 UPnP/1.1',
    'ST: ' + NASTV_ST, 'USN: uuid:nastv-' + ip + '::' + NASTV_ST, '', ''].join('\r\n'));
}

// Answers SSDP searches for NasTV. Never fatal: if UDP 1900 is taken, discovery by typing still works.
function startSsdpResponder(httpPort, ssdpPort) {
  const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true });
  sock.on('error', () => { try { sock.close(); } catch (e) { /* ignore */ } });
  sock.on('message', (msg, rinfo) => {
    const reply = ssdpReply(msg, rinfo, httpPort);
    if (reply) sock.send(reply, rinfo.port, rinfo.address);
  });
  sock.bind(ssdpPort === undefined ? 1900 : ssdpPort, () => {
    try { sock.addMembership('239.255.255.250'); } catch (e) { /* no multicast on this interface */ }
  });
  return sock;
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
    startSsdpResponder(PORT);
    console.log('NasTV web is running (LAN only, no login). The Android app can find it automatically.');
    for (const ip of ips) {
      console.log('  Phone / controller : http://' + ip + ':' + PORT + '/');
      console.log('  TV browser (player): http://' + ip + ':' + PORT + '/tv');
    }
  });
}

module.exports = {
  server, parseDidl, srtToVtt, assertLan, describe, describeRenderer,
  parseDescription, browse, ssdpSearchMessage, startSsdpResponder, NASTV_ST,
};
