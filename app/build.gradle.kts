
plugins {
    id("dev.trickuild")
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}


val appVersionName = providers.environmentVariable("VERSION_NAME").orElse("1.1.1-IntDev").get()
// Increase this for each distributed APK, regardless of its release channel.
val appVersionCode = 5

// Accept Android Studio's signed-build wizard or the existing environment setup.
// Debug builds and analysis do not need credentials; release packaging must never
// silently fall back to a debug key.
val signingPropertyNames = mapOf(
    "STORE_FILE" to "android.injected.signing.store.file",
    "STORE_PASSWORD" to "android.injected.signing.store.password",
    "KEY_ALIAS" to "android.injected.signing.key.alias",
    "KEY_PASSWORD" to "android.injected.signing.key.password"
)
val useInjectedSigning = providers.gradleProperty(signingPropertyNames.getValue("STORE_FILE"))
    .orNull?.isNotBlank() == true
val releaseSigning = signingPropertyNames.mapValues { (environmentName, propertyName) ->
    (if (useInjectedSigning) providers.gradleProperty(propertyName).orNull else System.getenv(environmentName))
        ?.takeIf(String::isNotBlank)
}
val keystorePath = releaseSigning["STORE_FILE"]
val validateReleaseSigning = tasks.register("validateReleaseSigning") {
    doLast {
        val missing = releaseSigning.filterValues { it == null }.keys
        check(missing.isEmpty()) {
            "Release signing is required. Configure signing in Android Studio or set: ${missing.joinToString()}. Debug signing is not allowed for release APKs or bundles."
        }
        check(file(checkNotNull(keystorePath)).isFile) { "The configured release keystore does not exist." }
    }
}
tasks.configureEach {
    if (name in setOf("assembleRelease", "bundleRelease", "packageRelease", "packageReleaseBundle", "signReleaseBundle")) {
        dependsOn(validateReleaseSigning)
    }
}

trickuild {
    codename.set("Lethe")
    buildNumber {
        enabled.set(true)
        hashLength.set(5)
        timestampSource.set("build")
        timeZone.set("Asia/Tokyo")
    }
    roulette {
        enabled.set(true)
        namespace.set("ShutUp")
    }
}

android {
    namespace = "jp.linkserver.shutter"
    compileSdk = 37

    defaultConfig {
        applicationId = "jp.linkserver.shutter"
        minSdk = 28
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = appVersionCode
        versionName = appVersionName
    }

    buildFeatures {
        aidl = true
        buildConfig = true
        compose = true
    }

    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = releaseSigning["STORE_PASSWORD"]
                keyAlias = releaseSigning["KEY_ALIAS"]
                keyPassword = releaseSigning["KEY_PASSWORD"]
            }
        }
    }

    buildTypes {
        release {
            optimization {
                enable = true
            }
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    val useLocalGoldy = providers.gradleProperty("useLocalGoldy").map(String::toBoolean).getOrElse(false)
    val goldyVersion = "12aaeb055c4007f446d1aab62deace75b5bbc39c"
    implementation(
        if (useLocalGoldy) "jp.linkserver.goldy:elief:0.1.0-SNAPSHOT"
        else "com.github.Link2011-Act2.Goldy:elief:$goldyVersion"
    )
    val pyriteVersion = providers.gradleProperty("pyriteVersion").orNull
    val pyriteLocal = providers.gradleProperty("pyriteLocal").map(String::toBoolean).getOrElse(pyriteVersion == null)
    if (pyriteLocal) {
        check(rootProject.file("../pyrite/build/repository/jp/linkserver/pyrite/0.1.0-SNAPSHOT/maven-metadata.xml").isFile) {
            "Run :pyrite:publishReleasePublicationToPyriteLocalRepository in ../pyrite first."
        }
        implementation("jp.linkserver:pyrite:0.1.0-SNAPSHOT")
    } else {
        require(pyriteVersion != null && pyriteVersion.matches(Regex("[0-9a-f]{40}"))) {
            "Set -PpyriteVersion=<published Pyrite commit>."
        }
        implementation("com.github.Link2011-Act2:Pyrite:$pyriteVersion")
    }
    implementation("androidx.compose.ui:ui:1.12.0")
    implementation("androidx.compose.foundation:foundation:1.12.0")
    implementation("androidx.compose.animation:animation:1.12.0")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.graphics:graphics-shapes:1.0.1")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    debugImplementation("androidx.compose.ui:ui-tooling:1.12.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest:1.12.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.12.0")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.work:work-testing:2.12.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
    testImplementation("junit:junit:4.13.2")
}
