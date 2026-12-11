import org.apache.tools.ant.filters.ReplaceTokens
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType

// macOS host app — a thin shell like ios-app: main() calls runJamiMacApp() in :shared.
// Plan and background: doc/plan_macos.md (M3).
//
//   ./gradlew :macos-app:bundleDebugApp   → macos-app/build/Jami.app (ad-hoc signed, sandboxed)
//   open macos-app/build/Jami.app
//   ./gradlew :macos-app:packageAppStore -Pmacos.buildNumber=N … → build/Jami.pkg for the Mac App
//     Store / TestFlight; normally run by `fastlane mac beta` (ios-app/fastlane, RELEASING.md)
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

// Release identity, overridable from the command line (fastlane passes the build number).
val bundleId = providers.gradleProperty("macos.bundleId").getOrElse("net.jami.kmp.macos")
val appVersion = providers.gradleProperty("macos.version").getOrElse("1.0")
val buildNumber = providers.gradleProperty("macos.buildNumber").getOrElse("1")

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
        from("Info.plist") {
            into("Contents")
            filter<ReplaceTokens>(
                "tokens" to mapOf("BUNDLE_ID" to bundleId, "VERSION" to appVersion, "BUILD_NUMBER" to buildNumber)
            )
        }
        inputs.properties(mapOf("bundleId" to bundleId, "version" to appVersion, "buildNumber" to buildNumber))
        // Made from the iOS icon by scripts/make_macos_icon.swift (committed).
        from("icon/AppIcon.icns") { into("Contents/Resources") }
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

// ---- Mac App Store package ------------------------------------------------------------------

// The Release Jami.app signed for the Mac App Store and wrapped in a signed installer package,
// ready for TestFlight. Signing details are package-appstore.sh's; the identities and the
// profile come from properties so nothing account-specific is hard-coded here:
//   -Pmacos.signIdentity      "Apple Distribution: …"            (default: that prefix, any team)
//   -Pmacos.installerIdentity "3rd Party Mac Developer Installer: …" (default: that prefix; the name
//                             Xcode gives a "Mac Installer Distribution" certificate in the keychain)
//   -Pmacos.profile           path to the Mac App Store .provisionprofile (required by TestFlight)
//   -Pmacos.teamId            K4K982LMZ9
tasks.register<Exec>("packageAppStore") {
    group = "macos"
    description = "Signs the Release Jami.app for the Mac App Store and builds build/Jami.pkg"
    dependsOn("assembleReleaseApp")
    val app = layout.buildDirectory.dir("Jami.app").get().asFile
    val pkg = layout.buildDirectory.file("Jami.pkg").get().asFile
    commandLine(
        "bash", file("package-appstore.sh").absolutePath,
        app.absolutePath, pkg.absolutePath, file("Jami.entitlements").absolutePath,
        bundleId,
        providers.gradleProperty("macos.teamId").getOrElse("K4K982LMZ9"),
        providers.gradleProperty("macos.signIdentity").getOrElse("Apple Distribution"),
        providers.gradleProperty("macos.installerIdentity").getOrElse("3rd Party Mac Developer Installer"),
        providers.gradleProperty("macos.profile").getOrElse(""),
    )
}
