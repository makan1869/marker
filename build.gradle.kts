plugins {
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.kotlinCompose) apply false
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.ktlint) apply false
}

// ktlint for every project: Kotlin sources and the Gradle .kts scripts. Rules are configured in .editorconfig;
// `./gradlew check` runs it, `./gradlew ktlintFormat` fixes what can be fixed automatically.
val ktlintVersion = libs.versions.ktlint.get()
val ktlintLogbackVersion = libs.versions.ktlintLogback.get()
allprojects {
    apply(plugin = "org.jlleitschuh.gradle.ktlint")
    configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
        version.set(ktlintVersion)
    }
    // ktlint 1.8.0 brings logback 1.3.16, which has known vulnerabilities (scripts/osv_scan.py reports them).
    configurations.matching { it.name == "ktlint" }.configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "ch.qos.logback") useVersion(ktlintLogbackVersion)
        }
    }
}
