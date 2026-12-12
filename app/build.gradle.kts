plugins {
    id("com.android.application") version "9.0.1"
}

android {
    namespace = "com.livesafar.passenger"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.livesafar.passenger"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        val mapsKey = providers.gradleProperty("MAPS_API_KEY")
            .orElse(providers.environmentVariable("MAPS_API_KEY"))
            .orElse("").get().trim()
        manifestPlaceholders["MAPS_API_KEY"] = mapsKey
        buildConfigField("boolean", "GOOGLE_MAPS_CONFIGURED", mapsKey.isNotEmpty().toString())
    }

    buildFeatures {
        buildConfig = true
    }

    listOf("FIREBASE_DATABASE_URL", "FIREBASE_WEB_API_KEY")
        .forEach { name ->
            val value = providers.gradleProperty(name).orElse(providers.environmentVariable(name)).orElse("").get()
            defaultConfig.buildConfigField("String", name, "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\"")
        }

    buildTypes {
        debug {
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
        }
    }
}

dependencies {
    implementation("com.google.android.material:material:1.13.0")
    implementation("com.google.android.gms:play-services-maps:20.1.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.fragment:fragment:1.5.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.google.code.gson:gson:2.11.0")
    testImplementation("junit:junit:4.13.2")
}
