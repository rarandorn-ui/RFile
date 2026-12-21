package com.bosmuda.backupapk

import jcifs.CIFSContext
import jcifs.CIFSException
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbAuthException
import jcifs.smb.SmbException
import jcifs.smb.SmbFile
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLEncoder
import java.util.Properties

/**
 * SMB/Samba (Windows, NAS, Samba) lewat jcifs-ng. Hanya SMB2 dan SMB3 (SMB1 sengaja dimatikan karena tidak aman).
 * Jalur diawali nama folder bersama (share): /data/foto/liburan.jpg. Jalur "/" menampilkan daftar folder bersama.
 * Kata sandi tidak bisa dicek kuncinya seperti SFTP; SMB memakai NTLM, jadi pakai hanya di jaringan yang dipercaya.
 */
class KlienSmb(private val s: Server, private val sandi: String) : KlienDasar() {

    private var konteks: CIFSContext? = null

    private fun url(jalur: String, folder: Boolean): String {
        val p = if (s.port > 0 && s.port != 445) ":${s.port}" else ""
        val bagian = JalurJauh.rapikan(jalur).split('/').filter { it.isNotEmpty() }
        val enc = bagian.joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        return "smb://${s.host}$p/" + enc + (if (folder && enc.isNotEmpty()) "/" else "")
    }

    private fun buatKonteks(): CIFSContext {
        val prop = Properties()
        prop.setProperty("jcifs.smb.client.minVersion", "SMB202")
        prop.setProperty("jcifs.smb.client.maxVersion", "SMB311")
        prop.setProperty("jcifs.smb.client.useSMB2Negotiation", "true")
        prop.setProperty("jcifs.resolveOrder", "DNS")
        prop.setProperty("jcifs.smb.client.connTimeout", "15000")
        prop.setProperty("jcifs.smb.client.responseTimeout", "30000")
        prop.setProperty("jcifs.smb.client.soTimeout", "35000")
        val dasar = BaseContext(PropertyConfiguration(prop))
        if (s.pengguna.isBlank()) return dasar.withGuestCrendentials()
        val domain: String
        val user: String
        if (s.pengguna.contains('\\')) {
            domain = s.pengguna.substringBefore('\\')
            user = s.pengguna.substringAfter('\\')
        } else {
            domain = ""
            user = s.pengguna
        }
        return dasar.withCredentials(NtlmPasswordAuthenticator(domain, user, sandi))
    }

    override fun sambung() {
        try {
            val k = buatKonteks()
            konteks = k
            // Dites dengan membuka folder awal, supaya kata sandi yang salah ketahuan sekarang
            val awal = folderAwal()
            SmbFile(url(awal, true), k).use { it.listFiles() }
        } catch (e: Exception) {
            tutupDiam()
            throw terjemah(e)
        }
    }

    private fun terjemah(e: Throwable): GagalJaringan {
        var t: Throwable? = e
        var n = 0
        while (t != null && n < 8) {
            if (t is SmbAuthException) return GagalJaringan("Pengguna atau kata sandi salah.", e)
            t = t.cause
            n++
        }
        val m = e.message.orEmpty()
        return GagalJaringan(
            when {
                m.contains("STATUS_LOGON_FAILURE", true) || m.contains("Logon failure", true) -> "Pengguna atau kata sandi salah."
                m.contains("STATUS_ACCESS_DENIED", true) || m.contains("Access is denied", true) -> "Server tidak mengizinkan tindakan ini (akses ditolak)."
                m.contains("STATUS_OBJECT_NAME_NOT_FOUND", true) || m.contains("STATUS_OBJECT_PATH_NOT_FOUND", true) ||
                    m.contains("cannot find", true) -> "Berkas atau folder tidak ditemukan di server."
                m.contains("STATUS_BAD_NETWORK_NAME", true) -> "Nama folder bersama (share) tidak ada di server itu."
                m.contains("STATUS_SHARING_VIOLATION", true) -> "Berkas sedang dipakai program lain di server."
                m.contains("STATUS_OBJECT_NAME_COLLISION", true) -> "Nama itu sudah dipakai di server."
                m.contains("STATUS_DISK_FULL", true) -> "Ruang di server penuh."
                m.contains("Failed to connect", true) || m.contains("Connection refused", true) || m.contains("Unable to connect", true) ->
                    "Tidak bisa tersambung. Cek alamat dan port, dan pastikan SMB2 atau SMB3 menyala di server."
                else -> pesanJaringan(e)
            },
            e,
        )
    }

    private fun tutupDiam() {
        try {
            konteks?.close()
        } catch (e: Exception) {
            // Sudah tertutup
        }
        konteks = null
    }

    override fun close() {
        tutupDiam()
    }

    private fun k(): CIFSContext = konteks ?: throw GagalJaringan("Belum tersambung ke server")

    private fun <T> jalankan(blok: () -> T): T {
        try {
            return blok()
        } catch (e: GagalJaringan) {
            throw e
        } catch (e: SmbException) {
            throw terjemah(e)
        } catch (e: CIFSException) {
            throw terjemah(e)
        } catch (e: IOException) {
            if (e.message == "dibatalkan") throw e
            throw terjemah(e)
        }
    }

    override fun folderAwal(): String {
        val f = s.folderAwal.trim()
        return if (f.isEmpty()) "/" else JalurJauh.rapikan(f)
    }

    override fun daftar(jalur: String): List<BerkasJauh> = jalankan {
        val akar = JalurJauh.rapikan(jalur) == "/"
        val hasil = ArrayList<BerkasJauh>()
        SmbFile(url(jalur, true), k()).use { dir ->
            for (f in dir.listFiles()) {
                val nama = f.name.trimEnd('/')
                if (nama.isEmpty() || nama == "." || nama == "..") continue
                if (akar && nama.endsWith("$")) continue
                val folder = akar || f.isDirectory
                hasil.add(
                    BerkasJauh(
                        nama, JalurJauh.gabung(jalur, nama), folder,
                        if (folder) 0L else f.length(), if (akar) 0L else f.lastModified(),
                    ),
                )
                f.close()
            }
        }
        hasil
    }

    override fun unduh(jalur: String, keluar: OutputStream, k: Kemajuan) {
        jalankan {
            SmbFile(url(jalur, false), k()).use { f ->
                f.inputStream.use { masuk -> salin(masuk, keluar, k) }
            }
        }
    }

    override fun unggah(masuk: InputStream, ukuran: Long, jalur: String, k: Kemajuan) {
        jalankan {
            SmbFile(url(jalur, false), k()).use { f ->
                f.outputStream.use { o -> salin(masuk, o, k) }
            }
        }
    }

    override fun buatFolder(jalur: String) {
        jalankan { SmbFile(url(jalur, true), k()).use { it.mkdir() } }
    }

    override fun hapusBerkas(jalur: String) {
        jalankan { SmbFile(url(jalur, false), k()).use { it.delete() } }
    }

    override fun hapusFolderKosong(jalur: String) {
        jalankan { SmbFile(url(jalur, true), k()).use { it.delete() } }
    }

    override fun ganti(dari: String, ke: String) {
        jalankan {
            val folder = SmbFile(url(dari, true), k()).use { it.isDirectory }
            SmbFile(url(dari, folder), k()).use { a ->
                SmbFile(url(ke, folder), k()).use { b -> a.renameTo(b) }
            }
        }
    }
}
