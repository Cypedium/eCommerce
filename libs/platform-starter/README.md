# platform-starter

Shared Spring Boot auto-configuration for every Java service. Add the dependency and a service gets the security and error-handling rules from [CLAUDE.md](../../CLAUDE.md) §7–8 without copying code.

```xml
<dependency>
  <groupId>se.Aurellgoods</groupId>
  <artifactId>platform-starter</artifactId>
  <version>${project.version}</version>
</dependency>
```

## What it does

| Concern | Behavior |
| --- | --- |
| Authentication | OAuth2 resource server. Every request needs a valid bearer token: RS256 signature from the issuer's JWKS, `iss`, `exp`/`nbf` and `aud` (must contain `shop-api`) are checked. Keys are fetched lazily on the first request, so a service can start before the IdP. |
| Roles and scopes | The flat `roles` claim becomes `ROLE_<role>` (`@PreAuthorize("hasRole('admin')")`). `scope` (Keycloak) or `scp` (Entra) becomes `SCOPE_<scope>`. `Authentication.getName()` is the token's `sub`. |
| Method security | `@PreAuthorize` is enabled. |
| Sessions | Stateless: no session, no cookie, CSRF off (bearer tokens only). |
| 401 / 403 | RFC 7807 `application/problem+json`, with a `WWW-Authenticate: Bearer` challenge. The token is never echoed. |
| Errors | `@RestControllerAdvice` returns problem details. Bean Validation failures give 400 with `errors: [{field, message}]` and no rejected values. `@PreAuthorize` denials give 403. Anything unexpected gives 500 with a fixed message (the exception is logged, not returned). |

## Configuration

| Property | Default | Meaning |
| --- | --- | --- |
| `platform.security.issuer-uri` | — (required) | OIDC issuer, e.g. `http://localhost:8080/realms/shop`. The service fails to start without it. |
| `platform.security.audience` | `shop-api` | Value the `aud` claim must contain. |

## Overriding

Every bean backs off if the service defines its own:

- `SecurityFilterChain`: for a different rule, such as payment-service's Klarna webhook, which must verify the provider's signature instead of a token.
- `JwtDecoder`, `PlatformJwtAuthenticationConverter`.
- Any `ResponseEntityExceptionHandler` replaces `PlatformExceptionHandler`.

## Not yet included

- Transactional outbox and idempotent consumers. They need a schema-migration tool and an event serialization choice first.
- Client-credentials tokens for service-to-service calls and the gRPC auth interceptor. They come with inventory-service.
- Tracing. The OpenTelemetry Java agent is attached to the container image, so no code is needed here.

## Tests

`../../mvnw verify -pl libs/platform-starter` starts a real server with a test app, runs a local OIDC issuer (JDK HTTP server and JWKS), and calls it with real signed tokens: missing, malformed, wrong audience, wrong issuer, expired, unknown key, wrong role, validation and unexpected errors.
