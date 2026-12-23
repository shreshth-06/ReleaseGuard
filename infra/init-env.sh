#!/usr/bin/env bash
# Shreshth :: Creates .env with random secrets. Existing values are never changed.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
defaults() {
  cat <<'SETTINGS'
# Local settings of ReleaseGuard. This file holds real secrets: keep it private.

APP_PROFILE=local

POSTGRES_DB=releaseguard
POSTGRES_USER=releaseguard
POSTGRES_PASSWORD=change-me
REDIS_PASSWORD=change-me

# The first administrator, created when the database has no accounts. Sign in with these at http://localhost:3000.
ADMIN_EMAIL=admin@releaseguard.example
ADMIN_PASSWORD=change-me
# The only addresses projects may test, comma separated and exact. Never add this Mac, production or private services.
ALLOWED_TARGETS=http://buggyshop:3001
# Target host names that may have a private address. Every other target must have a public one.
INTERNAL_TARGET_HOSTS=buggyshop
# false only because this Mac uses plain http. Must be true behind https.
SESSION_COOKIE_SECURE=false

# Object storage (SeaweedFS, S3 API). Core may only read; the Worker may only write.
S3_BUCKET=releaseguard-artifacts
S3_CORE_ACCESS_KEY=change-me
S3_CORE_SECRET_KEY=change-me
S3_WORKER_ACCESS_KEY=change-me
S3_WORKER_SECRET_KEY=change-me
# After how many days infra/evidence-storage.sh may offer evidence for deletion. 0 keeps it for ever. Nothing is ever deleted by itself.
ARTIFACT_RETENTION_DAYS=0

# BuggyShop's synthetic test account. It exists only in the demo shop.
RG_QA_EMAIL=qa.shopper@buggyshop.example
RG_QA_PASSWORD=change-me

# Seeded defects to switch on, for example BUG-03,BUG-07. Empty means a healthy shop.
BUGGYSHOP_DEFECTS=
# BUG-08 only: how long a slow stock check takes, and the seed of its repeatable pattern.
BUGGYSHOP_DELAY_MS=20000
BUGGYSHOP_SEED=8

# Memory limit per container. Docker's total is set in Docker Desktop.
POSTGRES_MEMORY=512m
KAFKA_MEMORY=1g
REDIS_MEMORY=128m
SEAWEEDFS_MEMORY=512m
S3_GATEWAY_MEMORY=64m
CORE_MEMORY=1g
WORKER_MEMORY=2g
QA_INTELLIGENCE_MEMORY=768m
UI_MEMORY=256m
BUGGYSHOP_MEMORY=256m

# Ports on this Mac. All are bound to 127.0.0.1.
UI_PORT=3000
CORE_PORT=8080
BUGGYSHOP_PORT=3001
# Used only with infra/docker-compose.dev.yml
POSTGRES_PORT=5432
REDIS_PORT=6379
KAFKA_DEV_PORT=9094
S3_PORT=8333

# AI test generation and failure investigation. Both limits below count each of the two on its own. fake needs no key, costs nothing and calls nobody; its results are labelled as simulated.
LLM_PROVIDER=fake
LLM_TIMEOUT_SECONDS=45
LLM_MAX_OUTPUT_TOKENS=16000
# In characters. A larger request is refused.
LLM_MAX_INPUT_SIZE=60000
LLM_USER_HOURLY_LIMIT=10
LLM_WORKSPACE_DAILY_LIMIT=50
# Extra calls in one generation or investigation after a passing failure or a wrong format: 0 or 1 each. Most tests in one generation: 1 to 12.
LLM_MAX_RETRIES=1
LLM_MAX_REPAIRS=1
LLM_MAX_TESTS=12
LLM_INVESTIGATION_MAX_OUTPUT_TOKENS=6000
# Used only with LLM_PROVIDER=openai, see "AI: free by default" in README.md.
OPENAI_MODEL=gpt-6-luna
OPENAI_REASONING_EFFORT=none
# US dollars per million tokens, for the cost estimate. Check the current prices first. Empty means unknown.
OPENAI_INPUT_PRICE=
OPENAI_OUTPUT_PRICE=
# The key has no line here on purpose, so no script can add an empty one to .env. Add it to .env yourself:
#   OPENAI_API_KEY=<your key>

# The key pair that signs test runs has no line here: Compose creates it once and keeps it in its own volumes.
SETTINGS
}
fill() { if [[ $1 == *=change-me ]]; then echo "${1%%=*}=$(openssl rand -hex 24)"; else echo "$1"; fi; }
if [[ ! -e .env ]]; then
  while IFS= read -r line; do fill "$line"; done < <(defaults) > .env
  echo "Created .env with random local secrets."
  exit 0
fi
added=()
[[ -z $(tail -c 1 .env) ]] || echo >> .env
while IFS= read -r line; do
  name=${line%%=*}
  [[ $line =~ ^[A-Z][A-Z0-9_]*= ]] || continue
  grep -q "^$name=" .env || { fill "$line" >> .env; added+=("$name"); }
done < <(defaults)
echo "Kept the existing .env. Added: ${added[*]:-nothing}"
