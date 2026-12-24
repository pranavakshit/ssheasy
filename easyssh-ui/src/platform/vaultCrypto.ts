import { argon2id } from '@noble/hashes/argon2.js';

export interface KdfParams {
  memoryKib: number;
  iterations: number;
  parallelism: number;
}

export interface CipherBlob {
  nonceB64: string;
  ciphertextB64: string;
}

export interface BackupFileEnvelope {
  format: string;
  schemaVersion: number;
  kdfParams: KdfParams;
  kdfSaltB64: string;
  wrappedDek: CipherBlob;
  vault: CipherBlob;
}

export interface DerivedMasterKeys {
  authKey: Uint8Array;
  kek: Uint8Array;
}

export const DEFAULT_KDF_PARAMS: KdfParams = {
  memoryKib: 65_536,
  iterations: 3,
  parallelism: 4,
};

const enc = new TextEncoder();
const dec = new TextDecoder();
const HKDF_INFO_AUTH = enc.encode('easyssh/v1/auth-key');
const HKDF_INFO_KEK = enc.encode('easyssh/v1/kek');
const HKDF_INFO_RECOVERY = enc.encode('easyssh/v1/recovery-kek');
const BASE32_ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';

export function bytesToBase64(bytes: Uint8Array): string {
  let bin = '';
  for (let i = 0; i < bytes.length; i++) {
    bin += String.fromCharCode(bytes[i]);
  }
  return btoa(bin);
}

export function base64ToBytes(b64: string): Uint8Array {
  const bin = atob(b64.trim());
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) {
    out[i] = bin.charCodeAt(i);
  }
  return out;
}

function toArrayBuffer(bytes: Uint8Array): ArrayBuffer {
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  return copy.buffer;
}

async function hkdfExpand(
  ikm: Uint8Array,
  salt: Uint8Array,
  info: Uint8Array,
): Promise<Uint8Array> {
  const key = await crypto.subtle.importKey('raw', toArrayBuffer(ikm), 'HKDF', false, ['deriveBits']);
  const bits = await crypto.subtle.deriveBits(
    {
      name: 'HKDF',
      hash: 'SHA-256',
      salt: toArrayBuffer(salt),
      info: toArrayBuffer(info),
    },
    key,
    256,
  );
  return new Uint8Array(bits);
}

export async function deriveMasterKeys(
  email: string,
  password: string,
  salt: Uint8Array,
  params: KdfParams = DEFAULT_KDF_PARAMS,
): Promise<DerivedMasterKeys> {
  const normEmail = email.trim().toLowerCase();
  const ikm = enc.encode(`${normEmail}:${password}`);
  const root = argon2id(ikm, salt, {
    m: params.memoryKib,
    t: params.iterations,
    p: params.parallelism,
    dkLen: 32,
    version: 0x13,
  });
  try {
    const authKey = await hkdfExpand(root, salt, HKDF_INFO_AUTH);
    const kek = await hkdfExpand(root, salt, HKDF_INFO_KEK);
    return { authKey, kek };
  } finally {
    ikm.fill(0);
    root.fill(0);
  }
}

export function generateSalt(): Uint8Array {
  return crypto.getRandomValues(new Uint8Array(16));
}

export function generateDek(): Uint8Array {
  return crypto.getRandomValues(new Uint8Array(32));
}

export function generateRecoveryKey(): string {
  const raw = crypto.getRandomValues(new Uint8Array(15));
  let bits = 0;
  let value = 0;
  let out = '';
  for (let i = 0; i < raw.length; i++) {
    value = (value << 8) | raw[i];
    bits += 8;
    while (bits >= 5) {
      out += BASE32_ALPHABET[(value >>> (bits - 5)) & 31];
      bits -= 5;
    }
  }
  return out.match(/.{1,4}/g)?.join('-') ?? out;
}

function decodeBase32NoPad(input: string): Uint8Array {
  const clean = input.replace(/[\s-]/g, '').toUpperCase();
  let bits = 0;
  let value = 0;
  const out: number[] = [];
  for (let i = 0; i < clean.length; i++) {
    const idx = BASE32_ALPHABET.indexOf(clean[i]);
    if (idx < 0) throw new Error('Invalid recovery key character.');
    value = (value << 5) | idx;
    bits += 5;
    if (bits >= 8) {
      out.push((value >>> (bits - 8)) & 0xff);
      bits -= 8;
    }
  }
  return new Uint8Array(out);
}

export async function deriveRecoveryKek(formatted: string): Promise<Uint8Array> {
  const raw = decodeBase32NoPad(formatted);
  if (raw.length !== 15) {
    throw new Error('Invalid recovery key length (expected 24 Base32 characters).');
  }
  try {
    return await hkdfExpand(raw, enc.encode('easyssh-recovery-salt-v1'), HKDF_INFO_RECOVERY);
  } finally {
    raw.fill(0);
  }
}

export async function encryptAead(
  keyBytes: Uint8Array,
  plaintext: Uint8Array,
  aad: Uint8Array,
): Promise<CipherBlob> {
  const nonce = crypto.getRandomValues(new Uint8Array(12));
  const key = await crypto.subtle.importKey('raw', toArrayBuffer(keyBytes), 'AES-GCM', false, ['encrypt']);
  const ct = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv: toArrayBuffer(nonce), additionalData: toArrayBuffer(aad), tagLength: 128 },
    key,
    toArrayBuffer(plaintext),
  );
  return {
    nonceB64: bytesToBase64(nonce),
    ciphertextB64: bytesToBase64(new Uint8Array(ct)),
  };
}

export async function decryptAead(
  keyBytes: Uint8Array,
  blob: CipherBlob,
  aad: Uint8Array,
): Promise<Uint8Array> {
  const nonce = base64ToBytes(blob.nonceB64);
  if (nonce.length !== 12) throw new Error('Invalid AEAD nonce length.');
  const ct = base64ToBytes(blob.ciphertextB64);
  const key = await crypto.subtle.importKey('raw', toArrayBuffer(keyBytes), 'AES-GCM', false, ['decrypt']);
  const pt = await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv: toArrayBuffer(nonce), additionalData: toArrayBuffer(aad), tagLength: 128 },
    key,
    toArrayBuffer(ct),
  );
  return new Uint8Array(pt);
}

export async function exportEncryptedBackup(
  plaintextJson: string,
  password: string,
): Promise<BackupFileEnvelope> {
  const salt = generateSalt();
  const { kek } = await deriveMasterKeys('offline-backup', password, salt, DEFAULT_KDF_PARAMS);
  const dek = generateDek();
  try {
    const wrappedDek = await encryptAead(kek, dek, enc.encode('easyssh-backup-dek-v1'));
    const vault = await encryptAead(dek, enc.encode(plaintextJson), enc.encode('easyssh-backup-vault-v1'));
    return {
      format: 'easyssh-backup',
      schemaVersion: 1,
      kdfParams: DEFAULT_KDF_PARAMS,
      kdfSaltB64: bytesToBase64(salt),
      wrappedDek,
      vault,
    };
  } finally {
    kek.fill(0);
    dek.fill(0);
  }
}

export async function importEncryptedBackup(
  envelope: BackupFileEnvelope,
  password: string,
): Promise<string> {
  if (envelope.format !== 'easyssh-backup') {
    throw new Error('Not a valid EasySSH (.easyssh) backup file.');
  }
  const salt = base64ToBytes(envelope.kdfSaltB64);
  const { kek } = await deriveMasterKeys('offline-backup', password, salt, envelope.kdfParams);
  try {
    const dek = await decryptAead(kek, envelope.wrappedDek, enc.encode('easyssh-backup-dek-v1'));
    try {
      const pt = await decryptAead(dek, envelope.vault, enc.encode('easyssh-backup-vault-v1'));
      return dec.decode(pt);
    } finally {
      dek.fill(0);
    }
  } finally {
    kek.fill(0);
  }
}

export interface CloudVaultPushBody {
  expectedVersion: number;
  ciphertextB64: string;
  nonceB64: string;
  kdfSaltB64: string;
  clientWrappedDekB64: string;
  dekForEasyRecoveryB64: string | null;
}

export async function buildCloudVaultPush(
  plaintextJson: string,
  email: string,
  password: string,
  expectedVersion: number,
  recoveryMode: 'easy_recovery' | 'zero_knowledge',
): Promise<CloudVaultPushBody> {
  const salt = generateSalt();
  const { kek } = await deriveMasterKeys(email, password, salt, DEFAULT_KDF_PARAMS);
  const dek = generateDek();
  const aad = enc.encode(`${email.trim().toLowerCase()}:v${expectedVersion + 1}:s1`);
  try {
    const wrapped = await encryptAead(kek, dek, aad);
    const encVault = await encryptAead(dek, enc.encode(plaintextJson), aad);
    const wrappedJson = JSON.stringify({
      kdfParams: DEFAULT_KDF_PARAMS,
      wrappedDek: wrapped,
      aad: dec.decode(aad),
    });
    return {
      expectedVersion,
      ciphertextB64: encVault.ciphertextB64,
      nonceB64: encVault.nonceB64,
      kdfSaltB64: bytesToBase64(salt),
      clientWrappedDekB64: btoa(wrappedJson),
      dekForEasyRecoveryB64: recoveryMode === 'easy_recovery' ? bytesToBase64(dek) : null,
    };
  } finally {
    kek.fill(0);
    dek.fill(0);
  }
}

export async function decryptCloudVaultPull(
  vaultDto: {
    ciphertextB64: string;
    nonceB64: string;
    kdfSaltB64: string;
    clientWrappedDekB64: string;
  },
  email: string,
  password: string,
): Promise<string> {
  const salt = base64ToBytes(vaultDto.kdfSaltB64);
  const meta = JSON.parse(atob(vaultDto.clientWrappedDekB64)) as {
    kdfParams: KdfParams;
    wrappedDek: CipherBlob;
    aad: string;
  };
  const { kek } = await deriveMasterKeys(email, password, salt, meta.kdfParams || DEFAULT_KDF_PARAMS);
  const aad = enc.encode(meta.aad);
  try {
    const dek = await decryptAead(kek, meta.wrappedDek, aad);
    try {
      const pt = await decryptAead(
        dek,
        { nonceB64: vaultDto.nonceB64, ciphertextB64: vaultDto.ciphertextB64 },
        aad,
      );
      return dec.decode(pt);
    } finally {
      dek.fill(0);
    }
  } finally {
    kek.fill(0);
  }
}
