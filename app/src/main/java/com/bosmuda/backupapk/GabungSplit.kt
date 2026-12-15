package com.bosmuda.backupapk

import com.reandroid.apkeditor.merge.Merger
import com.reandroid.apkeditor.merge.MergerOptions
import java.io.File

/**
 * Menggabung aplikasi terpisah (split APK) jadi satu file .apk memakai APKEditor
 * (REAndroid, Apache-2.0). Opsi -clean-meta sengaja TIDAK dipakai, karena itu
 * menghapus tanda tangan v2 dan hasilnya tidak bisa dipasang.
 */
object GabungSplit {

    /**
     * Mengembalikan [tujuan] yang sudah berisi .apk gabungan.
     * Melempar exception kalau penggabungan gagal.
     */
    fun gabung(sumber: List<File>, tujuan: File): File {
        if (sumber.isEmpty()) throw IllegalArgumentException("tidak ada file APK")
        val induk = tujuan.absoluteFile.parentFile
            ?: throw IllegalStateException("folder tujuan tidak valid")
        val dirSementara = File(induk, "gabung_${System.nanoTime()}")
        try {
            if (!dirSementara.mkdirs()) throw IllegalStateException("tidak bisa membuat folder sementara")

            // base.apk ditaruh duluan supaya urutannya selalu benar
            val urut = sumber.sortedBy { if (it.name.startsWith("base")) 0 else 1 }
            urut.forEachIndexed { i, berkas ->
                val nama = if (i == 0) "base.apk" else "split_$i.apk"
                berkas.copyTo(File(dirSementara, nama), overwrite = true)
            }

            if (tujuan.exists()) tujuan.delete()

            val opsi = MergerOptions()
            opsi.inputFile = dirSementara
            opsi.outputFile = tujuan
            Merger(opsi).runCommand()

            // Merger diam-diam tidak menulis apa pun untuk aplikasi yang dilindungi
            if (!tujuan.isFile || tujuan.length() == 0L) {
                throw IllegalStateException("aplikasi ini tidak bisa digabung")
            }
            return tujuan
        } finally {
            dirSementara.deleteRecursively()
        }
    }
}
