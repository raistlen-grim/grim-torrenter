/** "3 hours", "2 days", "40 minutes" - the largest whole unit, since "how long" here is a sense
 * of scale, not a stopwatch. Never less than a minute. Empty when the start isn't known (0). */
export function standingFor(sinceEpochMillis: number, nowMillis: number): string {
  if (sinceEpochMillis <= 0) {
    return '';
  }
  const minutes = Math.max(1, Math.floor((nowMillis - sinceEpochMillis) / 60_000));
  const unit = (n: number, name: string) => `${n} ${name}${n === 1 ? '' : 's'}`;
  if (minutes < 60) {
    return unit(minutes, 'minute');
  }
  const hours = Math.floor(minutes / 60);
  return hours < 48 ? unit(hours, 'hour') : unit(Math.floor(hours / 24), 'day');
}
