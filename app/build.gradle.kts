plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
    id("org.jlleitschuh.gradle.ktlint")
    id("androidx.room")
}

// Room auto-migrations: export + validate schemas against the entities.
room {
    schemaDirectory("$projectDir/schemas")
}

ktlint {
    android.set(true)
    version.set("1.8.0")
}

android {
    namespace = "com.wbratley.llmchat"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.wbratley.llmchat"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("BUILD_NUMBER")?.toIntOrNull()) ?: 2
        versionName = "1.${System.getenv("BUILD_NUMBER") ?: "2"}"
        buildConfigField(
            "String",
            "DEFAULT_SERVER_URL",
            "\"http://192.168.8.184:8080\""
        )
        buildConfigField(
            "String",
            "DEFAULT_MODEL",
            "\"unsloth/Qwen3.8-27B-GGUF:UD-IQ3_XXS\""
        )
        buildConfigField(
            "String",
            "DEFAULT_SEARCH_URL",
            "\"http://192.168.8.184:8888\""
        )
        buildConfigField(
            "String",
            "DEFAULT_NEWS_URL",
            "\"http://192.168.8.184:8899\""
        )
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    sourceSets {
        // Exported Room schemas as androidTest assets, for MigrationTestHelper.
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    val composeBom = "androidx.compose:compose-bom:2026.12.00"
    val lifecycleVersion = "2.11.1"
    val roomVersion = "2.8.5"
    val hiltVersion = "2.61"
    val coroutinesVersion = "1.11.0"
    val okhttpVersion = "5.4.0"

    implementation("androidx.core:core-ktx:1.20.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation(platform(composeBom))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:$lifecycleVersion")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:$lifecycleVersion")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:$lifecycleVersion")

    implementation("com.google.dagger:hilt-android:$hiltVersion")
    implementation("androidx.hilt:hilt-navigation-compose:1.4.0")
    ksp("com.google.dagger:hilt-compiler:$hiltVersion")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:$coroutinesVersion")
    implementation("com.squareup.okhttp3:okhttp:$okhttpVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("androidx.security:security-crypto:1.1.0")

    // Markdown rendering of message text (GFM: bold, lists, code, links).
    // Links are clickable: the renderer opens them through the platform
    // UriHandler, which fires a browser ACTION_VIEW on Android.
    implementation("com.mikepenz:multiplatform-markdown-renderer:0.47.0")

    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // Unit tests (JVM)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:$coroutinesVersion")
    testImplementation("com.squareup.okhttp3:mockwebserver3:$okhttpVersion")
    testImplementation("app.cash.turbine:turbine:1.2.1")
    testImplementation("io.mockk:mockk:1.14.13")

    // Instrumented tests
    androidTestImplementation(platform(composeBom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("io.mockk:mockk-android:1.14.13")
    androidTestImplementation("androidx.room:room-testing:$roomVersion")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:$coroutinesVersion")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
