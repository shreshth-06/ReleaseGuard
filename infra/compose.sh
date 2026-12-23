#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
command -v docker >/dev/null || export PATH="$PATH:/Applications/Docker.app/Contents/Resources/bin:$HOME/.docker/bin"
[[ -e .env ]] || { echo "Run infra/init-env.sh first." >&2; exit 1; }
files=(-f infra/docker-compose.yml)
[[ ${DEV_PORTS:-0} == 1 ]] && files+=(-f infra/docker-compose.dev.yml)
[[ ${NETTEST:-0} == 1 ]] && files+=(-f infra/tests/docker-compose.nettest.yml)
provider=${LLM_PROVIDER-$(sed -n 's/^LLM_PROVIDER=//p' .env | tail -n 1 | tr -d '"\r'"'" | sed 's/[[:space:]].*//')}
case ${provider:-fake} in
  fake) ;;
  openai) files+=(-f infra/docker-compose.openai.yml) ;;
  *) echo "LLM_PROVIDER must be fake or openai." >&2; exit 1 ;;
esac
exec docker compose --env-file .env "${files[@]}" "$@" 
