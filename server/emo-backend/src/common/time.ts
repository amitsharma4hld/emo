const IST_OFFSET_MS = 5.5 * 60 * 60 * 1000;

/** Calendar date (YYYY-MM-DD) in Asia/Kolkata, which has no DST. */
export function istDate(d: Date): string {
  return new Date(d.getTime() + IST_OFFSET_MS).toISOString().slice(0, 10);
}

/** Month (YYYY-MM) in Asia/Kolkata, matching the warehouse's `FORMAT_TIMESTAMP('%Y-%m', ..., 'Asia/Kolkata')`. */
export function istMonth(d: Date): string {
  return istDate(d).slice(0, 7);
}

/** `date` (YYYY-MM-DD) shifted by whole days. */
export function shiftDate(date: string, days: number): string {
  return new Date(Date.parse(`${date}T00:00:00Z`) + days * 86_400_000).toISOString().slice(0, 10);
}
