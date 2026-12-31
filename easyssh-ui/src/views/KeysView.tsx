import React, { useState } from 'react';
import { AlertTriangle, Copy, KeyRound, Plus, Send, Trash2, Upload } from 'lucide-react';
import { Modal } from '../components/Modal';
import { SkeletonCard, SkeletonRegion } from '../components/Skeleton';
import type { ConnectionProfile, StoredKeySummary } from '../platform/types';
import { getTransport } from '../platform/transport';

interface KeysViewProps {
  keys: StoredKeySummary[];
  profiles: ConnectionProfile[];
  loading?: boolean;
  recycleCount?: number;
  onRefresh: () => Promise<void>;
  onOpenRecycleBin?: () => void;
  onToast: (msg: string, kind?: 'info' | 'success' | 'error') => void;
}

export function KeysView({
  keys,
  profiles,
  loading = false,
  recycleCount = 0,
  onRefresh,
  onOpenRecycleBin,
  onToast,
}: KeysViewProps) {
  const transport = getTransport();

  const [genOpen, setGenOpen] = useState(false);
  const [genName, setGenName] = useState('easyssh-ed25519');
  const [genPass, setGenPass] = useState('');

  const [importOpen, setImportOpen] = useState(false);
  const [impName, setImpName] = useState('');
  const [impPriv, setImpPriv] = useState('');
  const [impPub, setImpPub] = useState('');
  const [impPass, setImpPass] = useState('');

  const [deployKey, setDeployKey] = useState<StoredKeySummary | null>(null);
  const [deployProfileId, setDeployProfileId] = useState('');
  const [deployPassword, setDeployPassword] = useState('');
  const [busy, setBusy] = useState(false);

  const handleGenerate = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!genName.trim()) return;
    setBusy(true);
    try {
      await transport.generateEd25519Key(genName.trim(), genPass || undefined);
      setGenOpen(false);
      setGenPass('');
      await onRefresh();
      onToast('Generated Ed25519 key pair.', 'success');
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const handleImport = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!impName.trim() || !impPriv.trim()) {
      onToast('Key name and private key PEM are required.', 'error');
      return;
    }
    setBusy(true);
    try {
      await transport.importKey(impName.trim(), impPriv.trim(), impPub.trim(), impPass || undefined);
      setImportOpen(false);
      setImpName('');
      setImpPriv('');
      setImpPub('');
      setImpPass('');
      await onRefresh();
      onToast('Key imported.', 'success');
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const handleDeploy = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!deployKey || !deployProfileId) return;
    setBusy(true);
    try {
      const msg = await transport.deployPublicKey(deployKey.id, deployProfileId, deployPassword || undefined);
      setDeployKey(null);
      setDeployPassword('');
      onToast(msg || 'Public key installed in ~/.ssh/authorized_keys.', 'success');
    } catch (err) {
      onToast(String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const copyPub = async (k: StoredKeySummary) => {
    try {
      await navigator.clipboard.writeText(k.publicKey);
      onToast('Public key copied to clipboard.', 'success');
    } catch {
      onToast('Clipboard permission denied.', 'error');
    }
  };

  return (
    <div className="page-scroll">
      <div className="page-header">
        <div>
          <h1 className="page-title">SSH Keys</h1>
          <p className="page-subtitle">
            Generate Ed25519 key pairs locally and deploy public keys to servers in one click.
          </p>
        </div>
        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
          {onOpenRecycleBin && (
            <button type="button" className="btn" onClick={onOpenRecycleBin}>
              <Trash2 size={15} />
              Recycle Bin{recycleCount > 0 ? ` (${recycleCount})` : ''}
            </button>
          )}
          <button type="button" className="btn" onClick={() => setImportOpen(true)}>
            <Upload size={15} />
            Import Key
          </button>
          <button type="button" className="btn btn-primary" onClick={() => setGenOpen(true)}>
            <Plus size={15} />
            Generate Ed25519
          </button>
        </div>
      </div>

      {loading && keys.length === 0 ? (
        <SkeletonRegion label="Loading SSH keys" busy className="profile-grid">
          <SkeletonCard lines={2} />
          <SkeletonCard lines={2} />
        </SkeletonRegion>
      ) : keys.length === 0 ? (
        <div className="empty-state">
          <KeyRound size={32} />
          <div>
            <strong>No SSH keys stored yet</strong>
            <div style={{ marginTop: 4, fontSize: 12.5 }}>
              Ed25519 keys are small, fast, and recommended over legacy RSA or DSA.
            </div>
          </div>
          <button type="button" className="btn btn-primary" onClick={() => setGenOpen(true)}>
            <Plus size={15} />
            Generate Ed25519 Key
          </button>
        </div>
      ) : (
        <div className="profile-grid">
          {keys.map((k) => (
            <article key={k.id} className="card">
              <div className="card-header">
                <div style={{ minWidth: 0 }}>
                  <h2 className="card-title">{k.name}</h2>
                  <div className="chip-row" style={{ marginTop: 4 }}>
                    <span className="badge badge-accent">{k.keyType}</span>
                    {k.hasPassphrase && <span className="badge badge-neutral">Passphrase</span>}
                  </div>
                </div>
                <button
                  type="button"
                  className="btn btn-ghost btn-icon"
                  aria-label={`Delete key ${k.name}`}
                  onClick={async () => {
                    await transport.deleteKey(k.id);
                    await onRefresh();
                    onToast(`Moved key "${k.name}" to Recycle Bin (30d).`, 'success');
                  }}
                >
                  <Trash2 size={14} />
                </button>
              </div>
              <div className="card-meta" style={{ wordBreak: 'break-all' }}>
                {k.fingerprint}
              </div>
              {k.warning && (
                <div className="alert alert-warning" style={{ padding: '6px 10px' }}>
                  <AlertTriangle size={14} style={{ flexShrink: 0 }} />
                  <span>{k.warning}</span>
                </div>
              )}
              <div className="card-actions">
                <button type="button" className="btn btn-sm" onClick={() => copyPub(k)}>
                  <Copy size={13} />
                  Copy Public Key
                </button>
                <button
                  type="button"
                  className="btn btn-primary btn-sm"
                  disabled={profiles.length === 0}
                  onClick={() => {
                    setDeployKey(k);
                    setDeployProfileId(profiles[0]?.id ?? '');
                    setDeployPassword('');
                  }}
                >
                  <Send size={13} />
                  Deploy
                </button>
              </div>
            </article>
          ))}
        </div>
      )}

      <Modal
        open={genOpen}
        title="Generate Ed25519 Key Pair"
        onClose={() => setGenOpen(false)}
        footer={
          <>
            <button type="button" className="btn" onClick={() => setGenOpen(false)}>
              Cancel
            </button>
            <button type="submit" form="gen-key-form" className="btn btn-primary" disabled={busy}>
              Generate Key
            </button>
          </>
        }
      >
        <form id="gen-key-form" onSubmit={handleGenerate} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <div className="field">
            <label htmlFor="key-name">Key Name / Comment</label>
            <input
              id="key-name"
              className="input"
              value={genName}
              onChange={(e) => setGenName(e.target.value)}
              required
              autoFocus
            />
          </div>
          <div className="field">
            <label htmlFor="key-pass">Optional Passphrase</label>
            <input
              id="key-pass"
              type="password"
              className="input"
              value={genPass}
              onChange={(e) => setGenPass(e.target.value)}
              autoComplete="new-password"
            />
          </div>
        </form>
      </Modal>

      <Modal
        open={importOpen}
        title="Import SSH Key"
        onClose={() => setImportOpen(false)}
        footer={
          <>
            <button type="button" className="btn" onClick={() => setImportOpen(false)}>
              Cancel
            </button>
            <button type="submit" form="imp-key-form" className="btn btn-primary" disabled={busy}>
              Import
            </button>
          </>
        }
      >
        <form id="imp-key-form" onSubmit={handleImport} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <div className="field">
            <label htmlFor="imp-name">Key Name</label>
            <input id="imp-name" className="input" value={impName} onChange={(e) => setImpName(e.target.value)} required autoFocus />
          </div>
          <div className="field">
            <label htmlFor="imp-priv">Private Key (OpenSSH / PEM)</label>
            <textarea
              id="imp-priv"
              className="textarea mono"
              value={impPriv}
              onChange={(e) => setImpPriv(e.target.value)}
              placeholder="-----BEGIN OPENSSH PRIVATE KEY-----"
              required
            />
          </div>
          <div className="field">
            <label htmlFor="imp-pub">Public Key (optional)</label>
            <input
              id="imp-pub"
              className="input mono"
              value={impPub}
              onChange={(e) => setImpPub(e.target.value)}
              placeholder="ssh-ed25519 AAAA..."
              spellCheck={false}
            />
          </div>
          <div className="field">
            <label htmlFor="imp-pass">Passphrase (optional)</label>
            <input id="imp-pass" type="password" className="input" value={impPass} onChange={(e) => setImpPass(e.target.value)} />
          </div>
        </form>
      </Modal>

      <Modal
        open={Boolean(deployKey)}
        title="Deploy Public Key to authorized_keys"
        onClose={() => setDeployKey(null)}
        footer={
          <>
            <button type="button" className="btn" onClick={() => setDeployKey(null)}>
              Cancel
            </button>
            <button type="submit" form="deploy-key-form" className="btn btn-primary" disabled={busy}>
              Install Key
            </button>
          </>
        }
      >
        <form id="deploy-key-form" onSubmit={handleDeploy} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <p style={{ margin: 0, fontSize: 12.5, color: 'var(--text-secondary)' }}>
            Safely creates <code>~/.ssh</code> (<code>0700</code>), appends the public key if absent, and enforces{' '}
            <code>0600</code> permissions on <code>~/.ssh/authorized_keys</code>.
          </p>
          <div className="field">
            <label htmlFor="dep-host">Target Host</label>
            <select
              id="dep-host"
              className="select"
              value={deployProfileId}
              onChange={(e) => setDeployProfileId(e.target.value)}
              required
            >
              {profiles.map((p) => (
                <option key={p.id} value={p.id}>
                  {p.name} ({p.username}@{p.host}:{p.port})
                </option>
              ))}
            </select>
          </div>
          <div className="field">
            <label htmlFor="dep-pass">Password Override (optional, for bootstrap login)</label>
            <input
              id="dep-pass"
              type="password"
              className="input"
              value={deployPassword}
              onChange={(e) => setDeployPassword(e.target.value)}
            />
          </div>
        </form>
      </Modal>
    </div>
  );
}
