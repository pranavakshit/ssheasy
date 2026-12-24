#!/usr/bin/env bash
set -euo pipefail

# EasySSH idempotent deployment script for Oracle VM (/opt/easyssh)
APP_DIR="/opt/easyssh"
SRC_DIR="${APP_DIR}/src"

mkdir -p "${APP_DIR}/data" "${APP_DIR}/backups" "${APP_DIR}/secrets"
chown -R 10001:10001 "${APP_DIR}/data"

if [ ! -f "${APP_DIR}/secrets/recovery_kms_key" ]; then
  umask 077
  openssl rand -hex 32 > "${APP_DIR}/secrets/recovery_kms_key"
  chown 10001:10001 "${APP_DIR}/secrets/recovery_kms_key"
  chmod 400 "${APP_DIR}/secrets/recovery_kms_key"
  echo "Generated isolated recovery_kms_key (10001:10001, chmod 400)."
fi
chown 10001:10001 "${APP_DIR}/secrets/recovery_kms_key"
chmod 400 "${APP_DIR}/secrets/recovery_kms_key"

if [ ! -f "${APP_DIR}/.env" ]; then
  umask 077
  cat > "${APP_DIR}/.env" <<EOF
JWT_SECRET=$(openssl rand -base64 48 | tr -d '\n')
TOTP_ENCRYPTION_KEY=$(openssl rand -hex 32)
EOF
  chmod 600 "${APP_DIR}/.env"
  echo "Generated /opt/easyssh/.env (chmod 600)."
fi

cd "${SRC_DIR}"
docker compose -f deploy/docker-compose.oracle.yml up -d --build
sleep 4
curl -fsS http://127.0.0.1:8088/healthz
echo ""
echo "EasySSH server healthy on 127.0.0.1:8088"
