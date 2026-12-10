'use strict';
/*
 * Opaque ids for Files playback. The phone and the TV see the token, not a
 * filesystem path, a WebDAV URL, or a password. The token is AES-256-GCM of the
 * share-relative name, with a key that lives only in this process.
 */
const crypto = require('crypto');

let secret = null;

function mediaKey() {
  if (secret) return secret;
  secret = crypto.randomBytes(32);
  return secret;
}

function sealMediaId(rel) {
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', mediaKey(), iv);
  const ct = Buffer.concat([cipher.update(String(rel), 'utf8'), cipher.final()]);
  const tag = cipher.getAuthTag();
  return Buffer.concat([iv, tag, ct]).toString('base64url');
}

function openMediaId(token) {
  const raw = String(token || '');
  if (!/^[A-Za-z0-9_-]{16,512}$/.test(raw)) throw new Error('invalid file identifier');
  let buf;
  try { buf = Buffer.from(raw, 'base64url'); } catch (e) { throw new Error('invalid file identifier'); }
  if (buf.length < 12 + 16 + 1) throw new Error('invalid file identifier');
  const iv = buf.subarray(0, 12);
  const tag = buf.subarray(12, 28);
  const ct = buf.subarray(28);
  try {
    const decipher = crypto.createDecipheriv('aes-256-gcm', mediaKey(), iv);
    decipher.setAuthTag(tag);
    const plain = Buffer.concat([decipher.update(ct), decipher.final()]).toString('utf8');
    if (!plain || plain.includes('\0')) throw new Error('invalid file identifier');
    return plain;
  } catch (e) {
    if (e.message === 'invalid file identifier') throw e;
    throw new Error('invalid file identifier');
  }
}

module.exports = { sealMediaId, openMediaId };
