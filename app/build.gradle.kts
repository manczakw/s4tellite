plugins {
    id("com.android.application") version "8.11.1"
    id("org.jetbrains.kotlin.android") version "2.2.0"
}

val notices = layout.buildDirectory.dir("generated/licenseAssets")
val licenseAssets by tasks.registering(Sync::class) {
    from(rootProject.file("LICENSE"), rootProject.file("NOTICE"), rootProject.file("licenses"))
    into(notices)
}
tasks.named("preBuild") { dependsOn(licenseAssets) }

android {
    namespace = "dev.s4tellite.reader"
    compileSdk = 36
    sourceSets["main"].assets.srcDir(notices)
    buildTypes.configureEach { vcsInfo.include = false }
    buildFeatures.buildConfig = true
    defaultConfig {
        applicationId = "dev.s4tellite"
        resValue("string", "app_name", "s4tellite")
        minSdk = 31
        targetSdk = 36
        buildConfigField("boolean", "COCKPIT_SURFACE", "true")
        versionCode = 25
        versionName = "0.23.2"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

dependencies {
    implementation("androidx.car.app:app:1.8.0")
    implementation("androidx.car.app:app-projected:1.8.0")
    implementation("androidx.activity:activity:1.2.0")
}
