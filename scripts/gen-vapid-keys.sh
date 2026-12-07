#!/usr/bin/env bash
# Genera un par de llaves VAPID (P-256) para las notificaciones push del dashboard.
#
# Uso:
#   bash scripts/gen-vapid-keys.sh
#
# Pega la salida en el .env del servidor (PUSH_ENABLED=true, VAPID_PUBLIC_KEY,
# VAPID_PRIVATE_KEY, VAPID_SUBJECT) y reinicia el backend.
# Las llaves deben mantenerse estables: si cambian, los dispositivos tienen que
# volver a activar las notificaciones.

set -euo pipefail

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

openssl ecparam -name prime256v1 -genkey -noout -out "$TMP_DIR/vapid.pem"

# Punto público sin comprimir: últimos 65 bytes del SubjectPublicKeyInfo (0x04 || X || Y)
PUB_HEX="$(openssl ec -in "$TMP_DIR/vapid.pem" -pubout -outform DER 2>/dev/null | tail -c 65 | xxd -p -c 200)"

# Escalar privado (sección "priv:" del texto de la llave)
PRIV_HEX="$(openssl ec -in "$TMP_DIR/vapid.pem" -text -noout 2>/dev/null \
  | sed -n '/priv:/,/pub:/p' \
  | grep -v 'priv:' | grep -v 'pub:' \
  | tr -d ' :\n')"

python3 - "$PUB_HEX" "$PRIV_HEX" <<'PY'
import base64
import sys

pub = bytes.fromhex(sys.argv[1])
priv = bytes.fromhex(sys.argv[2]).rjust(32, b'\0')

def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).decode().rstrip('=')

print("# Copia estas líneas en el .env del servidor")
print("PUSH_ENABLED=true")
print("VAPID_PUBLIC_KEY=" + b64url(pub))
print("VAPID_PRIVATE_KEY=" + b64url(priv))
print("VAPID_SUBJECT=mailto:admin@benditochicharron.tech")
PY
