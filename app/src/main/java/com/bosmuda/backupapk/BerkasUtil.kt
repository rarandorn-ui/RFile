package com.bosmuda.backupapk

import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile

/** Fungsi kecil untuk berkas apa saja, bukan hanya APK. */
object BerkasUtil {

    /** Tipe MIME dari nama berkas. Kalau tidak dikenal, dipakai tipe umum. */
    fun mimeDari(nama: String): String {
        val ext = nama.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "apk" -> "application/vnd.android.package-archive"
            "apks", "" -> "application/octet-stream"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    /** Membuang karakter yang tidak boleh ada di nama file. */
    fun namaAman(nama: String): String = nama.replace(Regex("[\\\\/:*?\"<>|]"), "_")

    /**
     * Membuat berkas di folder tujuan. Sebagian HP menambah ekstensi sekali lagi (x.apk jadi x.apk.apk),
     * jadi kalau itu terjadi namanya dikembalikan ke nama yang diminta.
     */
    fun buatBerkas(folder: DocumentFile, nama: String): DocumentFile? {
        val berkas = folder.createFile(mimeDari(nama), nama) ?: return null
        val jadi = berkas.name
        if (jadi != null && jadi != nama && jadi.startsWith("$nama.")) {
            try {
                berkas.renameTo(nama)
            } catch (e: Exception) {
                // Gagal ganti nama: berkasnya tetap sah, hanya namanya ganda
            }
        }
        return berkas
    }
}
