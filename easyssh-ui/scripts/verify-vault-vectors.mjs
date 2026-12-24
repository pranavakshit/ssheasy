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

console.log('PASS: TypeScript/WebCrypto vault vectors match Rust byte-for-byte.');
