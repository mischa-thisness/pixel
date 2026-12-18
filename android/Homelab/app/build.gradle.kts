import java.io.File
import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
}

val keystorePropsFile = File(System.getProperty("user.home"), ".config/sovereigndeck/keystore.properties")
val keystoreProps = Properties().apply {
  if (keystorePropsFile.exists()) {
    keystorePropsFile.inputStream().use { load(it) }
  }
}

android {
  namespace = "us.thisness.sovereigndeck"
  compileSdk = 36

  defaultConfig {
    applicationId = "us.thisness.sovereigndeck"
    minSdk = 33
    targetSdk = 36
    versionCode = 17
    versionName = "3.8.0"
  }

  signingConfigs {
    create("sovereign") {
      if (keystorePropsFile.exists()) {
        storeFile = File(keystoreProps.getProperty("storeFile"))
        storePassword = keystoreProps.getProperty("storePassword")
        keyAlias = keystoreProps.getProperty("keyAlias")
        keyPassword = keystoreProps.getProperty("keyPassword")
      }
    }
  }

  buildTypes {
    debug {
      if (keystorePropsFile.exists()) {
        signingConfig = signingConfigs.getByName("sovereign")
      }
    }
    release {
      isMinifyEnabled = false
      if (keystorePropsFile.exists()) {
        signingConfig = signingConfigs.getByName("sovereign")
      }
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }

  buildFeatures {
    compose = true
    aidl = true
    buildConfig = true
    shaders = false
  }

  packaging {
    jniLibs {
      // Extract embedded native libagy.so to nativeLibraryDir with SELinux exec label (Android 10-17 W^X)
      useLegacyPackaging = true
    }
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
}

kotlin {
  jvmToolchain(21)
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.activity.compose)
  implementation(libs.kotlinx.coroutines.android)

  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material.icons)
  debugImplementation(libs.androidx.compose.ui.tooling)

  // Native Material You AppWidgets (Jetpack Glance) + Background Refresh
  implementation(libs.androidx.glance.appwidget)
  implementation(libs.androidx.glance.material3)
  implementation(libs.androidx.work.runtime.ktx)

  // Shizuku UID 2000 Privileged Shell & System Control (Zero-Root)
  implementation(libs.shizuku.api)
  implementation(libs.shizuku.provider)
}
