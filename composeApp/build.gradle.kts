import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinCompose)
    alias(libs.plugins.composeMultiplatform)
}

// Compose Desktop runtime (Skiko natives) for the OS/architecture we are building on.
val composeDesktopRuntime: String = run {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    val osId = when {
        "mac" in os -> "macos"
        "win" in os -> "windows"
        else -> "linux"
    }
    val archId = if (arch == "aarch64" || arch == "arm64") "arm64" else "x64"
    "org.jetbrains.compose.desktop:desktop-jvm-$osId-$archId:${libs.versions.compose.get()}"
}

kotlin {
    jvmToolchain(21)
    jvm("desktop")

    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.jetbrains.markdown)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
        named("desktopMain") {
            dependencies {
                implementation(composeDesktopRuntime)
            }
        }
    }
}

compose.desktop {
    application {
        mainClass = "io.github.marker.MainKt"

        // Applies to `./gradlew run` and to the packaged app. The appearance property makes the macOS title
        // bar and menus follow the system light/dark setting (it has to be set before AWT starts).
        jvmArgs += listOf(
            "-Dapple.awt.application.appearance=system",
            "-Dapple.awt.application.name=Marker",
        )
        if (System.getProperty("os.name").startsWith("Mac")) {
            jvmArgs += "-Xdock:name=Marker" // dock/menu title for `./gradlew run`
        }

        nativeDistributions {
            targetFormats(TargetFormat.Dmg)
            packageName = "Marker"
            packageVersion = "1.0.0"
            description = "A simple markdown viewer"
            vendor = "Marker"

            // jlink runtime: java.instrument and jdk.unsupported are needed by Compose/Skiko at runtime and
            // are not always pulled in by the dependency analysis.
            modules("java.instrument", "jdk.unsupported")

            macOS {
                bundleID = "io.github.marker.app"
                dockName = "Marker"
                minimumSystemVersion = "12.0"

                // File associations through the Compose DSL (jpackage writes CFBundleDocumentTypes), so
                // "Open With" and double-click work in Finder. Only the DSL is used: no hand-written
                // CFBundleDocumentTypes / UTI declarations that could conflict with it.
                fileAssociation(mimeType = "text/markdown", extension = "md", description = "Markdown document")
                fileAssociation(mimeType = "text/markdown", extension = "markdown", description = "Markdown document")
            }
        }
    }
}
