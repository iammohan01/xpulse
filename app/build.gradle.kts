import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Signing credentials live outside the build file so the keystore password is
// never part of the source. keystore.properties is gitignored; without it the
// release build simply has no signing config and Gradle says so.
val signing = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "com.xpulse.ride"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.xpulse.ride"
        minSdk = 31
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        create("release") {
            if (signing.containsKey("storeFile")) {
                storeFile = rootProject.file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
            // minSdk is 31, so the v1 JAR signature buys nothing. v3 carries
            // the key-rotation record modern Android looks for.
            enableV1Signing = false
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Fall back to the debug key so a release build is always
            // installable; keystore.properties still wins when present.
            signingConfig = if (signing.containsKey("storeFile")) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    /**
     * Two personalities of the same app:
     *
     *  rider — the clean build. No camera, no dev screen, no maneuver
     *          simulation, no in-app photo report. Only the permissions the
     *          mirroring features actually use. What you'd hand to a friend.
     *
     *  dev   — everything above plus the developer view: token sweep,
     *          in-app camera render reports, TCU scan, frame archives.
     *          cameraPermission=true adds CAMERA to the manifest and the
     *          CameraX deps; devView=true compiles the dev UI in.
     */
    flavorDimensions += "tools"
    productFlavors {
        create("rider") {
            dimension = "tools"
            buildConfigField("boolean", "DEV_TOOLS", "false")
            buildConfigField("boolean", "CAMERA_TOOLS", "false")
            buildConfigField("boolean", "TRIP_TOOLS", "false")
        }
        create("dev") {
            dimension = "tools"
            buildConfigField("boolean", "DEV_TOOLS", "true")
            buildConfigField("boolean", "CAMERA_TOOLS", "true")
            buildConfigField("boolean", "TRIP_TOOLS", "true")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")

    // In-app camera for the cluster render report (dev flavor only — the
    // rider build carries no camera code and no CAMERA permission).
    "devImplementation"("androidx.camera:camera-core:1.4.1")
    "devImplementation"("androidx.camera:camera-camera2:1.4.1")
    "devImplementation"("androidx.camera:camera-lifecycle:1.4.1")
    "devImplementation"("androidx.camera:camera-view:1.4.1")

    testImplementation("junit:junit:4.13.2")
}
