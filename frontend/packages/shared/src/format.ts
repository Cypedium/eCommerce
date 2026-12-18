const dateTime = new Intl.DateTimeFormat("en-SE", { dateStyle: "medium", timeStyle: "short" });

/** An ISO timestamp for people, such as "15 Dec 2026, 11:00". */
export const formatDateTime = (iso: string): string => dateTime.format(new Date(iso));

/** Minutes since an ISO timestamp, for "waiting 12 min" labels. Never negative. */
export const minutesSince = (iso: string, now = Date.now()): number => Math.max(0, Math.floor((now - Date.parse(iso)) / 60_000));
