#!/usr/bin/env bash
# Watch the circuit breaker open and recover. Run after: docker compose up --build -d
set -euo pipefail
ORDER=${ORDER:-http://localhost:8080}
INVENTORY=${INVENTORY:-http://localhost:8081}

order() { curl -s -o /dev/null -w "%{http_code} in %{time_total}s\n" -X POST "$ORDER/api/orders" \
  -H "Content-Type: application/json" -d '{"sku":"SKU-KEYBOARD","quantity":1}'; }
state() { curl -s "$ORDER/actuator/health" | python3 -c "import sys,json;print('breaker:', json.load(sys.stdin)['components']['circuitBreakers']['details']['inventory']['details']['state'])"; }

echo "== Healthy dependency";            for i in 1 2 3; do order; done; state
echo "== Inventory starts failing 100%"; curl -s -X POST "$INVENTORY/admin/chaos" -H "Content-Type: application/json" -d '{"failureRate":1.0,"latencyMs":0}' >/dev/null
for i in $(seq 1 6); do order; done; state
echo "   ^ once OPEN, calls fail in milliseconds without touching inventory"
echo "== Inventory recovers; waiting 11s for half-open"
curl -s -X POST "$INVENTORY/admin/chaos" -H "Content-Type: application/json" -d '{"failureRate":0,"latencyMs":0}' >/dev/null
sleep 11
for i in 1 2 3 4; do order; done; state
