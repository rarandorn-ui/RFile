package com.bosmuda.backupapk

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import com.android.apksig.ApkVerifier
import java.io.File
import java.security.MessageDigest

/**
 * Cadangan aplikasi terpisah (split). Semua bagian APK-nya disalin apa adanya, dengan nama aslinya,
 * ke satu folder. Tidak digabung dan tidak ditandatangani ulang, jadi tanda tangan aslinya tetap utuh.
 * Folder ini diberi info.txt (ditulis paling akhir) sebagai penanda bahwa isinya satu paket
 * yang harus dipasang bersamaan.
 */
object CadanganSplit {

    const val NAMA_INFO = "info.txt"

    /** Sidik jari SHA-256 sertifikat penanda APK, format AA:BB:..., atau null kalau tidak terbaca. */
    fun sidikJari(berkas: File): String? {
        return try {
            val sertifikat = ApkVerifier.Builder(berkas).build().verify().signerCertificates.firstOrNull()
                ?: return null
            MessageDigest.getInstance("SHA-256").digest(sertifikat.encoded)
                .joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
        } catch (e: Exception) {
            null
        }
    }

    /** Folder baru di dalam folder tujuan. Kalau namanya sudah ada, diberi nomor (2), (3), dan seterusnya. */
    fun folderUnik(root: DocumentFile, dasar: String): DocumentFile {
        var nama = dasar
        var nomor = 2
        while (root.findFile(nama) != null) {
            nama = "$dasar ($nomor)"
            nomor++
        }
        return root.createDirectory(nama) ?: throw IllegalStateException("folder cadangan tidak bisa dibuat di folder ini")
    }

    /** Menyalin semua bagian apa adanya. Nama tiap berkas dibiarkan sama dengan aslinya. */
    fun salinBagian(context: Context, folder: DocumentFile, bagian: List<File>) {
        for (berkas in bagian) {
            val tujuan = BerkasUtil.buatBerkas(folder, berkas.name)
                ?: throw IllegalStateException("berkas ${berkas.name} tidak bisa dibuat di folder ini")
            val out = context.contentResolver.openOutputStream(tujuan.uri)
                ?: throw IllegalStateException("berkas ${berkas.name} tidak bisa dibuka untuk ditulis")
            berkas.inputStream().use { masuk ->
                out.use { keluar -> masuk.copyTo(keluar) }
            }
        }
    }

    /** Menulis info.txt. Dipanggil paling akhir, setelah semua bagian tersalin. */
    fun tulisInfo(
        context: Context,
        folder: DocumentFile,
        nama: String,
        paket: String,
        versi: String,
        sidik: String?,
        bagian: List<String>,
    ) {
        val isi = buildString {
            appendLine("Cadangan RFile - aplikasi terpisah")
            appendLine("Nama aplikasi : $nama")
            appendLine("Nama paket    : $paket")
            appendLine("Versi         : ${versi.ifBlank { "tidak terbaca" }}")
            appendLine("Jumlah bagian : ${bagian.size}")
            appendLine("Tanda tangan  : ${sidik ?: "tidak terbaca"}")
            appendLine("Bagian:")
            bagian.forEach { appendLine("- $it") }
            appendLine()
            appendLine("Semua bagian di folder ini dipasang bersamaan lewat RFile, dengan tanda tangan aslinya.")
        }
        val berkas = BerkasUtil.buatBerkas(folder, NAMA_INFO)
            ?: throw IllegalStateException("info.txt tidak bisa dibuat di folder ini")
        val out = context.contentResolver.openOutputStream(berkas.uri)
            ?: throw IllegalStateException("info.txt tidak bisa dibuka untuk ditulis")
        out.use { it.write(isi.toByteArray(Charsets.UTF_8)) }
    }

    /** Folder yang punya info.txt adalah cadangan split yang sudah lengkap. */
    fun adalahFolderCadangan(folder: File): Boolean = File(folder, NAMA_INFO).isFile

    /** Bagian APK di dalam folder cadangan. Berkas base.apk selalu di depan. */
    fun bagianDalam(folder: File): List<File> =
        (folder.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".apk", ignoreCase = true) }
            .sortedWith(compareBy<File>({ it.name != "base.apk" }, { it.name }))
}
