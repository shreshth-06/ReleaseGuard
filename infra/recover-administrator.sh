#!/usr/bin/env bash
# Shreshth :: For when no administrator can sign in. Usage: infra/recover-administrator.sh <email>
set -euo pipefail
cd "$(dirname "$0")/.."
email=${1:?Give the email of the administrator}
echo "This ends every session of $email and replaces the password. The audit trail will show it."
read -rp "Type the email again to continue: " again
[[ $again == "$email" ]] || { echo "Not the same. Nothing was changed." >&2; exit 2; }
status=0
out=$(infra/compose.sh --profile app run --rm --no-deps -T -e SPRING_KAFKA_LISTENER_AUTO_STARTUP=false \
  -e RELEASEGUARD_RECOVERADMINISTRATOR="$email" core-service 2>/dev/null </dev/null) || status=$?
grep '^RECOVERY' <<<"$out" | sed 's/^RECOVERY //' || { echo "Recovery did not run. Is PostgreSQL running?" >&2; exit 1; }
[[ $status == 0 ]] && echo "Sign in with it now, and choose your own password. It is not stored anywhere else."
exit $status
