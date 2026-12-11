#!/usr/bin/env node
'use strict';
/*
 * Small remote for a NasTV server that is already running on this machine.
 * NASTV_URL overrides the address. When it is unset, the CLI uses loopback
 * and PORT (8080 unless you set that too), which is the server's own machine.
 */
const port = process.env.PORT || '8080';
const base = String(process.env.NASTV_URL || ('http://127.0.0.1:' + port)).replace(/\/$/, '');

function usage() {
  console.error('Usage: nastv.js <command>');
  console.error('  devices');
  console.error('  now-playing');
  console.error('  play-pause');
  console.error('  pause');
  console.error('  stop');
  console.error('  seek <seconds|+10|-10>');
  console.error('  volume <0-100>');
  console.error('NASTV_URL defaults to http://127.0.0.1:' + port);
  process.exit(1);
}

function fmtTime(seconds) {
  let s = Math.max(0, Math.floor(Number(seconds) || 0));
  const h = Math.floor(s / 3600);
  s -= h * 3600;
  const m = Math.floor(s / 60);
  s -= m * 60;
  const pad = (n) => (n < 10 ? '0' : '') + n;
  return h ? h + ':' + pad(m) + ':' + pad(s) : m + ':' + pad(s);
}

async function api(pathname, body) {
  let res;
  try {
    res = await fetch(base + pathname, body ? {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    } : undefined);
  } catch (e) {
    console.error('Cannot reach NasTV at ' + base);
    process.exit(1);
  }
  const text = await res.text();
  let data = {};
  try { data = text ? JSON.parse(text) : {}; } catch (e) { data = {}; }
  if (!res.ok) {
    console.error(data.error || ('HTTP ' + res.status));
    process.exit(1);
  }
  return data;
}

async function main() {
  const verb = process.argv[2];
  const arg = process.argv[3];
  if (!verb || verb === '-h' || verb === '--help' || verb === 'help') usage();

  if (verb === 'devices') {
    const [servers, renderers] = await Promise.all([api('/api/discover'), api('/api/renderers')]);
    console.log('Servers');
    const list = servers.servers || [];
    if (!list.length) console.log('  (none)');
    for (const s of list) console.log('  ' + s.name + '  ' + s.host);
    console.log('Renderers');
    const screens = renderers.renderers || [];
    if (!screens.length) console.log('  (none)');
    for (const r of screens) console.log('  ' + r.name + '  ' + r.host);
    return;
  }

  if (verb === 'now-playing') {
    const s = await api('/api/status');
    if (!s.title) {
      console.log('Nothing playing');
      console.log(s.outputName || 'TV browser');
      return;
    }
    console.log(s.title);
    console.log((s.paused ? 'Paused' : 'Playing') + ' on ' + (s.outputName || 'TV browser'));
    console.log(fmtTime(s.pos) + ' / ' + fmtTime(s.dur));
    if (s.volume != null) console.log('Volume ' + s.volume);
    return;
  }

  if (verb === 'play-pause') return api('/api/cmd', { cmd: 'toggle' });
  if (verb === 'pause') return api('/api/cmd', { cmd: 'pause' });
  if (verb === 'stop') return api('/api/cmd', { cmd: 'stop' });

  if (verb === 'seek') {
    if (!arg || !/^([+-]\d+|\d+)$/.test(arg)) usage();
    if (arg[0] === '+' || arg[0] === '-') return api('/api/cmd', { cmd: 'seek', delta: Number(arg) });
    return api('/api/cmd', { cmd: 'seekto', to: Number(arg) });
  }

  if (verb === 'volume') {
    if (arg == null || !/^\d+$/.test(arg) || Number(arg) > 100) usage();
    return api('/api/cmd', { cmd: 'volume', level: Number(arg) });
  }

  usage();
}

main().catch((e) => {
  console.error(e && e.message ? e.message : e);
  process.exit(1);
});
