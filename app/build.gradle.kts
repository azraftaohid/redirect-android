plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.spotless)
}

android {
  namespace = "me.azraftaohid.redirect"
  compileSdk { version = release(37) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "me.azraftaohid.redirect"
    minSdk = 28
    targetSdk = 36
    versionCode = 1
    versionName = "0.1.0-beta.1"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  val keystorePath = providers.environmentVariable("KEYSTORE_PATH").orNull?.takeIf { it.isNotBlank() }
  val releaseSigning = keystorePath?.let { path ->
    signingConfigs.create("release") {
      storeFile = file(path)
      storePassword = providers.environmentVariable("STORE_PASSWORD").orNull
      keyAlias = providers.environmentVariable("KEY_ALIAS").orNull
      keyPassword = providers.environmentVariable("KEY_PASSWORD").orNull
    }
  }

  buildTypes {
    debug {
      applicationIdSuffix = ".debug"
    }

    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      if (releaseSigning != null) signingConfig = releaseSigning
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  lint {
    abortOnError = true
    checkReleaseBuilds = true
    checkDependencies = false
    warningsAsErrors = false
    error +=
      setOf(
        "UnknownIssueId",
        "HardcodedDebugMode",
        "ExportedContentProvider",
        "ExportedReceiver",
        "ExportedService",
        "SetJavaScriptEnabled",
        "TrustAllX509TrustManager",
        "BadHostnameVerifier",
        "UnsafeImplicitIntentLaunch",
        "DataExtractionRules",
        "UnusedResources",
        "ObsoleteSdkInt",
      )
    disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

spotless {
  kotlin {
    target("src/**/*.kt")
    ktlint("1.8.0").customRuleSets(listOf("io.nlopez.compose.rules:ktlint:0.6.10"))
  }
  kotlinGradle {
    target("*.gradle.kts")
    ktlint("1.8.0")
  }
}

dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.okhttp)
  implementation(libs.zxing.core)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
}
