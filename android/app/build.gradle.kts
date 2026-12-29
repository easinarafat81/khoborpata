plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Google web client ID ও Firebase API key google-services.json থেকে পড়া হয়
// (public client পরিচয়, secret নয়) — manual build-ও একইভাবে নেয়।
val googleServices = groovy.json.JsonSlurper().parse(file("google-services.json")) as Map<*, *>
val firstClient = (googleServices["client"] as List<*>)[0] as Map<*, *>
val googleWebClientId = (firstClient["oauth_client"] as List<*>)
    .map { it as Map<*, *> }
    .first { it["client_type"] == 3 }["client_id"] as String
val firebaseApiKey = ((firstClient["api_key"] as List<*>)[0] as Map<*, *>)["current_key"] as String

android {
    namespace = "com.khoborpata.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.khoborpata.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "1.2.0"
        buildConfigField("String", "API_BASE_URL", "\"https://khoborpata-api.nsdnirob-93.workers.dev\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleWebClientId\"")
        buildConfigField("String", "FIREBASE_API_KEY", "\"$firebaseApiKey\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}
dependencies {
    // Google login (manual build-এ একই version tools/fetch-deps.py আনে)
    implementation("com.google.android.gms:play-services-auth:21.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
