// AGP 9's built-in Kotlin defaults to its bundled KGP; pin the current stable
// KGP (2.5.0), for AGP 9.5.3 and Gradle 9.9.4
// (kotlinlang.org/docs/gradle-configure-project.html).
buildscript {
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}
