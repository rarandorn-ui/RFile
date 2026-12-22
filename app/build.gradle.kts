plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bosmuda.backupapk"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.bosmuda.backupapk"
        minSdk = 26
        targetSdk = 34
        // Nomor build dari GitHub Actions (GITHUB_RUN_NUMBER), dipakai untuk cek pembaruan.
        // Di luar GitHub tetap 1.
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "1.0"
    }

    // Kunci rilis tetap dari GitHub Secrets (lihat .github/workflows/build.yml).
    // Kalau variabel ini tidak ada (build lokal), build memakai kunci debug bawaan.
    val kunciRilis = System.getenv("RFILE_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }

    signingConfigs {
        if (kunciRilis != null) {
            create("rilis") {
                storeFile = file(kunciRilis)
                storePassword = System.getenv("RFILE_STORE_PASS")
                keyAlias = System.getenv("RFILE_KEY_ALIAS")
                keyPassword = System.getenv("RFILE_KEY_PASS")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (kunciRilis != null) signingConfig = signingConfigs.getByName("rilis")
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    // JSch dan BouncyCastle sama-sama membawa manifest multi-rilis yang bentrok saat digabung ke APK
    packaging {
        resources {
            excludes += setOf(
                "META-INF/versions/**/OSGI-INF/MANIFEST.MF",
                "META-INF/versions/**/module-info.class",
                "META-INF/DEPENDENCIES",
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.2")
    // Untuk memilih folder di kartu SD lewat pemilih folder sistem
    implementation("androidx.documentfile:documentfile:1.0.1")
    // Kirim Cepat: koneksi antar HP di sekitar (butuh Google Play Services)
    implementation("com.google.android.gms:play-services-nearby:18.7.0")
    // Kirim Cepat: membuat dan membaca QR code
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.3")
    // Sambung akun Google Drive: login Google dan izin akses Drive
    implementation("com.google.android.gms:play-services-auth:21.2.0")
    // Gabung aplikasi terpisah (split) jadi satu .apk: APKEditor (REAndroid, Apache-2.0)
    implementation(files("libs/ARSCLib.jar", "libs/JCommand.jar", "libs/apksig.jar"))

    // ── Arsip: ekstrak dan buat ZIP (termasuk ZIP AES), 7z, TAR, GZIP, BZ2, XZ, RAR ──
    implementation("net.lingala.zip4j:zip4j:2.11.5")
    implementation("org.apache.commons:commons-compress:1.26.2")
    implementation("org.tukaani:xz:1.9")
    implementation("com.github.luben:zstd-jni:1.5.6-3")
    implementation("com.github.junrar:junrar:7.5.5")
    implementation("org.slf4j:slf4j-api:1.7.36")
    implementation("org.slf4j:slf4j-nop:1.7.36")

    // ── Akses jaringan: SFTP (JSch), FTP/FTPS (Commons Net), SMB (jcifs-ng) ──
    // WebDAV memakai klien HTTP buatan sendiri, jadi tidak perlu OkHttp.
    implementation("com.github.mwiede:jsch:0.2.20")
    implementation("commons-net:commons-net:3.11.1")
    implementation("eu.agno3.jcifs:jcifs-ng:2.1.10")
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1") // dipakai jcifs-ng untuk NTLM/SMB
}
