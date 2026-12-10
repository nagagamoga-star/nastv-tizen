'use strict';
/*
 * Read-only view of a NAS file share.
 *
 * Two ways, both with Node's own modules, so no extra dependency:
 *   - path: a folder the operating system has already mounted (SMB, NFS, or a local disk)
 *   - url:  a WebDAV collection (HTTP PROPFIND and GET), with optional basic auth
 * If path is set it wins. Address and login are never returned to the page.
 * Nothing here deletes, renames, moves, or uploads.
 */
const fs = require('fs');
const fsp = fs.promises;
const path = require('path');
const { assertLan } = require('./lan.js');

const TEXT_CAP = 256 * 1024;
const IMAGE_CAP = 8 * 1024 * 1024;
const PROPFIND_CAP = 2 * 1024 * 1024;
const VIDEO_EXT = new Set(['mkv', 'mp4', 'avi', 'm4v', 'mov', 'webm', 'ts', 'm2ts', 'wmv', 'mpg', 'mpeg']);
const AUDIO_EXT = new Set(['mp3', 'flac', 'm4a', 'aac', 'ogg', 'wav', 'opus']);
const IMAGE_MIME = { jpg: 'image/jpeg', jpeg: 'image/jpeg', png: 'image/png', webp: 'image/webp', gif: 'image/gif' };
const FOLDER_POSTERS = ['poster.jpg', 'poster.png', 'folder.jpg', 'cover.jpg', 'cover.png', 'folder.png'];
const FOLDER_META = ['tvshow.nfo', 'movie.nfo', 'season.nfo'];

const PUBLIC_ERRORS = new Set([
  'bad url',
  'only http is allowed',
  'only IPv4 LAN addresses are allowed',
  'address is not on a private network',
  'path is outside the share',
  'Not a folder',
  'Could not read the folder',
  'Could not read the share',
  'Not an image',
  'Could not read the file',
  'file share is not configured',
  'Share settings could not be read',
]);

function safeShareError(e) {
  const msg = e && e.message;
  return PUBLIC_ERRORS.has(msg) ? msg : 'Could not read the folder';
}

function loadShareConfig() {
  const file = process.env.NASTV_SHARE_SETTINGS || path.join(__dirname, 'share.settings.json');
  let fromFile = {};
  let invalid = false;
  try {
    if (fs.existsSync(file)) {
      const st = fs.statSync(file);
      if (!st.isFile() || st.size > 65536) invalid = true;
      const parsed = invalid ? null : JSON.parse(fs.readFileSync(file, 'utf8'));
      if (!invalid && (!parsed || typeof parsed !== 'object' || Array.isArray(parsed))) invalid = true;
      else if (!invalid) fromFile = parsed;
    }
  } catch (e) {
    invalid = true;
  }
  if (invalid) return { invalid: true, path: '', url: '', user: '', password: '' };
  const envOr = (name, fallback, trim) => {
    const v = process.env[name];
    if (v != null && v !== '') return trim ? v.trim() : v;
    if (fallback == null) return '';
    const s = String(fallback);
    return trim ? s.trim() : s;
  };
  return {
    invalid: false,
    path: envOr('NASTV_SHARE_PATH', fromFile.path, true),
    url: envOr('NASTV_SHARE_URL', fromFile.url, true),
    user: envOr('NASTV_SHARE_USER', fromFile.user, true),
    password: envOr('NASTV_SHARE_PASSWORD', fromFile.password, false),
  };
}

function resolveRel(rel) {
  const raw = String(rel || '').replace(/\\/g, '/');
  if (raw.includes('\0')) throw new Error('path is outside the share');
  const out = [];
  for (const part of raw.split('/')) {
    if (!part || part === '.') continue;
    if (part === '..') throw new Error('path is outside the share');
    out.push(part);
  }
  return out.join('/');
}

function joinRel(dir, name) {
  const d = resolveRel(dir);
  const n = resolveRel(name);
  if (!n) return d;
  return d ? d + '/' + n : n;
}

function extOf(name) {
  const base = path.posix.basename(name);
  const i = base.lastIndexOf('.');
  return i > 0 ? base.slice(i + 1).toLowerCase() : '';
}

function baseName(name) {
  const base = path.posix.basename(name);
  const i = base.lastIndexOf('.');
  return i > 0 ? base.slice(0, i) : base;
}

function kindOf(name, type) {
  if (type === 'dir') return 'dir';
  const e = extOf(name);
  if (VIDEO_EXT.has(e)) return 'video';
  if (AUDIO_EXT.has(e)) return 'audio';
  if (e === 'srt') return 'sub';
  if (IMAGE_MIME[e]) return 'image';
  if (e === 'nfo' || e === 'json') return 'meta';
  return 'file';
}

function naturalCompare(a, b) {
  const as = String(a).toLowerCase().match(/\d+|\D+/g) || [];
  const bs = String(b).toLowerCase().match(/\d+|\D+/g) || [];
  const n = Math.max(as.length, bs.length);
  for (let i = 0; i < n; i++) {
    const x = as[i] || '';
    const y = bs[i] || '';
    if (/^\d+$/.test(x) && /^\d+$/.test(y)) {
      const xs = x.replace(/^0+/, '') || '0';
      const ys = y.replace(/^0+/, '') || '0';
      if (xs.length !== ys.length) return xs.length - ys.length;
      if (xs !== ys) return xs < ys ? -1 : 1;
    } else if (x !== y) {
      return x < y ? -1 : 1;
    }
  }
  return 0;
}

function sortItems(items, key, desc) {
  const k = key === 'date' || key === 'size' ? key : 'name';
  const reverse = desc == null ? k !== 'name' : !!desc;
  const mul = reverse ? -1 : 1;
  const copy = items.slice();
  copy.sort((a, b) => {
    if (a.type !== b.type) return a.type === 'dir' ? -1 : 1;
    let c = 0;
    if (k === 'size') c = (a.size || 0) - (b.size || 0);
    else if (k === 'date') c = (a.mtime || 0) - (b.mtime || 0);
    else c = naturalCompare(a.name, b.name);
    if (c === 0) return naturalCompare(a.name, b.name);
    return c * mul;
  });
  return copy;
}

function subsFor(videoName, names) {
  const base = baseName(videoName).toLowerCase();
  return names.filter((n) => {
    const lower = n.toLowerCase();
    if (extOf(lower) !== 'srt') return false;
    return lower === base + '.srt' || (lower.startsWith(base + '.') && lower.endsWith('.srt'));
  });
}

function posterFor(videoName, names) {
  const lower = new Map(names.map((n) => [n.toLowerCase(), n]));
  const base = baseName(videoName);
  for (const ext of ['jpg', 'jpeg', 'png', 'webp']) {
    const own = lower.get((base + '.' + ext).toLowerCase());
    if (own) return own;
    const dashed = lower.get((base + '-poster.' + ext).toLowerCase());
    if (dashed) return dashed;
  }
  for (const p of FOLDER_POSTERS) {
    if (lower.has(p)) return lower.get(p);
  }
  return '';
}

function metaNameFor(videoName, names) {
  const lower = new Map(names.map((n) => [n.toLowerCase(), n]));
  const base = baseName(videoName).toLowerCase();
  return lower.get(base + '.nfo') || lower.get(base + '.json') || '';
}

function unesc(s) {
  return String(s == null ? '' : s)
    .replace(/&#x([0-9a-f]+);/gi, (_, h) => String.fromCodePoint(parseInt(h, 16)))
    .replace(/&#(\d+);/g, (_, d) => String.fromCodePoint(parseInt(d, 10)))
    .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&apos;/g, "'")
    .replace(/&amp;/g, '&');
}

function cleanText(s) {
  const t = unesc(s).replace(/<!\[CDATA\[([\s\S]*?)\]\]>/g, '$1').trim();
  return t.replace(/<[^>]+>/g, '').trim();
}

function grabTag(text, name) {
  const m = new RegExp('<' + name + '\\b[^>]*>([\\s\\S]*?)</' + name + '>', 'i').exec(text || '');
  return m ? cleanText(m[1]) : '';
}

function clip(s, n) {
  const t = String(s || '').replace(/\s+/g, ' ').trim();
  return t.length > n ? t.slice(0, n) : t;
}

function takeNum(v, max) {
  if (!/^\d{1,4}$/.test(v || '')) return null;
  const n = Number(v);
  return n <= max ? n : null;
}

function infoOrNull(info) {
  return info && Object.keys(info).length ? info : null;
}

function parseNfo(text) {
  const info = {};
  const title = clip(grabTag(text, 'title'), 300);
  const plot = clip(grabTag(text, 'plot') || grabTag(text, 'overview'), 600);
  const year = takeNum(grabTag(text, 'year'), 9999);
  const season = takeNum(grabTag(text, 'season'), 9999);
  const episode = takeNum(grabTag(text, 'episode'), 9999);
  if (title) info.title = title;
  if (plot) info.plot = plot;
  if (year != null && String(year).length === 4) info.year = year;
  if (season != null) info.season = season;
  if (episode != null) info.episode = episode;
  return info;
}

function parseMetaJson(text) {
  let o;
  try { o = JSON.parse(text); } catch (e) { return {}; }
  if (!o || typeof o !== 'object' || Array.isArray(o)) return {};
  const info = {};
  if (typeof o.title === 'string' && o.title.trim()) info.title = clip(o.title, 300);
  if (typeof o.plot === 'string' && o.plot.trim()) info.plot = clip(o.plot, 600);
  const year = takeNum(String(o.year == null ? '' : o.year), 9999);
  const season = takeNum(String(o.season == null ? '' : o.season), 9999);
  const episode = takeNum(String(o.episode == null ? '' : o.episode), 9999);
  if (year != null && String(year).length === 4) info.year = year;
  if (season != null) info.season = season;
  if (episode != null) info.episode = episode;
  return info;
}

function parseSidecar(name, text) {
  if (!text) return {};
  return extOf(name) === 'json' ? parseMetaJson(text) : parseNfo(text);
}

function normPathname(p) {
  let s = p || '/';
  try { s = decodeURIComponent(s); } catch (e) { /* keep the raw path */ }
  if (!s.startsWith('/')) s = '/' + s;
  const parts = [];
  for (const seg of s.split('/')) {
    if (!seg || seg === '.') continue;
    if (seg === '..') parts.pop();
    else parts.push(seg);
  }
  return '/' + parts.join('/');
}

function tagNs(block, local) {
  const re = new RegExp('<(?:[\\w.-]+:)?' + local + '\\b[^>]*>([\\s\\S]*?)</(?:[\\w.-]+:)?' + local + '>', 'i');
  const m = re.exec(block || '');
  return m ? m[1] : null;
}

function parsePropfind(xml, requestUrl) {
  const out = [];
  const re = /<(?:[\w.-]+:)?response\b[^>]*>([\s\S]*?)<\/(?:[\w.-]+:)?response>/gi;
  const requestPath = normPathname(requestUrl.pathname);
  let m;
  while ((m = re.exec(xml || ''))) {
    const block = m[1];
    const hrefRaw = unesc((tagNs(block, 'href') || '').trim());
    if (!hrefRaw) continue;
    let hrefUrl;
    try { hrefUrl = new URL(hrefRaw, requestUrl); } catch (e) { continue; }
    const pathname = normPathname(hrefUrl.pathname);
    const parent = pathname.slice(0, pathname.lastIndexOf('/')) || '/';
    if (parent !== requestPath) continue;
    const name = pathname.slice(pathname.lastIndexOf('/') + 1);
    if (!name) continue;
    const isDir = /<(?:[\w.-]+:)?collection\b/i.test(block);
    const len = tagNs(block, 'getcontentlength');
    const mod = tagNs(block, 'getlastmodified');
    out.push({
      name,
      type: isDir ? 'dir' : 'file',
      size: len && /^\d+$/.test(len.trim()) ? Number(len.trim()) : 0,
      mtime: mod ? (Date.parse(unesc(mod).trim()) || 0) : 0,
    });
  }
  return out;
}

async function readBody(res, cap) {
  if (!res.body) return Buffer.alloc(0);
  const chunks = [];
  let n = 0;
  for await (const chunk of res.body) {
    const buf = Buffer.from(chunk);
    n += buf.length;
    if (n > cap) {
      try { await res.body.cancel(); } catch (e) { /* ignore */ }
      return null;
    }
    chunks.push(buf);
  }
  return Buffer.concat(chunks);
}

function basicHeader(user, password) {
  return 'Basic ' + Buffer.from(String(user) + ':' + String(password == null ? '' : password), 'utf8').toString('base64');
}

function stripUserinfo(urlStr) {
  const u = new URL(urlStr);
  u.username = '';
  u.password = '';
  u.hash = '';
  return u;
}

function joinUrl(base, rel) {
  const u = stripUserinfo(base);
  u.search = '';
  const extra = resolveRel(rel).split('/').filter(Boolean);
  const segs = u.pathname.split('/').filter(Boolean).map((s) => {
    try { return decodeURIComponent(s); } catch (e) { return s; }
  });
  u.pathname = '/' + segs.concat(extra).map(encodeURIComponent).join('/');
  if (!extra.length && !u.pathname.endsWith('/')) u.pathname += '/';
  return u;
}

async function fetchShare(cfg, rel, method, extra) {
  const u = assertLan(joinUrl(cfg.url, rel).href);
  const headers = Object.assign({}, extra && extra.headers);
  if (cfg.user) headers.Authorization = basicHeader(cfg.user, cfg.password);
  let r;
  try {
    r = await fetch(u.href, {
      method,
      headers,
      body: extra && extra.body,
      redirect: 'manual',
      signal: AbortSignal.timeout(extra && extra.timeout || 10000),
    });
  } catch (e) {
    throw new Error('Could not read the share');
  }
  if (r.status >= 300 && r.status < 400) {
    try { await r.body.cancel(); } catch (e) { /* ignore */ }
    throw new Error('Could not read the share');
  }
  return { res: r, url: u };
}

function insideRoot(rootReal, candidate) {
  const rel = path.relative(rootReal, candidate);
  return rel === '' || (!rel.startsWith('..' + path.sep) && rel !== '..' && !path.isAbsolute(rel));
}

async function realRoot(root) {
  const resolved = path.resolve(root);
  try {
    return await fsp.realpath(resolved);
  } catch (e) {
    throw new Error('Could not read the folder');
  }
}

function lexicalInside(rootReal, rel) {
  const target = path.resolve(rootReal, rel);
  if (!insideRoot(rootReal, target)) throw new Error('path is outside the share');
  return target;
}

async function listFolder(root, rel) {
  const rootReal = await realRoot(root);
  const abs = lexicalInside(rootReal, rel);
  let dirents;
  try {
    dirents = await fsp.readdir(abs, { withFileTypes: true });
  } catch (e) {
    throw new Error(e.code === 'ENOTDIR' ? 'Not a folder' : 'Could not read the folder');
  }
  const items = [];
  for (const d of dirents) {
    if (d.isSymbolicLink()) continue;
    if (!d.name || d.name === '.' || d.name === '..') continue;
    const child = path.join(abs, d.name);
    let st;
    try { st = await fsp.lstat(child); } catch (e) { continue; }
    if (st.isSymbolicLink()) continue;
    let real;
    try { real = await fsp.realpath(child); } catch (e) { continue; }
    if (!insideRoot(rootReal, real)) continue;
    let realStat;
    try { realStat = await fsp.stat(real); } catch (e) { continue; }
    items.push({
      name: d.name,
      type: realStat.isDirectory() ? 'dir' : 'file',
      size: realStat.isDirectory() ? 0 : realStat.size,
      mtime: realStat.mtimeMs || 0,
    });
  }
  return items;
}

async function readTextFolder(root, rel) {
  const rootReal = await realRoot(root);
  const abs = lexicalInside(rootReal, rel);
  let st;
  try { st = await fsp.lstat(abs); } catch (e) { return ''; }
  if (st.isSymbolicLink() || !st.isFile() || st.size > TEXT_CAP) return '';
  try { return await fsp.readFile(abs, 'utf8'); } catch (e) { return ''; }
}

async function readImageFolder(root, rel) {
  const ext = extOf(rel);
  const mime = IMAGE_MIME[ext];
  if (!mime) throw new Error('Not an image');
  const rootReal = await realRoot(root);
  const abs = lexicalInside(rootReal, rel);
  let st;
  try { st = await fsp.lstat(abs); } catch (e) { throw new Error('Could not read the file'); }
  if (st.isSymbolicLink() || !st.isFile() || st.size > IMAGE_CAP) throw new Error('Could not read the file');
  try {
    return { mime, name: path.basename(abs), data: await fsp.readFile(abs) };
  } catch (e) {
    throw new Error('Could not read the file');
  }
}

async function listWebdav(cfg, rel) {
  const body = '<?xml version="1.0" encoding="utf-8"?>' +
    '<d:propfind xmlns:d="DAV:"><d:prop><d:getcontentlength/><d:getlastmodified/><d:resourcetype/></d:prop></d:propfind>';
  const { res, url } = await fetchShare(cfg, rel, 'PROPFIND', {
    headers: { Depth: '1', 'Content-Type': 'application/xml; charset=utf-8' },
    body,
  });
  if (res.status !== 207 && res.status !== 200) {
    try { await res.body.cancel(); } catch (e) { /* ignore */ }
    throw new Error('Could not read the share');
  }
  const buf = await readBody(res, PROPFIND_CAP);
  if (!buf) throw new Error('Could not read the share');
  return parsePropfind(buf.toString('utf8'), url);
}

async function readTextWebdav(cfg, rel) {
  const { res } = await fetchShare(cfg, rel, 'GET', { timeout: 8000 });
  if (res.status !== 200) {
    try { await res.body.cancel(); } catch (e) { /* ignore */ }
    return '';
  }
  const buf = await readBody(res, TEXT_CAP);
  return buf ? buf.toString('utf8') : '';
}

async function readImageWebdav(cfg, rel) {
  const ext = extOf(rel);
  const mime = IMAGE_MIME[ext];
  if (!mime) throw new Error('Not an image');
  const { res } = await fetchShare(cfg, rel, 'GET', { timeout: 8000 });
  if (res.status !== 200) {
    try { await res.body.cancel(); } catch (e) { /* ignore */ }
    throw new Error('Could not read the file');
  }
  const data = await readBody(res, IMAGE_CAP);
  if (!data) throw new Error('Could not read the file');
  return { mime, name: path.posix.basename(rel), data };
}

async function decorate(entries, readText, rel) {
  const names = entries.map((e) => e.name);
  const lower = new Map(names.map((n) => [n.toLowerCase(), n]));
  const items = entries.map((e) => {
    const kind = kindOf(e.name, e.type);
    const item = {
      name: e.name,
      type: e.type,
      size: e.size || 0,
      mtime: e.mtime || 0,
      kind,
    };
    if (kind === 'video' || kind === 'audio') {
      const subs = subsFor(e.name, names);
      if (subs.length) item.subs = subs;
    }
    if (kind === 'video') {
      const poster = posterFor(e.name, names);
      if (poster) item.poster = poster;
    }
    return item;
  });
  let info = null;
  for (const cand of FOLDER_META) {
    const found = lower.get(cand);
    if (!found) continue;
    const parsed = parseSidecar(found, await readText(joinRel(rel, found)).catch(() => ''));
    if (Object.keys(parsed).length) { info = parsed; break; }
  }
  const poster = FOLDER_POSTERS.map((n) => lower.get(n)).find(Boolean) || '';
  await Promise.all(items.map(async (item) => {
    if (item.kind !== 'video' && item.kind !== 'audio') return;
    const meta = metaNameFor(item.name, names);
    if (!meta) return;
    const parsed = parseSidecar(meta, await readText(joinRel(rel, meta)).catch(() => ''));
    const ready = infoOrNull(parsed);
    if (ready) item.info = ready;
  }));
  return { info: infoOrNull(info), poster, items };
}

function createShare(cfg) {
  const conf = cfg || {};
  const folder = !conf.invalid && conf.path ? conf.path : '';
  const url = !conf.invalid && !folder && conf.url ? conf.url : '';
  const configured = !conf.invalid && (!!folder || !!url);
  return {
    configured,
    async list(rel, sort, desc) {
      if (conf.invalid) {
        return { configured: false, path: '', sort: 'name', desc: false, info: null, poster: '', items: [],
          error: 'Share settings could not be read' };
      }
      if (!configured) {
        return { configured: false, path: '', sort: 'name', desc: false, info: null, poster: '', items: [] };
      }
      const safe = resolveRel(rel);
      const entries = folder ? await listFolder(folder, safe) : await listWebdav(conf, safe);
      const readText = (full) => (folder ? readTextFolder(folder, full) : readTextWebdav(conf, full));
      const decorated = await decorate(entries, readText, safe);
      const key = sort === 'date' || sort === 'size' ? sort : 'name';
      const isDesc = desc == null ? key !== 'name' : !!desc;
      return {
        configured: true,
        path: safe,
        sort: key,
        desc: isDesc,
        info: decorated.info,
        poster: decorated.poster,
        items: sortItems(decorated.items, key, isDesc),
      };
    },
    async readImage(rel) {
      if (!configured) throw new Error('file share is not configured');
      const safe = resolveRel(rel);
      if (!safe) throw new Error('Not an image');
      return folder ? readImageFolder(folder, safe) : readImageWebdav(conf, safe);
    },
  };
}

module.exports = {
  loadShareConfig,
  createShare,
  safeShareError,
  naturalCompare,
  sortItems,
  subsFor,
  parseSidecar,
  parsePropfind,
  resolveRel,
  PUBLIC_ERRORS,
};
