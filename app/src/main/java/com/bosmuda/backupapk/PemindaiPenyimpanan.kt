package com.bosmuda.backupapk

import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.security.MessageDigest

/** Satu berkas dalam indeks penyimpanan. */
class Entri(
    val jalur: String,
    val nama: String,
    val ukuran: Long,
    val ubah: Long,
    val jenis: Kategori,
) {
    val file: File get() = File(jalur)
}

/** Hasil pemindaian penuh: semua berkas, folder kosong, dan ukuran folder tingkat pertama. */
class HasilPindai(
    val entri: List<Entri>,
    /** Semua folder yang ketemu (untuk pencarian nama folder). */
    val semuaFolder: List<String>,
    val folderKosong: List<String>,
    /** Folder tingkat pertama tiap penyimpanan beserta total ukurannya, terbesar dulu. */
    val folderTerbesar: List<Pair<String, Long>>,
    val totalPerJenis: LongArray,
    val jumlahPerJenis: IntArray,
    val waktu: Long,
    val terpotong: Boolean,
) {
    fun total(j: Kategori): Long = totalPerJenis[j.ordinal]
    fun jumlah(j: Kategori): Int = jumlahPerJenis[j.ordinal]
    val totalSemua: Long get() = totalPerJenis.sum()
}

/** Sekelompok berkas yang isinya sama persis. */
class KelompokDuplikat(val berkas: List<Entri>) {
    val ukuran: Long get() = berkas.first().ukuran
    /** Ruang yang terbuang kalau tinggal satu yang disimpan. */
    val terbuang: Long get() = ukuran * (berkas.size - 1)
}

/**
 * Memindai penyimpanan dengan berkas biasa. Tidak mengikuti tautan simbolik, dan melewati
 * Android/data serta Android/obb (tertutup untuk aplikasi lain sejak Android 11).
 * Bisa dibatalkan kapan saja lewat [batal].
 */
object PemindaiPenyimpanan {

    private const val BATAS_ENTRI = 600_000
    private const val BATAS_DALAM = 48

    private fun tautan(f: File): Boolean = try {
        Files.isSymbolicLink(f.toPath())
    } catch (e: Exception) {
        false
    }

    private fun tertutup(f: File, akar: File): Boolean {
        val rel = f.path.removePrefix(akar.path).trimStart('/')
        return rel.equals("Android/data", true) || rel.equals("Android/obb", true)
    }

    fun pindai(akar: List<File>, batal: () -> Boolean, kabar: (Int) -> Unit): HasilPindai {
        val semua = ArrayList<Entri>(4096)
        val kosong = ArrayList<String>()
        val folderSemua = ArrayList<String>(1024)
        val tingkat1 = ArrayList<Pair<String, Long>>()
        val total = LongArray(Kategori.values().size)
        val jumlah = IntArray(Kategori.values().size)
        var terpotong = false

        // Mengembalikan total ukuran folder, supaya folder tingkat pertama bisa diurutkan
        fun jalan(dir: File, akarIni: File, dalam: Int): Long {
            if (batal() || terpotong) return 0L
            val isi = dir.listFiles() ?: return 0L
            if (isi.isEmpty() && dir != akarIni) kosong.add(dir.path)
            var jumlahUkuran = 0L
            for (f in isi) {
                if (batal() || terpotong) break
                if (tautan(f)) continue
                if (f.isDirectory) {
                    if (dalam >= BATAS_DALAM || tertutup(f, akarIni)) continue
                    folderSemua.add(f.path)
                    val u = jalan(f, akarIni, dalam + 1)
                    jumlahUkuran += u
                    if (dalam == 0) tingkat1.add(f.path to u)
                } else {
                    val u = f.length()
                    val j = Kategori.dari(f.name)
                    semua.add(Entri(f.path, f.name, u, f.lastModified(), j))
                    total[j.ordinal] += u
                    jumlah[j.ordinal]++
                    jumlahUkuran += u
                    if (semua.size >= BATAS_ENTRI) terpotong = true
                    if (semua.size % 500 == 0) kabar(semua.size)
                }
            }
            return jumlahUkuran
        }

        for (a in akar) {
            if (batal()) break
            if (a.isDirectory) jalan(a, a, 0)
        }
        kabar(semua.size)
        tingkat1.sortByDescending { it.second }
        return HasilPindai(
            semua, folderSemua, kosong, tingkat1.take(12), total, jumlah, System.currentTimeMillis(), terpotong,
        )
    }

    private fun hashAwal(f: File, panjang: Int): String? = try {
        FileInputStream(f).use { masuk ->
            val buf = ByteArray(panjang)
            var terbaca = 0
            while (terbaca < panjang) {
                val n = masuk.read(buf, terbaca, panjang - terbaca)
                if (n < 0) break
                terbaca += n
            }
            val md = MessageDigest.getInstance("SHA-1")
            md.update(buf, 0, terbaca)
            hex(md.digest())
        }
    } catch (e: Exception) {
        null
    }

    private fun hashPenuh(f: File, batal: () -> Boolean): String? = try {
        FileInputStream(f).use { masuk ->
            val md = MessageDigest.getInstance("SHA-1")
            val buf = ByteArray(256 * 1024)
            while (true) {
                if (batal()) return null
                val n = masuk.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
            hex(md.digest())
        }
    } catch (e: Exception) {
        null
    }

    private fun hex(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) sb.append(String.format("%02x", x))
        return sb.toString()
    }

    /**
     * Mencari berkas kembar: ukuran sama, lalu 64 KB pertama sama, lalu seluruh isi sama.
     * Berkas kecil (di bawah [minimal]) dilewati, karena tidak banyak menghemat dan banyak yang memang kembar.
     */
    fun cariDuplikat(
        entri: List<Entri>,
        minimal: Long,
        batal: () -> Boolean,
        kabar: (Int, Int) -> Unit,
    ): List<KelompokDuplikat> {
        val perUkuran = HashMap<Long, MutableList<Entri>>()
        for (e in entri) {
            if (e.ukuran >= minimal) perUkuran.getOrPut(e.ukuran) { ArrayList(2) }.add(e)
        }
        val calon = perUkuran.values.filter { it.size > 1 }
        val hasil = ArrayList<KelompokDuplikat>()
        var selesai = 0
        for (kel in calon) {
            if (batal()) break
            val perAwal = HashMap<String, MutableList<Entri>>()
            for (e in kel) {
                val h = hashAwal(e.file, 64 * 1024) ?: continue
                perAwal.getOrPut(h) { ArrayList(2) }.add(e)
            }
            for (kel2 in perAwal.values) {
                if (kel2.size < 2) continue
                val perPenuh = HashMap<String, MutableList<Entri>>()
                for (e in kel2) {
                    if (batal()) break
                    val h = hashPenuh(e.file, batal) ?: continue
                    perPenuh.getOrPut(h) { ArrayList(2) }.add(e)
                }
                for (k3 in perPenuh.values) {
                    if (k3.size > 1) hasil.add(KelompokDuplikat(k3.sortedBy { it.ubah }))
                }
            }
            selesai++
            kabar(selesai, calon.size)
        }
        hasil.sortByDescending { it.terbuang }
        return hasil
    }
}
