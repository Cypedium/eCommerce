/** Browser storage key for the shopper's favorite product IDs (no personal data, so not a cookie). */
export const FAVORITES_STORAGE_KEY = "nordic-goods:favorites";
const MAX_FAVORITES = 500;

/** Reads stored favorite IDs, ignoring anything malformed or tampered with. */
export const parseFavoriteIds = (raw: string | null): string[] => {
  if (!raw) return [];
  try {
    const value: unknown = JSON.parse(raw);
    if (!Array.isArray(value)) return [];
    const ids = value.filter((id): id is string => typeof id === "string" && id.length > 0 && id.length <= 100);
    return [...new Set(ids)].slice(0, MAX_FAVORITES);
  } catch {
    return [];
  }
};

/** Adds the ID if it is missing, removes it if present. */
export const toggleFavoriteId = (ids: string[], id: string): string[] =>
  ids.includes(id) ? ids.filter((existing) => existing !== id) : [...ids, id].slice(-MAX_FAVORITES);
