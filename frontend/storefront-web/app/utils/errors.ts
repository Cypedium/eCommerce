interface FetchErrorLike {
  statusCode?: number;
  statusMessage?: string;
  data?: { statusMessage?: string; data?: { detail?: string } };
}

const FALLBACK = "Something went wrong. Please try again.";

/** The most specific message in an error from $fetch / useFetch (problem detail first). */
export const errorMessage = (error: unknown, fallback = FALLBACK): string => {
  const e = (error ?? {}) as FetchErrorLike;
  return e.data?.data?.detail ?? e.data?.statusMessage ?? e.statusMessage ?? fallback;
};

export const errorStatus = (error: unknown): number | undefined => (error as FetchErrorLike | null)?.statusCode;
