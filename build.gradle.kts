// AGP 9 has built-in Kotlin. Pin its compiler to the version of the Compose compiler plugin below.
buildscript {
    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.2.20") }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20" apply false
}
