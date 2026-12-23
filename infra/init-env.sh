#!/usr/bin/env bash
# Shreshth :: Creates .env with random secrets. Existing values are never changed.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
fill() { if [[ $1 == *=change-me ]]; then echo "${1%%=*}=$(openssl rand -hex 24)"; else echo "$1"; fi; }
if [[ ! -e .env ]]; then
  while IFS= read -r line; do fill "$line"; done < .env.example > .env
  echo "Created .env with random local secrets."
  exit 0
fi
added=()
[[ -z $(tail -c 1 .env) ]] || echo >> .env
while IFS= read -r line; do
  name=${line%%=*}
  [[ $line =~ ^[A-Z][A-Z0-9_]*= ]] || continue
  grep -q "^$name=" .env || { fill "$line" >> .env; added+=("$name"); }
done < .env.example
echo "Kept the existing .env. Added: ${added[*]:-nothing}"
