package com.bosmuda.backupapk

import android.content.Context
import java.io.File
import java.util.UUID

/**
 * Sampah: berkas yang dihapus dari Jelajah dipindah ke folder tersembunyi ".rfile_sampah"
 * di akar tiap penyimpanan. Berkas di sana tetap memakai ruang sampai dikosongkan,
 * lalu hilang otomatis setelah [HARI_SIMPAN] hari.
 * Pemindahan memakai rename, jadi hanya bisa dalam satu penyimpanan. Kalau gagal, berkas tidak dihapus diam-diam.
 */
object Sampah {
    const val NAMA_FOLDER = ".rfile_sampah"
    const val HARI_SIMPAN = 30
    const val MS_SEHARI = 24L * 60 * 60 * 1000
    private const val NAMA_DAFTAR = "daftar.txt"

    /** Satu berkas di sampah. [akar] adalah folder sampah tempat berkas itu berada. */
    class Butir(val id: String, val jalurAsli: String, val waktu: Long, val akar: File, val berkas: File)

    /** Catatan di daftar.txt: id, jalur asli, dan waktu dihapus (ms). Satu baris per berkas. */
    private class Catatan(val id: String, val jalur: String, val waktu: Long)

    private fun akarSemua(ctx: Context): List<File> =
        Penyimpanan.daftar(ctx).map { File(it.akar, NAMA_FOLDER) }.filter { it.isDirectory }

    private fun akarUntuk(ctx: Context, f: File): File {
        val vol = Penyimpanan.daftar(ctx)
            .filter { f.path.startsWith(it.akar.path + "/") }
            .maxByOrNull { it.akar.path.length }
        return File(vol?.akar ?: f.parentFile ?: f, NAMA_FOLDER)
    }

    private fun namaDiSampah(c: Catatan): String = "${c.id}_${File(c.jalur).name}"

    private fun bacaDaftar(akar: File): List<Catatan> {
        val f = File(akar, NAMA_DAFTAR)
        if (!f.isFile) return emptyList()
        return f.readLines().mapNotNull { baris ->
            val p = baris.split('\t')
            if (p.size < 3) null else p[2].toLongOrNull()?.let { Catatan(p[0], p[1], it) }
        }
    }

    private fun tulisDaftar(akar: File, daftar: List<Catatan>) {
        val f = File(akar, NAMA_DAFTAR)
        if (daftar.isEmpty()) {
            f.delete()
            return
        }
        f.writeText(daftar.joinToString("\n") { "${it.id}\t${it.jalur}\t${it.waktu}" } + "\n")
    }

    /** Memindahkan berkas ke sampah. Yang gagal dicatat dengan alasannya dan tidak dihapus. */
    @Synchronized
    fun pindahkan(ctx: Context, berkas: List<File>): HasilOperasi {
        var berhasil = 0
        val gagal = ArrayList<String>()
        for (f in berkas) {
            if (!f.exists()) {
                gagal.add("${f.name}: sudah tidak ada")
                continue
            }
            val akar = akarUntuk(ctx, f)
            if (!akar.isDirectory && !akar.mkdirs()) {
                gagal.add("${f.name}: folder sampah tidak bisa dibuat")
                continue
            }
            val id = "${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(6)}"
            if (!f.renameTo(File(akar, "${id}_${f.name}"))) {
                gagal.add("${f.name}: tidak bisa dipindah ke sampah. Berkas tidak dihapus.")
                continue
            }
            tulisDaftar(akar, bacaDaftar(akar) + Catatan(id, f.path, System.currentTimeMillis()))
            berhasil++
        }
        return HasilOperasi(berhasil, gagal, false, emptyList())
    }

    /** Semua berkas yang masih ada di sampah, dari yang paling baru dihapus. */
    fun semua(ctx: Context): List<Butir> {
        val hasil = ArrayList<Butir>()
        for (akar in akarSemua(ctx)) {
            for (c in bacaDaftar(akar)) {
                val berkas = File(akar, namaDiSampah(c))
                if (berkas.exists()) hasil.add(Butir(c.id, c.jalur, c.waktu, akar, berkas))
            }
        }
        return hasil.sortedByDescending { it.waktu }
    }

    /** Mengembalikan berkas ke tempat semula. Kalau nama sudah dipakai, diberi angka di belakangnya. Mengembalikan null kalau berhasil. */
    @Synchronized
    fun pulihkan(b: Butir): String? {
        val asli = File(b.jalurAsli)
        val induk = asli.parentFile
        if (induk != null && !induk.isDirectory && !induk.mkdirs()) return "Folder asal tidak bisa dibuat"
        if (!b.berkas.renameTo(unik(asli))) return "Tidak bisa dipulihkan ke ${induk?.path ?: "tempat semula"}"
        tulisDaftar(b.akar, bacaDaftar(b.akar).filter { it.id != b.id })
        return null
    }

    private fun unik(f: File): File {
        if (!f.exists()) return f
        val induk = f.parentFile
        val nama = f.nameWithoutExtension
        val ekstensi = if (f.extension.isEmpty()) "" else ".${f.extension}"
        var i = 2
        while (true) {
            val calon = File(induk, "$nama ($i)$ekstensi")
            if (!calon.exists()) return calon
            i++
        }
    }

    /** Menghapus satu berkas dari sampah untuk selamanya. */
    @Synchronized
    fun hapusPermanen(b: Butir) {
        b.berkas.deleteRecursively()
        tulisDaftar(b.akar, bacaDaftar(b.akar).filter { it.id != b.id })
    }

    /** Mengosongkan seluruh sampah. Mengembalikan jumlah berkas yang dihapus. */
    @Synchronized
    fun kosongkan(ctx: Context): Int {
        val semua = semua(ctx)
        semua.forEach { hapusPermanen(it) }
        return semua.size
    }

    /** Menghapus yang sudah lewat [HARI_SIMPAN] hari, dan membuang catatan untuk berkas yang sudah tidak ada. */
    @Synchronized
    fun bersihkanKadaluarsa(ctx: Context) {
        val batas = System.currentTimeMillis() - HARI_SIMPAN * MS_SEHARI
        for (akar in akarSemua(ctx)) {
            val simpan = ArrayList<Catatan>()
            for (c in bacaDaftar(akar)) {
                val berkas = File(akar, namaDiSampah(c))
                when {
                    !berkas.exists() -> Unit
                    c.waktu < batas -> berkas.deleteRecursively()
                    else -> simpan.add(c)
                }
            }
            tulisDaftar(akar, simpan)
        }
    }
}
