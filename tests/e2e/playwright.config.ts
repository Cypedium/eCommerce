import { defineConfig, devices } from "@playwright/test";

/** Drives the local stack in a real browser: see README.md. */
export default defineConfig({
  testDir: "./specs",
  outputDir: "./test-results",
  globalSetup: "./support/check-stack.ts",
  // The warehouse can only claim the oldest order, so two orders in flight would get in each other's way.
  workers: 1,
  // A retry would hide a flaky saga, and leave another order behind.
  retries: 0,
  // The first visit to each page is slow: the dev servers compile it then.
  timeout: 180_000,
  expect: { timeout: 20_000 },
  // In CI, also marks failures on the pull request.
  reporter: process.env.CI ? [["list"], ["github"]] : "list",
  forbidOnly: !!process.env.CI,
  use: {
    ...devices["Desktop Chrome"],
    // Kept only for a failed test. A trace can contain the test users' password and tokens: do not share it.
    screenshot: "only-on-failure",
    trace: "retain-on-failure",
  },
});
