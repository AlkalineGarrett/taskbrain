import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { App } from './App'
import { setStructuralParentOracleLogging } from './editor/deriveParentBranchIds'
import { setStructuralWriteWhitelistEnabled } from './data/StructuralWriteWhitelist'
import './index.css'

// Phase 6 real-data diagnostic: in dev builds, log (don't throw) when a mutation
// leaves parentBranchId out of sync with the tab layout. Surfaces editing
// scenarios the unit tests don't cover before the reader flip. Safe — tabs are
// still authoritative, so a drift is a signal, not data loss.
if (import.meta.env.DEV) setStructuralParentOracleLogging(true)

// Phase 6 flip (F1) canary: in dev builds, let whitelisted notes persist their
// parents from the structural pointer (cross-checked against tabs on every save).
// Non-whitelisted notes are untouched. Managed from Admin → Structural canaries.
if (import.meta.env.DEV) setStructuralWriteWhitelistEnabled(true)

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
