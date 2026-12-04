// detekt, Kotlin's static analysis (`just detekt`): the rule sets that find bugs, from detekt.yml, with types. A finding
// fails the build.
import dev.detekt.gradle.Detekt

plugins {
    id("dev.detekt")
}

detekt {
    config.setFrom(rootProject.file("detekt.yml"))
    buildUponDefaultConfig = true
    parallel = true
}

// detektMain and detektTest cover each variant of an Android module; release has no sources of its own, so debug is enough.
tasks.matching { it.name.startsWith("detektRelease") }.configureEach { enabled = false }

// detekt reads the classes KSP generates for the same variant (Room, Hilt) without saying so to Gradle (2.0.0-alpha.7),
// which then refuses to run it: detektDebug runs after kspDebugKotlin, detektDebugUnitTest after kspDebugUnitTestKotlin.
tasks.withType<Detekt>().configureEach {
    val ksp = "ksp${name.removePrefix("detekt")}Kotlin"
    dependsOn(tasks.matching { it.name == ksp })
}
