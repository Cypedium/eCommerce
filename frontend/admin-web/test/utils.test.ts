import { afterEach, describe, expect, it, vi } from "vitest";
import { createApp, defineComponent, h } from "vue";
import { usePolling } from "../src/composables/usePolling";
import { loadConfig } from "../src/config";

afterEach(() => vi.useRealTimers());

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
  it("runs at mount, then on every interval while the tab is visible, and stops at unmount", async () => {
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
    await vi.advanceTimersByTimeAsync(2000);
    expect(task).toHaveBeenCalledTimes(3);

    const visibility = vi.spyOn(document, "visibilityState", "get").mockReturnValue("hidden");
    await vi.advanceTimersByTimeAsync(2000);
    expect(task).toHaveBeenCalledTimes(3);
    visibility.mockRestore();

    app.unmount();
    await vi.advanceTimersByTimeAsync(5000);
    expect(task).toHaveBeenCalledTimes(3);
  });

  it("stops once the condition holds", async () => {
    vi.useFakeTimers();
    let done = false;
    const task = vi.fn(() => {
      done = true;
    });
    const app = createApp(
      defineComponent({
        setup() {
          usePolling(task, 1000, { until: () => done });
          return () => h("div");
        },
      }),
    );
    app.mount(document.createElement("div"));
    await vi.advanceTimersByTimeAsync(5000);
    expect(task).toHaveBeenCalledTimes(1);
    app.unmount();
  });
});
