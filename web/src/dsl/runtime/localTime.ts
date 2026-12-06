/**
 * A Date as the local wall-clock "YYYY-MM-DDTHH:mm:ss" the DSL's datetime values use. The single
 * formatter for instants entering the DSL (now/datetime(), note .created/.modified), so they agree
 * with each other and with Android (ZoneId.systemDefault()).
 */
export function localDateTimeIso(d: Date): string {
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}
