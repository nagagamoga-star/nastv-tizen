'use strict';
/*
 * Control a DLNA MediaRenderer with SOAP, using Node's own HTTP client.
 * The phone never talks to the renderer. Every control address is checked
 * with assertLan before a packet is sent, same rule as browsing a NAS.
 */
const { assertLan } = require('./lan.js');

const AV_DEFAULT = 'urn:schemas-upnp-org:service:AVTransport:1';
const RC_DEFAULT = 'urn:schemas-upnp-org:service:RenderingControl:1';
const AV_TYPE = /^urn:schemas-upnp-org:service:AVTransport:\d+$/;
const RC_TYPE = /^urn:schemas-upnp-org:service:RenderingControl:\d+$/;
const SOAP_CAP = 256 * 1024;

function xmlEscape(s) {
  return String(s == null ? '' : s)
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;').replace(/'/g, '&apos;');
}

function tag(s, name) {
  const m = new RegExp('<' + name + '\\b[^>]*>([\\s\\S]*?)</' + name + '>', 'i').exec(s || '');
  return m ? m[1] : null;
}

function cleanMime(mime, kind) {
  const m = String(mime || '').toLowerCase();
  if (/^(video|audio)\/[a-z0-9.+-]+$/.test(m)) return m;
  return kind === 'audio' ? 'audio/mpeg' : 'video/mp4';
}

function cleanTitle(title) {
  const t = String(title || 'NasTV').replace(/[\u0000-\u001f]+/g, ' ').trim().slice(0, 180);
  return t || 'NasTV';
}

/*
 * DLNA.ORG_OP=01 tells the renderer this server can satisfy a byte-range
 * seek. NasTV answers Range on /api/media, and it does not implement the
 * DLNA time-seek header, so the time-seek flag stays off.
 */
function protocolInfo(mime, kind) {
  return 'http-get:*:' + cleanMime(mime, kind) + ':DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000';
}

function didlLite(item) {
  const kind = item.kind === 'audio' ? 'audio' : 'video';
  const cls = kind === 'audio' ? 'object.item.audioItem.musicTrack' : 'object.item.videoItem';
  let inner = '<item id="0" parentID="-1" restricted="1">' +
    '<dc:title>' + xmlEscape(cleanTitle(item.title)) + '</dc:title>' +
    '<upnp:class>' + cls + '</upnp:class>' +
    '<res protocolInfo="' + xmlEscape(protocolInfo(item.mime, kind)) + '">' + xmlEscape(item.url) + '</res>';
  if (item.captionUrl && kind === 'video') {
    const cap = xmlEscape(item.captionUrl);
    inner += '<sec:CaptionInfoEx sec:type="srt">' + cap + '</sec:CaptionInfoEx>';
    inner += '<sec:CaptionInfo sec:type="srt">' + cap + '</sec:CaptionInfo>';
  }
  inner += '</item>';
  return '<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" ' +
    'xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" ' +
    'xmlns:sec="http://www.sec.co.kr/">' + inner + '</DIDL-Lite>';
}

function formatRelTime(seconds) {
  let s = Math.floor(Number(seconds) || 0);
  if (!Number.isFinite(s) || s < 0) s = 0;
  const h = Math.floor(s / 3600);
  s -= h * 3600;
  const m = Math.floor(s / 60);
  s -= m * 60;
  const pad = (n) => (n < 10 ? '0' : '') + n;
  return pad(h) + ':' + pad(m) + ':' + pad(s);
}

function parseRelTime(text) {
  const raw = String(text || '').trim();
  if (!raw || /not_implemented/i.test(raw)) return 0;
  const m = /^(\d+):(\d{1,2}):(\d{1,2}(?:\.\d+)?)$/.exec(raw);
  if (!m) return 0;
  return Number(m[1]) * 3600 + Number(m[2]) * 60 + Number(m[3]);
}

function checkRenderer(renderer) {
  if (!renderer || !renderer.av) throw new Error('choose a DLNA renderer first');
  const avType = renderer.avType || AV_DEFAULT;
  const rcType = renderer.rcType || RC_DEFAULT;
  if (!AV_TYPE.test(avType)) throw new Error('bad renderer service');
  if (renderer.rc && !RC_TYPE.test(rcType)) throw new Error('bad renderer service');
  assertLan(renderer.av);
  if (renderer.rc) assertLan(renderer.rc);
  return { avType, rcType };
}

async function readCapped(res, max) {
  const reader = res.body && res.body.getReader ? res.body.getReader() : null;
  if (!reader) {
    const text = await res.text();
    if (text.length > max) throw new Error('renderer rejected the request');
    return text;
  }
  const chunks = [];
  let n = 0;
  for (;;) {
    const step = await reader.read();
    if (step.done) break;
    n += step.value.length;
    if (n > max) {
      try { reader.cancel(); } catch (e) { /* ignore */ }
      throw new Error('renderer rejected the request');
    }
    chunks.push(step.value);
  }
  return Buffer.concat(chunks).toString('utf8');
}

async function soapCall(controlUrl, serviceType, action, inner) {
  const endpoint = assertLan(controlUrl).href;
  const body = '<?xml version="1.0" encoding="utf-8"?>' +
    '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" ' +
    's:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>' +
    '<u:' + action + ' xmlns:u="' + xmlEscape(serviceType) + '">' + inner +
    '</u:' + action + '></s:Body></s:Envelope>';
  let res;
  try {
    res = await fetch(endpoint, {
      method: 'POST',
      headers: {
        'Content-Type': 'text/xml; charset="utf-8"',
        SOAPACTION: '"' + serviceType + '#' + action + '"',
      },
      body,
      signal: AbortSignal.timeout(4000),
    });
  } catch (e) {
    throw new Error('renderer unreachable');
  }
  const text = await readCapped(res, SOAP_CAP);
  if (!res.ok || /<(?:\w+:)?Fault\b/i.test(text)) throw new Error('renderer rejected ' + action);
  return text;
}

function avInner(extra) {
  return '<InstanceID>0</InstanceID>' + (extra || '');
}

async function setAVTransportURI(renderer, item) {
  const { avType } = checkRenderer(renderer);
  if (!item || !item.url) throw new Error('invalid playback request');
  assertLan(item.url);
  if (item.captionUrl) assertLan(item.captionUrl);
  const didl = didlLite(item);
  await soapCall(renderer.av, avType, 'SetAVTransportURI', avInner(
    '<CurrentURI>' + xmlEscape(item.url) + '</CurrentURI>' +
    '<CurrentURIMetaData>' + xmlEscape(didl) + '</CurrentURIMetaData>'
  ));
  return didl;
}

async function play(renderer) {
  const { avType } = checkRenderer(renderer);
  await soapCall(renderer.av, avType, 'Play', avInner('<Speed>1</Speed>'));
}

async function pause(renderer) {
  const { avType } = checkRenderer(renderer);
  await soapCall(renderer.av, avType, 'Pause', avInner());
}

async function stop(renderer) {
  const { avType } = checkRenderer(renderer);
  await soapCall(renderer.av, avType, 'Stop', avInner());
}

async function seek(renderer, seconds) {
  const { avType } = checkRenderer(renderer);
  await soapCall(renderer.av, avType, 'Seek', avInner(
    '<Unit>REL_TIME</Unit><Target>' + formatRelTime(seconds) + '</Target>'
  ));
}

async function getPositionInfo(renderer) {
  const { avType } = checkRenderer(renderer);
  const text = await soapCall(renderer.av, avType, 'GetPositionInfo', avInner());
  return {
    pos: parseRelTime(tag(text, 'RelTime')),
    dur: parseRelTime(tag(text, 'TrackDuration')),
    uri: tag(text, 'TrackURI') || '',
  };
}

async function getTransportInfo(renderer) {
  const { avType } = checkRenderer(renderer);
  const text = await soapCall(renderer.av, avType, 'GetTransportInfo', avInner());
  return {
    state: (tag(text, 'CurrentTransportState') || '').trim(),
    status: (tag(text, 'CurrentTransportStatus') || '').trim(),
  };
}

async function getVolume(renderer) {
  const { rcType } = checkRenderer(renderer);
  if (!renderer.rc) throw new Error('renderer has no volume control');
  const text = await soapCall(renderer.rc, rcType, 'GetVolume', avInner('<Channel>Master</Channel>'));
  const n = parseInt(tag(text, 'CurrentVolume') || '', 10);
  if (!Number.isFinite(n)) return null;
  return Math.max(0, Math.min(100, n));
}

async function setVolume(renderer, level) {
  const { rcType } = checkRenderer(renderer);
  if (!renderer.rc) throw new Error('renderer has no volume control');
  let n = Math.round(Number(level));
  if (!Number.isFinite(n)) throw new Error('bad volume');
  n = Math.max(0, Math.min(100, n));
  await soapCall(renderer.rc, rcType, 'SetVolume', avInner(
    '<Channel>Master</Channel><DesiredVolume>' + n + '</DesiredVolume>'
  ));
  return n;
}

module.exports = {
  didlLite,
  protocolInfo,
  formatRelTime,
  parseRelTime,
  setAVTransportURI,
  play,
  pause,
  stop,
  seek,
  getPositionInfo,
  getTransportInfo,
  getVolume,
  setVolume,
};
