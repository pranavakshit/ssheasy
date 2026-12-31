import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { argon2id } from '@noble/hashes/argon2.js';

const vecPath = path.resolve(import.meta.dirname, '../../tests/vault_vectors.json');
const vec = JSON.parse(fs.readFileSync(vecPath, 'utf8'));

const enc = new TextEncoder();
const dec = new TextDecoder();
const b64ToBytes = (b64) => new Uint8Array(Buffer.from(b64, 'base64'));
const bytesToB64 = (bytes) => Buffer.from(bytes).toString('base64');

async function hkdfExpand(ikm, salt, info) {
  const key = await crypto.subtle.importKey('raw', ikm, 'HKDF', false, ['deriveBits']);
  const bits = await crypto.subtle.deriveBits({ name: 'HKDF', hash: 'SHA-256', salt, info }, key, 256);
  return new Uint8Array(bits);
}

async function decryptAead(keyBytes, blob, aad) {
  const key = await crypto.subtle.importKey('raw', keyBytes, 'AES-GCM', false, ['decrypt']);
  const pt = await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv: b64ToBytes(blob.nonceB64), additionalData: aad, tagLength: 128 },
    key,
    b64ToBytes(blob.ciphertextB64),
  );
  return new Uint8Array(pt);
}

const salt = b64ToBytes(vec.saltB64);
const ikm = enc.encode(`${vec.email.trim().toLowerCase()}:${vec.password}`);
const root = argon2id(ikm, salt, {
  m: vec.kdfParams.memoryKib,
  t: vec.kdfParams.iterations,
  p: vec.kdfParams.parallelism,
  dkLen: 32,
  version: 0x13,
});
const authKey = await hkdfExpand(root, salt, enc.encode('easyssh/v1/auth-key'));
const kek = await hkdfExpand(root, salt, enc.encode('easyssh/v1/kek'));

assert.equal(bytesToB64(authKey), vec.expectedAuthKeyB64, 'authKey mismatch');
assert.equal(bytesToB64(kek), vec.expectedKekB64, 'kek mismatch');

const aad = enc.encode(vec.aadUtf8);
const dek = await decryptAead(kek, vec.wrappedDek, aad);
const plaintext = await decryptAead(dek, vec.vault, aad);
assert.equal(dec.decode(plaintext), vec.expectedPlaintextUtf8, 'plaintext mismatch');

// Verify deterministic canonical hash algorithm matches easyssh-core::crypto::canonical_vault_hash_from_json
async function canonicalHash(root) {
  const chunks = [];
  let total = 0;
  const push = (b) => { chunks.push(b); total += b.byteLength; };
  const u32 = (n) => { const b = new Uint8Array(4); new DataView(b.buffer).setUint32(0, n >>> 0, false); push(b); };
  const bool = (b) => push(new Uint8Array([b ? 1 : 0]));
  const str = (s) => {
    if (s == null) { push(new Uint8Array([0xff, 0xff, 0xff, 0xff])); return; }
    const b = enc.encode(s); u32(b.byteLength); push(b);
  };
  const opt = (v) => (typeof v === 'string' && v.length > 0 ? v : null);
  push(enc.encode('EASYSSH-VAULT-CANON-V1\0'));
  const profiles = [...(root.profiles || [])].sort((a, b) => a.id.localeCompare(b.id));
  u32(profiles.length);
  for (const p of profiles) {
    str(p.id); bool(Boolean(p.deleted || p.purged)); bool(Boolean(p.purged));
    str(p.name || ''); str(p.host || ''); u32(p.port ?? 22); str(p.username || '');
    str(p.authMethod || 'private_key'); str(p.group || ''); str((p.envTag || 'dev').toLowerCase());
    str(p.notes || ''); str(opt(p.jumpHostId)); bool(Boolean(p.useSudoForOps)); str(opt(p.keyId));
    str(p.privateKeyPath || ''); str(opt(p.macAddress)); bool(Boolean(p.keepXrdpRunning));
  }
  const secEntries = Object.entries(root.secrets || {}).sort((a, b) => a[0].localeCompare(b[0]))
    .map(([pid, v]) => [pid, opt(v.password), opt(v.passphrase)]).filter(([, pw, pp]) => pw || pp);
  u32(secEntries.length);
  for (const [pid, pw, pp] of secEntries) { str(pid); str(pw); str(pp); }
  const keys = [...(root.keys || [])].sort((a, b) => a.id.localeCompare(b.id));
  u32(keys.length);
  for (const k of keys) {
    str(k.id); bool(Boolean(k.deleted || k.purged)); bool(Boolean(k.purged));
    str(k.name || ''); str(k.keyType || ''); str(k.privatePem || ''); str(k.publicKey || ''); str(opt(k.passphrase));
  }
  const rawTags = root.preferences && Array.isArray(root.preferences.customEnvTags) ? root.preferences.customEnvTags : [];
  const tagMap = new Map();
  for (const t of rawTags) {
    if (!t || typeof t !== 'object') continue;
    const name = typeof t.name === 'string' ? t.name.trim().replace(/\s+/g, ' ').toLowerCase() : '';
    if (!name || tagMap.has(name)) continue;
    const color = typeof t.color === 'string' && t.color.trim() ? t.color.trim().toLowerCase() : 'violet';
    tagMap.set(name, color);
  }
  const sortedTags = [...tagMap.entries()].sort((a, b) => a[0].localeCompare(b[0]));
  if (sortedTags.length > 0) {
    push(enc.encode('EASYSSH-CUSTOM-TAGS-V1\0'));
    u32(sortedTags.length);
    for (const [name, color] of sortedTags) { str(name); str(color); }
  }
  const buf = new Uint8Array(total); let off = 0; for (const c of chunks) { buf.set(c, off); off += c.byteLength; }
  const dig = await crypto.subtle.digest('SHA-256', buf);
  return [...new Uint8Array(dig)].map((b) => b.toString(16).padStart(2, '0')).join('');
}

const sampleA = {
  exportedAt: '2026-01-01T00:00:00Z',
  profiles: [
    { id: 'p2', name: 'B', host: '2.2.2.2', port: 22, username: 'root', authMethod: 'password', updatedAt: '2026-01-01T00:00:00Z' },
    { id: 'p1', name: 'A', host: '1.1.1.1', port: 22, username: 'ubuntu', authMethod: 'private_key', updatedAt: '2026-01-01T00:00:00Z', deleted: false },
  ],
  secrets: { p2: { password: 'pw', passphrase: '' } },
  keys: [{ id: 'k1', name: 'Main', keyType: 'ssh-ed25519', privatePem: 'PEM', publicKey: 'PUB', updatedAt: '2026-01-01T00:00:00Z' }],
};
const sampleB = {
  exportedAt: '2026-12-25T12:00:00Z',
  profiles: [
    { id: 'p1', name: 'A', host: '1.1.1.1', port: 22, username: 'ubuntu', authMethod: 'private_key', updatedAt: '2026-12-25T12:00:00Z', deleted: false },
    { id: 'p2', name: 'B', host: '2.2.2.2', port: 22, username: 'root', authMethod: 'password', updatedAt: '2026-12-25T12:00:00Z', lastConnected: '2026-12-25T12:00:00Z' },
  ],
  secrets: { p2: { password: 'pw' } },
  keys: [{ id: 'k1', name: 'Main', keyType: 'ssh-ed25519', privatePem: 'PEM', publicKey: 'PUB', updatedAt: '2026-12-25T12:00:00Z' }],
};
const hashA = await canonicalHash(sampleA);
assert.equal(hashA, await canonicalHash(sampleB), 'canonical hash must ignore timestamps');
assert.equal(hashA, 'f5ded4539592b505d0188f8f5dd55415cdf01564fb305231e6d317a75ed53b32', 'canonical hash must match Rust/Kotlin');

const sampleWithTags = { ...sampleA, preferences: { customEnvTags: [{ name: ' Lab ', color: 'AQUA' }, { name: 'edge', color: 'violet' }] } };
const sampleWithTagsReordered = { ...sampleB, preferences: { customEnvTags: [{ name: 'EDGE', color: 'violet' }, { name: 'lab', color: 'aqua' }] } };
const hashTags = await canonicalHash(sampleWithTags);
assert.notEqual(hashTags, hashA, 'customEnvTags must affect canonical hash when non-empty');
assert.equal(hashTags, await canonicalHash(sampleWithTagsReordered), 'customEnvTags hash must be order/case-insensitive');

console.log('PASS: TypeScript/WebCrypto vault vectors match Rust byte-for-byte.');
