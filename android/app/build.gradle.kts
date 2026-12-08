import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// Public values only (authority PUBLIC key and API address); written by `python -m app.keys`.
val authority = Properties().apply {
    rootProject.file("authority.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "com.rescuegrid.ai"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.rescuegrid.ai"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.3.1"
        buildConfigField("String", "AUTHORITY_PUBLIC_KEY", "\"${authority.getProperty("AUTHORITY_PUBLIC_KEY", "")}\"")
        // -PapiBaseUrl=... wins over the file, so a shared build does not carry one computer's address.
        val apiBaseUrl = providers.gradleProperty("apiBaseUrl")
            .getOrElse(authority.getProperty("API_BASE_URL", "http://127.0.0.1:8010/"))
        buildConfigField("String", "API_BASE_URL", "\"$apiBaseUrl\"")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    lint {
        // Translations are only provided for citizen-facing strings.
        disable += "MissingTranslation"
    }
    // The language is chosen inside the app, so every translation must ship in every install.
    bundle { language { enableSplit = false } }
}

dependencies {
    implementation(project(":mesh"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons)
    implementation(libs.coroutines.android)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.work.runtime.ktx)
    implementation(libs.okhttp)
    implementation(libs.maplibre.android)
    testImplementation(libs.junit)
}

// The live test talks to a real server only when its address is passed in.
tasks.withType<Test>().configureEach {
    listOf("RG_LIVE_URL", "RG_RESCUER_CODE", "RG_OFFICER_CODE", "RG_AUTHORITY_PUBLIC").forEach { name ->
        inputs.property(name, System.getenv(name) ?: "")
    }
}
