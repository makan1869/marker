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

        if (System.getProperty("os.name").startsWith("Mac")) {
            jvmArgs += "-Xdock:name=Marker" // dock/menu title for `./gradlew run`
        }

        nativeDistributions {
            targetFormats(TargetFormat.Dmg)
            packageName = "Marker"
            packageVersion = "1.0.0"
            description = "A simple markdown viewer"
            vendor = "Marker"

            macOS {
                bundleID = "io.github.marker.app"
                dockName = "Marker"
                infoPlist {
                    extraKeysRawXml = """
                        <key>CFBundleDocumentTypes</key>
                        <array>
                            <dict>
                                <key>CFBundleTypeName</key>
                                <string>Markdown Document</string>
                                <key>CFBundleTypeRole</key>
                                <string>Viewer</string>
                                <key>LSHandlerRank</key>
                                <string>Default</string>
                                <key>CFBundleTypeExtensions</key>
                                <array>
                                    <string>md</string>
                                    <string>markdown</string>
                                </array>
                                <key>LSItemContentTypes</key>
                                <array>
                                    <string>net.daringfireball.markdown</string>
                                </array>
                            </dict>
                        </array>
                    """.trimIndent()
                }
            }
        }
    }
}
