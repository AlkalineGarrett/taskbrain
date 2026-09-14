import { createContext } from 'react'

/** The top-level open note remains the context through nested views. */
export const DisplayContext = createContext<string | null>(null)
export const DisplayAncestorsContext = createContext<readonly string[]>([])
