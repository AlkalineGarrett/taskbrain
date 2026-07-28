import { useEffect, useLayoutEffect, type RefObject } from 'react'

/**
 * True when the browser can auto-size a textarea to its content via the CSS
 * `field-sizing: content` property (Chromium 123+). When supported, the CSS in
 * EditorLine.module.css does the sizing and the JS below is skipped entirely —
 * which matters a lot: the JS path writes `height=0` then reads `scrollHeight`
 * per textarea, and React flushes every mounted line's layout effect in one
 * synchronous pass, so a view directive with dozens of embedded editors turns
 * into an O(n^2) reflow storm (measured at ~5s for one 65-note view). CSS
 * field-sizing has no measurement and no reflow.
 *
 * Computed once at module load. `CSS.supports` is cheap but this is called from
 * every EditorLine, so memoize it.
 */
const CSS_FIELD_SIZING_SUPPORTED =
  typeof CSS !== 'undefined' &&
  typeof CSS.supports === 'function' &&
  CSS.supports('field-sizing', 'content')

/**
 * Resizes a textarea to fit its wrapped content. On browsers with CSS
 * `field-sizing: content` this is a no-op (the CSS handles it without any layout
 * measurement). On older browsers it falls back to the JS scrollHeight approach:
 * re-fires when the content changes (synchronously, before paint) and when the
 * parent's width changes (wrapping may add/remove visual rows).
 */
export function useTextareaAutoResize(
  inputRef: RefObject<HTMLTextAreaElement | null>,
  content: string,
) {
  useLayoutEffect(() => {
    if (CSS_FIELD_SIZING_SUPPORTED) return
    const textarea = inputRef.current
    if (!textarea) return
    textarea.style.height = '0'
    textarea.style.height = `${textarea.scrollHeight}px`
  }, [content, inputRef])

  useEffect(() => {
    if (CSS_FIELD_SIZING_SUPPORTED) return
    const textarea = inputRef.current
    if (!textarea?.parentElement) return
    const resize = () => {
      textarea.style.height = '0'
      textarea.style.height = `${textarea.scrollHeight}px`
    }
    const observer = new ResizeObserver(resize)
    observer.observe(textarea.parentElement)
    return () => observer.disconnect()
  }, [inputRef])
}
