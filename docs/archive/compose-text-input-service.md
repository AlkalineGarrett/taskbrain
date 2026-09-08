# Compose Text Input Service

### Legacy Approach: TextInputService
```kotlin
val textInputService = LocalTextInputService.current

// When focused:
val session = textInputService?.startInput(
    value = TextFieldValue(text, selection),
    imeOptions = ImeOptions(...),
    onEditCommand = { commands -> /* handle edits */ },
    onImeActionPerformed = { action -> /* handle IME actions */ }
)

// When unfocused:
session?.dispose()
```

**Note**: `TextInputService` is now deprecated in favor of `PlatformTextInputModifierNode`.
