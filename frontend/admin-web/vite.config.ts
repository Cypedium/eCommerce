import vue from "@vitejs/plugin-vue";
import { defineConfig } from "vitest/config";

/** CLAUDE.md §9: minimum 70% line coverage. Checked by `pnpm test:coverage`. */
const COVERAGE_MIN_LINES = 70;

export default defineConfig({
  plugins: [vue()],
  server: { port: 5174, strictPort: true },
  preview: { port: 5174, strictPort: true },
  test: {
    environment: "happy-dom",
    include: ["test/**/*.test.ts"],
    coverage: {
      provider: "v8",
      // Logic lives in .ts modules (ADR 0001); .vue templates are left to the end-to-end tests.
      include: ["src/**/*.ts"],
      exclude: ["src/main.ts"],
      reporter: ["text-summary", "html", "lcov"],
      thresholds: { lines: COVERAGE_MIN_LINES },
    },
  },
});
