#!/bin/bash
# Creates the order saga topics (CLAUDE.md §6). All are keyed by orderId, so one order's events stay in order.
set -euo pipefail

BOOTSTRAP=kafka:29092
PARTITIONS=3

for topic in \
  order.placed \
  inventory.stock-reserved \
  inventory.reservation-failed \
  inventory.stock-changed \
  payment.authorized \
  payment.captured \
  payment.failed \
  fulfillment.packed \
  fulfillment.shipped; do
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server "$BOOTSTRAP" --create --if-not-exists \
    --topic "$topic" --partitions "$PARTITIONS" --replication-factor 1
done
/opt/kafka/bin/kafka-topics.sh --bootstrap-server "$BOOTSTRAP" --list
