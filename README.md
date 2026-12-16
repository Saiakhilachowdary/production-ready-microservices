# Production-Ready Microservices

Two Spring Boot services, **order-service** and **inventory-service**, built to keep working when a dependency fails, to show what's happening while it does, and to deploy safely to Kubernetes.

**Java 21 · Spring Boot 3 · Resilience4j · Micrometer + Prometheus + Grafana · OpenTelemetry + Jaeger · Docker · Kubernetes (Kustomize) · Terraform (AWS EKS) · GitHub Actions + kind**

![CI](https://github.com/Saiakhilachowdary/production-ready-microservices/actions/workflows/ci.yml/badge.svg)

> A portfolio project with synthetic data. No employer code or architecture.

## The problem

order-service can't confirm an order without calling inventory-service. If inventory becomes slow or starts failing, a naive client:

1. **waits forever** on hung connections until its own threads run out, so *it* goes down too;
2. **keeps hammering** the struggling service, making recovery harder;
3. **can't tell** a real outage ("inventory is down") from a normal answer ("out of stock").

That's how one sick service takes down a whole system. This project shows the standard defences, **with tests that prove each one works**.

## Resilience: three layers around every call

```mermaid
flowchart LR
    C[Client] --> O[order-service]
    O --> R{Retry<br/>3 attempts,<br/>200ms→400ms backoff}
    R --> CB{Circuit breaker<br/>opens at ≥50% failures}
    CB -- closed --> T[HTTP call<br/>1s connect / 2s read timeout]
    T --> I[inventory-service]
    CB -- open --> F[Fail fast:<br/>503 + Retry-After]
```

| Layer | What it does | Configured |
|---|---|---|
| **Timeouts** | A slow dependency fails in 2s instead of holding a thread forever | `inventory.read-timeout` |
| **Retry with exponential backoff** | Rides out a brief blip (one 5xx, one timeout) | 3 attempts, only on 5xx and I/O errors |
| **Circuit breaker** | After repeated failures, stops calling for 10s and fails in milliseconds, then lets 3 trial calls through (half-open) to test recovery | 50% of the last 10 calls; slow calls count too |
| **Business errors excluded** | "Out of stock" (409) is a valid answer: never retried, never trips the breaker | `ignore-exceptions` |
| **Honest failure** | When inventory is down, the client gets **503 + `Retry-After`**, never a made-up "confirmed" | `OrderController` |
| **Idempotent reservations** | A retry after a timeout can't reserve stock twice: inventory deduplicates by `orderId` | `InventoryService.reserve` |

**A detail that matters:** Resilience4j wraps *Retry around CircuitBreaker*, so every retry attempt is recorded by the breaker, and the fallback sits on the **outer** (retry) layer. With the fallback on the inner layer, failures would be converted before Retry saw them, and retries would silently never happen.

## Observability

| Signal | Tooling | Where |
|---|---|---|
| **Metrics** | Micrometer → Prometheus → Grafana: request rate, **p95 latency**, breaker state, rejected calls, retries, orders by outcome | Grafana `:3000` (dashboard provisioned automatically) |
| **Traces** | OpenTelemetry (Micrometer Tracing) → Jaeger. One trace spans order → inventory; trace headers propagate automatically | Jaeger `:16686` |
| **Logs** | Trace and span IDs in every log line, so a log entry links to its trace | stdout |
| **Health** | Separate **liveness** and **readiness** probes; breaker state visible at `/actuator/health` | `/actuator/health/*` |

**Readiness doesn't include downstream health, on purpose.** If it did, an inventory outage would make Kubernetes pull every order-service pod out of the load balancer, turning a partial outage into a total one. The CI test checks that order-service stays ready while inventory fails.

## Kubernetes

`k8s/` uses Kustomize: a shared `base` plus `dev` (kind, 1 replica) and `prod` (EKS, 3+ replicas, ECR images) overlays.

- **Zero-downtime deploys:** `maxUnavailable: 0`; a `preStop` delay plus Spring's graceful shutdown let in-flight requests finish
- **Probes:** a startup probe (JVM boot time) separate from liveness and readiness
- **Capacity:** CPU/memory requests and limits, a **HorizontalPodAutoscaler** (70% CPU), and a **PodDisruptionBudget** so node drains can't take every replica
- **Security:** non-root user, **read-only root filesystem**, all Linux capabilities dropped, no privilege escalation, seccomp `RuntimeDefault`
- **Network policy:** inventory accepts traffic **only from order-service**

## Infrastructure (Terraform)

`infra/terraform` provisions an AWS **VPC** (3 AZs, private nodes, public load balancers), an **EKS** cluster with an autoscaling node group, and **ECR** repositories (immutable tags, scan-on-push, lifecycle policy). See [infra/terraform/README.md](infra/terraform/README.md).

## CI/CD pipeline

```mermaid
flowchart LR
    P[push] --> B[build-and-test<br/>mvn verify]
    P --> TF[terraform<br/>fmt · init · validate]
    B --> E[kubernetes-e2e]
    E --> E1[build images] --> E2[kind cluster] --> E3[server-side validate prod overlay] --> E4[deploy dev overlay] --> E5[smoke test +<br/>inject failures +<br/>assert breaker OPEN<br/>and pods still ready]
```

Every push spins up a **real Kubernetes cluster (kind)** in CI, deploys both services, places an order, switches inventory into failure mode, and asserts that the circuit breaker opens while order-service stays ready.

## Run it locally

```bash
docker compose up --build -d
./scripts/chaos-demo.sh
```

The demo places orders, makes inventory fail 100% of requests, shows the breaker **opening** (calls then fail in milliseconds without reaching inventory), restores inventory, and shows the breaker **recovering** through half-open.

| | URL |
|---|---|
| order-service | http://localhost:8080/api/orders |
| inventory-service | http://localhost:8081/api/inventory/SKU-LAPTOP |
| Grafana dashboard | http://localhost:3000 → Microservices → *Order & Inventory Services* |
| Prometheus | http://localhost:9090 |
| Jaeger traces | http://localhost:16686 |

Fault injection: `POST /admin/chaos {"failureRate": 0.5, "latencyMs": 3000}` on inventory-service. (A demo-only endpoint; in a real system it wouldn't exist or would sit behind auth.)

## Tests

`mvn verify` runs 18 tests.

**order-service** (inventory faked with **WireMock**):
- Happy path → 201 CONFIRMED
- Out of stock → 409 REJECTED, **called once (no retry)**, breaker **stays closed** after 6 rejections
- One 500 then success → **retried**, order confirmed
- Inventory takes 3s → **times out**; the whole request finishes in < 2.5s (not 9s)
- Repeated failures → breaker **OPEN** → next call returns 503 in **< 200ms** with **zero requests** to inventory
- Breaker **recovers** through half-open once inventory is healthy
- Input validation; liveness/readiness probes; Prometheus exposes breaker and order metrics

**inventory-service:**
- Reservation decrements stock; the **same orderId twice reserves once** (safe retries)
- **100 concurrent reservations on 25 units → exactly 25 succeed**, no overselling
- 409 out of stock / 404 unknown SKU / 400 invalid input
- Chaos mode injects failures while probes stay healthy

## Project structure

```
order-service/        Orders API, InventoryClient (timeouts + retry + circuit breaker)
inventory-service/    Stock + idempotent reservations, fault injection
k8s/base, overlays/   Kustomize manifests (dev = kind, prod = EKS)
infra/terraform/      VPC + EKS + ECR
observability/        Prometheus config, Grafana datasource + dashboard
scripts/chaos-demo.sh Breaker open/recover walkthrough
Dockerfile            One multi-stage build for both services (non-root runtime)
```

## Trade-offs and next steps

- **In-memory state** keeps the focus on resilience; real services would use a database, and the order flow would become a saga or outbox (see my event-driven-transaction-system project).
- **Jaeger isn't deployed in the Kubernetes overlays**; in a cluster you'd run an OpenTelemetry Collector (traces are wired, only the backend is missing).
- **Bulkheads** (separate thread pools per dependency) and **rate limiting at the gateway** are the next resilience layers.
- **CD:** pushing images to ECR and deploying with Argo CD (GitOps) would complete the pipeline.
