plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xskip-metadata-version-check")
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

android {
    namespace = "com.neuromaniac.phantomfetch"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.neuromaniacai.phantomfetch"
        minSdk = 26
        targetSdk = 36
        versionCode = 33
        versionName = "4.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("KEYSTORE_PATH")
            if (!ksPath.isNullOrBlank()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("KEYSTORE_PASS")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASS")
            }
        }
    }

    flavorDimensions += "engine"
    productFlavors {
        create("lite") {
            dimension = "engine"
            buildConfigField("boolean", "HAS_YTDLP", "false")
            buildConfigField("boolean", "HAS_ARIA2", "false")
        }
        create("full") {
            dimension = "engine"
            buildConfigField("boolean", "HAS_YTDLP", "true")
            buildConfigField("boolean", "HAS_ARIA2", "false")
            ndk {
                abiFilters += listOf("arm64-v8a")
            }
        }
        create("aria2") {
            dimension = "engine"
            buildConfigField("boolean", "HAS_YTDLP", "false")
            buildConfigField("boolean", "HAS_ARIA2", "true")
            ndk {
                abiFilters += listOf("arm64-v8a")
            }
        }
        create("max") {
            dimension = "engine"
            buildConfigField("boolean", "HAS_YTDLP", "true")
            buildConfigField("boolean", "HAS_ARIA2", "true")
            ndk {
                abiFilters += listOf("arm64-v8a")
            }
        }
    }

    sourceSets {
        getByName("lite") {
            kotlin.directories.add("src/aria2Stub/java")
            kotlin.directories.add("src/ytdlpStub/java")
        }
        getByName("aria2") {
            kotlin.directories.add("src/aria2Shared/java")
            kotlin.directories.add("src/ytdlpStub/java")
        }
        getByName("full") {
            kotlin.directories.add("src/aria2Stub/java")
            kotlin.directories.add("src/ytdlpShared/java")
        }
        getByName("max") {
            kotlin.directories.add("src/aria2Shared/java")
            kotlin.directories.add("src/ytdlpShared/java")
        }
    }

    providers.gradleProperty("aria2JniLibs").orNull?.let { dirPath ->
        val libs = file(dirPath)
        check(libs.resolve("arm64-v8a/libphantom_aria2.so").isFile) {
            "Missing built aria2-next JNI library: $libs/arm64-v8a/libphantom_aria2.so"
        }
        sourceSets.getByName("aria2").jniLibs.srcDir(libs)
        sourceSets.getByName("max").jniLibs.srcDir(libs)
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            val ksPath = System.getenv("KEYSTORE_PATH")
            if (!ksPath.isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.haze)
    implementation(libs.media3.muxer)
    implementation(libs.media3.common)
    "fullImplementation"(libs.youtubedl.library)
    "fullImplementation"(libs.youtubedl.ffmpeg)
    "maxImplementation"(libs.youtubedl.library)
    "maxImplementation"(libs.youtubedl.ffmpeg)
    compileOnly(libs.libxposed.api)
    implementation(libs.libxposed.service)
    testImplementation(libs.junit)
    testImplementation(libs.json)
}
