import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { App } from './App'
import { setStructuralParentOracleLogging } from './editor/deriveParentBranchIds'
import './index.css'

// Phase 6 real-data diagnostic: in dev builds, log (don't throw) when a mutation
// leaves parentBranchId out of sync with the tab layout. Surfaces editing
// scenarios the unit tests don't cover before the reader flip. Safe — tabs are
// still authoritative, so a drift is a signal, not data loss.
if (import.meta.env.DEV) setStructuralParentOracleLogging(true)

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
