import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp, defineComponent, h } from "vue";
import { usePolling } from "../src/composables/usePolling";
import { loadConfig } from "../src/config";
import { formatDateTime, minutesSince } from "../src/utils/format";

afterEach(() => vi.useRealTimers());

describe("format", () => {
  it("formats a timestamp for people", () => {
    expect(formatDateTime("2026-12-15T10:00:00Z")).toMatch(/2026/);
  });

  it("counts whole minutes since a timestamp, never negative", () => {
    const now = Date.parse("2026-12-15T10:12:59Z");
    expect(minutesSince("2026-12-15T10:00:00Z", now)).toBe(12);
    expect(minutesSince("2026-12-15T10:20:00Z", now)).toBe(0);
  });
});

describe("loadConfig", () => {
  it("reads /config.json without caching", async () => {
    const fetchMock = vi.fn(
      async () =>
        new Response(
          JSON.stringify({ apiBaseUrl: "a", catalogGraphqlUrl: "b", oidcAuthority: "c", oidcClientId: "d" }),
          { status: 200 },
        ),
    );
    await expect(loadConfig(fetchMock)).resolves.toMatchObject({ apiBaseUrl: "a", oidcClientId: "d" });
    expect(fetchMock).toHaveBeenCalledWith("/config.json", { cache: "no-store" });
  });

  it("fails clearly when the file is missing", async () => {
    await expect(loadConfig(vi.fn(async () => new Response("", { status: 404 })))).rejects.toThrow(/404/);
  });
});

describe("usePolling", () => {
  it("runs at mount, then on every interval while the tab is visible, and stops at unmount", () => {
    vi.useFakeTimers();
    const task = vi.fn();
    const app = createApp(
      defineComponent({
        setup() {
          usePolling(task, 1000);
          return () => h("div");
        },
      }),
    );
    app.mount(document.createElement("div"));
    expect(task).toHaveBeenCalledTimes(1);
    vi.advanceTimersByTime(2000);
    expect(task).toHaveBeenCalledTimes(3);

    const visibility = vi.spyOn(document, "visibilityState", "get").mockReturnValue("hidden");
    vi.advanceTimersByTime(2000);
    expect(task).toHaveBeenCalledTimes(3);
    visibility.mockRestore();

    app.unmount();
    vi.advanceTimersByTime(5000);
    expect(task).toHaveBeenCalledTimes(3);
  });
});
