package com.bosmuda.backupapk

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.ZipFile
import javax.security.auth.x500.X500Principal

/**
 * Tanda tangan untuk APK hasil gabungan. Hasil penggabungan membawa tanda tangan lama dari APK dasar,
 * dan tanda tangan itu tidak cocok lagi dengan isinya, jadi Android menolak pemasangannya
 * ("digest of contents did not verify"). Di sini APK ditandatangani ulang dengan kunci RFile.
 *
 * Kunci dibuat sekali di HP ini lewat Android Keystore dan tidak pernah keluar dari HP.
 * Tidak ada kunci privat di dalam APK. Akibatnya APK gabungan dari satu HP tidak bisa menimpa
 * aplikasi yang ditandatangani HP lain, tapi tetap bisa dipasang sebagai aplikasi baru.
 */
object Penandatangan {

    private const val ALIAS_KUNCI = "rfile_kunci_perangkat"
    private const val NAMA_PENANDA = "RFile"

    /** Null kalau tanda tangan berkas sudah benar, kalau tidak berisi alasannya. */
    fun periksa(berkas: File): String? = try {
        val hasil = ApkVerifier.Builder(berkas).build().verify()
        if (hasil.isVerified) {
            null
        } else {
            hasil.errors.joinToString("; ").ifBlank { "tanda tangan tidak valid" }
        }
    } catch (e: Exception) {
        e.message ?: e.javaClass.simpleName
    }

    /**
     * Kunci RSA 2048 dan sertifikat penandanya. Dibuat sekali, lalu dipakai terus di HP ini.
     * Kunci privatnya tetap di Android Keystore.
     */
    private fun kunciPerangkat(): Pair<PrivateKey, X509Certificate> {
        val penyimpan = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!penyimpan.containsAlias(ALIAS_KUNCI)) {
            val spek = KeyGenParameterSpec.Builder(ALIAS_KUNCI, KeyProperties.PURPOSE_SIGN)
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .setCertificateSubject(X500Principal("CN=RFile"))
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(spek)
                generateKeyPair()
            }
        }
        val kunci = penyimpan.getKey(ALIAS_KUNCI, null) as PrivateKey
        val sertifikat = penyimpan.getCertificate(ALIAS_KUNCI) as X509Certificate
        return kunci to sertifikat
    }

    /** Menandatangani [masuk] dan menulisnya ke [keluar]. Berkas masuk tidak diubah. */
    fun tandatangani(context: Context, masuk: File, keluar: File) {
        val (kunci, sertifikat) = kunciPerangkat()
        val konfig = ApkSigner.SignerConfig.Builder(NAMA_PENANDA, kunci, listOf(sertifikat)).build()
        ApkSigner.Builder(listOf(konfig))
            .setInputApk(masuk)
            .setOutputApk(keluar)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
            .sign()
    }

    /** Dipakai setelah penggabungan: tanda tangani, cek ulang, lalu gantikan berkas gabungan. */
    fun tandatanganiGabungan(context: Context, berkas: File): File {
        val sementara = File(berkas.parentFile, berkas.name + ".ttd")
        try {
            tandatangani(context, berkas, sementara)
            periksa(sementara)?.let { throw IllegalStateException("tanda tangan gagal: $it") }
            if (!berkas.delete() || !sementara.renameTo(berkas)) {
                throw IllegalStateException("tidak bisa menyimpan APK yang sudah ditandatangani")
            }
        } finally {
            sementara.delete()
        }
        return berkas
    }

    /**
     * Dipakai di Pasang APK. Hanya APK hasil gabungan dari versi RFile sebelumnya yang ditandatangani ulang,
     * dan hanya kalau tanda tangannya memang rusak. Mengembalikan berkas yang dipasang dan apakah diperbaiki.
     */
    fun siapkanUntukPasang(context: Context, berkas: File): Pair<File, Boolean> {
        if (!adalahHasilGabung(berkas) || periksa(berkas) == null) return berkas to false
        val dir = File(context.cacheDir, "pasang").apply { mkdirs() }
        val keluar = File(dir, berkas.name)
        keluar.delete()
        tandatangani(context, berkas, keluar)
        periksa(keluar)?.let { throw IllegalStateException("tanda tangan ulang gagal: $it") }
        return keluar to true
    }

    /** Hasil penggabungan APKEditor masih membawa berkas BNDLTOOL dari APK dasar. */
    private fun adalahHasilGabung(berkas: File): Boolean = try {
        ZipFile(berkas).use { zip ->
            zip.entries().asSequence().any { it.name.startsWith("META-INF/BNDLTOOL") }
        }
    } catch (e: Exception) {
        false
    }
}
