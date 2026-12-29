# End-to-end test

Two orders in a real browser (Playwright), through the storefront, the admin app and all seven Java services.

| Test | What it proves |
| --- | --- |
| An order ships by itself once the warehouse has packed it | A guest's cart survives sign-in. After payment, "packed" is the only manual step: the shopper's page shows "Shipped" and a tracking number, and the confirmed and shipped emails arrive once each. |
| A declined payment stops the order and releases the stock | The unit is reserved while the shopper pays, the order shows "Payment failed", and the unit can be sold again within 30 s. |

The race for the last unit and the 401/403 rules are tested in the services' own integration tests.

## Run it

Once per machine, and again after a Playwright upgrade:

```bash
pnpm install
pnpm --dir tests/e2e exec playwright install chromium
```

Then start the whole stack:

1. `docker compose up -d --wait`
2. All seven services with the `local` profile, plus storefront-web and admin-web (**All services** in IntelliJ).
3. Both frontends must use the gateway and Keycloak: see "Frontends against the Java services" in the [root README](../../README.md#frontends-against-the-java-services).

```bash
pnpm --dir tests/e2e test             # about a minute
pnpm --dir tests/e2e test --headed    # watch it
```

`pnpm test` in the repo root does not run it. Before ordering anything, the test checks the stack and lists what is missing or set up wrongly ([check-stack.ts](support/check-stack.ts)). The test users' password comes from `KC_TEST_USER_PASSWORD` in the repo's `.env`.

## What it does to your local data

- Each run adds two orders and sells one unit of *Linen tea towels, 2-pack*. Set new stock in the admin app when it runs out.
- **The pick queue must be empty,** because a worker can only claim the oldest order. Otherwise the test stops before it orders anything. If a run fails between payment and packing, pack that order by hand before the next run.
- **The carts of `anna` and `bertil` must be empty.** A run that fails before checkout can leave a product there.
- **An order left unpaid** by a failed run is cancelled after 15 minutes. If that happens during a later run, its returned unit can fail the stock check once.

## In CI

The **End to end** job in [ci.yml](../../.github/workflows/ci.yml) runs the same tests on every pull request. It builds everything and starts a fresh stack with [start-ci-stack.sh](scripts/start-ci-stack.sh), using passwords made up for that run and the production builds of both frontends. It is not a required check yet.

When it fails, the run has an `end-to-end-logs` artifact for 7 days, with every log and the screenshots. Traces are left out, because anyone can download it.

## When it fails

`test-results/` (git-ignored) has a screenshot and a trace of the failed test. Open the trace with `pnpm --dir tests/e2e exec playwright show-trace <path>/trace.zip`.

**Do not share a trace:** it can contain the test users' password and their tokens.
