import { useEffect, useRef } from 'react'

/** Fire at a wall-clock deadline and catch up when a suspended page resumes. */
export function useWallClockDeadline(deadline: number | null, scopeKey: string | null, onDue: () => void) {
  const onDueRef = useRef(onDue)
  onDueRef.current = onDue
  useEffect(() => {
    if (deadline == null || scopeKey == null) return
    let timer: ReturnType<typeof setTimeout> | undefined
    let fired = false
    const check = () => {
      clearTimeout(timer)
      if (fired) return
      const remaining = deadline - Date.now()
      if (remaining <= 0) {
        fired = true
        onDueRef.current()
      } else {
        // Bound the delay to notice wall-clock changes without overflowing browser timers.
        timer = setTimeout(check, Math.min(remaining, 60_000))
      }
    }
    check()
    window.addEventListener('focus', check)
    document.addEventListener('visibilitychange', check)
    return () => {
      clearTimeout(timer)
      window.removeEventListener('focus', check)
      document.removeEventListener('visibilitychange', check)
    }
  }, [deadline, scopeKey])
}
