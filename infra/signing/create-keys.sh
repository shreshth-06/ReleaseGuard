#!/bin/bash
set -euo pipefail
PRIVATE=/private/core-signing-key.pem PUBLIC=/public/core-signing-key.pub.pem
umask 077
if [[ ! -s $PRIVATE ]]; then
  openssl genpkey -algorithm ed25519 -out $PRIVATE.new
  mv $PRIVATE.new $PRIVATE
  echo "Signing key created"
fi
openssl pkey -in $PRIVATE -pubout -out $PUBLIC.new
mv $PUBLIC.new $PUBLIC
chown 10001:10001 /private $PRIVATE
chmod 500 /private
chmod 400 $PRIVATE
chmod 755 /public
chmod 444 $PUBLIC
