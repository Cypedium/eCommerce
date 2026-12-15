const dateTime = new Intl.DateTimeFormat("en-SE", { dateStyle: "medium", timeStyle: "short" });

export const formatDateTime = (iso: string): string => dateTime.format(new Date(iso));

/** Minutes since an ISO timestamp, for "waiting 12 min" labels. */
export const minutesSince = (iso: string, now = Date.now()): number => Math.max(0, Math.floor((now - Date.parse(iso)) / 60_000));
