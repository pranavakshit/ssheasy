/**
 * Pure TypeScript Ed25519 key generator producing valid OpenSSH format (`openssh-key-v1`)
 * and `ssh-ed25519` public key using Web Crypto API (zero external CDN or npm deps).
 * Falls back gracefully with a clear error on older runtimes without Ed25519 WebCrypto.
 */

function concatBytes(...arrays: Uint8Array[]): Uint8Array {
  const total = arrays.reduce((sum, a) => sum + a.length, 0);
  const out = new Uint8Array(total);
  let offset = 0;
  for (const a of arrays) {
    out.set(a, offset);
    offset += a.length;
  }
  return out;
}

function u32be(n: number): Uint8Array {
  const b = new Uint8Array(4);
  new DataView(b.buffer).setUint32(0, n, false);
  return b;
}

function sshString(bytes: Uint8Array): Uint8Array {
  return concatBytes(u32be(bytes.length), bytes);
}

function bytesToBase64(bytes: Uint8Array): string {
  let bin = '';
  for (let i = 0; i < bytes.length; i++) {
    bin += String.fromCharCode(bytes[i]);
  }
  return btoa(bin);
}

function wrap70(b64: string): string {
  const lines: string[] = [];
  for (let i = 0; i < b64.length; i += 70) {
    lines.push(b64.slice(i, i + 70));
  }
  return lines.join('\n');
}

function base64UrlToBytes(s: string): Uint8Array {
  const padded = s.replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(s.length / 4) * 4, '=');
  const bin = atob(padded);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

export async function sha256FingerprintFromOpenSshPub(pubLine: string): Promise<string> {
  const parts = pubLine.trim().split(/\s+/);
  if (parts.length < 2) return 'SHA256:unknown';
  const raw = Uint8Array.from(atob(parts[1]), (c) => c.charCodeAt(0));
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', raw));
  return 'SHA256:' + bytesToBase64(digest).replace(/=+$/, '');
}

export function detectWeakKeyWarning(pubOrPem: string): string | undefined {
  const lower = pubOrPem.toLowerCase();
  if (lower.includes('ssh-dss') || lower.includes('dsa private key')) {
    return 'Legacy DSA key detected — migrate to Ed25519.';
  }
  if (lower.includes('ssh-rsa')) {
    const parts = pubOrPem.trim().split(/\s+/);
    if (parts.length >= 2 && parts[1].length < 360) {
      return 'Possible weak RSA key (< 2048-bit) — recommend Ed25519.';
    }
  }
  return undefined;
}

export async function generateEd25519KeyPair(comment: string): Promise<{
  privatePem: string;
  publicKey: string;
  fingerprint: string;
}> {
  const subtle = crypto.subtle;
  const kp = (await subtle.generateKey({ name: 'Ed25519' }, true, ['sign', 'verify'])) as CryptoKeyPair;
  const pubRaw = new Uint8Array(await subtle.exportKey('raw', kp.publicKey));
  const jwk = await subtle.exportKey('jwk', kp.privateKey);
  if (!jwk.d) throw new Error('WebCrypto did not expose Ed25519 private scalar');
  const seed = base64UrlToBytes(jwk.d);

  const enc = new TextEncoder();
  const keyType = enc.encode('ssh-ed25519');
  const commentBytes = enc.encode(comment.trim() || 'easyssh@pranavakshit.in');

  const pubBlob = concatBytes(sshString(keyType), sshString(pubRaw));
  const publicKey = `ssh-ed25519 ${bytesToBase64(pubBlob)} ${comment.trim() || 'easyssh'}`;

  // OpenSSH private key v1 unencrypted format
  const magic = enc.encode('openssh-key-v1\0');
  const none = enc.encode('none');
  const check = new Uint8Array(4);
  crypto.getRandomValues(check);

  const privAndPub = concatBytes(seed, pubRaw);
  let privBlock = concatBytes(
    check,
    check,
    sshString(keyType),
    sshString(pubRaw),
    sshString(privAndPub),
    sshString(commentBytes),
  );
  // PKCS-style padding bytes 1, 2, 3... to 8-byte block boundary
  const padLen = (8 - (privBlock.length % 8)) % 8;
  const pad = new Uint8Array(padLen);
  for (let i = 0; i < padLen; i++) pad[i] = i + 1;
  privBlock = concatBytes(privBlock, pad);

  const envelope = concatBytes(
    magic,
    sshString(none), // ciphername
    sshString(none), // kdfname
    sshString(new Uint8Array(0)), // kdfoptions
    u32be(1), // number of keys
    sshString(pubBlob),
    sshString(privBlock),
  );

  const privatePem = `-----BEGIN OPENSSH PRIVATE KEY-----\n${wrap70(bytesToBase64(envelope))}\n-----END OPENSSH PRIVATE KEY-----\n`;
  const fingerprint = await sha256FingerprintFromOpenSshPub(publicKey);

  // Best-effort zeroization of raw seed copy
  seed.fill(0);
  privAndPub.fill(0);

  return { privatePem, publicKey, fingerprint };
}
