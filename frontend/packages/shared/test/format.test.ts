import { describe, expect, it } from "vitest";
import { formatDateTime, minutesSince } from "../src/format.ts";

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
