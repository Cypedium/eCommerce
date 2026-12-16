import { existsSync, readFileSync } from "node:fs";
import vue from "@vitejs/plugin-vue";
import type { Connect, Plugin } from "vite";
import { defineConfig } from "vitest/config";

/** CLAUDE.md §9: minimum 70% line coverage. Checked by `pnpm test:coverage`. */
const COVERAGE_MIN_LINES = 70;

/**
 * Local override of the runtime config: when config.local.json exists (git-ignored, e.g. pointing at
 * local Keycloak), dev and preview serve it as /config.json instead of public/config.json.
 * It sits outside public/, so it never ends up in a build.
 */
const LOCAL_CONFIG = new URL("./config.local.json", import.meta.url);

const serveLocalConfig: Connect.NextHandleFunction = (req, res, next) => {
  if (req.url?.split("?")[0] !== "/config.json" || !existsSync(LOCAL_CONFIG)) return next();
  res.setHeader("content-type", "application/json");
  res.setHeader("cache-control", "no-store");
  res.end(readFileSync(LOCAL_CONFIG));
};

const localConfig = (): Plugin => ({
  name: "admin-local-config",
  configureServer: (server) => void server.middlewares.use(serveLocalConfig),
  configurePreviewServer: (server) => void server.middlewares.use(serveLocalConfig),
});

export default defineConfig({
  plugins: [vue(), localConfig()],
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
