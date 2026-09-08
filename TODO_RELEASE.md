# Release To-Dos

## Signing Configuration
- [ ] Generate a keystore file using Android Studio (Build > Generate Signed Bundle / APK) or keytool.
- [ ] Add the following properties to your `gradle.properties` (or `~/.gradle/gradle.properties`):
    ```properties
    RELEASE_STORE_FILE=/path/to/your/keystore.jks
    RELEASE_STORE_PASSWORD=your_store_password
    RELEASE_KEY_ALIAS=your_key_alias
    RELEASE_KEY_PASSWORD=your_key_password
    ```

## Build
- [ ] Switch `release` in `app/build.gradle.kts` from `signingConfigs.getByName("debug")` to `signingConfigs.getByName("release")`; defining keystore properties alone does not enable release signing. Enable the intended minification/resource-shrinking settings and verify that build.
- [ ] Run `./gradlew assembleRelease` to build the signed APK.

## Testing
- [ ] Install the release APK on a physical device: `adb install app/build/outputs/apk/release/app-release.apk`
