package com.bosmuda.backupapk

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Sesi brankas yang terbuka. Kunci utamanya hanya ada di memori dan dihapus saat [tutup]. */
class SesiBrankas internal constructor(internal val kunci: ByteArray) {
    @Volatile var terbuka: Boolean = true
        private set

    fun tutup() {
        terbuka = false
        kunci.fill(0)
    }
}

class PinSalah(val sisaSebelumKunci: Int) : Exception("PIN salah")
class BrankasTerkunci(val detik: Long) : Exception("Brankas terkunci sementara")
class BrankasRusak(pesan: String) : Exception(pesan)

/** Satu berkas di dalam brankas. [id] nama berkas terenkripsi, [nama] nama asli (boleh memuat folder). */
class ItemBrankas(val id: String, val nama: String, val ukuran: Long, val ubah: Long, val ditambahkan: Long) {
    val namaBerkas: String get() = nama.substringAfterLast('/')
}

/**
 * Brankas berkas terenkripsi.
 *
 * - PIN diubah dengan PBKDF2-HMAC-SHA256 menjadi kunci pembungkus, yang membuka kunci utama acak 256-bit.
 * - Tiap berkas punya kunci sendiri (HMAC dari kunci utama dan garam acak) dan dienkripsi AES-256-GCM per 1 MiB.
 *   Potongan terakhir ditandai, jadi berkas yang terpotong ketahuan.
 * - Nama asli, ukuran, dan tanggal disimpan terenkripsi di kepala berkas, bukan di nama berkasnya.
 * - Percobaan PIN salah dihitung. Tiap 5 kali salah, brankas terkunci sementara dengan jeda yang makin lama.
 *
 * Catatan jujur: PIN 6 angka hanya 1 juta kemungkinan. PBKDF2 membuat tiap tebakan lambat, tapi orang yang bisa
 * menyalin penyimpanan HP dan punya komputer kuat tetap bisa mencoba semuanya. Ini melindungi dari orang yang
 * meminjam HP, bukan dari serangan laboratorium.
 */
class BrankasEngine(
    private val folder: File,
    private val putaran: Int = 120_000,
    private val jam: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        private val MAGIC_BERKAS = byteArrayOf('R'.code.toByte(), 'F'.code.toByte(), 'V'.code.toByte(), '1'.code.toByte())
        private val MAGIC_KONFIG = byteArrayOf('R'.code.toByte(), 'F'.code.toByte(), 'C'.code.toByte(), '1'.code.toByte())
        private const val POTONGAN = 1024 * 1024
        private const val TAG = 16
        private const val AAD_KEPALA: Byte = 2
        private const val AAD_TENGAH: Byte = 0
        private const val AAD_AKHIR: Byte = 1
        private val CANARY = "RFile-brankas-ok".toByteArray()
        private val acak = SecureRandom()

        /** Jeda kunci (detik) setelah tiap kelipatan 5 kali salah. */
        fun jedaDetik(totalSalah: Int): Long = when {
            totalSalah < 5 -> 0L
            totalSalah < 10 -> 30L
            totalSalah < 15 -> 60L
            totalSalah < 20 -> 300L
            totalSalah < 25 -> 900L
            else -> 3600L
        }
    }

    private val berkasKonfig = File(folder, "konfigurasi.rfc")
    private val folderData = File(folder, "data")

    private class Konfig(
        var putaran: Int,
        var garam: ByteArray,
        var terbungkus: ByteArray,
        var canary: ByteArray,
        var totalSalah: Int,
        var kunciSampai: Long,
    )

    val sudahDibuat: Boolean get() = berkasKonfig.isFile

    // ---------- Kriptografi dasar ----------

    private fun kekPin(pin: CharArray, garam: ByteArray, putaran: Int): ByteArray {
        val spec = PBEKeySpec(pin, garam, putaran, 256)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun gcm(mode: Int, kunci: ByteArray, iv: ByteArray, aad: Byte?): Cipher {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(mode, SecretKeySpec(kunci, "AES"), GCMParameterSpec(128, iv))
        if (aad != null) c.updateAAD(byteArrayOf(aad))
        return c
    }

    private fun ivAcak(): ByteArray = ByteArray(12).also { acak.nextBytes(it) }

    private fun bungkus(kunci: ByteArray, data: ByteArray): ByteArray {
        val iv = ivAcak()
        return iv + gcm(Cipher.ENCRYPT_MODE, kunci, iv, null).doFinal(data)
    }

    private fun bukaBungkus(kunci: ByteArray, data: ByteArray): ByteArray {
        if (data.size < 12 + TAG) throw GeneralSecurityException("terlalu pendek")
        return gcm(Cipher.DECRYPT_MODE, kunci, data.copyOfRange(0, 12), null).doFinal(data, 12, data.size - 12)
    }

    private fun kunciBerkas(utama: ByteArray, garam: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(utama, "HmacSHA256"))
        mac.update("RFV1-berkas".toByteArray())
        mac.update(garam)
        return mac.doFinal()
    }

    private fun ivPotongan(n: Long): ByteArray {
        val iv = ByteArray(12)
        for (i in 0 until 8) iv[11 - i] = (n ushr (8 * i)).toByte()
        return iv
    }

    // ---------- Konfigurasi ----------

    private fun tulisKonfig(k: Konfig) {
        folder.mkdirs()
        val tmp = File(folder, "konfigurasi.rfc.tmp")
        FileOutputStream(tmp).use { fos ->
            val o = DataOutputStream(fos)
            o.write(MAGIC_KONFIG)
            o.writeInt(k.putaran)
            o.writeInt(k.garam.size); o.write(k.garam)
            o.writeInt(k.terbungkus.size); o.write(k.terbungkus)
            o.writeInt(k.canary.size); o.write(k.canary)
            o.writeInt(k.totalSalah)
            o.writeLong(k.kunciSampai)
            o.flush()
            fos.fd.sync()
        }
        if (!tmp.renameTo(berkasKonfig)) {
            berkasKonfig.delete()
            if (!tmp.renameTo(berkasKonfig)) throw IOException("Konfigurasi brankas tidak bisa disimpan")
        }
    }

    private fun bacaKonfig(): Konfig {
        try {
            DataInputStream(BufferedInputStream(FileInputStream(berkasKonfig))).use { i ->
                val m = ByteArray(4); i.readFully(m)
                if (!m.contentEquals(MAGIC_KONFIG)) throw BrankasRusak("Konfigurasi brankas tidak dikenali")
                val put = i.readInt()
                val garam = ByteArray(i.readInt().also { if (it !in 8..64) throw BrankasRusak("Konfigurasi rusak") }); i.readFully(garam)
                val terb = ByteArray(i.readInt().also { if (it !in 28..256) throw BrankasRusak("Konfigurasi rusak") }); i.readFully(terb)
                val can = ByteArray(i.readInt().also { if (it !in 28..256) throw BrankasRusak("Konfigurasi rusak") }); i.readFully(can)
                val salah = i.readInt()
                val sampai = i.readLong()
                if (put !in 1000..5_000_000) throw BrankasRusak("Konfigurasi rusak")
                return Konfig(put, garam, terb, can, salah, sampai)
            }
        } catch (e: EOFException) {
            throw BrankasRusak("Konfigurasi brankas terpotong")
        }
    }

    // ---------- Membuat dan membuka ----------

    /** Membuat brankas baru dengan [pin]. Gagal kalau sudah ada. */
    fun buat(pin: CharArray): SesiBrankas {
        if (sudahDibuat) throw IllegalStateException("Brankas sudah ada")
        val utama = ByteArray(32).also { acak.nextBytes(it) }
        val garam = ByteArray(16).also { acak.nextBytes(it) }
        val kek = kekPin(pin, garam, putaran)
        try {
            val k = Konfig(putaran, garam, bungkus(kek, utama), bungkus(utama, CANARY), 0, 0L)
            folderData.mkdirs()
            tulisKonfig(k)
        } finally {
            kek.fill(0)
        }
        return SesiBrankas(utama)
    }

    /** Detik sisa kunci sementara, atau 0. */
    fun sisaKunci(): Long {
        if (!sudahDibuat) return 0L
        val k = try { bacaKonfig() } catch (e: Exception) { return 0L }
        val sisaMs = k.kunciSampai - jam()
        return if (sisaMs <= 0L) 0L else (sisaMs + 999L) / 1000L
    }

    /** Membuka dengan PIN. Melempar [PinSalah], [BrankasTerkunci], atau [BrankasRusak]. */
    fun buka(pin: CharArray): SesiBrankas {
        val k = bacaKonfig()
        val sekarang = jam()
        if (k.kunciSampai > sekarang) throw BrankasTerkunci((k.kunciSampai - sekarang + 999) / 1000)
        val kek = kekPin(pin, k.garam, k.putaran)
        try {
            val utama = try {
                bukaBungkus(kek, k.terbungkus)
            } catch (e: GeneralSecurityException) {
                k.totalSalah++
                val jeda = if (k.totalSalah % 5 == 0) jedaDetik(k.totalSalah) else 0L
                if (jeda > 0) k.kunciSampai = jam() + jeda * 1000L
                tulisKonfig(k)
                if (jeda > 0) throw BrankasTerkunci(jeda)
                throw PinSalah(5 - k.totalSalah % 5)
            }
            if (k.totalSalah != 0 || k.kunciSampai != 0L) {
                k.totalSalah = 0
                k.kunciSampai = 0L
                tulisKonfig(k)
            }
            return SesiBrankas(utama)
        } finally {
            kek.fill(0)
        }
    }

    /** Membuka dengan kunci utama mentah (dari sidik jari). Mengembalikan null kalau kuncinya tidak cocok. */
    fun bukaDenganKunci(kunci: ByteArray): SesiBrankas? {
        val k = bacaKonfig()
        return try {
            if (!bukaBungkus(kunci, k.canary).contentEquals(CANARY)) null else SesiBrankas(kunci.copyOf())
        } catch (e: GeneralSecurityException) {
            null
        }
    }

    /** Salinan kunci utama untuk dibungkus oleh Keystore (sidik jari). Pemanggil wajib menghapusnya setelah dipakai. */
    fun kunciMentah(sesi: SesiBrankas): ByteArray = sesi.kunci.copyOf()

    fun ubahPin(sesi: SesiBrankas, pinBaru: CharArray) {
        val k = bacaKonfig()
        val garam = ByteArray(16).also { acak.nextBytes(it) }
        val kek = kekPin(pinBaru, garam, putaran)
        try {
            k.putaran = putaran
            k.garam = garam
            k.terbungkus = bungkus(kek, sesi.kunci)
            tulisKonfig(k)
        } finally {
            kek.fill(0)
        }
    }

    /** Menghapus seluruh brankas, termasuk berkas terenkripsi. Dipakai kalau PIN lupa. */
    fun hapusSemua() {
        folder.deleteRecursively()
    }

    // ---------- Berkas ----------

    private fun kepalaBerkas(sesi: SesiBrankas, garam: ByteArray, nama: String, ukuran: Long, ubah: Long): ByteArray {
        val bos = ByteArrayOutputStream()
        DataOutputStream(bos).use {
            it.writeUTF(nama)
            it.writeLong(ukuran)
            it.writeLong(ubah)
            it.writeLong(jam())
        }
        val kb = kunciBerkas(sesi.kunci, garam)
        try {
            return gcm(Cipher.ENCRYPT_MODE, kb, ivPotongan(-1L), AAD_KEPALA).doFinal(bos.toByteArray())
        } finally {
            kb.fill(0)
        }
    }

    private class Terbaca(val garam: ByteArray, val item: ItemBrankas, val kunciBerkas: ByteArray, val masukan: InputStream)

    private fun bacaKepala(sesi: SesiBrankas, f: File, bacaIsi: Boolean): Terbaca {
        if (!sesi.terbuka) throw IllegalStateException("Brankas sudah ditutup")
        val masuk = DataInputStream(BufferedInputStream(FileInputStream(f), 64 * 1024))
        try {
            val m = ByteArray(4); masuk.readFully(m)
            if (!m.contentEquals(MAGIC_BERKAS)) throw BrankasRusak("Bukan berkas brankas: ${f.name}")
            val garam = ByteArray(16); masuk.readFully(garam)
            val panjang = masuk.readUnsignedShort()
            val kepala = ByteArray(panjang); masuk.readFully(kepala)
            val kb = kunciBerkas(sesi.kunci, garam)
            val plain = try {
                gcm(Cipher.DECRYPT_MODE, kb, ivPotongan(-1L), AAD_KEPALA).doFinal(kepala)
            } catch (e: GeneralSecurityException) {
                kb.fill(0)
                throw BrankasRusak("Berkas brankas rusak atau kuncinya tidak cocok: ${f.name}")
            }
            val d = DataInputStream(ByteArrayInputStream(plain))
            val nama = d.readUTF()
            val ukuran = d.readLong()
            val ubah = d.readLong()
            val tambah = d.readLong()
            if (!bacaIsi) {
                masuk.close()
                kb.fill(0)
                return Terbaca(garam, ItemBrankas(f.name.removeSuffix(".rfv"), nama, ukuran, ubah, tambah), ByteArray(0), ByteArrayInputStream(ByteArray(0)))
            }
            return Terbaca(garam, ItemBrankas(f.name.removeSuffix(".rfv"), nama, ukuran, ubah, tambah), kb, masuk)
        } catch (e: EOFException) {
            masuk.close()
            throw BrankasRusak("Berkas brankas terpotong: ${f.name}")
        } catch (e: Exception) {
            masuk.close()
            throw e
        }
    }

    /** Daftar isi brankas. Berkas yang rusak dilaporkan lewat [rusak] dan tidak ikut daftar. */
    fun daftar(sesi: SesiBrankas, rusak: MutableList<String>? = null): List<ItemBrankas> {
        val hasil = ArrayList<ItemBrankas>()
        for (f in folderData.listFiles { x -> x.name.endsWith(".rfv") }.orEmpty()) {
            try {
                hasil.add(bacaKepala(sesi, f, false).item)
            } catch (e: BrankasRusak) {
                rusak?.add(f.name)
            } catch (e: IOException) {
                rusak?.add(f.name)
            }
        }
        return hasil.sortedBy { it.nama.lowercase() }
    }

    private fun tulisBerkas(sesi: SesiBrankas, sumber: File, nama: String, k: Kemajuan, tujuan: File): ByteArray {
        val garam = ByteArray(16).also { acak.nextBytes(it) }
        val md = MessageDigest.getInstance("SHA-256")
        val kb = kunciBerkas(sesi.kunci, garam)
        try {
            val kepala = kepalaBerkas(sesi, garam, nama, sumber.length(), sumber.lastModified())
            DataOutputStream(java.io.BufferedOutputStream(FileOutputStream(tujuan), 64 * 1024)).use { o ->
                o.write(MAGIC_BERKAS)
                o.write(garam)
                o.writeShort(kepala.size)
                o.write(kepala)
                FileInputStream(sumber).use { masuk ->
                    var buf = ByteArray(POTONGAN)
                    var berikut = ByteArray(POTONGAN)
                    var n = bacaPenuh(masuk, buf)
                    var indeks = 0L
                    while (true) {
                        if (k.batal) throw IOException("dibatalkan")
                        val nBerikut = if (n == POTONGAN) bacaPenuh(masuk, berikut) else 0
                        val terakhir = nBerikut == 0
                        md.update(buf, 0, n)
                        val c = gcm(Cipher.ENCRYPT_MODE, kb, ivPotongan(indeks), if (terakhir) AAD_AKHIR else AAD_TENGAH)
                        val sandi = c.doFinal(buf, 0, n)
                        o.writeInt(sandi.size)
                        o.write(sandi)
                        k.byteSelesai += n
                        if (terakhir) break
                        val tukar = buf
                        buf = berikut
                        berikut = tukar
                        n = nBerikut
                        indeks++
                    }
                }
                o.flush()
            }
        } finally {
            kb.fill(0)
        }
        return md.digest()
    }

    private fun bacaPenuh(masuk: InputStream, buf: ByteArray): Int {
        var t = 0
        while (t < buf.size) {
            val n = masuk.read(buf, t, buf.size - t)
            if (n < 0) break
            t += n
        }
        return t
    }

    /** Mendekripsi berkas brankas ke [keluar] dan mengembalikan SHA-256 isinya. Memeriksa keutuhan tiap potongan. */
    private fun bacaIsi(sesi: SesiBrankas, f: File, keluar: OutputStream?, k: Kemajuan?): ByteArray {
        val t = bacaKepala(sesi, f, true)
        val md = MessageDigest.getInstance("SHA-256")
        try {
            val masuk = DataInputStream(t.masukan)
            masuk.use {
                var indeks = 0L
                var panjang = bacaPanjang(masuk)
                if (panjang < 0) throw BrankasRusak("Berkas brankas tidak berisi data: ${f.name}")
                while (true) {
                    if (panjang < TAG || panjang > POTONGAN + TAG) throw BrankasRusak("Berkas brankas rusak: ${f.name}")
                    val sandi = ByteArray(panjang)
                    masuk.readFully(sandi)
                    val berikut = bacaPanjang(masuk)
                    val terakhir = berikut < 0
                    val plain = try {
                        gcm(Cipher.DECRYPT_MODE, t.kunciBerkas, ivPotongan(indeks), if (terakhir) AAD_AKHIR else AAD_TENGAH).doFinal(sandi)
                    } catch (e: GeneralSecurityException) {
                        throw BrankasRusak("Berkas brankas rusak atau terpotong: ${f.name}")
                    }
                    md.update(plain)
                    keluar?.write(plain)
                    if (k != null) {
                        if (k.batal) throw IOException("dibatalkan")
                        k.byteSelesai += plain.size
                    }
                    if (terakhir) break
                    panjang = berikut
                    indeks++
                }
            }
        } catch (e: EOFException) {
            throw BrankasRusak("Berkas brankas terpotong: ${f.name}")
        } finally {
            t.kunciBerkas.fill(0)
        }
        return md.digest()
    }

    /** Membaca awalan panjang potongan, atau -1 kalau sudah di ujung berkas. */
    private fun bacaPanjang(masuk: DataInputStream): Int {
        val b0 = masuk.read()
        if (b0 < 0) return -1
        val b1 = masuk.read(); val b2 = masuk.read(); val b3 = masuk.read()
        if (b1 < 0 || b2 < 0 || b3 < 0) throw EOFException()
        return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
    }

    private fun idBaru(): String {
        val b = ByteArray(16).also { acak.nextBytes(it) }
        return b.joinToString("") { String.format("%02x", it) }
    }

    /**
     * Memasukkan [sumber] ke brankas dengan nama [nama]. Hasilnya diperiksa dengan membaca ulang dan membandingkan
     * SHA-256. Berkas asli dihapus HANYA kalau [hapusAsli] dan pemeriksaan lolos.
     */
    fun masukkan(sesi: SesiBrankas, sumber: File, nama: String, hapusAsli: Boolean, k: Kemajuan): ItemBrankas {
        folderData.mkdirs()
        val id = idBaru()
        val tmp = File(folderData, "$id.tmp")
        val akhir = File(folderData, "$id.rfv")
        var ok = false
        try {
            k.nama = sumber.name
            val sebelum = tulisBerkas(sesi, sumber, nama, k, tmp)
            if (!tmp.renameTo(akhir)) throw IOException("Berkas brankas tidak bisa disimpan")
            val sesudah = bacaIsi(sesi, akhir, null, null)
            if (!MessageDigest.isEqual(sebelum, sesudah)) throw BrankasRusak("Pemeriksaan gagal: isi di brankas tidak sama dengan aslinya")
            ok = true
        } finally {
            tmp.delete()
            if (!ok) akhir.delete()
        }
        val item = bacaKepala(sesi, akhir, false).item
        k.berkasSelesai++
        if (hapusAsli && !sumber.delete()) {
            // Salinan aman sudah ada; berkas asli gagal dihapus akan dilaporkan oleh pemanggil
            throw GagalOperasi("Sudah masuk brankas, tapi berkas asli tidak bisa dihapus: ${sumber.name}")
        }
        return item
    }

    /** Mendekripsi ke [tujuan] (nama diberi nomor kalau bentrok). Brankas tidak diubah. */
    fun keluarkan(sesi: SesiBrankas, id: String, tujuanFolder: File, k: Kemajuan): File {
        val f = File(folderData, "$id.rfv")
        if (!f.isFile) throw BrankasRusak("Berkas tidak ada di brankas")
        val item = bacaKepala(sesi, f, false).item
        tujuanFolder.mkdirs()
        val sasaran = OperasiBerkas.namaBebas(tujuanFolder, item.namaBerkas)
        k.nama = item.namaBerkas
        var utuh = false
        try {
            FileOutputStream(sasaran).use { o ->
                java.io.BufferedOutputStream(o, 64 * 1024).use { b -> bacaIsi(sesi, f, b, k) }
            }
            utuh = true
        } finally {
            if (!utuh) sasaran.delete()
        }
        if (item.ubah > 0) sasaran.setLastModified(item.ubah)
        k.berkasSelesai++
        return sasaran
    }

    fun hapus(id: String): Boolean {
        if (!Regex("[0-9a-f]{32}").matches(id)) return false
        return File(folderData, "$id.rfv").delete()
    }
}
