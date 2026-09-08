import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ScopedArtifacts
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.google.services)
    alias(libs.plugins.kotlin.compose)
    jacoco
}

jacoco {
    toolVersion = "0.8.14"
}

tasks.withType<Test>().configureEach {
    extensions.configure<JacocoTaskExtension> {
        // Collect app code only; dependencies and JDK classes are not report inputs.
        includes = listOf("org.alkaline.taskbrain.*")
    }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
    val projectJars = objects.listProperty<RegularFile>()
    val projectDirectories = objects.listProperty<Directory>()
    val coverageTests = tasks.withType<Test>().matching {
        it.name == "testDebugUnitTest" || it.name == "slowTest"
    }
    val generatedClasses = listOf(
        "**/R.class", "**/R\$*.class", "**/BuildConfig.class",
        "**/databinding/**", "**/DataBinderMapperImpl*.class", "**/BR.class",
    )
    val report = tasks.register<JacocoReport>("unitTestCoverage") {
        group = "verification"
        description = "Runs all debug JVM tests, including slow tests, and reports Android coverage."
        dependsOn(coverageTests)
        executionData.from(provider {
            check(coverageTests.size == 2) { "Coverage requires both testDebugUnitTest and slowTest." }
            coverageTests.map { it.extensions.getByType<JacocoTaskExtension>().destinationFile }
        })
        // Consume every project class, including classes no test loads. AGP supplies
        // both Kotlin/Java outputs through its public API, without build-path guesses.
        classDirectories.from(
            projectJars.map { jars -> jars.map { zipTree(it).matching { exclude(generatedClasses) } } },
            projectDirectories.map { dirs -> dirs.map { fileTree(it).matching { exclude(generatedClasses) } } },
        )
        sourceDirectories.from("src/main/java", "src/main/kotlin", "src/debug/java", "src/debug/kotlin")
        doFirst {
            check(!classDirectories.isEmpty) { "No production classes found for coverage." }
            check(executionData.files.all { it.isFile && it.length() > 0 }) {
                "Missing execution data: run both unit suites through unitTestCoverage."
            }
        }
        reports {
            html.required.set(true)
            xml.required.set(true)
            csv.required.set(true)
            html.outputLocation.set(layout.buildDirectory.dir("reports/jacoco/unitTestCoverage/html"))
            xml.outputLocation.set(layout.buildDirectory.file("reports/jacoco/unitTestCoverage/coverage.xml"))
            csv.outputLocation.set(layout.buildDirectory.file("reports/jacoco/unitTestCoverage/coverage.csv"))
        }
    }
    variant.artifacts.forScope(ScopedArtifacts.Scope.PROJECT).use(report).toGet(
        ScopedArtifact.CLASSES,
        { projectJars },
        { projectDirectories },
    )
}

android {
    namespace = "org.alkaline.taskbrain"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.alkaline.taskbrain"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val keyStorePath = project.findProperty("RELEASE_STORE_FILE") as String?
            if (keyStorePath != null) {
                storeFile = file(keyStorePath)
                storePassword = project.findProperty("RELEASE_STORE_PASSWORD") as String?
                keyAlias = project.findProperty("RELEASE_KEY_ALIAS") as String?
                keyPassword = project.findProperty("RELEASE_KEY_PASSWORD") as String?
            }
        }
    }

    val useFirebaseEmulator = (project.findProperty("useFirebaseEmulator") as String?)
        ?.toBoolean() ?: false

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("Boolean", "AGENT_COMMAND_ENABLED", "false")
            buildConfigField(
                "Boolean", "USE_FIREBASE_EMULATOR", useFirebaseEmulator.toString()
            )
        }
        release {
            buildConfigField("Boolean", "AGENT_COMMAND_ENABLED", "false")
            buildConfigField("Boolean", "USE_FIREBASE_EMULATOR", "false")
            // -- not truly release
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
            // -- actual release settings
            // isMinifyEnabled = true
            // isShrinkResources = true
            // signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
        }
    }
    buildFeatures {
        viewBinding = true
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

// Slow test configuration
// By default, exclude slow tests from regular test runs
// Run with: ./gradlew slowTest
tasks.withType<Test>().configureEach {
    if (name != "slowTest") {
        useJUnit {
            excludeCategories("org.alkaline.taskbrain.testutil.SlowTest")
        }
    }
    // Cross-platform DSL conformance corpus — declared so the test re-runs
    // when the corpus changes (Gradle would otherwise treat the JVM test task
    // as UP-TO-DATE based on classpath + source inputs only). rootProject's
    // projectDir IS the repo root here, so the corpus sits at
    // `${rootProject.projectDir}/dsl-conformance/corpus.json` (no `..`).
    inputs.file(rootProject.file("dsl-conformance/corpus.json"))
        .withPropertyName("dslConformanceCorpus")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

// Custom task to run only slow tests
// Uses afterEvaluate to ensure testDebugUnitTest task exists
afterEvaluate {
    tasks.register<Test>("slowTest") {
        description = "Runs slow integration tests only"
        group = "verification"

        // Configure the test classpath from the debug unit test task
        val debugTestTask = tasks.named<Test>("testDebugUnitTest").get()
        classpath = debugTestTask.classpath
        testClassesDirs = debugTestTask.testClassesDirs

        useJUnit {
            includeCategories("org.alkaline.taskbrain.testutil.SlowTest")
        }
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.lifecycle.livedata.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.navigation.fragment.ktx)
    implementation(libs.androidx.navigation.ui.ktx)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.auth)
    implementation(libs.firebase.ai)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.compose.runtime.livedata)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.arch.core.testing)
    testImplementation(libs.json)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// Guard: instrumentation tests with `-PuseFirebaseEmulator=true` MUST
// run on an AVD. The Firebase emulator listens on the host's
// localhost; the AVD reaches it via 10.0.2.2, but a physical device
// can't — and depending on Firebase config could silently hit
// production Firestore instead and mutate real user data.
//
// This task pre-flights `connectedDebugAndroidTest`. It queries every
// connected device via `adb` and:
//   - fails if no AVD is connected;
//   - if an AVD *and* a physical device are connected, pins AGP to the
//     AVD by setting ANDROID_SERIAL in the daemon's env so the physical
//     device is never even installed onto;
//   - if only physical devices are connected, fails with a clear message.
val useFirebaseEmulatorFlag = (project.findProperty("useFirebaseEmulator") as String?)
    ?.toBoolean() ?: false

val checkAllDevicesAreEmulators = tasks.register("checkAllDevicesAreEmulators") {
    group = "verification"
    description =
        "Ensures an AVD is connected and pins ANDROID_SERIAL to it when a " +
            "physical device is also attached. Required for connectedDebugAndroidTest " +
            "with -PuseFirebaseEmulator=true."
    doLast {
        val androidHome = System.getenv("ANDROID_HOME")
            ?: System.getenv("ANDROID_SDK_ROOT")
            ?: "${System.getProperty("user.home")}/Library/Android/sdk"
        val adb = file("$androidHome/platform-tools/adb")
        check(adb.exists()) { "adb not found at $adb" }

        val devicesOutput = providers.exec {
            commandLine(adb.absolutePath, "devices")
        }.standardOutput.asText.get()
        val serials = devicesOutput.lines()
            .drop(1) // header line "List of devices attached"
            .mapNotNull { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 2 && parts[1] == "device") parts[0] else null
            }

        check(serials.isNotEmpty()) {
            "No connected adb devices. Start an AVD: scripts/test-env-up.sh --with-avd"
        }

        val emulators = mutableListOf<String>()
        val realDevices = mutableListOf<Pair<String, String>>()
        for (serial in serials) {
            val hwOutput = providers.exec {
                commandLine(adb.absolutePath, "-s", serial, "shell", "getprop", "ro.hardware")
            }.standardOutput.asText.get().trim().lowercase()
            val isEmulator = hwOutput.contains("ranchu") || hwOutput.contains("goldfish")
            if (isEmulator) emulators += serial else realDevices += serial to hwOutput
        }

        check(emulators.isNotEmpty()) {
            "No AVD connected — only physical device(s): " +
                realDevices.joinToString { "${it.first}(ro.hardware=${it.second})" } +
                ". Start an AVD: scripts/test-env-up.sh --with-avd"
        }

        if (realDevices.isNotEmpty()) {
            // AVD + phone both plugged in: pin AGP to the AVD via
            // ANDROID_SERIAL. AGP's ConnectedDeviceProvider reads the env
            // at task-execution time; mutating it requires reflection
            // (see setEnvHack KDoc).
            val targetEmulator = emulators.first()
            val reflectionFailure = setEnvHack("ANDROID_SERIAL", targetEmulator, logger)
            if (reflectionFailure == null) {
                logger.warn(
                    "checkAllDevicesAreEmulators: physical device(s) detected " +
                        "(${realDevices.joinToString { it.first }}); pinned " +
                        "ANDROID_SERIAL=$targetEmulator so only the AVD is used."
                )
            } else {
                error(
                    "Physical device(s) detected: " +
                        realDevices.joinToString { "${it.first}(ro.hardware=${it.second})" } +
                        ". Couldn't auto-pin ANDROID_SERIAL: $reflectionFailure. " +
                        "Either rerun with ANDROID_SERIAL=$targetEmulator ./gradlew ... " +
                        "or 'adb -s <serial> tcpip 0' the physical device(s)."
                )
            }
        }
    }
}

/**
 * Sets an env var in the running JVM by reflecting into
 * java.lang.ProcessEnvironment's internal maps. Returns null on success,
 * or a short description of the failure (also logged at INFO).
 *
 * The standard library deliberately exposes no public setter, so this is
 * the documented (and only) cross-JDK workaround. Two map shapes are in
 * play:
 *   - POSIX JDKs (Linux/macOS): `Map<ProcessEnvironment$Variable, $Value>`,
 *     so String keys/values have to be wrapped via the static `valueOf`
 *     factories on those nested classes.
 *   - Windows JDKs: `Map<String, String>` directly, plus a second
 *     case-insensitive map `theCaseInsensitiveEnvironment`.
 *
 * Requires `--add-opens java.base/java.lang=ALL-UNNAMED` on the daemon
 * (see gradle.properties).
 */
@Suppress("UNCHECKED_CAST")
fun setEnvHack(name: String, value: String, logger: org.gradle.api.logging.Logger? = null): String? = try {
    val pe = Class.forName("java.lang.ProcessEnvironment")
    val theEnvField = pe.getDeclaredField("theEnvironment").apply { isAccessible = true }
    val theEnv = theEnvField.get(null) as MutableMap<Any, Any>

    val variableClass = runCatching { Class.forName("java.lang.ProcessEnvironment\$Variable") }.getOrNull()
    if (variableClass != null) {
        val valueClass = Class.forName("java.lang.ProcessEnvironment\$Value")
        fun valueOf(cls: Class<*>, s: String): Any =
            cls.getDeclaredMethod("valueOf", String::class.java)
                .apply { isAccessible = true }
                .invoke(null, s)!!
        theEnv[valueOf(variableClass, name)] = valueOf(valueClass, value)
    } else {
        (theEnv as MutableMap<String, String>)[name] = value
        runCatching {
            val ci = pe.getDeclaredField("theCaseInsensitiveEnvironment").apply { isAccessible = true }
            (ci.get(null) as MutableMap<String, String>)[name] = value
        }
    }
    null
} catch (t: Throwable) {
    val msg = "${t.javaClass.simpleName}: ${t.message}"
    logger?.info("setEnvHack failed: $msg", t)
    msg
}

// Diagnostic task: verifies the setEnvHack reflection works in the current
// JDK/daemon config (i.e. the --add-opens is wired through gradle.properties).
// Useful to run after a JDK upgrade — if this fails, the device-tolerant path
// in checkAllDevicesAreEmulators will also fail.
tasks.register("verifyEmulatorGuardReflection") {
    group = "verification"
    description = "Smoke-tests the env-var reflection used by checkAllDevicesAreEmulators."
    doLast {
        val probe = "TASKBRAIN_GUARD_PROBE_${System.currentTimeMillis()}"
        val failure = setEnvHack(probe, "ok", logger)
        val readBack = System.getenv(probe)
        check(failure == null && readBack == "ok") {
            "setEnvHack failed: failure=$failure, System.getenv($probe)=$readBack. " +
                "Check that gradle.properties has " +
                "'--add-opens=java.base/java.lang=ALL-UNNAMED' on org.gradle.jvmargs " +
                "and the daemon has restarted."
        }
        logger.lifecycle("setEnvHack OK on JDK ${System.getProperty("java.version")}")
    }
}

if (useFirebaseEmulatorFlag) {
    afterEvaluate {
        tasks.matching { it.name == "connectedDebugAndroidTest" }.configureEach {
            dependsOn(checkAllDevicesAreEmulators)
        }
    }
}
