# Ime Bug History

## Historical Bugs

See `IME_FAILED_APPROACHES.md` for documentation of bugs encountered and failed approaches.

The main bug was `commitCorrection` calling `state.commitText()`, causing double text insertion
when the IME sent both `commitCorrection` (metadata) and `commitText` (actual edit).
