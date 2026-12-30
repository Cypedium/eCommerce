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
6. The order reaches "Shipped". `notification-service` emails the customer when the order is confirmed and when it ships.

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
| `notification-service` | Order emails, delivery log | none (message consumer) |
| `integration-service` | Shipping labels; later the Kafka to Service Bus bridge | none (message consumer) |
| `agent-service` | AI agents (from phase 2) | REST |

## Tech stack

| Layer | Choice |
| --- | --- |
| Backend | Java 25, Spring Boot 4.2, Spring gRPC, Maven, Lombok |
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
│   ├── test-support/      # shared Testcontainers for integration tests (test scope)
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
├── .claude/agents/      # Claude Code subagents: saga-reviewer, test-runner
├── .github/workflows/   # CI for every pull request; later also nightly-tests.yml
├── docker-compose.yml
└── pom.xml
```

Each service folder has its own README with its API, events and environment variables.

## Getting started

### Prerequisites

- JDK 25 (Maven itself is downloaded by `./mvnw`)
- In IntelliJ IDEA, the bundled Lombok plugin and enabled annotation processing (Settings > Build > Compiler > Annotation Processors). Maven builds need nothing extra.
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
cp .env.example .env        # then fill in every empty value (e.g. openssl rand -base64 24)
docker compose up -d --wait # Kafka, RabbitMQ, PostgreSQL, Redis, Keycloak, Mailpit, and the gateway on :8000
./mvnw spring-boot:run -pl services/catalog-service -Dspring-boot.run.profiles=local   # demo catalog; repeat per service, or run them from your IDE
pnpm install
pnpm --filter storefront-web dev
pnpm --filter admin-web dev
```

**From IntelliJ IDEA:** the shared run configurations in [.run/](.run) appear in the run menu after the Maven import.

- **All services** starts everything with one click: `catalog-service`, `inventory-service`, `order-service`, `payment-service`, `fulfillment-service`, `notification-service` and `integration-service` with the `local` profile, then `admin-web` and `storefront-web`. The frontends use the mock API until you point them at the gateway (see [Frontends against the Java services](#frontends-against-the-java-services)); then `mock-api` is not needed.
- **Before the first run:**
  - Start the Docker stack.
  - Run `pnpm install`.
  - Set the project's Node interpreter to Node 26 (Settings > Languages & Frameworks > Node.js).
- **While it runs:** the Services tool window (`Alt+8`) shows each one's log. Build with `Ctrl+F9` and DevTools restarts the changed Java service.

The local stack (`docker-compose.yml`) binds every port to loopback only, on both `127.0.0.1` and `[::1]`, so `localhost` connects at once on Windows too (it tries `::1` first). All passwords and secrets come from `.env`, which is git-ignored:

| Service | Address | Notes |
| --- | --- | --- |
| PostgreSQL 19 | `localhost:5432` (`POSTGRES_PORT`) | One database and login role per service: `catalog`, `orders`, `inventory`, `payments`, `fulfillment`, `notifications`, `integration`, plus `keycloak`. A role can connect only to its own database. Created by `local/postgres/init-databases.sh` on the first start; run it again to add a new service's database (see [integration-service](services/integration-service/README.md#run-locally)) |
| Redis 8 | `localhost:6379` | Password `REDIS_PASSWORD` |
| Kafka 4.4 (KRaft) | `localhost:9092`, `kafka:29092` from containers | Auto-create is off. `local/kafka/create-topics.sh` creates the saga topics (3 partitions each) |
| RabbitMQ 4.4 | `localhost:5672`, UI at http://localhost:15672 | User `RABBITMQ_USER` / `RABBITMQ_PASSWORD`. Services declare their own queues |
| Mailpit 1.35 | Inbox at http://localhost:8025, SMTP on `localhost:1025` | Catches every email `notification-service` sends. Nothing leaves your machine |
| Keycloak 26.8 | http://localhost:8080, admin console at `/admin` | Realm `shop`, imported from `local/keycloak/shop-realm.json` |
| Gateway (nginx 1.30) | http://localhost:8000 (`GATEWAY_PORT`), on both `127.0.0.1` and `[::1]` | Stands in for APIM: routes `/v1/*` and `/catalog/graphql` to the services on the host and answers CORS for the admin app. Checks no tokens; the services do. Routes in `local/gateway/nginx.conf`, [ADR 0010](docs/adr/0010-local-api-gateway.md) |

Keycloak realm `shop`:

- **Test users** `anna` and `bertil` (customer), `admin` (admin) and `warehouse` (warehouse). They all use the password `KC_TEST_USER_PASSWORD`, and their emails match the mock API's users.
- **Clients:**
  - `storefront-web`: confidential, Authorization Code with PKCE (S256), secret `KC_STOREFRONT_CLIENT_SECRET`. Its service account can request `catalog.read` for signed-out catalog reads.
  - `admin-web`: public, Authorization Code with PKCE.
  - `order-service`: confidential, client credentials only, secret `KC_ORDER_SERVICE_CLIENT_SECRET`. Its tokens carry `catalog.read` and `inventory.reserve`.
  - `fulfillment-service`: confidential, client credentials only, secret `KC_FULFILLMENT_SERVICE_CLIENT_SECRET`. Its tokens carry `orders.read` and `catalog.read`.
  - `notification-service`: confidential, client credentials only, secret `KC_NOTIFICATION_SERVICE_CLIENT_SECRET`. Its tokens carry `orders.read`. To add it to a realm imported earlier, see its [README](services/notification-service/README.md#run-locally).
  - No client allows password grants.
- **Roles** reach tokens as a flat `roles` claim, the same shape Entra External ID uses, so the apps read both the same way.
- **No MFA.** Keycloak MFA has an unpatched CVE, see [CLAUDE.md](CLAUDE.md).

To sign in to the frontends with Keycloak while the mock API still stands in for the services:

1. **Storefront:** in `frontend/storefront-web/.env`, set `NUXT_OIDC_ISSUER=http://localhost:8080/realms/shop` and `NUXT_OIDC_SCOPE=openid profile email` (with Keycloak, `offline_access` breaks single sign-on to the admin app and sign-out). Set `NUXT_OIDC_CLIENT_SECRET` to the `KC_STOREFRONT_CLIENT_SECRET` value from the root `.env`.
2. **Admin:** copy `frontend/admin-web/config.local.example.json` to `frontend/admin-web/config.local.json`. The dev server serves it as `/config.json`. Sign in as `admin` or `warehouse`.
3. **Mock API:** copy `frontend/mock-api/.env.example` to `frontend/mock-api/.env`. Its `MOCK_API_TRUSTED_ISSUER` makes the mock accept Keycloak's access tokens. The mock checks the RS256 signature against Keycloak's keys, the issuer, the `shop-api` audience and the expiry.
4. Restart `pnpm dev:mock-api`, the storefront and the admin app.

### Frontends against the Java services

With the Docker stack and all seven services running, point both apps at the gateway instead of the mock API:

1. **Storefront:** in `frontend/storefront-web/.env`, set:
   - `NUXT_API_BASE_URL=http://localhost:8000`
   - `NUXT_CATALOG_GRAPHQL_URL=http://localhost:8000/catalog/graphql`
   - `NUXT_OIDC_ISSUER=http://localhost:8080/realms/shop`
   - `NUXT_OIDC_SCOPE=openid profile email`
   - `NUXT_OIDC_CLIENT_SECRET` to the `KC_STOREFRONT_CLIENT_SECRET` value from the root `.env`
2. **Admin:** in `frontend/admin-web/config.local.json`, set `apiBaseUrl` to `http://localhost:8000` and `catalogGraphqlUrl` to `http://localhost:8000/catalog/graphql`, with Keycloak as `oidcAuthority` (see `config.local.example.json`).
3. Restart the storefront and the admin app. The storefront must run on port 3000: Keycloak accepts its sign-in callback only there.

Then walk the order flow as in [frontend/README.md](frontend/README.md#walk-the-mvp-flow), signed in with the Keycloak test users: `anna` checks out, `warehouse` packs. The `warehouse` user can sign in on the storefront too: it sends them straight to the admin app's pick queue, and signing out there brings them back to the storefront. The `admin` user is sent to the admin app's orders page in the same way, but stays in the admin app after signing out. The payment page is payment-service's local simulator. About a second after **Mark packed**, the carrier simulator ships the order with a tracking number.

A service that is not running gives `503 Service Unavailable` from the gateway.

Keycloak imports the realm only when it does not exist yet. After changing `shop-realm.json`, reset with `docker compose down -v` (this deletes all local data) and start again.

If another project already uses port 5432, set `POSTGRES_PORT` in `.env`, for example to `5433`.

The containers restart by themselves when Docker Desktop or the machine restarts (`restart: unless-stopped`). Their data lives in named volumes and survives restarts and recreation. To stop them until you start them again, run `docker compose stop`.

## Running tests

| Suite | Command |
| --- | --- |
| All Java unit and integration tests | `./mvnw verify` (about 10 min) |
| The same, services in parallel | `./mvnw -T 1C verify` (about 7 min on 8 cores) |
| One service | `./mvnw verify -pl services/order-service` |
| Frontend tests | `pnpm test` |
| Frontend coverage (fails below 70% lines) | `pnpm test:coverage` |
| Contract tests | `./mvnw verify -pl tests/contract` |
| End-to-end (order to "Shipped") | `pnpm --dir tests/e2e test`, with the whole stack running ([README](tests/e2e/README.md)) |

Integration tests use Testcontainers, so Docker must be running. Each module starts its Postgres, Kafka, RabbitMQ, Redis and Mailpit once and shares them between its test classes ([libs/test-support](libs/test-support/README.md)).

`-T 1C` builds the seven services at the same time once platform-starter is done. Each service's tests run 3–5 times slower then, because they share the CPU and Docker, so use it on a machine with spare cores and memory for Docker, not on a small CI runner. A failure is easier to read without it: the modules' logs interleave.

`-pl` builds one module against the others' last installed versions. After changing platform-starter or test-support, run `./mvnw install -pl libs/test-support,libs/platform-starter -DskipTests` first, or add `-am`.

Java modules inherit the root [pom.xml](pom.xml): unit tests run with Surefire, classes named `*IT` run with Failsafe, and `verify` fails if a module's line coverage is below 70% (JaCoCo). The build also refuses any JDK other than 25.

If Maven fails with `PKIX path building failed`, an antivirus or proxy is inspecting HTTPS with a certificate the JDK doesn't trust. On Windows, let Java use the Windows certificate store: set the user environment variable `MAVEN_OPTS=-Djavax.net.ssl.trustStoreType=Windows-ROOT`.

### CI

[ci.yml](.github/workflows/ci.yml) runs on every pull request and on `main` after each merge:

| Check | What it runs |
| --- | --- |
| Java | `./mvnw verify` |
| Frontend | `pnpm lint`, `pnpm test:coverage`, `pnpm build` |
| Result | Passes only if both passed. This is the check to require for `main`. |
| End to end | The [end-to-end test](tests/e2e/README.md) against the whole stack. Not required yet, until it has proved stable. |

When Java tests fail, their reports are attached to the run for 7 days. The workflow uses no secrets and can only read the code. The image scan does not run in CI yet.

### Nightly test reports (planned)

Every night at 02:00 Stockholm time, the `nightly-tests.yml` workflow will run every suite on `main`. An AI agent reads the results and writes `docs/test-reports/testreport-YYMMDD.md` for that date (for example `testreport-261211.md` for 11 Dec 2026). Each report lists:

- pass and fail counts per service
- each failed test with its likely cause
- flaky tests
- coverage against the 70% target

When anything fails, the agent also opens a GitHub issue.

## Deployment (planned)

GitHub Actions builds each service, scans and signs the image, and pushes it to Azure Container Registry. Argo CD syncs dev automatically, and staging and prod after approval. Secrets come from Azure Key Vault; none are stored in Git or Helm values.

## Roadmap

| Phase | Focus |
| --- | --- |
| P1 (MVP) | Walking skeleton: one product bought and shipped end to end, every technology in its simplest form |
| P2 | Robustness: several carriers, canary releases, order exception and customer support agents |
| P3 | Sellers and partners, plus shopper, inventory and catalog enrichment agents |
