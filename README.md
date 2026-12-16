# E-commerce order fulfillment platform

An online store whose orders flow through inventory, payment, warehouse and carrier steps without manual work. Java microservices on Spring Boot, a Nuxt storefront, a Vue admin app, Kafka and RabbitMQ for messaging, and Azure for hosting and integration.

This is a learning and portfolio project. Every external service (Klarna, PostNord) runs in test or sandbox mode.

Full requirements: [PRD: E-commerce order fulfillment platform](https://claude.ai/artifact/YFLAa4A7Uk1KLt1dMJrus8)

## How an order flows

1. A shopper signs in and places an order in the storefront.
2. `order-service` starts the saga and publishes `order.*` events on Kafka.
3. `inventory-service` reserves stock; `payment-service` takes a Klarna payment (test mode, BankID for Swedish bank payments).
4. On `payment.captured`, `fulfillment-service` creates a pick job on RabbitMQ for the warehouse.
5. A `label.request` goes through APIM to a Logic App, which gets a label and tracking number from the PostNord sandbox.
6. The order reaches "Shipped" and `notification-service` emails the customer.

## Services

| Service | Owns | Exposes |
| --- | --- | --- |
| `storefront-web` | Shopper UI | Nuxt app (SSR) |
| `admin-web` | Admin and warehouse UI, role-based routes | Vue SPA |
| `catalog-service` | Products, categories, prices | GraphQL |
| `order-service` | Carts, orders, saga state | REST |
| `inventory-service` | Stock and reservations | gRPC |
| `payment-service` | Payments, refunds | REST (Klarna webhook) |
| `fulfillment-service` | Pick jobs, shipments | REST (warehouse UI) |
| `notification-service` | Templates, delivery log | none (RabbitMQ consumer) |
| `integration-service` | Kafka to Service Bus bridge, label requests | none (message consumer) |
| `agent-service` | AI agents (from phase 2) | REST |

## Tech stack

| Layer | Choice |
| --- | --- |
| Backend | Java 25, Spring Boot 4.2, Spring gRPC, Maven |
| Frontend | Nuxt 4, Vue 3.5, Vite, Pinia, TypeScript 7, pnpm |
| Data | PostgreSQL (one database per service), Redis |
| Messaging | Kafka 4.4 (events), RabbitMQ 4.4 (work queues) |
| Identity | Entra External ID in Azure, Keycloak locally |
| Integration | Azure API Management, Logic Apps, Service Bus, Event Grid |
| Runtime | Docker, AKS, Helm, Argo CD, KEDA, GitHub Actions |
| Observability | OpenTelemetry, Prometheus, Grafana, Azure Monitor |

## Repository structure

```
ecommerce-platform/
├── services/            # Java services, one Maven module each
├── libs/
│   ├── platform-starter/  # shared Spring Boot starter: security, tracing, outbox
│   └── contracts/         # gRPC, GraphQL, OpenAPI and event schemas
├── frontend/            # pnpm workspace: storefront-web, admin-web, shared packages
├── integration/         # Logic Apps workflows, APIM configuration
├── deploy/              # Helm charts, Argo CD apps, operators
├── infra/               # Azure infrastructure as code
├── local/keycloak/      # realm export for local sign-in
├── tests/               # contract and end-to-end tests
├── docs/
│   ├── adr/             # architecture decision records
│   └── test-reports/    # nightly testreport-YYMMDD.md files
├── .github/workflows/   # CI per service and frontend, plus nightly-tests.yml
├── docker-compose.yml
└── pom.xml
```

Each service folder has its own README with its API, events and environment variables.

## Getting started

### Prerequisites

- Java 25
- Node.js 22.22.3+, 24.15+ or 26 (current LTS), and pnpm 12
- Docker with Docker Compose

### Run only the frontends

No Java services or Docker needed: a local mock API stands in for APIM, the services and the identity provider. See [frontend/README.md](frontend/README.md).

```bash
pnpm install
pnpm dev:mock-api                  # http://localhost:4000
pnpm --filter storefront-web dev   # http://localhost:3000
pnpm --filter admin-web dev        # http://localhost:5174
```

### Run the full stack locally

```bash
git clone <repo-url> ecommerce-platform
cd ecommerce-platform
docker compose up -d        # Kafka, RabbitMQ, PostgreSQL, Redis, Keycloak
./mvnw spring-boot:run -pl services/order-service   # repeat per service, or run them from your IDE
pnpm install
pnpm --filter storefront-web dev
pnpm --filter admin-web dev
```

Test users for shoppers, admins and warehouse staff are defined in the Keycloak realm export in `local/keycloak/`.

## Running tests

| Suite | Command |
| --- | --- |
| All Java unit and integration tests | `./mvnw verify` |
| One service | `./mvnw verify -pl services/order-service` |
| Frontend tests | `pnpm test` |
| Frontend coverage (fails below 70% lines) | `pnpm test:coverage` |
| Contract tests | `./mvnw verify -pl tests/contract` |
| End-to-end (order to "Shipped") | `pnpm --dir tests/e2e test` |

Integration tests use Testcontainers, so Docker must be running.

### Nightly test reports

Every night at 02:00 Stockholm time, the `nightly-tests.yml` workflow runs every suite on `main`. An AI agent reads the results and writes `docs/test-reports/testreport-YYMMDD.md` for that date (for example `testreport-261211.md` for 11 Dec 2026). Each report lists:

- pass and fail counts per service
- each failed test with its likely cause
- flaky tests
- coverage against the 70% target

When anything fails, the agent also opens a GitHub issue.

## Deployment

GitHub Actions builds and tests each service, scans and signs the image, and pushes it to Azure Container Registry. Argo CD syncs dev automatically, and staging and prod after approval. Secrets come from Azure Key Vault; none are stored in Git or Helm values.

## Roadmap

| Phase | Focus |
| --- | --- |
| P1 (MVP) | Walking skeleton: one product bought and shipped end to end, every technology in its simplest form |
| P2 | Robustness: several carriers, canary releases, order exception and customer support agents |
| P3 | Sellers and partners, plus shopper, inventory and catalog enrichment agents |
