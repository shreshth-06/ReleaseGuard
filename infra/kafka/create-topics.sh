#!/usr/bin/env bash
set -euo pipefail
export KAFKA_HEAP_OPTS="-Xmx128m"
topics=/opt/kafka/bin/kafka-topics.sh
server=kafka:9092

value() { sed -nE "s/^ *\"$1\": \"?([^\",]+)\"?,?\$/\1/p" /setup/topics.json; }
wanted=$(paste -d' ' <(value name) <(value partitions) <(value dlq) |
  while read -r name partitions dlq; do echo "$name $partitions"; echo "$dlq 1"; done | sort)
[[ $(wc -l <<<"$wanted") -ge 2 ]] || { echo "Could not read topics.json" >&2; exit 1; }

existing=$($topics --bootstrap-server $server --list)
while read -r name partitions; do
  grep -qxF "$name" <<<"$existing" || echo "$name $partitions"
done <<<"$wanted" | xargs -r -P 4 -n 2 sh -c \
  "$topics --bootstrap-server $server --create --if-not-exists --replication-factor 1 --topic \$0 --partitions \$1"

actual=$($topics --bootstrap-server $server --list | grep '^rg\.' | sort)
diff <(cut -d' ' -f1 <<<"$wanted") <(echo "$actual") || { echo "Broker topics differ from topics.json" >&2; exit 1; }
echo "$(wc -l <<<"$actual") topics match topics.json" 
