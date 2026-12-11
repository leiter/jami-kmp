import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType

// macOS host app — a thin shell like ios-app: main() calls runJamiMacApp() in :shared.
// Plan and background: doc/plan_macos.md (M3).
//
//   ./gradlew :macos-app:bundleDebugApp   → macos-app/build/Jami.app (ad-hoc signed, sandboxed)
//   open macos-app/build/Jami.app
//
// Needs lib-macos/ populated: python3 scripts/make_macos_links.py

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

val libMacosDir = rootProject.file("shared/src/nativeInterop/cinterop/lib-macos")

// Every archive in lib-macos/ (libjami-core, the wrapper and all contrib libraries), discovered
// rather than listed: the contrib set changes with the daemon revision.
val macosNativeLibs: List<String> = (libMacosDir.listFiles() ?: emptyArray())
    .map { it.name }
    .filter { it.startsWith("lib") && it.endsWith(".a") }
    .sorted()
    .map { "-l" + it.removePrefix("lib").removeSuffix(".a") }

// System libraries and frameworks the daemon needs on macOS — the list the M2 link test proved.
val macosSystemLinkerOpts = listOf(
    "-lc++", "-liconv", "-lresolv", "-lbz2", "-lsqlite3", // sqlite3: SQLDelight's native driver
    "-framework", "Foundation", "-framework", "AppKit", "-framework", "AVFoundation",
    "-framework", "CoreAudio", "-framework", "AudioToolbox", "-framework", "CoreMedia",
    "-framework", "CoreVideo", "-framework", "VideoToolbox", "-framework", "Security",
    "-framework", "SystemConfiguration", "-framework", "IOKit", "-framework", "CoreFoundation",
    "-framework", "OpenGL", "-framework", "CoreImage", "-framework", "Metal",
)

kotlin {
    macosArm64 {
        binaries.executable {
            baseName = "Jami"
            entryPoint = "net.jami.macos.main"
            linkerOpts(listOf("-L${libMacosDir.absolutePath}") + macosNativeLibs + macosSystemLinkerOpts)
        }
    }

    sourceSets {
        val macosArm64Main by getting {
            dependencies {
                implementation(project(":shared"))
            }
        }
    }
}

// ---- Jami.app bundle ------------------------------------------------------------------------

fun registerBundleTask(buildType: NativeBuildType) {
    val typeName = buildType.name.lowercase().replaceFirstChar { it.uppercase() }
    val executable = kotlin.macosArm64().binaries.getExecutable(buildType)
    val appDir = layout.buildDirectory.dir("Jami.app")

    val assemble = tasks.register<Sync>("assemble${typeName}App") {
        group = "macos"
        description = "Assembles Jami.app from the $typeName executable"
        dependsOn(executable.linkTaskProvider)
        into(appDir)
        from(executable.outputFile) {
            into("Contents/MacOS")
            rename { "Jami" }
        }
        from("Info.plist") { into("Contents") }
        // Compose resources of :shared and of the libraries (Koin, compose components), where
        // Compose reads them on macOS: <bundle>/Contents/Resources/compose-resources/composeResources/<package>/…
        from(tasks.named("macosArm64AggregateResources")) {
            into("Contents/Resources/compose-resources")
        }
        // The ringtones, shared with Android's assets (one copy in the repo). The daemon's own
        // default is /usr/local/share/jami/ringtones/default.opus, which no Mac has, so calls rang
        // silently; MacOSRingtones points the accounts here at launch.
        from(rootProject.file("android-app/src/androidMain/assets/ringtones")) {
            into("Contents/Resources/ringtones")
        }
    }

    tasks.register<Exec>("bundle${typeName}App") {
        group = "macos"
        description = "Assembles and ad-hoc signs Jami.app ($typeName) with the sandbox entitlements"
        dependsOn(assemble)
        val app = appDir.get().asFile
        commandLine(
            "codesign", "--force", "--sign", "-",
            "--entitlements", file("Jami.entitlements").absolutePath,
            app.absolutePath,
        )
    }
}

registerBundleTask(NativeBuildType.DEBUG)
registerBundleTask(NativeBuildType.RELEASE)
