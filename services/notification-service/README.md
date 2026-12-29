# notification-service

Emails the shopper when an order is confirmed and when it ships. It has no API. Built on [platform-starter](../../libs/platform-starter/README.md). Decisions: [ADR 0013](../../docs/adr/0013-notification-service.md).

| Email | Sent when | Content |
| --- | --- | --- |
| Order confirmed | `payment.captured` | Order number, items, total, delivery address, link to the order |
| Order shipped | `fulfillment.shipped` | Carrier, tracking number and link, items, total, delivery address, link to the order |

Each email has an HTML and a plain text version, in English, with prices written as in the shop (`199,00 kr`). Templates: [templates/](src/main/resources/templates). Everything from the order is escaped in the HTML, and a tracking link that is not https is left out.

## Flow

1. The Kafka event arrives and a `notify.email` work item is queued on RabbitMQ. The event counts as processed only once RabbitMQ has confirmed the item.
2. The worker reads the order from order-service, fills in the template and sends the email over SMTP.
3. The delivery log records it. A repeated event or message for the same order and email type sends nothing.

- **Duplicates:** if the service dies after the mail server accepted an email but before the log is committed, that email is sent again.
- **Old events:** events older than `MAX_EVENT_AGE` are skipped, so a first start or a replay does not email about old orders.
- **Cancelled orders:** a paid order that order-service shows as `CANCELLED` or `PAYMENT_FAILED` gets no confirmation. It is logged as an error for an admin to refund.

## Messaging

| Direction | Name | Contract |
| --- | --- | --- |
| Consumes (Kafka) | `payment.captured` | [v1](../../libs/contracts/events/payment.captured.v1.schema.json) |
| Consumes (Kafka) | `fulfillment.shipped` | [v1](../../libs/contracts/events/fulfillment.shipped.v1.schema.json) |
| Sends and consumes (RabbitMQ) | `notify.email` | [v1](../../libs/contracts/amqp/notify.email.v1.schema.json) |

- Kafka consumer group `notification-service`. Malformed events are logged without their payload and skipped.
- **Retries:** if order-service or the mail server fails, the item is retried after 1 min and then 10 min, and then moved to `notify.email.dlq`. An item that can never succeed goes there at once: a malformed message, an unknown order, or an address that is malformed or refused for good.
- **Dead letters** stay until an operator moves them back, for example with **Move messages** in the RabbitMQ management UI (needs the shovel plugins). The `x-failure` header names the exception, never the address.

## Calls to other services

| Service | Call | Used for | Timeout |
| --- | --- | --- | --- |
| order-service | `GET /v1/admin/orders/{orderId}`, own client-credentials token with scope `orders.read` | The shopper's email, lines, total and address | 2 s connect, 5 s read |
| Mail server | SMTP | Sending | 5 s connect, 10 s per read or write |

## Data

PostgreSQL database `notifications` (Flyway, [db/migration](src/main/resources/db/migration)):

- `email_delivery`: order ID, email type and time sent; one row per order and type

The shopper's name and address are used only while an email is being sent. They are never stored, logged or queued here.

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `PORT` | `8106` | HTTP port. It has no endpoints: 401 without a token, 404 with one. |
| `MANAGEMENT_PORT` | `9106` | Health probes without a token. Cluster-internal only. |
| `DB_HOST`, `POSTGRES_PORT` | `localhost`, `5432` | Database host and port |
| `POSTGRES_SERVICE_PASSWORD` | — | Password of the `notifications` role |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka |
| `RABBITMQ_HOST`, `RABBITMQ_PORT` | `localhost`, `5672` | RabbitMQ |
| `RABBITMQ_USER`, `RABBITMQ_PASSWORD` | `shop`, — | RabbitMQ login, from the repo's `.env` locally |
| `SMTP_HOST`, `SMTP_PORT` | `localhost`, `1025` | Mail server. The default is Mailpit. |
| `SMTP_USERNAME`, `SMTP_PASSWORD` | — | Mail server login, from Key Vault in Azure |
| `SMTP_AUTH`, `SMTP_STARTTLS` | `false` | Set both to `true` for a real mail server. With STARTTLS on, an unencrypted connection is refused. |
| `EMAIL_FROM` | `Aurell Goods <orders@aurellgoods.example>` | Sender |
| `STOREFRONT_URL` | `http://localhost:3000` | Start of the order link in the emails |
| `ORDER_SERVICE_URL` | `http://localhost:8103` | order-service |
| `OIDC_ISSUER_URI` | `http://localhost:8080/realms/shop` | Issuer of incoming tokens |
| `OIDC_TOKEN_URI` | Keycloak's token endpoint | Where the service gets its own token |
| `OIDC_CLIENT_ID`, `OIDC_CLIENT_SECRET` | `notification-service`, `KC_NOTIFICATION_SERVICE_CLIENT_SECRET` | Its client credentials. Read from the repo's `.env` locally, from Key Vault in Azure. |
| `MAX_EVENT_AGE` | `24h` | Older events send no email |
| `WORK_RETRY_DELAYS` | `1m,10m` | Waits before the second and third attempt |

## Run locally

```bash
docker compose up -d --wait                                   # repo root
./mvnw -pl services/notification-service spring-boot:run -Dspring-boot.run.profiles=local
```

With order-service and the other services running (**All services** in IntelliJ), buy something in the storefront and open **http://localhost:8025**. Mailpit shows every email there, and nothing leaves your machine. Mailpit forgets the emails when its container is recreated.

**If your Keycloak realm is older than this service:**

1. Set `KC_NOTIFICATION_SERVICE_CLIENT_SECRET` in `.env` (for example from `openssl rand -base64 24`). Until then, every `docker compose` command stops with an error.
2. Run `docker compose up -d --wait`.
3. Add the client. Nothing else in the realm changes, and running it again is safe:

   ```bash
   docker compose exec keycloak bash /scripts/add-notification-client.sh
   ```

   In Git Bash on Windows, write `//scripts` instead of `/scripts`.

## Tests

`./mvnw verify -pl services/notification-service -am` (needs Docker). The 70% coverage gate applies.

- **`NotificationServiceIT`** runs Postgres, Kafka, RabbitMQ and Mailpit via Testcontainers. `FakeServices` stands in for the token endpoint and order-service. It covers both emails, escaping, duplicates and parallel workers, outages of order-service and the mail server, refused addresses, malformed work, cancelled orders, old events, and that the address reaches neither the log nor the dead-letter queue.
- **`EmailSenderTest`** covers a mail server that is down and malformed addresses.
