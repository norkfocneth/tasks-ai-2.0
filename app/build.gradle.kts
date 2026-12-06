plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
android {
    namespace = "dev.taskai"
    compileSdk = 36
    ndkVersion = "27.1.12297006"
    defaultConfig {
        applicationId = "dev.taskai"
        minSdk = 28
        targetSdk = 36
        versionCode = 24
        versionName = "0.10.11"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_shared"
                arguments += "-DCMAKE_BUILD_TYPE=Release"
                arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
            }
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    signingConfigs {
        val keystorePath = System.getenv("TASKAI_KEYSTORE")?.takeIf { it.isNotBlank() }
        if (keystorePath != null) {
            create("distribution") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("TASKAI_STORE_PASSWORD")
                keyAlias = System.getenv("TASKAI_KEY_ALIAS")
                keyPassword = System.getenv("TASKAI_KEY_PASSWORD")
            }
        } else {
            val debugKeystore = file("${System.getProperty("user.home")}/.android/debug.keystore")
            if (debugKeystore.isFile) {
                create("debugFallback") {
                    storeFile = debugKeystore
                    storePassword = "android"
                    keyAlias = "androiddebugkey"
                    keyPassword = "android"
                }
            }
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("distribution")
                ?: signingConfigs.findByName("debugFallback")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

    buildFeatures { compose = true }
    androidResources { noCompress += listOf("onnx", "bin", "tsv") }
    packaging {
        jniLibs {
            excludes += listOf("lib/x86/**", "lib/x86_64/**", "lib/armeabi-v7a/**")
        }
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(files("libs/whisper-android-1.0.0.aar"))
    implementation(files("libs/sherpa-onnx-static-link-onnxruntime-1.13.8.aar"))
    implementation(project(":domain"))
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    ksp("androidx.room:room-compiler:2.8.4")
    implementation("androidx.datastore:datastore-preferences:1.1.2")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
ksp { arg("room.schemaLocation", file("schemas").absolutePath) }

val buildWebUi by tasks.registering(Exec::class) {
    val auroraDir = file("../aurora")
    workingDir = auroraDir
    commandLine("node", "build.mjs")
    onlyIf { file("../aurora/node_modules").isDirectory }
    inputs.dir("../aurora/src")
    inputs.file("../aurora/build.mjs")
    outputs.dir("src/main/assets/ui")
}

tasks.named("preBuild") {
    dependsOn(buildWebUi)
    doFirst {
        val indexFile = file("src/main/assets/ui/index.html")
        if (!indexFile.isFile) {
            throw GradleException("Missing WebView UI bundle at ${indexFile.absolutePath}. Run `node build.mjs` in aurora/.")
        }
    }
}
