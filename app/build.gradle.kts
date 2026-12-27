plugins {
    id("com.android.application") version "8.11.1"
    id("org.jetbrains.kotlin.android") version "2.2.0"
}

val bundledAssets = layout.buildDirectory.dir("generated/bundledAssets")
val stageBundledAssets by tasks.registering(Sync::class) {
    val model = rootProject.file("models/s4-b85/s4_b85.glb")
    from(rootProject.file("LICENSE"), rootProject.file("NOTICE"), rootProject.file("licenses"))
    from(model)
    into(bundledAssets)
    doFirst {
        // Sync silently skips a missing source. Garage needs the pinned model in every APK.
        check(model.isFile) {
            "Garage model missing. Run git submodule update --init --recursive from the repository root."
        }
        check(model.inputStream().use { it.readNBytes(4) }.contentEquals("glTF".toByteArray())) {
            "Expected a binary glTF model at $model"
        }
    }
}
tasks.named("preBuild") { dependsOn(stageBundledAssets) }

android {
    namespace = "dev.s4tellite.reader"
    compileSdk = 36
    sourceSets["main"].assets.srcDir(bundledAssets)
    buildTypes.configureEach { vcsInfo.include = false }
    buildFeatures.buildConfig = true
    defaultConfig {
        applicationId = "dev.s4tellite"
        resValue("string", "app_name", "s4tellite")
        minSdk = 31
        targetSdk = 36
        buildConfigField("boolean", "COCKPIT_SURFACE", "true")
        versionCode = 34
        versionName = "0.26.2"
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
