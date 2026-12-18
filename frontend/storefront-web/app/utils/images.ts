/**
 * Loading hints for product photos. Photos are served by the catalog's image host at a fixed 600 px width, so the
 * gains here come from loading the right photos first, not from resizing.
 */

/** Cards in the first row of the grid on a desktop screen (columns are at least 230 px wide). */
export const EAGER_CARD_COUNT = 4;

export interface ImageLoading {
  loading: "eager" | "lazy";
  fetchpriority: "high" | "auto";
}

/**
 * The first row of cards loads at once, the first card ahead of everything else, because it is usually the largest
 * paint. The rest wait until they scroll near the screen. A card without a position (such as on the favorites page)
 * is lazy.
 */
export const cardImageLoading = (position?: number): ImageLoading => {
  if (position === undefined || position >= EAGER_CARD_COUNT) return { loading: "lazy", fetchpriority: "auto" };
  return { loading: "eager", fetchpriority: position === 0 ? "high" : "auto" };
};

/** Hosts other than the site that serve these photos, for `<link rel="preconnect">`. Broken URLs are skipped. */
export const imageOrigins = (urls: (string | undefined)[], siteUrl: string): string[] => {
  const site = originOf(siteUrl);
  const origins = new Set<string>();
  for (const url of urls) {
    const origin = url ? originOf(url) : undefined;
    if (origin && origin !== site) origins.add(origin);
  }
  return [...origins];
};

const originOf = (url: string): string | undefined => {
  try {
    const origin = new URL(url).origin;
    return origin === "null" ? undefined : origin;
  } catch {
    return undefined;
  }
};

/** `<link>` entries that open the connection to the photo hosts while the HTML is still arriving. */
export const preconnectLinks = (urls: (string | undefined)[], siteUrl: string) =>
  imageOrigins(urls, siteUrl).map((href) => ({ rel: "preconnect", href }));
