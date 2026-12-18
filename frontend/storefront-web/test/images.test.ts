import { describe, expect, it } from "vitest";
import { cardImageLoading, EAGER_CARD_COUNT, imageOrigins, preconnectLinks } from "../app/utils/images";

describe("card image loading", () => {
  it("loads the first row at once and the first card first", () => {
    expect(cardImageLoading(0)).toEqual({ loading: "eager", fetchpriority: "high" });
    expect(cardImageLoading(EAGER_CARD_COUNT - 1)).toEqual({ loading: "eager", fetchpriority: "auto" });
  });

  it("waits with the rest, and with cards that have no position", () => {
    expect(cardImageLoading(EAGER_CARD_COUNT)).toEqual({ loading: "lazy", fetchpriority: "auto" });
    expect(cardImageLoading()).toEqual({ loading: "lazy", fetchpriority: "auto" });
  });
});

describe("image origins", () => {
  const site = "https://shop.test";

  it("lists each other host once and skips the site, missing and broken URLs", () => {
    expect(
      imageOrigins(
        ["https://img.test/a.jpg", "https://img.test/b.jpg", "https://shop.test/c.jpg", undefined, "not a url", "data:image/png;base64,AA"],
        site,
      ),
    ).toEqual(["https://img.test"]);
  });

  it("builds preconnect links", () => {
    expect(preconnectLinks(["http://localhost:4000/images/mug.jpg"], site)).toEqual([{ rel: "preconnect", href: "http://localhost:4000" }]);
    expect(preconnectLinks([], site)).toEqual([]);
  });
});
