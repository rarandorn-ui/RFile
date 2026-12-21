package com.bosmuda.backupapk

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * SFTP lewat JSch. Hanya kata sandi (belum kunci privat). Kunci server dipercaya pada sambungan pertama dengan
 * persetujuan pengguna, lalu dikunci: kalau berubah, sambungan ditolak sampai pengguna memutuskan.
 */
class KlienSftp(
    private val s: Server,
    private val sandi: String,
    private val percaya: PercayaKunci,
) : KlienDasar() {

    private var sesi: Session? = null
    private var kanal: ChannelSftp? = null
    private var rumah: String = "/"

    /** Mencatat apa yang dilihat saat pemeriksaan kunci server, supaya kegagalannya bisa dijelaskan. */
    private inner class Gudang : HostKeyRepository {
        @Volatile var terlihat: String? = null
        @Volatile var jenisKunci: String = "SSH"
        @Volatile var lama: String? = null
        @Volatile var status: Int = HostKeyRepository.NOT_INCLUDED

        override fun check(host: String?, key: ByteArray): Int {
            val sj = sidikJariSha256(key)
            terlihat = sj
            val tersimpan = percaya.ambil(s.id)
            lama = tersimpan
            status = when {
                tersimpan == null -> HostKeyRepository.NOT_INCLUDED
                tersimpan == sj -> HostKeyRepository.OK
                else -> HostKeyRepository.CHANGED
            }
            return status
        }

        override fun add(hostkey: HostKey?, ui: UserInfo?) {}
        override fun remove(host: String?, type: String?) {}
        override fun remove(host: String?, type: String?, key: ByteArray?) {}
        override fun getKnownHostsRepositoryID(): String = "rfile"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }

    private inner class Pengguna : UserInfo, UIKeyboardInteractive {
        override fun getPassphrase(): String? = null
        override fun getPassword(): String = sandi
        override fun promptPassword(message: String?): Boolean = true
        override fun promptPassphrase(message: String?): Boolean = false
        override fun promptYesNo(message: String?): Boolean = false
        override fun showMessage(message: String?) {}
        override fun promptKeyboardInteractive(
            destination: String?, name: String?, instruction: String?, prompt: Array<out String>?, echo: BooleanArray?,
        ): Array<String>? = if (prompt == null) null else Array(prompt.size) { sandi }
    }

    override fun sambung() {
        val gudang = Gudang()
        val jsch = JSch()
        jsch.hostKeyRepository = gudang
        try {
            val sesiBaru = jsch.getSession(s.pengguna, s.host, if (s.port > 0) s.port else 22)
            sesiBaru.setPassword(sandi)
            sesiBaru.userInfo = Pengguna()
            sesiBaru.setConfig("StrictHostKeyChecking", "yes")
            sesiBaru.setConfig("PreferredAuthentications", "password,keyboard-interactive")
            sesiBaru.setServerAliveInterval(15_000)
            sesiBaru.connect(15_000)
            sesi = sesiBaru
            val k = sesiBaru.openChannel("sftp") as ChannelSftp
            k.connect(15_000)
            kanal = k
            rumah = try {
                k.pwd()
            } catch (e: Exception) {
                "/"
            }
        } catch (e: JSchException) {
            tutupDiam()
            val sj = gudang.terlihat
            if (sj != null && gudang.status == HostKeyRepository.NOT_INCLUDED) throw KunciBaru(sj, gudang.jenisKunci)
            if (sj != null && gudang.status == HostKeyRepository.CHANGED) throw KunciBerubah(gudang.lama.orEmpty(), sj)
            throw GagalJaringan(pesanJaringan(e), e)
        }
    }

    private fun tutupDiam() {
        try {
            kanal?.disconnect()
        } catch (e: Exception) {
            // Sudah tertutup
        }
        try {
            sesi?.disconnect()
        } catch (e: Exception) {
            // Sudah tertutup
        }
        kanal = null
        sesi = null
    }

    override fun close() {
        tutupDiam()
    }

    private fun ch(): ChannelSftp = kanal ?: throw GagalJaringan("Belum tersambung ke server")

    private fun <T> jalankan(blok: () -> T): T {
        try {
            return blok()
        } catch (e: SftpException) {
            throw GagalJaringan(
                when (e.id) {
                    ChannelSftp.SSH_FX_NO_SUCH_FILE -> "Berkas atau folder tidak ditemukan di server."
                    ChannelSftp.SSH_FX_PERMISSION_DENIED -> "Server tidak mengizinkan tindakan ini (izin ditolak)."
                    ChannelSftp.SSH_FX_FAILURE -> "Server menolak tindakan ini: ${e.message ?: "gagal"}"
                    else -> e.message ?: "Gagal di server"
                },
                e,
            )
        } catch (e: JSchException) {
            throw GagalJaringan(pesanJaringan(e), e)
        }
    }

    override fun folderAwal(): String {
        val f = s.folderAwal.trim()
        return if (f.isEmpty() || f == "/") (if (f == "/") "/" else rumah) else JalurJauh.rapikan(if (f.startsWith("/")) f else JalurJauh.gabung(rumah, f))
    }

    override fun daftar(jalur: String): List<BerkasJauh> = jalankan {
        val hasil = ArrayList<BerkasJauh>()
        for (o in ch().ls(jalur)) {
            val e = o as ChannelSftp.LsEntry
            val nama = e.filename
            if (nama == "." || nama == "..") continue
            val p = JalurJauh.gabung(jalur, nama)
            var folder = e.attrs.isDir
            var ukuran = e.attrs.size
            if (e.attrs.isLink) {
                try {
                    val a = ch().stat(p)
                    folder = a.isDir
                    ukuran = a.size
                } catch (x: SftpException) {
                    // Tautan putus: ditampilkan sebagai berkas
                }
            }
            hasil.add(BerkasJauh(nama, p, folder, if (folder) 0L else ukuran, e.attrs.mTime * 1000L))
        }
        hasil
    }

    override fun unduh(jalur: String, keluar: OutputStream, k: Kemajuan) {
        jalankan {
            ch().get(jalur).use { masuk -> salin(masuk, keluar, k) }
        }
    }

    override fun unggah(masuk: InputStream, ukuran: Long, jalur: String, k: Kemajuan) {
        jalankan {
            val o = ch().put(jalur)
            try {
                salin(masuk, o, k)
            } finally {
                try {
                    o.close()
                } catch (e: IOException) {
                    // Kegagalan tutup dilaporkan lewat pemeriksaan ukuran oleh pemanggil
                }
            }
        }
    }

    override fun buatFolder(jalur: String) {
        jalankan { ch().mkdir(jalur) }
    }

    override fun hapusBerkas(jalur: String) {
        jalankan { ch().rm(jalur) }
    }

    override fun hapusFolderKosong(jalur: String) {
        jalankan { ch().rmdir(jalur) }
    }

    override fun ganti(dari: String, ke: String) {
        jalankan { ch().rename(dari, ke) }
    }
}
