// AGP 9 has built-in Kotlin (no kotlin-android plugin needed).
//
// Kotlin version choice: the whole current AndroidX/Compose stack is compiled
// with Kotlin 2.4 (metadata 2.4.0), while Hilt 2.61's annotation processor
// only reads metadata up to 2.4.0. So we pin KGP 2.4.21 (emits 2.4.0) via
// the buildscript classpath — the latest KGP (2.5.0) emits 2.5.0 and breaks
// Hilt. Bump this once Hilt supports metadata 2.5.x.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.21" apply false
    id("com.google.devtools.ksp") version "2.3.16" apply false
    id("com.google.dagger.hilt.android") version "2.61" apply false
    id("org.jlleitschuh.gradle.ktlint") version "15.0.1" apply false
    id("androidx.room") version "2.8.5" apply false
}
