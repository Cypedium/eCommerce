import { describe, expect, it } from "vitest";
import { parseFavoriteIds, toggleFavoriteId } from "../app/utils/favorites";

describe("favorites", () => {
  it("toggles an ID on and off, keeping the saved order", () => {
    let ids = toggleFavoriteId([], "a");
    ids = toggleFavoriteId(ids, "b");
    expect(ids).toEqual(["a", "b"]);
    expect(toggleFavoriteId(ids, "a")).toEqual(["b"]);
  });

  it("reads stored IDs and ignores malformed storage", () => {
    expect(parseFavoriteIds(JSON.stringify(["a", "b", "a"]))).toEqual(["a", "b"]);
    expect(parseFavoriteIds(JSON.stringify(["a", 3, null, ""]))).toEqual(["a"]);
    expect(parseFavoriteIds("{not json")).toEqual([]);
    expect(parseFavoriteIds(JSON.stringify({ a: 1 }))).toEqual([]);
    expect(parseFavoriteIds(null)).toEqual([]);
  });
});
