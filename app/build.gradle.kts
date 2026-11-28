plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.forai.folio"
    compileSdk {
        version = release(37)
    }

    // CI sets GITHUB_RUN_NUMBER so every build has a higher versionCode and updates install over older ones.
    val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
    val patch = (findProperty("folio.patch") as String?) ?: "1"
    val minify = (findProperty("folio.minify") as String?) == "true"

    defaultConfig {
        applicationId = "com.forai.folio"
        minSdk = 28
        targetSdk = 37
        versionCode = runNumber
        versionName = "1." + patch + "." + runNumber
    }

    // Persistent signing key in the repo so debug and release builds, on any machine, install over each other.
    signingConfigs {
        create("folio") {
            storeFile = file("folio.keystore")
            storePassword = "EvQ5FC3BuYcDY06yjFO2"
            keyAlias = "folio"
            keyPassword = "EvQ5FC3BuYcDY06yjFO2"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("folio")
        }
        release {
            signingConfig = signingConfigs.getByName("folio")
            optimization {
                enable = minify
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.pdfbox.android)
}
