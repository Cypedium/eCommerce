import { createRequire } from "node:module";
import { dirname } from "node:path";
import { defineConfig } from "vitest/config";

/** CLAUDE.md §9: minimum 70% line coverage. Checked by `pnpm test:coverage`. */
const COVERAGE_MIN_LINES = 70;

// Server routes import h3, which reaches this app through Nuxt. Tests use that same copy instead of a second dependency.
const fromNuxt = createRequire(createRequire(import.meta.url).resolve("nuxt/package.json"));
const h3Dir = dirname(fromNuxt.resolve("h3/package.json"));

export default defineConfig({
  resolve: { alias: { h3: h3Dir } },
  // Store and plugin tests run as the browser side. Vitest fixes these at start-up, so server-only branches are left to the e2e tests.
  define: { "import.meta.client": "true", "import.meta.server": "false" },
  test: {
    environment: "node",
    include: ["test/**/*.test.ts"],
    coverage: {
      provider: "v8",
      // Logic lives in .ts modules (ADR 0001); .vue templates are left to the end-to-end tests.
      include: ["app/**/*.ts", "server/**/*.ts"],
      reporter: ["text-summary", "html", "lcov"],
      thresholds: { lines: COVERAGE_MIN_LINES },
    },
  },
});
