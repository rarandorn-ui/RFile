package com.bosmuda.backupapk

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files

/** Kemajuan satu pekerjaan berkas. Dibaca layar dari thread lain, jadi semuanya @Volatile. */
class Kemajuan {
    @Volatile var batal: Boolean = false
    @Volatile var byteSelesai: Long = 0L
    @Volatile var byteTotal: Long = 0L
    @Volatile var berkasSelesai: Int = 0
    @Volatile var berkasTotal: Int = 0
    @Volatile var nama: String = ""
}

/** Hasil satu pekerjaan: yang berhasil, yang gagal beserta alasannya, dan berkas barunya. */
class HasilOperasi(
    val berhasil: Int,
    val gagal: List<String>,
    val dibatalkan: Boolean,
    val hasil: List<File>,
)

/** Pekerjaan yang tidak bisa dilanjutkan dan harus dikabarkan ke pengguna apa adanya. */
class GagalOperasi(pesan: String) : Exception(pesan)

private class DibatalkanSignal : Exception()

/**
 * Operasi berkas dasar: salin, pindah, hapus, ganti nama, buat folder.
 * Aturan keselamatan: tidak pernah menimpa berkas yang sudah ada (nama bentrok jadi "nama (1)"),
 * pindah antar penyimpanan hanya menghapus sumber kalau salinannya selesai penuh,
 * dan folder tidak boleh disalin atau dipindah ke dalam dirinya sendiri.
 */
object OperasiBerkas {

    private const val PENYANGGA = 256 * 1024

    private fun tautan(f: File): Boolean = try {
        Files.isSymbolicLink(f.toPath())
    } catch (e: Exception) {
        false
    }

    /** Nama yang belum dipakai di [dir]: "foto.jpg", lalu "foto (1).jpg", "foto (2).jpg", dan seterusnya. */
    fun namaBebas(dir: File, nama: String): File {
        var calon = File(dir, nama)
        if (!calon.exists() && !tautan(calon)) return calon
        val titik = nama.lastIndexOf('.')
        val (pokok, ujung) = if (titik > 0) nama.substring(0, titik) to nama.substring(titik) else nama to ""
        var n = 1
        while (true) {
            calon = File(dir, "$pokok ($n)$ujung")
            if (!calon.exists() && !tautan(calon)) return calon
            n++
        }
    }

    /** Jumlah byte dan berkas di semua [sumber], folder dihitung sampai ke dalam. */
    fun hitung(sumber: List<File>): Pair<Long, Int> {
        var byte = 0L
        var jumlah = 0
        fun jalan(f: File) {
            if (tautan(f) && f.isDirectory) return
            if (f.isDirectory) {
                f.listFiles()?.forEach { jalan(it) }
            } else {
                byte += f.length()
                jumlah++
            }
        }
        sumber.forEach { jalan(it) }
        return byte to jumlah
    }

    private fun sama(a: File, b: File): Boolean = try {
        a.canonicalFile == b.canonicalFile
    } catch (e: IOException) {
        a.absoluteFile == b.absoluteFile
    }

    private fun didalam(anak: File, induk: File): Boolean {
        val a = try { anak.canonicalFile } catch (e: IOException) { anak.absoluteFile }
        val b = try { induk.canonicalFile } catch (e: IOException) { induk.absoluteFile }
        var p: File? = a
        while (p != null) {
            if (p == b) return true
            p = p.parentFile
        }
        return false
    }

    private fun salinBerkas(sumber: File, tujuan: File, k: Kemajuan) {
        k.nama = sumber.name
        var selesai = false
        try {
            FileInputStream(sumber).use { masuk ->
                FileOutputStream(tujuan).use { keluar ->
                    val buf = ByteArray(PENYANGGA)
                    while (true) {
                        if (k.batal) throw DibatalkanSignal()
                        val n = masuk.read(buf)
                        if (n < 0) break
                        keluar.write(buf, 0, n)
                        k.byteSelesai += n
                    }
                    keluar.flush()
                }
            }
            selesai = true
        } finally {
            if (!selesai) tujuan.delete()
        }
        tujuan.setLastModified(sumber.lastModified())
        k.berkasSelesai++
    }

    private fun salinPohon(sumber: File, tujuan: File, k: Kemajuan) {
        if (k.batal) throw DibatalkanSignal()
        if (sumber.isDirectory) {
            if (tautan(sumber)) return
            if (!tujuan.mkdirs() && !tujuan.isDirectory) throw GagalOperasi("Folder tidak bisa dibuat: ${tujuan.name}")
            val isi = sumber.listFiles() ?: throw GagalOperasi("Folder tidak bisa dibaca: ${sumber.name}")
            for (anak in isi) salinPohon(anak, File(tujuan, anak.name), k)
            tujuan.setLastModified(sumber.lastModified())
        } else {
            salinBerkas(sumber, tujuan, k)
        }
    }

    private fun periksaTujuan(sumber: List<File>, tujuan: File, bawaPindah: Boolean) {
        if (!tujuan.isDirectory) throw GagalOperasi("Folder tujuan tidak ada")
        if (!tujuan.canWrite()) throw GagalOperasi("Folder tujuan tidak bisa ditulis")
        for (s in sumber) {
            if (s.isDirectory && didalam(tujuan, s)) {
                throw GagalOperasi(
                    if (bawaPindah) "Folder \"${s.name}\" tidak bisa dipindah ke dalam dirinya sendiri"
                    else "Folder \"${s.name}\" tidak bisa disalin ke dalam dirinya sendiri",
                )
            }
        }
    }

    /** Menyalin [sumber] ke folder [tujuan]. Nama yang bentrok diberi nomor, tidak pernah menimpa. */
    fun salin(sumber: List<File>, tujuan: File, k: Kemajuan): HasilOperasi {
        periksaTujuan(sumber, tujuan, false)
        val (byte, jumlah) = hitung(sumber)
        k.byteTotal = byte
        k.berkasTotal = jumlah
        if (byte > tujuan.usableSpace) {
            throw GagalOperasi("Ruang di tujuan tidak cukup. Perlu ${formatUkuran(byte)}, sisa ${formatUkuran(tujuan.usableSpace)}")
        }
        val gagal = mutableListOf<String>()
        val hasil = mutableListOf<File>()
        var batal = false
        for (s in sumber) {
            try {
                val sasaran = namaBebas(tujuan, s.name)
                salinPohon(s, sasaran, k)
                hasil.add(sasaran)
            } catch (e: DibatalkanSignal) {
                batal = true
                break
            } catch (e: Exception) {
                gagal.add("${s.name}: ${e.message ?: "gagal"}")
            }
        }
        return HasilOperasi(hasil.size, gagal, batal, hasil)
    }

    /** Hapus semua isi [f]. Tautan simbolik dihapus sebagai tautan, isinya tidak disentuh. */
    private fun hapusPohon(f: File, k: Kemajuan?) {
        if (k?.batal == true) throw DibatalkanSignal()
        if (f.isDirectory && !tautan(f)) {
            val isi = f.listFiles() ?: throw GagalOperasi("Folder tidak bisa dibaca: ${f.name}")
            for (a in isi) hapusPohon(a, k)
        }
        k?.nama = f.name
        if (!f.delete() && (f.exists() || tautan(f))) throw GagalOperasi("Tidak bisa dihapus: ${f.name}")
        k?.berkasSelesai = (k?.berkasSelesai ?: 0) + 1
    }

    /** Menghapus selamanya. Tidak ada tempat sampah. */
    fun hapus(sumber: List<File>, k: Kemajuan): HasilOperasi {
        val (_, jumlah) = hitung(sumber)
        k.berkasTotal = jumlah + sumber.count { it.isDirectory }
        val gagal = mutableListOf<String>()
        var berhasil = 0
        var batal = false
        for (s in sumber) {
            try {
                hapusPohon(s, k)
                berhasil++
            } catch (e: DibatalkanSignal) {
                batal = true
                break
            } catch (e: Exception) {
                gagal.add("${s.name}: ${e.message ?: "gagal"}")
            }
        }
        return HasilOperasi(berhasil, gagal, batal, emptyList())
    }

    /**
     * Memindahkan [sumber] ke folder [tujuan]. Di penyimpanan yang sama cukup mengganti nama (instan).
     * Antar penyimpanan: disalin dulu sampai selesai, baru sumber dihapus.
     */
    fun pindah(sumber: List<File>, tujuan: File, k: Kemajuan): HasilOperasi {
        periksaTujuan(sumber, tujuan, true)
        val (byte, jumlah) = hitung(sumber)
        k.byteTotal = byte
        k.berkasTotal = jumlah
        val gagal = mutableListOf<String>()
        val hasil = mutableListOf<File>()
        var batal = false
        for (s in sumber) {
            if (k.batal) {
                batal = true
                break
            }
            try {
                // Dipindah ke folder yang sama: tidak ada yang berubah
                if (sama(s.parentFile ?: s, tujuan)) {
                    hasil.add(s)
                    continue
                }
                val sasaran = namaBebas(tujuan, s.name)
                k.nama = s.name
                if (s.renameTo(sasaran)) {
                    val (b, n) = hitung(listOf(sasaran))
                    k.byteSelesai += b
                    k.berkasSelesai += n
                    hasil.add(sasaran)
                    continue
                }
                // Beda penyimpanan: salin utuh, baru hapus sumber
                val (bS, _) = hitung(listOf(s))
                if (bS > tujuan.usableSpace) {
                    throw GagalOperasi("Ruang di tujuan tidak cukup untuk ${s.name}")
                }
                salinPohon(s, sasaran, k)
                hapusPohon(s, null)
                hasil.add(sasaran)
            } catch (e: DibatalkanSignal) {
                batal = true
                break
            } catch (e: Exception) {
                gagal.add("${s.name}: ${e.message ?: "gagal"}")
            }
        }
        return HasilOperasi(hasil.size, gagal, batal, hasil)
    }

    private val NAMA_DILARANG = Regex("[\\\\/:*?\"<>|\\u0000]")

    /** Memeriksa nama baru. Mengembalikan alasan kalau tidak boleh, atau null kalau boleh. */
    fun periksaNama(nama: String): String? = when {
        nama.isBlank() -> "Nama tidak boleh kosong"
        nama == "." || nama == ".." -> "Nama itu tidak boleh dipakai"
        nama.length > 200 -> "Nama terlalu panjang"
        NAMA_DILARANG.containsMatchIn(nama) -> "Nama tidak boleh berisi \\ / : * ? \" < > |"
        else -> null
    }

    /** Mengganti nama. Kalau nama baru sudah dipakai berkas lain, ditolak (tidak menimpa). */
    fun gantiNama(f: File, namaBaru: String): File {
        val nama = namaBaru.trim()
        periksaNama(nama)?.let { throw GagalOperasi(it) }
        if (nama == f.name) return f
        val baru = File(f.parentFile, nama)
        // Ganti besar-kecil huruf saja (Foto.jpg ke foto.jpg) di sistem berkas yang tidak membedakan
        val hanyaHuruf = nama.equals(f.name, ignoreCase = true)
        if (!hanyaHuruf && (baru.exists() || tautan(baru))) throw GagalOperasi("Sudah ada berkas bernama \"$nama\"")
        if (!f.renameTo(baru)) throw GagalOperasi("Nama tidak bisa diganti")
        return baru
    }

    fun buatFolder(induk: File, nama: String): File {
        val bersih = nama.trim()
        periksaNama(bersih)?.let { throw GagalOperasi(it) }
        val baru = File(induk, bersih)
        if (baru.exists()) throw GagalOperasi("Sudah ada \"$bersih\"")
        if (!baru.mkdirs()) throw GagalOperasi("Folder tidak bisa dibuat")
        return baru
    }
}
