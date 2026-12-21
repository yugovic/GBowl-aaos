plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "jp.yogilab.marug"
    compileSdk = 34

    defaultConfig {
        applicationId = "jp.yogilab.marug"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"
    }
    buildTypes {
        // Stand-alone debug install. Never replace the existing G FLOW package or its history.
        create("sonnetDemo") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".sonnetdemo"
            versionNameSuffix = "-sim"
            matchingFallbacks += "debug"
        }
        release {
            isMinifyEnabled = false
        }
    }
    testOptions.unitTests.isIncludeAndroidResources = true
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.google.code.gson:gson:2.13.2")
    "testSonnetDemoImplementation"("org.robolectric:robolectric:4.14.1")
    testImplementation("junit:junit:4.13.2")
}
