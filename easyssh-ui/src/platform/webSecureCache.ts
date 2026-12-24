// Encrypted Web cache & sync secret storage using a non-extractable WebCrypto
// AES-256-GCM key stored in IndexedDB. Zero secrets are ever written to localStorage.

const DB_NAME = 'easyssh_secure_db';
const STORE_NAME = 'kv';
const WRAP_KEY_ID = 'wrap_key_v1';
const SYNC_SECRET_ID = 'sync_secret_v1';
const VAULT_CACHE_ID = 'vault_cache_v1';

interface EncryptedEntry {
  iv: Uint8Array;
  ct: ArrayBuffer;
}

const enc = new TextEncoder();
const dec = new TextDecoder();

function hasIndexedDb(): boolean {
  return typeof indexedDB !== 'undefined' && typeof crypto?.subtle !== 'undefined';
}

function openDb(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, 1);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains(STORE_NAME)) {
        db.createObjectStore(STORE_NAME);
      }
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error ?? new Error('Failed to open IndexedDB'));
  });
}

async function idbGet<T>(key: string): Promise<T | undefined> {
  if (!hasIndexedDb()) return undefined;
  const db = await openDb();
  try {
    return await new Promise<T | undefined>((resolve, reject) => {
      const tx = db.transaction(STORE_NAME, 'readonly');
      const req = tx.objectStore(STORE_NAME).get(key);
      req.onsuccess = () => resolve(req.result as T | undefined);
      req.onerror = () => reject(req.error);
    });
  } finally {
    db.close();
  }
}

async function idbSet(key: string, val: unknown): Promise<void> {
  if (!hasIndexedDb()) return;
  const db = await openDb();
  try {
    await new Promise<void>((resolve, reject) => {
      const tx = db.transaction(STORE_NAME, 'readwrite');
      tx.objectStore(STORE_NAME).put(val, key);
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error);
    });
  } finally {
    db.close();
  }
}

async function idbDelete(key: string): Promise<void> {
  if (!hasIndexedDb()) return;
  const db = await openDb();
  try {
    await new Promise<void>((resolve, reject) => {
      const tx = db.transaction(STORE_NAME, 'readwrite');
      tx.objectStore(STORE_NAME).delete(key);
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error);
    });
  } finally {
    db.close();
  }
}

async function getOrCreateWrapKey(): Promise<CryptoKey | null> {
  if (!hasIndexedDb()) return null;
  const existing = await idbGet<CryptoKey>(WRAP_KEY_ID);
  if (existing) return existing;
  // Non-extractable AES-256-GCM key: JavaScript can encrypt/decrypt but cannot export key bytes
  const fresh = await crypto.subtle.generateKey(
    { name: 'AES-GCM', length: 256 },
    false,
    ['encrypt', 'decrypt'],
  );
  await idbSet(WRAP_KEY_ID, fresh);
  return fresh;
}

async function encryptString(key: CryptoKey, plaintext: string, aad: string): Promise<EncryptedEntry> {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ct = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv, additionalData: enc.encode(aad), tagLength: 128 },
    key,
    enc.encode(plaintext),
  );
  return { iv, ct };
}

async function decryptString(key: CryptoKey, entry: EncryptedEntry, aad: string): Promise<string> {
  const iv = new Uint8Array(entry.iv);
  const pt = await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv, additionalData: enc.encode(aad), tagLength: 128 },
    key,
    entry.ct,
  );
  return dec.decode(pt);
}

export const webSecureCache = {
  async saveSyncSecret(secret: string | null): Promise<void> {
    if (!hasIndexedDb()) return;
    if (!secret) {
      await idbDelete(SYNC_SECRET_ID);
      return;
    }
    const key = await getOrCreateWrapKey();
    if (!key) return;
    const encEntry = await encryptString(key, secret, 'easyssh-web-sync-secret');
    await idbSet(SYNC_SECRET_ID, encEntry);
  },

  async loadSyncSecret(): Promise<string | null> {
    try {
      const key = await idbGet<CryptoKey>(WRAP_KEY_ID);
      const entry = await idbGet<EncryptedEntry>(SYNC_SECRET_ID);
      if (!key || !entry) return null;
      return await decryptString(key, entry, 'easyssh-web-sync-secret');
    } catch {
      return null;
    }
  },

  async saveVaultSnapshotJson(json: string): Promise<void> {
    if (!hasIndexedDb()) return;
    const key = await getOrCreateWrapKey();
    if (!key) return;
    const encEntry = await encryptString(key, json, 'easyssh-web-vault-cache');
    await idbSet(VAULT_CACHE_ID, encEntry);
  },

  async loadVaultSnapshotJson(): Promise<string | null> {
    try {
      const key = await idbGet<CryptoKey>(WRAP_KEY_ID);
      const entry = await idbGet<EncryptedEntry>(VAULT_CACHE_ID);
      if (!key || !entry) return null;
      return await decryptString(key, entry, 'easyssh-web-vault-cache');
    } catch {
      return null;
    }
  },

  async clearAll(): Promise<void> {
    await Promise.allSettled([
      idbDelete(SYNC_SECRET_ID),
      idbDelete(VAULT_CACHE_ID),
      idbDelete(WRAP_KEY_ID),
    ]);
  },
};
