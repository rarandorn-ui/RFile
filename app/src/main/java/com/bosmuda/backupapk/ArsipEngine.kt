package com.bosmuda.backupapk

import com.github.junrar.Archive
import com.github.luben.zstd.ZstdInputStream
import com.github.luben.zstd.ZstdOutputStream
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import net.lingala.zip4j.progress.ProgressMonitor
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.lz4.FramedLZ4CompressorInputStream
import org.apache.commons.compress.compressors.lz4.FramedLZ4CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.Date
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class FormatArsip(val label: String, val akhiran: String, val bisaDibuat: Boolean) {
    ZIP("ZIP", ".zip", true),
    SEVENZ("7z", ".7z", true),
    TAR("TAR", ".tar", true),
    TARGZ("TAR.GZ", ".tar.gz", true),
    TARBZ2("TAR.BZ2", ".tar.bz2", true),
    TARXZ("TAR.XZ", ".tar.xz", true),
    TARLZ4("TAR.LZ4", ".tar.lz4", true),
    TARZST("TAR.ZST", ".tar.zst", true),
    GZ("GZIP", ".gz", false),
    BZ2("BZIP2", ".bz2", false),
    XZ("XZ", ".xz", false),
    RAR("RAR", ".rar", false),
}

/** Satu entri di dalam arsip. [nama] sudah dibersihkan: pemisah "/" dan tanpa "/" di ujung. */
class EntriArsip(
    val nama: String,
    val folder: Boolean,
    val ukuran: Long,
    val ubah: Long,
    val terenkripsi: Boolean,
) {
    val namaBerkas: String get() = nama.substringAfterLast('/')
}

/** Arsip terkunci dan belum diberi kata sandi. */
class SandiDiperlukan : Exception("Arsip ini dikunci dengan kata sandi")

/** Kata sandi yang diberikan tidak cocok. */
class SandiSalah : Exception("Kata sandi salah")

/** Arsip tidak bisa dibaca: rusak, bukan arsip, atau versi yang belum didukung. */
class ArsipRusak(pesan: String) : Exception(pesan)

private class DibatalkanArsip : IOException("dibatalkan")

private fun interface IsiEntri {
    fun salinKe(keluar: OutputStream)
}

private abstract class Penelusur : AutoCloseable {
    /** Perkiraan total byte isi (setelah diekstrak), atau -1 kalau tidak diketahui tanpa membaca semuanya. */
    open val totalByte: Long get() = -1L

    /** Memanggil [tiap] untuk tiap entri secara berurutan. [IsiEntri] hanya sah selama panggilan itu. */
    abstract fun jalan(tiap: (EntriArsip, IsiEntri) -> Unit)
}

private class MasukanHitung(masuk: InputStream, private val k: Kemajuan) : FilterInputStream(masuk) {
    override fun read(): Int {
        if (k.batal) throw DibatalkanArsip()
        val b = super.read()
        if (b >= 0) k.byteSelesai++
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (k.batal) throw DibatalkanArsip()
        val n = super.read(b, off, len)
        if (n > 0) k.byteSelesai += n
        return n
    }
}

object ArsipEngine {

    private const val PENYANGGA = 128 * 1024

    private val BENTUK: List<Pair<String, FormatArsip>> = listOf(
        ".tar.gz" to FormatArsip.TARGZ, ".tgz" to FormatArsip.TARGZ,
        ".tar.bz2" to FormatArsip.TARBZ2, ".tbz2" to FormatArsip.TARBZ2, ".tbz" to FormatArsip.TARBZ2,
        ".tar.xz" to FormatArsip.TARXZ, ".txz" to FormatArsip.TARXZ,
        ".tar.lz4" to FormatArsip.TARLZ4, ".tar.zst" to FormatArsip.TARZST, ".tzst" to FormatArsip.TARZST,
        ".tar" to FormatArsip.TAR, ".zip" to FormatArsip.ZIP, ".7z" to FormatArsip.SEVENZ,
        ".rar" to FormatArsip.RAR, ".gz" to FormatArsip.GZ, ".bz2" to FormatArsip.BZ2, ".xz" to FormatArsip.XZ,
    )

    fun formatDari(nama: String): FormatArsip? {
        val n = nama.lowercase()
        return BENTUK.firstOrNull { n.endsWith(it.first) }?.second
    }

    fun bisaDibuka(nama: String): Boolean = formatDari(nama) != null

    /** Nama folder hasil ekstrak, misalnya "foto.tar.gz" menjadi "foto". */
    fun namaPokok(nama: String): String {
        val n = nama.lowercase()
        val akhir = BENTUK.firstOrNull { n.endsWith(it.first) }?.first ?: return nama.substringBeforeLast('.', nama)
        return nama.dropLast(akhir.length).ifEmpty { "arsip" }
    }

    /**
     * Membersihkan nama entri supaya tidak bisa keluar dari folder tujuan (serangan "zip slip").
     * Mengembalikan null kalau nama berbahaya, misalnya memuat "..".
     */
    fun namaAman(nama: String): String? {
        val bagian = nama.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (bagian.isEmpty() || bagian.any { it == ".." }) return null
        if (bagian.any { it.contains('\u0000') }) return null
        return bagian.joinToString("/")
    }

    private fun entri(nama: String, folder: Boolean, ukuran: Long, ubah: Long, enkripsi: Boolean): EntriArsip? {
        val n = namaAman(nama) ?: return null
        return EntriArsip(n, folder, if (folder) 0L else ukuran.coerceAtLeast(0L), ubah, enkripsi)
    }

    // ---------- Membuka arsip ----------

    /**
     * Membaca semua isi arsip sampai habis. Error dilempar kalau ada bagian yang rusak atau sandinya salah.
     * Mengembalikan jumlah berkas yang berhasil dibaca. Belum memeriksa CRC tiap format.
     */
    fun uji(arsip: File, sandi: CharArray?): Int {
        var jumlah = 0
        buka(arsip, sandi).use { p ->
            p.jalan { e, isi ->
                if (!e.folder) {
                    isi.salinKe(BuangKeluaran)
                    jumlah++
                }
            }
        }
        return jumlah
    }

    private fun buka(arsip: File, sandi: CharArray?): Penelusur {
        val f = formatDari(arsip.name) ?: throw ArsipRusak("Format arsip ini belum didukung")
        return when (f) {
            FormatArsip.ZIP -> PenelusurZip(arsip, sandi)
            FormatArsip.SEVENZ -> PenelusurSevenZ(arsip, sandi)
            FormatArsip.RAR -> PenelusurRar(arsip, sandi)
            FormatArsip.TAR, FormatArsip.TARGZ, FormatArsip.TARBZ2, FormatArsip.TARXZ, FormatArsip.TARLZ4, FormatArsip.TARZST ->
                PenelusurTar(arsip, f)
            FormatArsip.GZ, FormatArsip.BZ2, FormatArsip.XZ -> PenelusurTunggal(arsip, f)
        }
    }

    /** Daftar isi arsip. ZIP dan RAR tanpa kata sandi tetap bisa dilihat isinya. */
    fun daftar(arsip: File, sandi: CharArray?): List<EntriArsip> {
        val hasil = ArrayList<EntriArsip>()
        try {
            buka(arsip, sandi).use { p -> p.jalan { e, _ -> hasil.add(e) } }
        } catch (e: PasswordRequiredException) {
            throw SandiDiperlukan()
        } catch (e: ZipException) {
            throw terjemahZip(e, sandi)
        } catch (e: SandiDiperlukan) {
            throw e
        } catch (e: SandiSalah) {
            throw e
        } catch (e: ArsipRusak) {
            throw e
        } catch (e: IOException) {
            throw ArsipRusak(e.message ?: "Arsip tidak bisa dibaca")
        } catch (e: com.github.junrar.exception.RarException) {
            throw terjemahRar(e, sandi)
        }
        return hasil
    }

    private fun terjemahZip(e: ZipException, sandi: CharArray?): Exception =
        if (e.type == ZipException.Type.WRONG_PASSWORD) {
            if (sandi == null) SandiDiperlukan() else SandiSalah()
        } else {
            ArsipRusak(e.message ?: "Arsip tidak bisa dibaca")
        }

    private fun terjemahRar(e: Exception, sandi: CharArray?): Exception = when (e) {
        is com.github.junrar.exception.UnsupportedRarV5Exception -> ArsipRusak("RAR versi 5 belum didukung. Ekstrak dengan aplikasi lain, atau minta arsip dibuat ulang sebagai ZIP atau 7z")
        is com.github.junrar.exception.UnsupportedRarEncryptedException -> ArsipRusak("Jenis enkripsi RAR ini belum didukung")
        is com.github.junrar.exception.CorruptHeaderException -> if (sandi != null) SandiSalah() else ArsipRusak("Header arsip RAR rusak")
        is com.github.junrar.exception.InitDeciphererFailedException,
        is com.github.junrar.exception.CrcErrorException -> if (sandi == null) SandiDiperlukan() else SandiSalah()
        else -> ArsipRusak(e.message ?: "Arsip RAR tidak bisa dibaca")
    }

    // ---------- Ekstrak ----------

    /**
     * Mengekstrak ke folder [tujuan]. Kalau [pilihan] tidak null, hanya entri itu (dan isi folder yang dipilih).
     * Tidak menimpa berkas yang sudah ada: namanya diberi nomor. Entri berbahaya (nama ".." dan semacamnya) dilewati.
     */
    fun ekstrak(arsip: File, tujuan: File, sandi: CharArray?, pilihan: Set<String>?, k: Kemajuan): HasilOperasi {
        if (!tujuan.isDirectory && !tujuan.mkdirs()) throw GagalOperasi("Folder tujuan tidak bisa dibuat")
        val dasar = try { tujuan.canonicalFile } catch (e: IOException) { tujuan.absoluteFile }
        val dibuat = LinkedHashSet<File>()
        val gagal = ArrayList<String>()
        var berhasil = 0
        var dibatalkan = false
        val format = formatDari(arsip.name)
        val streaming = format == FormatArsip.TAR || format == FormatArsip.TARGZ || format == FormatArsip.TARBZ2 ||
            format == FormatArsip.TARXZ || format == FormatArsip.TARLZ4 || format == FormatArsip.TARZST ||
            format == FormatArsip.GZ || format == FormatArsip.BZ2 || format == FormatArsip.XZ

        fun termasuk(nama: String): Boolean {
            if (pilihan == null) return true
            if (nama in pilihan) return true
            var induk = nama.substringBeforeLast('/', "")
            while (induk.isNotEmpty()) {
                if (induk in pilihan) return true
                induk = induk.substringBeforeLast('/', "")
            }
            return false
        }

        try {
            val p = try {
                buka(arsip, sandi)
            } catch (e: PasswordRequiredException) {
                throw SandiDiperlukan()
            } catch (e: ZipException) {
                throw terjemahZip(e, sandi)
            } catch (e: com.github.junrar.exception.RarException) {
                throw terjemahRar(e, sandi)
            }
            p.use { pen ->
                if (streaming) {
                    k.byteTotal = arsip.length()
                } else if (pen.totalByte >= 0) {
                    k.byteTotal = pen.totalByte
                    if (pen.totalByte > tujuan.usableSpace) {
                        throw GagalOperasi("Ruang tidak cukup. Perlu ${formatUkuran(pen.totalByte)}, sisa ${formatUkuran(tujuan.usableSpace)}")
                    }
                }
                pen.jalan { e, isi ->
                    if (k.batal) throw DibatalkanArsip()
                    if (!termasuk(e.nama)) return@jalan
                    val sasaranAsal = File(tujuan, e.nama)
                    val sasaranKanon = try { sasaranAsal.canonicalFile } catch (x: IOException) { sasaranAsal.absoluteFile }
                    if (!sasaranKanon.path.startsWith(dasar.path + File.separator)) {
                        gagal.add("${e.nama}: dilewati karena lokasinya di luar folder tujuan")
                        return@jalan
                    }
                    k.nama = e.namaBerkas
                    if (e.folder) {
                        if (!sasaranAsal.isDirectory && !sasaranAsal.mkdirs()) throw IOException("Folder tidak bisa dibuat: ${e.nama}")
                        if (!e.nama.contains('/')) dibuat.add(sasaranAsal)
                        return@jalan
                    }
                    val induk = sasaranAsal.parentFile
                    if (induk != null && !induk.isDirectory && !induk.mkdirs()) throw IOException("Folder tidak bisa dibuat: ${induk.name}")
                    val file = if (induk != null) OperasiBerkas.namaBebas(induk, sasaranAsal.name) else sasaranAsal
                    var utuh = false
                    try {
                        BufferedOutputStream(FileOutputStream(file), PENYANGGA).use { keluar ->
                            val hitung = object : OutputStream() {
                                override fun write(b: Int) {
                                    if (k.batal) throw DibatalkanArsip()
                                    keluar.write(b)
                                    if (!streaming) k.byteSelesai++
                                }

                                override fun write(b: ByteArray, off: Int, len: Int) {
                                    if (k.batal) throw DibatalkanArsip()
                                    keluar.write(b, off, len)
                                    if (!streaming) k.byteSelesai += len
                                }
                            }
                            isi.salinKe(hitung)
                        }
                        utuh = true
                    } finally {
                        if (!utuh) file.delete()
                    }
                    if (e.ubah > 0) file.setLastModified(e.ubah)
                    k.berkasSelesai++
                    berhasil++
                    if (!e.nama.contains('/')) dibuat.add(file)
                }
            }
        } catch (e: DibatalkanArsip) {
            dibatalkan = true
        } catch (e: SandiDiperlukan) {
            throw e
        } catch (e: SandiSalah) {
            throw e
        } catch (e: GagalOperasi) {
            throw e
        } catch (e: PasswordRequiredException) {
            throw SandiDiperlukan()
        } catch (e: ZipException) {
            if (k.batal) dibatalkan = true else throw terjemahZip(e, sandi)
        } catch (e: com.github.junrar.exception.RarException) {
            if (k.batal) dibatalkan = true else throw terjemahRar(e, sandi)
        } catch (e: IOException) {
            if (k.batal) dibatalkan = true
            else if (sandi != null && format == FormatArsip.SEVENZ) throw SandiSalah()
            else throw ArsipRusak(e.message ?: "Arsip rusak atau terpotong")
        }
        return HasilOperasi(berhasil, gagal, dibatalkan, dibuat.toList())
    }

    // ---------- Penelusur tiap format ----------

    /**
     * Membuka ZIP dengan nama berkas dibaca sebagai UTF-8 (pembuat ZIP di Linux, Mac, dan Android umumnya
     * tidak menandai UTF-8). Kalau hasilnya berisi karakter rusak, dibaca ulang dengan Cp437 seperti ZIP lama.
     */
    private fun bukaZip(arsip: File, sandi: CharArray?): ZipFile {
        fun buat(cs: java.nio.charset.Charset): ZipFile {
            val z = if (sandi != null) ZipFile(arsip, sandi) else ZipFile(arsip)
            z.charset = cs
            return z
        }
        val utf = buat(Charsets.UTF_8)
        if (utf.fileHeaders.none { it.fileName?.contains('\uFFFD') == true }) return utf
        utf.close()
        return buat(java.nio.charset.Charset.forName("Cp437"))
    }

    private class PenelusurZip(private val arsip: File, private val sandi: CharArray?) : Penelusur() {
        private val zf: ZipFile = bukaZip(arsip, sandi)

        override val totalByte: Long
            get() = zf.fileHeaders.filter { !it.isDirectory }.sumOf { it.uncompressedSize.coerceAtLeast(0L) }

        override fun jalan(tiap: (EntriArsip, IsiEntri) -> Unit) {
            if (!zf.isValidZipFile) throw ArsipRusak("Bukan berkas ZIP yang sah atau berkasnya rusak")
            for (h in zf.fileHeaders) {
                val e = entri(h.fileName, h.isDirectory, h.uncompressedSize, h.lastModifiedTimeEpoch, h.isEncrypted) ?: continue
                tiap(e, IsiEntri { keluar ->
                    if (h.isEncrypted && sandi == null) throw SandiDiperlukan()
                    zf.getInputStream(h).use { masuk ->
                        val buf = ByteArray(PENYANGGA)
                        while (true) {
                            val n = masuk.read(buf)
                            if (n < 0) break
                            keluar.write(buf, 0, n)
                        }
                    }
                })
            }
        }

        override fun close() {
            zf.close()
        }
    }

    private class PenelusurSevenZ(arsip: File, sandi: CharArray?) : Penelusur() {
        private val sz: SevenZFile = if (sandi != null) SevenZFile(arsip, sandi) else SevenZFile(arsip)

        override val totalByte: Long
            get() = sz.entries.filter { !it.isDirectory }.sumOf { it.size.coerceAtLeast(0L) }

        override fun jalan(tiap: (EntriArsip, IsiEntri) -> Unit) {
            while (true) {
                val h: SevenZArchiveEntry = sz.nextEntry ?: break
                if (h.isAntiItem) continue
                val ubah = if (h.hasLastModifiedDate) h.lastModifiedDate.time else 0L
                val e = entri(h.name ?: continue, h.isDirectory, h.size, ubah, false) ?: continue
                tiap(e, IsiEntri { keluar ->
                    val buf = ByteArray(PENYANGGA)
                    while (true) {
                        val n = sz.read(buf)
                        if (n < 0) break
                        keluar.write(buf, 0, n)
                    }
                })
            }
        }

        override fun close() {
            sz.close()
        }
    }

    private class PenelusurRar(private val arsip: File, private val sandi: CharArray?) : Penelusur() {
        private val rar: Archive = Archive(arsip, sandi?.let { String(it) })

        override val totalByte: Long
            get() = rar.fileHeaders.filter { !it.isDirectory }.sumOf { it.fullUnpackSize.coerceAtLeast(0L) }

        override fun jalan(tiap: (EntriArsip, IsiEntri) -> Unit) {
            // Nama berkas ikut dienkripsi: tanpa kata sandi daftar kosong dan tidak ada galat, jadi periksa sendiri
            if (sandi == null && rar.isEncrypted) throw SandiDiperlukan()
            for (h in rar.fileHeaders) {
                val nama = h.fileName ?: continue
                val e = entri(nama, h.isDirectory, h.fullUnpackSize, h.mTime?.time ?: 0L, h.isEncrypted) ?: continue
                tiap(e, IsiEntri { keluar ->
                    if (h.isEncrypted && sandi == null) throw SandiDiperlukan()
                    rar.extractFile(h, keluar)
                })
            }
        }

        override fun close() {
            rar.close()
        }
    }

    private class PenelusurTar(private val arsip: File, private val format: FormatArsip) : Penelusur() {
        private var masuk: InputStream? = null

        override fun jalan(tiap: (EntriArsip, IsiEntri) -> Unit) {
            val dasar = BufferedInputStream(FileInputStream(arsip), PENYANGGA)
            masuk = dasar
            val dekompresi: InputStream = when (format) {
                FormatArsip.TARGZ -> GzipCompressorInputStream(dasar, true)
                FormatArsip.TARBZ2 -> BZip2CompressorInputStream(dasar, true)
                FormatArsip.TARXZ -> XZCompressorInputStream(dasar, true)
                FormatArsip.TARLZ4 -> FramedLZ4CompressorInputStream(dasar)
                FormatArsip.TARZST -> ZstdInputStream(dasar)
                else -> dasar
            }
            val tar = TarArchiveInputStream(dekompresi)
            while (true) {
                val h: TarArchiveEntry = tar.nextTarEntry ?: break
                if (h.isSymbolicLink || h.isLink) continue
                if (!h.isDirectory && !h.isFile) continue
                val e = entri(h.name, h.isDirectory, h.size, h.modTime?.time ?: 0L, false) ?: continue
                tiap(e, IsiEntri { keluar ->
                    val buf = ByteArray(PENYANGGA)
                    while (true) {
                        val n = tar.read(buf)
                        if (n < 0) break
                        keluar.write(buf, 0, n)
                    }
                })
            }
        }

        override fun close() {
            masuk?.close()
        }
    }

    /** Satu berkas yang dimampatkan sendirian: .gz, .bz2, atau .xz. */
    private class PenelusurTunggal(private val arsip: File, private val format: FormatArsip) : Penelusur() {
        override fun jalan(tiap: (EntriArsip, IsiEntri) -> Unit) {
            val nama = namaPokok(arsip.name)
            val e = entri(nama, false, -1L, arsip.lastModified(), false) ?: return
            tiap(e, IsiEntri { keluar ->
                val dasar = BufferedInputStream(FileInputStream(arsip), PENYANGGA)
                dasar.use {
                    val s: InputStream = when (format) {
                        FormatArsip.GZ -> GzipCompressorInputStream(it, true)
                        FormatArsip.BZ2 -> BZip2CompressorInputStream(it, true)
                        else -> XZCompressorInputStream(it, true)
                    }
                    val buf = ByteArray(PENYANGGA)
                    while (true) {
                        val n = s.read(buf)
                        if (n < 0) break
                        keluar.write(buf, 0, n)
                    }
                }
            })
        }

        override fun close() {}
    }

    // ---------- Buat arsip ----------

    private val SUDAH_MAMPAT = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "heic", "mp4", "mkv", "avi", "mov", "3gp", "webm", "m4v",
        "mp3", "m4a", "aac", "ogg", "opus", "flac", "zip", "rar", "7z", "gz", "bz2", "xz", "apk", "jar", "pdf",
    )

    private interface Penulis {
        fun folder(nama: String, f: File)
        fun berkas(nama: String, f: File, k: Kemajuan)
    }

    private fun tautan(f: File): Boolean = try {
        Files.isSymbolicLink(f.toPath())
    } catch (e: Exception) {
        false
    }

    private fun tambahPohon(f: File, nama: String, p: Penulis, k: Kemajuan, kecuali: File) {
        if (k.batal) throw DibatalkanArsip()
        if (tautan(f)) return
        if (f.absoluteFile == kecuali.absoluteFile) return
        if (f.isDirectory) {
            p.folder(nama, f)
            val isi = f.listFiles() ?: throw IOException("Folder tidak bisa dibaca: ${f.name}")
            for (a in isi.sortedBy { it.name }) tambahPohon(a, "$nama/${a.name}", p, k, kecuali)
        } else {
            k.nama = f.name
            p.berkas(nama, f, k)
        }
    }

    private fun salinIsi(f: File, keluar: OutputStream, k: Kemajuan) {
        FileInputStream(f).use { masuk ->
            val buf = ByteArray(PENYANGGA)
            while (true) {
                if (k.batal) throw DibatalkanArsip()
                val n = masuk.read(buf)
                if (n < 0) break
                keluar.write(buf, 0, n)
                k.byteSelesai += n
            }
        }
        k.berkasSelesai++
    }

    /**
     * Membuat arsip [format] dari [sumber] ke berkas [hasil]. Kata sandi hanya untuk ZIP (enkripsi AES-256).
     * Kalau gagal atau dibatalkan, berkas arsip yang setengah jadi dihapus.
     */
    fun buat(format: FormatArsip, sumber: List<File>, hasil: File, sandi: CharArray?, k: Kemajuan): HasilOperasi {
        if (!format.bisaDibuat) throw GagalOperasi("Format ${format.label} belum bisa dibuat, hanya dibuka")
        if (sandi != null && format != FormatArsip.ZIP) throw GagalOperasi("Kata sandi hanya tersedia untuk ZIP")
        if (sandi != null && sandi.isEmpty()) throw GagalOperasi("Kata sandi tidak boleh kosong")
        val induk = hasil.absoluteFile.parentFile ?: throw GagalOperasi("Lokasi arsip tidak jelas")
        if (!induk.isDirectory || !induk.canWrite()) throw GagalOperasi("Folder tujuan tidak bisa ditulis")
        val (byte, jumlah) = OperasiBerkas.hitung(sumber)
        k.byteTotal = byte
        k.berkasTotal = jumlah
        if (byte > induk.usableSpace) {
            throw GagalOperasi("Ruang tidak cukup. Perlu sekitar ${formatUkuran(byte)}, sisa ${formatUkuran(induk.usableSpace)}")
        }
        var selesai = false
        try {
            when (format) {
                FormatArsip.ZIP -> if (sandi == null) buatZip(sumber, hasil, k) else buatZipSandi(sumber, hasil, sandi, k)
                FormatArsip.SEVENZ -> buatSevenZ(sumber, hasil, k)
                FormatArsip.TAR, FormatArsip.TARGZ, FormatArsip.TARBZ2, FormatArsip.TARXZ, FormatArsip.TARLZ4, FormatArsip.TARZST ->
                    buatTar(sumber, hasil, format, k)
                else -> throw GagalOperasi("Format tidak didukung")
            }
            selesai = true
        } catch (e: DibatalkanArsip) {
            return HasilOperasi(0, emptyList(), true, emptyList())
        } catch (e: ZipException) {
            if (k.batal) return HasilOperasi(0, emptyList(), true, emptyList())
            throw GagalOperasi(e.message ?: "Arsip gagal dibuat")
        } catch (e: IOException) {
            if (k.batal) return HasilOperasi(0, emptyList(), true, emptyList())
            throw GagalOperasi(e.message ?: "Arsip gagal dibuat")
        } finally {
            if (!selesai) hasil.delete()
        }
        return HasilOperasi(1, emptyList(), false, listOf(hasil))
    }

    private fun buatZip(sumber: List<File>, hasil: File, k: Kemajuan) {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(hasil), PENYANGGA)).use { z ->
            val p = object : Penulis {
                override fun folder(nama: String, f: File) {
                    val e = ZipEntry("$nama/")
                    e.time = f.lastModified()
                    z.putNextEntry(e)
                    z.closeEntry()
                }

                override fun berkas(nama: String, f: File, k: Kemajuan) {
                    val e = ZipEntry(nama)
                    e.time = f.lastModified()
                    z.setLevel(if (Kategori.ekstensiDari(f.name) in SUDAH_MAMPAT) Deflater.NO_COMPRESSION else Deflater.DEFAULT_COMPRESSION)
                    z.putNextEntry(e)
                    salinIsi(f, z, k)
                    z.closeEntry()
                }
            }
            for (s in sumber) tambahPohon(s, s.name, p, k, hasil)
        }
    }

    /** ZIP dengan enkripsi AES-256 lewat zip4j. Kemajuan dibaca dari ProgressMonitor di thread terpisah. */
    private fun buatZipSandi(sumber: List<File>, hasil: File, sandi: CharArray, k: Kemajuan) {
        val zf = ZipFile(hasil, sandi)
        val par = ZipParameters().apply {
            compressionMethod = CompressionMethod.DEFLATE
            compressionLevel = CompressionLevel.NORMAL
            isEncryptFiles = true
            encryptionMethod = EncryptionMethod.AES
            aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
        }
        val pm: ProgressMonitor = zf.progressMonitor
        zf.isRunInThread = false
        var jalan = true
        var dasar = 0L
        val pengawas = Thread {
            while (jalan) {
                if (k.batal) pm.isCancelAllTasks = true
                k.byteSelesai = dasar + pm.workCompleted
                pm.fileName?.let { k.nama = File(it).name }
                try {
                    Thread.sleep(80)
                } catch (e: InterruptedException) {
                    break
                }
            }
        }
        pengawas.isDaemon = true
        pengawas.start()
        try {
            for (s in sumber) {
                if (k.batal) throw DibatalkanArsip()
                if (tautan(s)) continue
                if (s.isDirectory) zf.addFolder(s, par) else zf.addFile(s, par)
                dasar += OperasiBerkas.hitung(listOf(s)).first
            }
        } finally {
            jalan = false
            pengawas.interrupt()
            zf.close()
        }
        if (k.batal) throw DibatalkanArsip()
        k.byteSelesai = k.byteTotal
    }

    private fun buatSevenZ(sumber: List<File>, hasil: File, k: Kemajuan) {
        SevenZOutputFile(hasil).use { s7 ->
            val p = object : Penulis {
                override fun folder(nama: String, f: File) {
                    val e = s7.createArchiveEntry(f, "$nama/")
                    s7.putArchiveEntry(e)
                    s7.closeArchiveEntry()
                }

                override fun berkas(nama: String, f: File, k: Kemajuan) {
                    val e = s7.createArchiveEntry(f, nama)
                    s7.putArchiveEntry(e)
                    val keluar = object : OutputStream() {
                        override fun write(b: Int) = s7.write(b)
                        override fun write(b: ByteArray, off: Int, len: Int) = s7.write(b, off, len)
                    }
                    salinIsi(f, keluar, k)
                    s7.closeArchiveEntry()
                }
            }
            for (s in sumber) tambahPohon(s, s.name, p, k, hasil)
            s7.finish()
        }
    }

    private fun buatTar(sumber: List<File>, hasil: File, format: FormatArsip, k: Kemajuan) {
        val keluar: OutputStream = bungkus(format, BufferedOutputStream(FileOutputStream(hasil), PENYANGGA))
        TarArchiveOutputStream(keluar).use { t ->
            t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            t.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
            val p = object : Penulis {
                override fun folder(nama: String, f: File) {
                    val e = TarArchiveEntry(f, nama)
                    t.putArchiveEntry(e)
                    t.closeArchiveEntry()
                }

                override fun berkas(nama: String, f: File, k: Kemajuan) {
                    val e = TarArchiveEntry(f, nama)
                    t.putArchiveEntry(e)
                    salinIsi(f, t, k)
                    t.closeArchiveEntry()
                }
            }
            for (s in sumber) tambahPohon(s, s.name, p, k, hasil)
            t.finish()
        }
    }

    /** Membungkus keluaran tar dengan pemampatan sesuai format. TAR polos tidak dimampatkan. */
    private fun bungkus(format: FormatArsip, dasar: OutputStream): OutputStream = when (format) {
        FormatArsip.TARGZ -> GzipCompressorOutputStream(dasar)
        FormatArsip.TARBZ2 -> BZip2CompressorOutputStream(dasar)
        FormatArsip.TARXZ -> XZCompressorOutputStream(dasar)
        FormatArsip.TARLZ4 -> FramedLZ4CompressorOutputStream(dasar)
        FormatArsip.TARZST -> ZstdOutputStream(dasar)
        else -> dasar
    }

    // ---------- Bagian (multi-part) ----------

    private val POLA_BAGIAN = Regex("^(.+)\\.(\\d{3})$")

    /** Nama bagian ke-[nomor] dari [dasar]: laporan.7z.001, laporan.7z.002, dan seterusnya. */
    fun namaBagian(dasar: String, nomor: Int): String = "%s.%03d".format(dasar, nomor)

    /**
     * Memotong [arsip] menjadi bagian sebesar [ukuran] byte: laporan.7z.001, .002, dan seterusnya.
     * Arsip asli dihapus hanya setelah semua bagian tertulis. Kalau gagal atau dibatalkan, bagian yang sudah jadi dihapus.
     */
    fun pisah(arsip: File, ukuran: Long, k: Kemajuan): List<File> {
        val induk = arsip.absoluteFile.parentFile ?: throw GagalOperasi("Lokasi arsip tidak jelas")
        val bagian = ArrayList<File>()
        var berhasil = false
        k.byteTotal = arsip.length()
        try {
            FileInputStream(arsip).use { masuk ->
                val buf = ByteArray(PENYANGGA)
                var nomor = 1
                var habis = false
                while (!habis) {
                    val f = File(induk, namaBagian(arsip.name, nomor))
                    bagian.add(f)
                    var tertulis = 0L
                    BufferedOutputStream(FileOutputStream(f), PENYANGGA).use { keluar ->
                        while (tertulis < ukuran) {
                            if (k.batal) throw DibatalkanArsip()
                            val n = masuk.read(buf, 0, minOf(buf.size.toLong(), ukuran - tertulis).toInt())
                            if (n < 0) {
                                habis = true
                                break
                            }
                            keluar.write(buf, 0, n)
                            tertulis += n
                            k.byteSelesai += n
                        }
                    }
                    if (tertulis == 0L) {
                        f.delete()
                        bagian.removeAt(bagian.size - 1)
                    }
                    nomor++
                }
            }
            if (bagian.isEmpty()) throw GagalOperasi("Arsip kosong, tidak ada yang bisa dipisah")
            if (!arsip.delete()) throw IOException("Arsip asli tidak bisa dihapus setelah dipisah")
            berhasil = true
            return bagian
        } finally {
            if (!berhasil) bagian.forEach { it.delete() }
        }
    }

    /**
     * Kalau [arsip] adalah salah satu bagian (berakhiran .001, .002, dan seterusnya), menggabungkan semua bagian
     * ke [folder] dan mengembalikan berkas gabungannya. Kalau bukan bagian, [arsip] dikembalikan apa adanya.
     * Semua bagian diperiksa dulu: kalau ada yang hilang, tidak ada yang ditulis.
     */
    fun siapkanBagian(arsip: File, folder: File): File {
        val cocok = POLA_BAGIAN.find(arsip.name) ?: return arsip
        val dasar = cocok.groupValues[1]
        val induk = arsip.absoluteFile.parentFile ?: throw GagalOperasi("Lokasi arsip tidak jelas")
        val daftar = ArrayList<File>()
        var nomor = 1
        while (File(induk, namaBagian(dasar, nomor)).isFile) {
            daftar.add(File(induk, namaBagian(dasar, nomor)))
            nomor++
        }
        if (daftar.isEmpty()) throw GagalOperasi("Bagian pertama ${namaBagian(dasar, 1)} tidak ditemukan")
        for (n in nomor + 1..nomor + 50) {
            if (File(induk, namaBagian(dasar, n)).isFile) {
                throw GagalOperasi("Bagian ${"%03d".format(nomor)} hilang. Ekstraksi dibatalkan sebelum menulis apa pun")
            }
        }
        val total = daftar.sumOf { it.length() }
        folder.mkdirs()
        if (total > folder.usableSpace) throw GagalOperasi("Ruang tidak cukup untuk menggabung bagian. Perlu ${formatUkuran(total)}")
        val gabungan = File(folder, dasar)
        try {
            BufferedOutputStream(FileOutputStream(gabungan), PENYANGGA).use { keluar ->
                val buf = ByteArray(PENYANGGA)
                for (b in daftar) {
                    FileInputStream(b).use { masuk ->
                        while (true) {
                            val n = masuk.read(buf)
                            if (n < 0) break
                            keluar.write(buf, 0, n)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            gabungan.delete()
            throw e
        }
        return gabungan
    }

    // ---------- Ubah isi arsip ----------

    /**
     * Menambah berkas ke folder [folderDalam] di dalam arsip, dan menghapus entri di [hapus] beserta isinya.
     * ZIP diubah di tempat lewat zip4j. Format lain ditulis ulang ke berkas sementara, lalu menggantikan arsip asli
     * setelah berhasil, jadi arsip asli tetap utuh kalau gagal atau dibatalkan.
     */
    fun ubahIsi(arsip: File, sandi: CharArray?, tambah: List<File>, folderDalam: String, hapus: Set<String>, k: Kemajuan): HasilOperasi {
        val format = formatDari(arsip.name) ?: throw GagalOperasi("Format arsip ini belum didukung")
        if (format == FormatArsip.RAR) throw GagalOperasi("Arsip RAR hanya bisa dibaca, belum bisa diubah")
        if (format != FormatArsip.ZIP && sandi != null) throw GagalOperasi("Arsip terenkripsi hanya bisa diubah untuk ZIP")
        return try {
            if (format == FormatArsip.ZIP) {
                ubahZip(arsip, sandi, tambah, folderDalam, hapus, k)
            } else {
                tulisUlang(arsip, format, tambah, folderDalam, hapus, k)
            }
            HasilOperasi(1, emptyList(), false, listOf(arsip))
        } catch (e: DibatalkanArsip) {
            HasilOperasi(0, emptyList(), true, emptyList())
        }
    }

    private fun ubahZip(arsip: File, sandi: CharArray?, tambah: List<File>, folderDalam: String, hapus: Set<String>, k: Kemajuan) {
        val zf = try {
            if (sandi != null) ZipFile(arsip, sandi) else ZipFile(arsip)
        } catch (e: ZipException) {
            throw terjemahZip(e, sandi)
        }
        zf.isRunInThread = false
        try {
            val terenkripsi = zf.fileHeaders.any { it.isEncrypted }
            val buang = zf.fileHeaders.map { it.fileName }.filter { n -> hapus.any { h -> n == h || n.startsWith("$h/") } }
            if (buang.isNotEmpty()) zf.removeFiles(buang)
            for (f in tambah) {
                if (k.batal) throw DibatalkanArsip()
                k.nama = f.name
                val p = ZipParameters()
                p.compressionMethod = CompressionMethod.DEFLATE
                p.compressionLevel = CompressionLevel.NORMAL
                if (terenkripsi) {
                    p.isEncryptFiles = true
                    p.encryptionMethod = EncryptionMethod.AES
                    p.aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                }
                if (folderDalam.isNotEmpty()) {
                    if (f.isDirectory) {
                        p.rootFolderNameInZip = folderDalam
                    } else {
                        p.fileNameInZip = "$folderDalam/${f.name}"
                    }
                }
                if (f.isDirectory) zf.addFolder(f, p) else zf.addFile(f, p)
            }
        } catch (e: ZipException) {
            throw GagalOperasi(e.message ?: "Arsip ZIP gagal diubah")
        } finally {
            zf.close()
        }
    }

    private fun tulisUlang(arsip: File, format: FormatArsip, tambah: List<File>, folderDalam: String, hapus: Set<String>, k: Kemajuan) {
        val induk = arsip.absoluteFile.parentFile ?: throw GagalOperasi("Lokasi arsip tidak jelas")
        val sementara = File(induk, ".${arsip.name}.ubah")
        val cadangan = File(induk, ".${arsip.name}.lama")
        sementara.delete()
        cadangan.delete()
        val (bytesTambah, _) = OperasiBerkas.hitung(tambah)
        val perlu = arsip.length() + bytesTambah
        if (perlu > induk.usableSpace) throw GagalOperasi("Ruang tidak cukup untuk menulis ulang arsip. Perlu sekitar ${formatUkuran(perlu)}")
        k.byteTotal = arsip.length()
        var sukses = false
        try {
            val w: Tulis = if (format == FormatArsip.SEVENZ) TulisSevenZ(sementara) else TulisTar(format, sementara)
            try {
                buka(arsip, null).use { pen ->
                    pen.jalan { e, isi ->
                        if (k.batal) throw DibatalkanArsip()
                        if (hapus.any { h -> e.nama == h || e.nama.startsWith("$h/") }) return@jalan
                        k.nama = e.namaBerkas
                        if (e.folder) {
                            w.folder(e.nama, e.ubah)
                        } else {
                            w.berkas(e.nama, e.ukuran, e.ubah) { keluar -> isi.salinKe(keluar) }
                        }
                    }
                }
                for (f in tambah) {
                    tambahKeTulis(f, if (folderDalam.isEmpty()) f.name else "$folderDalam/${f.name}", w, k)
                }
            } finally {
                w.close()
            }
            if (!arsip.renameTo(cadangan)) throw IOException("Arsip asli tidak bisa diganti")
            if (!sementara.renameTo(arsip)) {
                cadangan.renameTo(arsip)
                throw IOException("Arsip baru tidak bisa dipasang. Arsip asli dikembalikan")
            }
            cadangan.delete()
            sukses = true
        } finally {
            if (!sukses) sementara.delete()
        }
    }

    private fun tambahKeTulis(f: File, nama: String, w: Tulis, k: Kemajuan) {
        if (k.batal) throw DibatalkanArsip()
        if (tautan(f)) return
        if (f.isDirectory) {
            w.folder(nama, f.lastModified())
            val isi = f.listFiles() ?: throw IOException("Folder tidak bisa dibaca: ${f.name}")
            for (a in isi.sortedBy { it.name }) tambahKeTulis(a, "$nama/${a.name}", w, k)
        } else {
            k.nama = f.name
            w.berkas(nama, f.length(), f.lastModified()) { keluar -> salinIsi(f, keluar, k) }
        }
    }

    /** Penulis untuk penulisan ulang arsip: entri folder dan berkas, dengan isi lewat callback. */
    private interface Tulis : AutoCloseable {
        fun folder(nama: String, ubah: Long)
        fun berkas(nama: String, ukuran: Long, ubah: Long, isi: (OutputStream) -> Unit)
    }

    private class TulisTar(format: FormatArsip, hasil: File) : Tulis {
        private val t: TarArchiveOutputStream = TarArchiveOutputStream(bungkus(format, BufferedOutputStream(FileOutputStream(hasil), PENYANGGA)))

        init {
            t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            t.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
        }

        override fun folder(nama: String, ubah: Long) {
            val e = TarArchiveEntry("$nama/")
            e.setModTime(Date(ubah))
            t.putArchiveEntry(e)
            t.closeArchiveEntry()
        }

        override fun berkas(nama: String, ukuran: Long, ubah: Long, isi: (OutputStream) -> Unit) {
            val e = TarArchiveEntry(nama)
            e.setSize(ukuran)
            e.setModTime(Date(ubah))
            t.putArchiveEntry(e)
            isi(t)
            t.closeArchiveEntry()
        }

        override fun close() {
            t.finish()
            t.close()
        }
    }

    private class TulisSevenZ(hasil: File) : Tulis {
        private val s7 = SevenZOutputFile(hasil)

        override fun folder(nama: String, ubah: Long) {
            val e = SevenZArchiveEntry()
            e.name = nama
            e.setDirectory(true)
            e.setHasStream(false)
            e.setLastModifiedDate(Date(ubah))
            s7.putArchiveEntry(e)
            s7.closeArchiveEntry()
        }

        override fun berkas(nama: String, ukuran: Long, ubah: Long, isi: (OutputStream) -> Unit) {
            val e = SevenZArchiveEntry()
            e.name = nama
            e.setDirectory(false)
            e.setHasStream(true)
            e.setSize(ukuran)
            e.setLastModifiedDate(Date(ubah))
            s7.putArchiveEntry(e)
            isi(object : OutputStream() {
                override fun write(b: Int) = s7.write(b)
                override fun write(b: ByteArray, off: Int, len: Int) = s7.write(b, off, len)
            })
            s7.closeArchiveEntry()
        }

        override fun close() {
            s7.finish()
            s7.close()
        }
    }
}

/** Keluaran yang dibuang, dipakai saat uji arsip hanya perlu membaca isinya. */
private object BuangKeluaran : OutputStream() {
    override fun write(b: Int) {}
    override fun write(b: ByteArray, off: Int, len: Int) {}
}
