plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

// Firebase Cloud Messaging is opt-in at build time: the google-services plugin is applied only
// when a `google-services.json` has been dropped in. Without it the app still builds and runs —
// FirebaseApp.initializeApp() returns null and PushServiceManager falls back to the persistent
// daemon (LOCAL_NODE connectivity). This keeps the repo buildable without Firebase credentials.
val hasFirebaseConfig = file("google-services.json").exists()
if (hasFirebaseConfig) {
    apply(plugin = "com.google.gms.google-services")
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        val androidMain by getting {
            dependencies {
                implementation(project(":shared"))
                implementation(compose.material3)
                implementation(compose.foundation)
                implementation(compose.ui)
                implementation(libs.androidx.activity.compose)
                implementation(libs.androidx.lifecycle.runtime)
                implementation(libs.androidx.lifecycle.viewmodel)
                // ProcessLifecycleOwner: app-wide foreground/background transitions.
                implementation(libs.androidx.lifecycle.process)
                implementation(libs.koin.android)
                implementation(libs.koin.compose)
                implementation(libs.firebase.messaging)
            }
        }
        // JVM unit tests (src/androidUnitTest — the Android-style src/test path is deprecated).
        // They had no test dependencies at all, so they never compiled: the receiver test had
        // been dead since it was written.
        val androidUnitTest by getting {
            dependencies {
                implementation(libs.kotlin.test.junit)
                implementation(libs.robolectric)
                implementation(libs.mockk)
                implementation(libs.koin.test)
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

android {
    namespace = "net.jami.android"
    compileSdk = libs.versions.androidCompileSdk.get().toInt()

    testOptions {
        // Robolectric needs the merged manifest and resources to build its Context.
        unitTests.isIncludeAndroidResources = true
    }

    // E2E test harness flavor (out-of-band agent; see doc/end2endTesting.md).
    // `standard` is the production build; `harness` adds the on-device agent and
    // installs under a separate applicationId so its account storage is isolated.
    // (AGP forbids flavor names starting with "test", hence `harness`.)
    flavorDimensions += "mode"
    productFlavors {
        create("standard") { dimension = "mode" }
        create("harness") {
            dimension = "mode"
            applicationIdSuffix = ".harness"
            versionNameSuffix = "-harness"
        }
    }

    // KMP android-source-set-layout-v2 reads the flavor's *Kotlin* from
    // `src/androidHarness/`, but AGP-managed files (manifest, res) for a flavor
    // still default to the legacy `src/harness/` path. Repoint both the harness
    // manifest and res so the on-device agent's <service> and the flavor's icon
    // override live next to its Kotlin.
    sourceSets.getByName("harness") {
        manifest.srcFile("src/androidHarness/AndroidManifest.xml")
        res.srcDir("src/androidHarness/res")
    }

    defaultConfig {
        applicationId = "net.jami.android"
        minSdk = libs.versions.androidMinSdk.get().toInt()
        targetSdk = libs.versions.androidTargetSdk.get().toInt()
        versionCode = 1
        versionName = "1.0.0"
        // arm64-v8a is the only ABI with a libjami library in the tree, so it is the only one
        // listed (2026-12-08).
        //  - armeabi-v7a was listed here until 2026-12-08 with no `jniLibs/armeabi-v7a/` to back
        //    it, so it never contributed anything; 32-bit ARM is unsupported.
        //  - x86_64 is emulator-only and excluded on purpose: its jami-core libs are 4KB-aligned
        //    and can't be recompiled here, so packaging them would break 16KB page alignment.
        //    They were also stale (659 JNI exports against 712 in the bindings) and were moved
        //    out to ../so-archive/stale-x86_64-2026-02/ on 2026-12-08.
        ndk {
            abiFilters += setOf("arm64-v8a")
        }
    }

    // The shared debug keystore is gitignored (`.gitignore:6`), so it is present only on a
    // machine that already had it. Requiring it unconditionally meant a fresh clone could not
    // build the debug APK at all — it configured fine and then failed late, in
    // `packageStandardDebug`, which is how it first showed up on CI (2026-12-28).
    //
    // When it is there we keep using it, so every device that already has a build installed
    // keeps the same signature and updates in place. When it is not, AGP's own auto-generated
    // `~/.android/debug.keystore` is used instead: the APK still builds and still runs, but it
    // is signed with a different key, so installing it over one from the shared keystore will
    // be refused until the old one is uninstalled. Warned about rather than left to puzzle over.
    val sharedDebugKeystore = file("debug.keystore")
    val hasSharedDebugKeystore = sharedDebugKeystore.exists()

    signingConfigs {
        if (hasSharedDebugKeystore) {
            getByName("debug") {
                storeFile = sharedDebugKeystore
                storePassword = "jami-kmp-debug"
                keyAlias = "jami-kmp-debug"
                keyPassword = "jami-kmp-debug"
            }
        } else {
            logger.lifecycle(
                "android-app: no debug.keystore in ${sharedDebugKeystore.parentFile}; " +
                    "falling back to AGP's default debug signing. The APK will not update over " +
                    "one signed with the shared keystore."
            )
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        checkDependencies = false
        checkReleaseBuilds = false
        abortOnError = false
        ignoreWarnings = true
        quiet = true
    }
}

// harness flavor-only dependencies (on-device agent: protocol + Ktor WS client).
dependencies {
    "harnessImplementation"(project(":e2e-protocol"))
    "harnessImplementation"(libs.ktor.client.core)
    "harnessImplementation"(libs.ktor.client.okhttp)
    "harnessImplementation"(libs.ktor.client.websockets)
}
