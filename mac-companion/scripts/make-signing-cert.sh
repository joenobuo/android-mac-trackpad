#!/bin/bash
# Creates a self-signed Code Signing certificate "MacTrackpad Dev" in the login keychain so that
# rebuilds of MacTrackpadCompanion keep their TCC (Accessibility) grant: TCC keys the grant on the
# app's designated requirement (identifier + signing certificate), not on the binary's cdhash.
# Idempotent: exits 0 if the identity already exists. No Apple Developer account needed.
set -euo pipefail
NAME="${1:-MacTrackpad Dev}"
if security find-identity -v -p codesigning 2>/dev/null | grep -q "\"$NAME\""; then
  echo "identity '$NAME' already exists"; exit 0
fi
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
cat > "$TMP/ext.cnf" <<EOF
[req]
distinguished_name = dn
x509_extensions = ext
prompt = no
[dn]
CN = $NAME
[ext]
keyUsage = critical, digitalSignature
extendedKeyUsage = critical, codeSigning
basicConstraints = critical, CA:false
subjectKeyIdentifier = hash
EOF
openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -config "$TMP/ext.cnf" \
  -keyout "$TMP/key.pem" -out "$TMP/cert.pem" >/dev/null 2>&1
# The pkcs12 password "x" is a throwaway used only within this run (file lives in $TMP and is removed on exit).
# OpenSSL 3 defaults to AES/PBKDF2/SHA-256 for PKCS#12, which macOS `security import` cannot read
# ("MAC verification failed"). Force the legacy PBE algorithms that Keychain accepts.
openssl pkcs12 -export -inkey "$TMP/key.pem" -in "$TMP/cert.pem" -out "$TMP/id.p12" -passout pass:x -name "$NAME" \
  -keypbe PBE-SHA1-3DES -certpbe PBE-SHA1-3DES -macalg sha1
KEYCHAIN="$HOME/Library/Keychains/login.keychain-db"
security import "$TMP/id.p12" -k "$KEYCHAIN" -P x -T /usr/bin/codesign -T /usr/bin/security >/dev/null
# Trust the cert for code signing (user trust store; a password dialog may appear once).
security add-trusted-cert -r trustRoot -p codeSign -k "$KEYCHAIN" "$TMP/cert.pem"
# Let codesign use the key without a prompt per build. This fails on a login keychain that has a
# real password (a bare "" password does not unlock it); when it fails, codesign will prompt once
# on the first build instead.
if ! security set-key-partition-list -S apple-tool:,apple: -s "$KEYCHAIN" >/dev/null 2>&1; then
  echo "note: could not pre-authorize the key; the first codesign run will ask for the keychain password — click \"Always Allow\" (not \"Allow\") so it does not ask again." >&2
fi
if security find-identity -v -p codesigning 2>/dev/null | grep -qF "\"$NAME\""; then
  echo "created identity '$NAME'"
else
  echo "warning: import succeeded but '$NAME' is not listed as a code-signing identity yet; open Keychain Access and check the certificate's trust settings (Code Signing: Always Trust)" >&2
fi
