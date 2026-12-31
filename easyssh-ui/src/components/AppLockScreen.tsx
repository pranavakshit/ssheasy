import React, { useEffect, useState } from 'react';
import { Eye, EyeOff, Fingerprint, KeyRound, Lock, LogOut, ShieldCheck } from 'lucide-react';
import { apiFetch, getAuthState, persistNativeAuthTokens, setAuthState } from '../platform/authStore';
import { getTransport } from '../platform/transport';
import type { LockCapabilities } from '../platform/types';

function b64uToBytes(b64u: string): Uint8Array {
  const padded = b64u.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((b64u.length + 3) % 4);
  const bin = atob(padded);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

function bytesToB64u(buf: ArrayBuffer): string {
  const bytes = new Uint8Array(buf);
  let bin = '';
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

interface AppLockScreenProps {
  apiBase: string;
  email: string;
  onUnlock: () => void;
  onSignOut: () => void;
  onToast: (msg: string, kind?: 'info' | 'success' | 'error') => void;
}

export function AppLockScreen({
  apiBase,
  email,
  onUnlock,
  onSignOut,
  onToast,
}: AppLockScreenProps) {
  const transport = getTransport();
  const [caps, setCaps] = useState<LockCapabilities | null>(null);
  const [password, setPassword] = useState('');
  const [showPass, setShowPass] = useState(false);
  const [showPwForm, setShowPwForm] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    transport
      .appLockCapabilities()
      .then(setCaps)
      .catch(() => setCaps(null));
  }, [transport]);

  const handleOsUnlock = async () => {
    setError(null);
    setBusy(true);
    try {
      const ok = await transport.appLockVerifyOs('Unlock EasySSH');
      if (ok) {
        onUnlock();
      } else {
        setError('Verification cancelled or did not succeed. Try again or use a fallback.');
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  };

  const handlePasskeyUnlock = async () => {
    setError(null);
    if (typeof window === 'undefined' || typeof PublicKeyCredential === 'undefined' || !navigator.credentials?.get) {
      setError('Passkeys are not supported in this runtime. Use OS Unlock or account password.');
      return;
    }
    setBusy(true);
    try {
      const optResp = await apiFetch(
        apiBase,
        '/v1/auth/passkey/unlock/options',
        { method: 'POST', body: JSON.stringify({ email: email || undefined }) },
        false,
      );
      const optData = await optResp.json();
      if (!optResp.ok) throw new Error(optData.error || 'Could not start passkey challenge.');

      const rawPk = optData.publicKey;
      const pkOptions: PublicKeyCredentialRequestOptions =
        typeof (PublicKeyCredential as unknown as { parseRequestOptionsFromJSON?: (j: unknown) => PublicKeyCredentialRequestOptions })
          .parseRequestOptionsFromJSON === 'function'
          ? (PublicKeyCredential as unknown as { parseRequestOptionsFromJSON: (j: unknown) => PublicKeyCredentialRequestOptions })
              .parseRequestOptionsFromJSON(rawPk)
          : {
              challenge: b64uToBytes(rawPk.challenge) as unknown as BufferSource,
              rpId: rawPk.rpId,
              timeout: rawPk.timeout ?? 60000,
              userVerification: rawPk.userVerification ?? 'preferred',
              allowCredentials: Array.isArray(rawPk.allowCredentials)
                ? rawPk.allowCredentials.map((c: { type: 'public-key'; id: string }) => ({
                    type: c.type,
                    id: b64uToBytes(c.id) as unknown as BufferSource,
                  }))
                : undefined,
            };

      const cred = (await navigator.credentials.get({ publicKey: pkOptions })) as PublicKeyCredential | null;
      if (!cred) throw new Error('Passkey prompt dismissed.');
      const resp = cred.response as AuthenticatorAssertionResponse;
      const verifyResp = await apiFetch(
        apiBase,
        '/v1/auth/passkey/unlock/verify',
        {
          method: 'POST',
          body: JSON.stringify({
            challengeId: optData.challengeId,
            credentialId: bytesToB64u(cred.rawId),
            clientDataJson: bytesToB64u(resp.clientDataJSON),
            authenticatorData: bytesToB64u(resp.authenticatorData),
            signature: bytesToB64u(resp.signature),
            deviceLabel: transport.isDesktop ? 'EasySSH Desktop' : 'EasySSH Web',
          }),
        },
        false,
      );
      const data = await verifyResp.json();
      if (!verifyResp.ok) throw new Error(data.error || 'Passkey verification failed.');
      if (data.accessToken && data.user) {
        await persistNativeAuthTokens(data.refreshToken, data.trustedDeviceToken);
        setAuthState({ accessToken: data.accessToken, user: data.user });
      }
      onToast('Unlocked with passkey.', 'success');
      onUnlock();
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setError(msg.includes('NotAllowedError') ? 'Passkey prompt cancelled.' : msg);
    } finally {
      setBusy(false);
    }
  };

  const handlePasswordUnlock = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);
    const activeEmail = email || getAuthState().user?.email || '';
    if (!activeEmail) {
      setError('No signed-in email available for online password verification. Use OS Unlock instead.');
      return;
    }
    setBusy(true);
    try {
      const resp = await apiFetch(
        apiBase,
        '/v1/auth/login',
        {
          method: 'POST',
          body: JSON.stringify({
            email: activeEmail,
            password,
            deviceLabel: transport.isDesktop ? 'EasySSH Desktop Unlock' : 'EasySSH Web Unlock',
          }),
        },
        false,
      );
      const data = await resp.json();
      if (!resp.ok) throw new Error(data.error || 'Incorrect account password.');
      if (data.accessToken && data.user) {
        await persistNativeAuthTokens(data.refreshToken, data.trustedDeviceToken);
        setAuthState({ accessToken: data.accessToken, user: data.user });
      }
      setPassword('');
      onUnlock();
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  };

  const passkeyReady = typeof window !== 'undefined' && typeof PublicKeyCredential !== 'undefined';

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 900,
        display: 'flex',
        flexDirection: 'column',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 24,
        background: 'var(--bg-canvas)',
        backdropFilter: 'blur(8px)',
      }}
      role="dialog"
      aria-modal="true"
      aria-label="EasySSH App Lock"
    >
      <div className="settings-section" style={{ width: 'min(420px, 100%)', padding: 28, gap: 16 }}>
        <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 10, textAlign: 'center' }}>
          <div
            style={{
              width: 52,
              height: 52,
              borderRadius: '50%',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center',
              background: 'var(--accent-soft)',
              color: 'var(--accent)',
            }}
          >
            <Lock size={24} />
          </div>
          <div>
            <h1 style={{ margin: 0, fontSize: 19 }}>EasySSH Locked</h1>
            <p style={{ margin: '4px 0 0', fontSize: 12.5, color: 'var(--text-secondary)' }}>
              {email ? `Active sessions stay alive behind lock for ${email}.` : 'Active sessions stay alive behind lock.'}
            </p>
          </div>
        </div>

        {error && (
          <div className="alert alert-danger">
            <span>{error}</span>
          </div>
        )}

        <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
          {transport.isDesktop && (
            <button type="button" className="btn btn-primary" disabled={busy} onClick={handleOsUnlock}>
              <Fingerprint size={16} />
              Unlock with {caps?.label || 'Biometrics / Passcode'}
            </button>
          )}

          {passkeyReady && (
            <button
              type="button"
              className={transport.isDesktop ? 'btn' : 'btn btn-primary'}
              disabled={busy}
              onClick={handlePasskeyUnlock}
            >
              <KeyRound size={15} />
              Unlock with Passkey
            </button>
          )}

          {!showPwForm ? (
            <button type="button" className="btn" onClick={() => setShowPwForm(true)}>
              <ShieldCheck size={15} />
              Use Account Password
            </button>
          ) : (
            <form onSubmit={handlePasswordUnlock} style={{ display: 'flex', flexDirection: 'column', gap: 10, marginTop: 4 }}>
              <div className="field">
                <label htmlFor="lock-pw">Account Password</label>
                <div className="input-with-btn">
                  <input
                    id="lock-pw"
                    type={showPass ? 'text' : 'password'}
                    className="input"
                    autoFocus
                    autoComplete="current-password"
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                    required
                  />
                  <button
                    type="button"
                    className="btn btn-icon"
                    aria-label={showPass ? 'Hide password' : 'Show password'}
                    onClick={() => setShowPass((v) => !v)}
                  >
                    {showPass ? <EyeOff size={15} /> : <Eye size={15} />}
                  </button>
                </div>
              </div>
              <button type="submit" className="btn btn-primary" disabled={busy || !password}>
                Verify &amp; Unlock
              </button>
            </form>
          )}
        </div>

        <button
          type="button"
          className="btn btn-ghost btn-sm"
          style={{ alignSelf: 'center' }}
          disabled={busy}
          onClick={onSignOut}
        >
          <LogOut size={13} />
          Sign Out
        </button>
      </div>
    </div>
  );
}
