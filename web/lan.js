'use strict';
/*
 * Only fetch from private LAN IPv4 literals. Stops this server being used as an open proxy.
 * Loopback is allowed only when NASTV_ALLOW_LOOPBACK=1, which the tests set.
 */
const ALLOW_LOOPBACK = process.env.NASTV_ALLOW_LOOPBACK === '1';

function assertLan(urlStr) {
  let u;
  try { u = new URL(urlStr); } catch (e) { throw new Error('bad url'); }
  if (u.protocol !== 'http:') throw new Error('only http is allowed');
  const m = /^(\d+)\.(\d+)\.(\d+)\.(\d+)$/.exec(u.hostname);
  if (!m) throw new Error('only IPv4 LAN addresses are allowed');
  const a = +m[1], b = +m[2];
  const ok = a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168) ||
    (a === 169 && b === 254) || (ALLOW_LOOPBACK && a === 127);
  if (!ok) throw new Error('address is not on a private network');
  return u;
}

module.exports = { assertLan };
