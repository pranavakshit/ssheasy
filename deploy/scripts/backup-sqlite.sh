#!/usr/bin/env bash
set -euo pipefail

# Atomic SQLite online backup for EasySSH (/opt/easyssh/data/easyssh.db).
# Strictly excludes /opt/easyssh/secrets/recovery_kms_key so leaked DB snapshots
# alone cannot unwrap Easy Recovery vaults.

DB_PATH="/opt/easyssh/data/easyssh.db"
BACKUP_DIR="/opt/easyssh/backups"
KEEP_DAYS=14
STAMP="$(date -u +%Y%m%d-%H%M%S)"
TMP_DB="${BACKUP_DIR}/easyssh-${STAMP}.db"
OUT_GZ="${TMP_DB}.gz"

if [ ! -f "${DB_PATH}" ]; then
  echo "easyssh-backup: database not found at ${DB_PATH}" >&2
  exit 0
fi

mkdir -p "${BACKUP_DIR}"
chmod 700 "${BACKUP_DIR}"
umask 077

# Use Python's built-in sqlite3 online backup API (safe under active WAL writes, zero extra deps)
python3 - "${DB_PATH}" "${TMP_DB}" <<'PY'
import sqlite3, sys
src_path, dst_path = sys.argv[1], sys.argv[2]
src = sqlite3.connect(f"file:{src_path}?mode=ro", uri=True)
dst = sqlite3.connect(dst_path)
try:
    src.backup(dst)
    chk = dst.execute("PRAGMA integrity_check;").fetchone()[0]
    if chk != "ok":
        raise RuntimeError(f"Backup integrity check failed: {chk}")
finally:
    dst.close()
    src.close()
PY

gzip -9 "${TMP_DB}"
chmod 600 "${OUT_GZ}"

# Prune backups older than 14 days (matches PRIVACY.md retention commitment)
find "${BACKUP_DIR}" -maxdepth 1 -type f -name 'easyssh-*.db.gz' -mtime "+${KEEP_DAYS}" -delete

echo "easyssh-backup: ok -> ${OUT_GZ} ($(stat -c%s "${OUT_GZ}") bytes)"
