plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 署名の鍵は、リポジトリには置かない。GitHub Actions の Secrets から、ビルドのときだけ渡す。
// 鍵が無いとき(手元で試すとき)は、デバッグ用の鍵で署名する(その APK は、公開した版の上からは入れられない)。
val keystorePath: String? = System.getenv("KEYSTORE_FILE")
val keystorePassword: String? = System.getenv("KEYSTORE_PASSWORD")
val hasKeystore = !keystorePath.isNullOrEmpty() && !keystorePassword.isNullOrEmpty() && file(keystorePath!!).exists()

android {
    namespace = "io.github.tatata17.m2tsremote"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.tatata17.m2tsremote"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "1.2.0"
    }

    signingConfigs {
        if (hasKeystore) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = System.getenv("KEY_ALIAS") ?: "key0"
                keyPassword = System.getenv("KEY_PASSWORD") ?: keystorePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (hasKeystore) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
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
    // QR コードを読み取る(ZXing の、読み取りの計算の部分だけ。カメラの扱いは、アプリの中に書いてある)
    implementation("com.google.zxing:core:3.5.3")
    // ページを、指の動きに合わせて左右にずらす
    implementation("androidx.viewpager:viewpager:1.0.0")
}
