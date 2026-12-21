package com.bosmuda.backupapk

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Jenis server yang didukung. [portAwal] dipakai kalau pengguna tidak mengisi port. */
enum class JenisServer(val label: String, val portAwal: Int, val awalan: String) {
    SMB("SMB", 445, "smb"),
    FTP("FTP", 21, "ftp"),
    FTPS("FTPS", 21, "ftps"),
    SFTP("SFTP", 22, "sftp"),
    WEBDAV("WebDAV", 443, "https"),
}

/** Satu server yang disimpan pengguna. Kata sandi tidak ada di sini; diambil terpisah dari penyimpan terenkripsi. */
class Server(
    val id: String,
    var jenis: JenisServer,
    var nama: String,
    var host: String,
    var port: Int,
    var pengguna: String,
    var folderAwal: String,
    /** Khusus WebDAV: true untuk https, false untuk http biasa. */
    var aman: Boolean = true,
    /** 0 belum dicek, 1 tersambung, 2 gagal pada percobaan terakhir. */
    var status: Int = 0,
) {
    /** Alamat untuk ditampilkan, misalnya smb://192.168.1.20/data. */
    fun alamat(): String {
        val skema = if (jenis == JenisServer.WEBDAV) (if (aman) "https" else "http") else jenis.awalan
        val p = if (port == jenis.portAwal || port <= 0 || (jenis == JenisServer.WEBDAV && port == (if (aman) 443 else 80))) "" else ":$port"
        val f = folderAwal.trim().let { if (it.isEmpty() || it == "/") "" else if (it.startsWith("/")) it else "/$it" }
        return "$skema://$host$p$f"
    }
}

/** Satu entri di server jauh. [jalur] selalu diawali "/" dan memakai garis miring biasa. */
class BerkasJauh(val nama: String, val jalur: String, val folder: Boolean, val ukuran: Long, val ubah: Long)

/** Tempat menyimpan sidik jari kunci server yang sudah dipercaya (dipercaya pada pertama kali, lalu dikunci). */
interface PercayaKunci {
    fun ambil(idServer: String): String?
    fun simpan(idServer: String, sidikJari: String)
}

/** Server belum pernah disambungi: pengguna harus mencocokkan [sidikJari] lalu memutuskan untuk percaya. */
class KunciBaru(val sidikJari: String, val jenisKunci: String) : Exception("Kunci server baru")

/** Kunci server berbeda dari yang dipercaya sebelumnya. Bisa tanda server diganti, bisa juga serangan. */
class KunciBerubah(val lama: String, val baru: String) : Exception("Kunci server berubah")

/** Kegagalan jaringan atau server dengan pesan yang sudah siap ditampilkan. */
class GagalJaringan(pesan: String, kausa: Throwable? = null) : IOException(pesan, kausa)

/** Sambungan ke satu server. Satu objek untuk satu sesi; tutup kalau selesai. Tidak aman dipakai dari beberapa thread sekaligus. */
interface KlienJauh : Closeable {
    /** Membuka sambungan. Melempar [KunciBaru], [KunciBerubah], atau [GagalJaringan]. */
    fun sambung()

    /** Jalur folder awal (diawali "/"). */
    fun folderAwal(): String

    fun daftar(jalur: String): List<BerkasJauh>

    fun unduh(jalur: String, keluar: OutputStream, k: Kemajuan)

    fun unggah(masuk: InputStream, ukuran: Long, jalur: String, k: Kemajuan)

    fun buatFolder(jalur: String)

    /** Menghapus berkas, atau folder beserta seluruh isinya. */
    fun hapus(jalur: String, folder: Boolean)

    fun ganti(dari: String, ke: String)
}

/** Pembantu jalur jauh. */
object JalurJauh {
    fun gabung(induk: String, nama: String): String =
        (if (induk.endsWith("/")) induk else "$induk/") + nama.trim('/')

    fun induk(jalur: String): String {
        val p = jalur.trimEnd('/').substringBeforeLast('/', "")
        return if (p.isEmpty()) "/" else p
    }

    fun nama(jalur: String): String = jalur.trimEnd('/').substringAfterLast('/')

    /** Merapikan jalur: satu garis miring di depan, tanpa ganda, tanpa "." dan "..". */
    fun rapikan(jalur: String): String {
        val bagian = ArrayList<String>()
        for (b in jalur.replace('\\', '/').split('/')) {
            when {
                b.isEmpty() || b == "." -> {}
                b == ".." -> if (bagian.isNotEmpty()) bagian.removeAt(bagian.size - 1)
                else -> bagian.add(b)
            }
        }
        return "/" + bagian.joinToString("/")
    }
}

/** Dasar klien: menyalin aliran dengan kemajuan dan pembatalan, dan hapus folder bertingkat. */
abstract class KlienDasar : KlienJauh {

    protected fun salin(masuk: InputStream, keluar: OutputStream, k: Kemajuan) {
        val buf = ByteArray(64 * 1024)
        while (true) {
            if (k.batal) throw IOException("dibatalkan")
            val n = masuk.read(buf)
            if (n < 0) break
            keluar.write(buf, 0, n)
            k.byteSelesai += n
        }
        keluar.flush()
    }

    protected abstract fun hapusBerkas(jalur: String)
    protected abstract fun hapusFolderKosong(jalur: String)

    override fun hapus(jalur: String, folder: Boolean) {
        if (!folder) {
            hapusBerkas(jalur)
            return
        }
        for (e in daftar(jalur)) hapus(e.jalur, e.folder)
        hapusFolderKosong(jalur)
    }
}

/** Sidik jari SHA-256 dalam bentuk heksadesimal berpasangan, misalnya "A1:B2:...". */
fun sidikJariSha256(data: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(data).joinToString(":") { String.format("%02X", it) }

/**
 * Pengelola kepercayaan sertifikat TLS: sertifikat yang sah menurut sistem langsung diterima. Yang tidak sah
 * (misalnya self-signed di NAS rumah) hanya diterima kalau sidik jarinya sama dengan yang dipercaya pengguna.
 * Sidik jari yang belum dikenal dicatat di [terlihat] lalu ditolak, supaya pengguna bisa memutuskan.
 */
class PercayaSertifikat(
    private val idServer: String,
    private val host: String,
    private val percaya: PercayaKunci,
) : X509TrustManager {
    @Volatile var terlihat: String? = null
        private set
    @Volatile var berubahDari: String? = null
        private set

    private val bawaan: X509TrustManager = run {
        val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        f.init(null as java.security.KeyStore?)
        f.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        bawaan.checkClientTrusted(chain, authType)
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String?) {
        try {
            bawaan.checkServerTrusted(chain, authType)
            // Sah menurut sistem, tapi harus untuk alamat ini juga, bukan sertifikat sah milik situs lain
            if (cocokHost(chain[0], host)) return
        } catch (e: java.security.cert.CertificateException) {
            // Tidak dikenal sistem: periksa sidik jari yang dipercaya
        }
        val sj = sidikJariSha256(chain[0].encoded)
        val lama = percaya.ambil(idServer)
        terlihat = sj
        if (lama == sj) return
        berubahDari = lama
        throw java.security.cert.CertificateException(if (lama == null) "Sertifikat server belum dipercaya" else "Sertifikat server berubah")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = bawaan.acceptedIssuers

    companion object {
        /** Mencocokkan alamat dengan nama di sertifikat (SAN, atau CN kalau tidak ada SAN). Mendukung wildcard satu tingkat. */
        fun cocokHost(cert: X509Certificate, host: String): Boolean {
            val h = host.trim().trimStart('[').trimEnd(']').lowercase()
            val san = try {
                cert.subjectAlternativeNames
            } catch (e: Exception) {
                null
            }
            val nama = ArrayList<String>()
            if (san != null) {
                for (entri in san) {
                    val jenis = entri[0] as? Int ?: continue
                    val nilai = entri[1] as? String ?: continue
                    if (jenis == 2 || jenis == 7) nama.add(nilai.lowercase())
                }
            }
            if (nama.isEmpty()) {
                val dn = cert.subjectX500Principal.getName(javax.security.auth.x500.X500Principal.RFC2253)
                val cn = dn.split(',').map { it.trim() }.firstOrNull { it.startsWith("CN=", true) }?.substring(3)
                if (cn != null) nama.add(cn.lowercase())
            }
            return nama.any { n ->
                if (n.startsWith("*.")) {
                    val akhiran = n.substring(1)
                    h.endsWith(akhiran) && h.indexOf('.') == h.length - akhiran.length && h.length > akhiran.length
                } else {
                    n == h
                }
            }
        }
    }

    /** Mengubah kegagalan sertifikat menjadi [KunciBaru] atau [KunciBerubah] kalau memang itu penyebabnya. */
    fun terjemahkan(e: Throwable): Exception? {
        val sj = terlihat ?: return null
        val lama = berubahDari
        return if (lama == null) KunciBaru(sj, "Sertifikat TLS") else KunciBerubah(lama, sj)
    }

    fun konteks(): SSLContext {
        val c = SSLContext.getInstance("TLS")
        c.init(null, arrayOf<TrustManager>(this), null)
        return c
    }
}

/** Membuat klien yang sesuai dengan jenis server. */
object FabrikKlien {
    fun buat(s: Server, sandi: String, percaya: PercayaKunci): KlienJauh = when (s.jenis) {
        JenisServer.SFTP -> KlienSftp(s, sandi, percaya)
        JenisServer.FTP -> KlienFtp(s, sandi, percaya, tls = false)
        JenisServer.FTPS -> KlienFtp(s, sandi, percaya, tls = true)
        JenisServer.WEBDAV -> KlienWebdav(s, sandi, percaya)
        JenisServer.SMB -> KlienSmb(s, sandi)
    }
}
