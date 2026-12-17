package com.bosmuda.backupapk

import android.content.Context
import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import java.io.File
import java.security.KeyFactory
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.zip.ZipFile

/**
 * Tanda tangan untuk APK hasil gabungan. Hasil penggabungan membawa tanda tangan lama dari APK dasar,
 * dan tanda tangan itu tidak cocok lagi dengan isinya, jadi Android menolak pemasangannya
 * ("digest of contents did not verify"). Di sini APK ditandatangani ulang dengan kunci RFile.
 *
 * Kunci dan sertifikat ada di folder assets. Semua HP yang memakai RFile memakai kunci yang sama,
 * supaya APK gabungan dari satu HP bisa diperbarui di HP lain.
 */
object Penandatangan {

    private const val BERKAS_KUNCI = "rfile_kunci.pk8"
    private const val BERKAS_SERTIFIKAT = "rfile_sertifikat.der"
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

    /** Menandatangani [masuk] dan menulisnya ke [keluar]. Berkas masuk tidak diubah. */
    fun tandatangani(context: Context, masuk: File, keluar: File) {
        val kunci = context.assets.open(BERKAS_KUNCI).use { aliran ->
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(aliran.readBytes()))
        }
        val sertifikat = context.assets.open(BERKAS_SERTIFIKAT).use { aliran ->
            CertificateFactory.getInstance("X.509").generateCertificate(aliran) as X509Certificate
        }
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
