package com.bosmuda.backupapk

import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Duration

/**
 * FTP dan FTPS (TLS eksplisit di port 21, atau implisit di port 990) lewat Apache Commons Net.
 * Mode pasif. Sertifikat TLS yang tidak sah menurut sistem hanya diterima kalau sidik jarinya sudah dipercaya pengguna.
 */
class KlienFtp(
    private val s: Server,
    private val sandi: String,
    private val percaya: PercayaKunci,
    private val tls: Boolean,
) : KlienDasar() {

    private var c: FTPClient? = null

    private class KeluarBerhitung(private val d: OutputStream, private val k: Kemajuan) : OutputStream() {
        override fun write(b: Int) {
            if (k.batal) throw IOException("dibatalkan")
            d.write(b)
            k.byteSelesai += 1
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (k.batal) throw IOException("dibatalkan")
            d.write(b, off, len)
            k.byteSelesai += len
        }

        override fun flush() = d.flush()
    }

    private class MasukBerhitung(d: InputStream, private val k: Kemajuan) : FilterInputStream(d) {
        override fun read(): Int {
            if (k.batal) throw IOException("dibatalkan")
            val r = super.read()
            if (r >= 0) k.byteSelesai += 1
            return r
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (k.batal) throw IOException("dibatalkan")
            val r = super.read(b, off, len)
            if (r > 0) k.byteSelesai += r
            return r
        }
    }

    override fun sambung() {
        val tm = if (tls) PercayaSertifikat(s.id, s.host, percaya) else null
        val port = if (s.port > 0) s.port else if (tls) 21 else 21
        val klien: FTPClient = if (tls) {
            FTPSClient(port == 990).also {
                it.setTrustManager(tm)
                it.isEndpointCheckingEnabled = false
                it.enabledProtocols = arrayOf("TLSv1.2")
            }
        } else {
            FTPClient()
        }
        klien.connectTimeout = 15_000
        klien.defaultTimeout = 30_000
        klien.setDataTimeout(Duration.ofSeconds(30))
        klien.controlEncoding = "UTF-8"
        try {
            klien.connect(s.host, port)
            if (!FTPReply.isPositiveCompletion(klien.replyCode)) {
                throw GagalJaringan("Server FTP menolak sambungan: ${klien.replyString.trim()}")
            }
            val user = s.pengguna.ifBlank { "anonymous" }
            val pass = if (s.pengguna.isBlank() && sandi.isEmpty()) "anonymous@" else sandi
            if (!klien.login(user, pass)) throw GagalJaringan("Pengguna atau kata sandi salah.")
            if (klien is FTPSClient) {
                klien.execPBSZ(0)
                klien.execPROT("P")
            }
            klien.enterLocalPassiveMode()
            klien.setFileType(FTP.BINARY_FILE_TYPE)
            c = klien
        } catch (e: Exception) {
            try {
                if (klien.isConnected) klien.disconnect()
            } catch (x: Exception) {
                // Sudah putus
            }
            if (e is GagalJaringan) throw e
            val t = tm?.terjemahkan(e)
            if (t != null) throw t
            throw GagalJaringan(pesanJaringan(e), e)
        }
    }

    override fun close() {
        val k = c ?: return
        try {
            if (k.isConnected) {
                try {
                    k.logout()
                } catch (e: Exception) {
                    // Putus saja
                }
                k.disconnect()
            }
        } catch (e: Exception) {
            // Sudah putus
        }
        c = null
    }

    private fun cl(): FTPClient = c ?: throw GagalJaringan("Belum tersambung ke server")

    private fun galatDari(k: FTPClient, bawaan: String): GagalJaringan {
        val kode = k.replyCode
        val pesan = when (kode) {
            530 -> "Pengguna atau kata sandi salah, atau sesi sudah berakhir."
            550 -> "Berkas atau folder tidak ditemukan, atau server tidak mengizinkannya."
            553 -> "Nama itu tidak diizinkan oleh server."
            452, 552 -> "Ruang di server penuh."
            421 -> "Server menutup sambungan. Coba sambung lagi."
            else -> k.replyString.trim().ifBlank { bawaan }
        }
        return GagalJaringan(pesan)
    }

    private fun <T> jalankan(blok: () -> T): T {
        try {
            return blok()
        } catch (e: GagalJaringan) {
            throw e
        } catch (e: IOException) {
            // Pembatalan dilaporkan apa adanya supaya pemanggil bisa mengenalinya
            if (e.message == "dibatalkan" || e.cause?.message == "dibatalkan" || e.cause?.cause?.message == "dibatalkan") {
                pulihSetelahBatal()
                throw IOException("dibatalkan")
            }
            throw GagalJaringan(pesanJaringan(e), e)
        }
    }

    /**
     * Transfer yang dibatalkan di tengah meninggalkan balasan server (426) yang belum dibaca. Kalau tidak dibaca,
     * perintah berikutnya salah membaca balasan lama dan daftar folder jadi kosong. Balasan itu dibaca dulu di sini;
     * kalau gagal, sambungan ditutup dan perintah berikutnya meminta sambung ulang.
     */
    private fun pulihSetelahBatal() {
        val k = c ?: return
        val pulih = try {
            k.completePendingCommand()
            true
        } catch (e: Exception) {
            false
        }
        if (!pulih) {
            try {
                k.disconnect()
            } catch (x: Exception) {
                // Sudah putus
            }
            c = null
        }
    }

    override fun folderAwal(): String {
        val f = s.folderAwal.trim()
        if (f.isNotEmpty()) return JalurJauh.rapikan(f)
        return try {
            cl().printWorkingDirectory() ?: "/"
        } catch (e: Exception) {
            "/"
        }
    }

    override fun daftar(jalur: String): List<BerkasJauh> = jalankan {
        val k = cl()
        var isi: Array<FTPFile>? = null
        try {
            val m = k.mlistDir(jalur)
            if (FTPReply.isPositiveCompletion(k.replyCode)) isi = m
        } catch (e: Exception) {
            // Server tanpa MLSD: pakai LIST
        }
        if (isi == null) {
            isi = k.listFiles(jalur)
            if (!FTPReply.isPositiveCompletion(k.replyCode)) throw galatDari(k, "Folder tidak bisa dibuka")
        }
        val hasil = ArrayList<BerkasJauh>()
        for (f in isi) {
            val nama = f.name ?: continue
            val polos = nama.substringAfterLast('/')
            if (polos == "." || polos == ".." || polos.isEmpty()) continue
            if (f.type == FTPFile.UNKNOWN_TYPE && !f.isDirectory && !f.isFile) continue
            val p = JalurJauh.gabung(jalur, polos)
            var folder = f.isDirectory
            if (f.isSymbolicLink) {
                // Tautan: dianggap folder kalau bisa dimasuki
                folder = try {
                    val ok = k.changeWorkingDirectory(p)
                    if (ok) k.changeWorkingDirectory("/")
                    ok
                } catch (e: Exception) {
                    false
                }
            }
            hasil.add(BerkasJauh(polos, p, folder, if (folder) 0L else f.size, f.timestamp?.timeInMillis ?: 0L))
        }
        hasil
    }

    override fun unduh(jalur: String, keluar: OutputStream, k: Kemajuan) {
        jalankan {
            val klien = cl()
            if (!klien.retrieveFile(jalur, KeluarBerhitung(keluar, k))) throw galatDari(klien, "Berkas tidak bisa diunduh")
            keluar.flush()
        }
    }

    override fun unggah(masuk: InputStream, ukuran: Long, jalur: String, k: Kemajuan) {
        jalankan {
            val klien = cl()
            if (!klien.storeFile(jalur, MasukBerhitung(masuk, k))) throw galatDari(klien, "Berkas tidak bisa diunggah")
        }
    }

    override fun buatFolder(jalur: String) {
        jalankan {
            val klien = cl()
            if (!klien.makeDirectory(jalur)) throw galatDari(klien, "Folder tidak bisa dibuat")
        }
    }

    override fun hapusBerkas(jalur: String) {
        jalankan {
            val klien = cl()
            if (!klien.deleteFile(jalur)) throw galatDari(klien, "Berkas tidak bisa dihapus")
        }
    }

    override fun hapusFolderKosong(jalur: String) {
        jalankan {
            val klien = cl()
            if (!klien.removeDirectory(jalur)) throw galatDari(klien, "Folder tidak bisa dihapus")
        }
    }

    override fun ganti(dari: String, ke: String) {
        jalankan {
            val klien = cl()
            if (!klien.rename(dari, ke)) throw galatDari(klien, "Nama tidak bisa diganti")
        }
    }
}
