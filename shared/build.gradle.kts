plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.sqldelight)
}

// Set to true when JamiBridge Objective-C++ wrapper is compiled as a static library
// The JamiBridgeWrapper.mm must be compiled and linked with libjami.a first
// See: shared/src/nativeInterop/cinterop/JamiBridge/README.md for build instructions
val enableJamiBridgeCinterop = true
val jamiBridgePath = "${projectDir}/src/nativeInterop/cinterop"
val libjamiLibPath = "${projectDir}/src/nativeInterop/cinterop/lib"

kotlin {
    // Android
    androidTarget {
        compilations.all {
            kotlinOptions {
                jvmTarget = "17"
            }
        }
    }

    // iOS
    //
    // No iosX64: the Intel simulator cannot be linked here. scripts/make_sim_links.py links
    // arm64-simulator slices only (it excludes ios-x86_64-simulator deliberately), so lib-sim/
    // holds no x86_64 libjami or dependencies to link against. While the target was declared,
    // an Intel-simulator build compiled fine and then failed at *link* time with undefined
    // symbols for every daemon function — the expensive failure mode the bridge README warns
    // about. Without it, Xcode's embedAndSignAppleFrameworkForXcode fails immediately instead,
    // naming the unmatched architecture.
    //
    // Re-adding it means rebuilding the jami-client-ios dependencies for the x86_64 simulator
    // first, and teaching make_sim_links.py to pick those slices.
    val iosArm64Target = iosArm64()
    val iosSimArm64Target = iosSimulatorArm64()

    listOf(iosArm64Target, iosSimArm64Target).forEach { iosTarget ->
        val libPath = when (iosTarget) {
            iosArm64Target -> libjamiLibPath
            else -> "${projectDir}/src/nativeInterop/cinterop/lib-sim"
        }
        iosTarget.binaries.framework {
            baseName = "JamiShared"
            isStatic = true
            if (enableJamiBridgeCinterop) {
                linkerOpts("-L$libPath", "-lc++")
            }
        }
        if (enableJamiBridgeCinterop) {
            val libName = when (iosTarget) {
                iosArm64Target -> "JamiBridge_ios"
                else -> "JamiBridge_iossim"
            }
            iosTarget.compilations.getByName("main") {
                cinterops {
                    create("JamiBridge") {
                        defFile(project.file("src/nativeInterop/cinterop/JamiBridge.def"))
                        includeDirs(jamiBridgePath)
                        extraOpts("-libraryPath", libPath)
                    }
                }
                kotlinOptions {
                    freeCompilerArgs = listOf("-linker-options", "-L$libPath -l$libName -lc++")
                }
            }
        }
    }

    // macOS
    //
    // No linker options here. The klib must not carry any: they used to point at lib/ (the iOS
    // *device* libraries) and a nonexistent -ljami, which every macOS executable would inherit.
    // The one macOS executable, :macos-app, links lib-macos/ itself (doc/plan_macos.md, M3).
    listOf(
        macosX64(),
        macosArm64()
    ).forEach { macosTarget ->
        macosTarget.binaries.framework {
            baseName = "JamiShared"
            isStatic = true
        }
        if (enableJamiBridgeCinterop) {
            macosTarget.compilations.getByName("main") {
                cinterops {
                    create("JamiBridge") {
                        defFile(project.file("src/nativeInterop/cinterop/JamiBridge.def"))
                        includeDirs(jamiBridgePath)
                    }
                }
            }
        }
    }

    // Desktop (JVM)
    jvm("desktop")

    // Web (JS)
    js {
        browser {
            webpackTask {
                mainOutputFileName = "jami-shared.js"
            }
        }
        binaries.executable()
    }

    // Apply default hierarchy template
    applyDefaultHierarchyTemplate()

    // `Instant` and `Clock` moved out of kotlinx-datetime and into the standard library in
    // kotlinx-datetime 0.7; in Kotlin 2.2 their new home `kotlin.time` is still annotated
    // @ExperimentalTime. Opting in once here keeps the annotation off every call site. Revisit
    // when the Kotlin version that stabilises them lands — the opt-in becomes a no-op then.
    sourceSets.all {
        languageSettings.optIn("kotlin.time.ExperimentalTime")
    }

    sourceSets {
        val commonMain by getting {
            dependencies {
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.atomicfu)
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.kotlinx.datetime)
                implementation(libs.koin.core)
                implementation(libs.koin.compose)
                implementation(libs.koin.compose.viewmodel)
                implementation(libs.okio)
                implementation(libs.ktor.client.core)
                implementation(libs.sqldelight.runtime)
                implementation(libs.sqldelight.coroutines)
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.material3)
                implementation(compose.materialIconsExtended)
                implementation(compose.ui)
                implementation(compose.components.resources)
                implementation(libs.navigation.compose)
                implementation(libs.androidx.lifecycle.runtime.compose)
            }
        }

        val commonTest by getting {
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.kotlinx.coroutines.test)
            }
        }

        // Android JVM unit tests. Robolectric gives the Android actuals a real Context,
        // SharedPreferences and AudioManager, which is what kept four common test classes
        // running on the desktop target only — see the Robolectric* subclasses in
        // src/androidUnitTest.
        val androidUnitTest by getting {
            dependencies {
                implementation(libs.robolectric)
                implementation(libs.kotlin.test.junit)
            }
        }

        // Compose UI tests on the JVM, where they need no device. compose-ui-test-junit4 has
        // been in the version catalog since the TestTags landed and was wired only for
        // instrumented tests, so the accessibility semantics it exists to protect had no
        // regression guard that CI could run.
        val desktopTest by getting {
            dependencies {
                implementation(compose.desktop.currentOs)
                @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
                implementation(compose.uiTest)
            }
        }

        val androidInstrumentedTest by getting {
            dependencies {
                implementation(libs.compose.ui.test.junit4)
                implementation(libs.compose.ui.test.manifest)
                implementation(libs.androidx.test.ext.junit)
                implementation(libs.androidx.test.runner)
                // Force espresso-core 3.6.1+ — 3.5.x crashes on Android 16 (API 36)
                // because InputManager.getInstance() was removed from the public API.
                implementation(libs.espresso.core)
            }
        }

        val androidMain by getting {
            dependencies {
                implementation(libs.ktor.client.okhttp)
                implementation(libs.kotlinx.coroutines.android)
                implementation(libs.koin.android)
                implementation(libs.sqldelight.android)
                implementation(libs.zxing.core)
                implementation(libs.camerax.core)
                implementation(libs.camerax.camera2)
                implementation(libs.camerax.lifecycle)
                implementation(libs.camerax.view)
                implementation(libs.androidx.core)
                implementation(libs.androidx.biometric)
                // The TV home-screen channel (doc/plan_tv.md, A6); same version as the reference.
                implementation(libs.androidx.tvprovider)
                implementation(libs.osmdroid)
                implementation(libs.androidx.media3.exoplayer)
                implementation(libs.androidx.media3.ui)
            }
        }

        val iosMain by getting {
            dependencies {
                implementation(libs.ktor.client.darwin)
                implementation(libs.sqldelight.native)
            }
        }

        val macosMain by getting {
            dependencies {
                implementation(libs.ktor.client.darwin)
                implementation(libs.sqldelight.native)
            }
        }

        val desktopMain by getting {
            dependencies {
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.ktor.client.cio)
                implementation(libs.sqldelight.jvm)
                implementation(libs.zxing.core)
            }
        }

        val jsMain by getting {
            dependencies {
                implementation(libs.ktor.client.js)
            }
        }
    }
}

android {
    namespace = "net.jami.shared"
    compileSdk = libs.versions.androidCompileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.androidMinSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // JVM unit tests run against android.jar stubs: return defaults instead of throwing, so
    // common tests can construct Android service actuals (e.g. HardwareService's placeholder Context).
    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric needs the merged resources and manifest to build its Context.
        unitTests.isIncludeAndroidResources = true
    }

    // Include SWIG-generated Java sources and native libraries
    sourceSets {
        getByName("main") {
            java.srcDirs("src/androidMain/java")
            jniLibs.srcDirs("src/androidMain/jniLibs")
        }
    }

    lint {
        checkDependencies = false
        checkReleaseBuilds = false
        abortOnError = false
        ignoreWarnings = true
        quiet = true
    }
}

// Android JVM unit tests run the common tests against the Android actuals, but without an Android
// runtime: the classes below need a real Context, whether for a platform service (Koin-backed
// SharedPreferences via LocalPrefs, AudioManager, ConnectivityManager, MediaProjection) or just to
// let Compose Multiplatform read a string resource, which on Android goes through the module's
// assets. They are not untested on Android — each is re-run under Robolectric, which supplies the
// Context, by a subclass in src/androidUnitTest (net.jami.robolectric.*). They also run on the
// desktop target (`:shared:desktopTest`), where services are plain implementations and resources
// come off the classpath. Keep the exclusions: they apply to the base classes, not the subclasses,
// and dropping one puts the class back to failing here rather than to being covered twice.
tasks.withType<Test>().matching { it.name.endsWith("UnitTest") }.configureEach {
    filter {
        excludeTestsMatching("net.jami.services.HardwareServiceTest")
        excludeTestsMatching("net.jami.viewmodel.AppSettingsViewModelTest")
        excludeTestsMatching("net.jami.viewmodel.AppViewModelTest")
        excludeTestsMatching("net.jami.viewmodel.CallViewModelTest")
        excludeTestsMatching("net.jami.viewmodel.ContactDetailsViewModelTest")
        excludeTestsMatching("net.jami.viewmodel.GroupMemberBanTest")
        excludeTestsMatching("net.jami.viewmodel.ImportAccountViewModelTest")
    }
}

sqldelight {
    databases {
        create("JamiDatabase") {
            packageName.set("net.jami.database")
            schemaOutputDirectory.set(file("src/commonMain/sqldelight/databases"))
            verifyMigrations.set(true)
        }
    }
}


/*
 * The collaborative editor's page (Quill + Yjs, from jami-client-android's
 * app/src/collabeditor, copied to src/collabeditor with two marked edits).
 *
 * Its built output under composeResources/files/collab/ is COMMITTED, so a machine without
 * node builds the app. This task is deliberately not wired into the build: run it after
 * changing src/collabeditor, check `npm test` there, and commit the regenerated files.
 *
 *   ./gradlew :shared:buildCollabEditor
 */
tasks.register<Exec>("buildCollabEditor") {
    group = "build"
    description = "Rebuild the collaborative editor bundle into composeResources/files/collab (needs node + npm)."
    val editorDir = layout.projectDirectory.dir("src/collabeditor").asFile
    val outDir = layout.projectDirectory.dir("src/commonMain/composeResources/files").asFile
    workingDir = editorDir
    commandLine("sh", "-c", "npm ci --no-audit --no-fund && node esbuild.mjs --outdir \"${outDir.absolutePath}\"")
}
