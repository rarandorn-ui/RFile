package com.bosmuda.backupapk

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLSocket
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * WebDAV (Nextcloud, ownCloud, NAS, dan lain-lain) lewat HTTP/1.1 sederhana buatan sendiri, tanpa pustaka tambahan.
 * Autentikasi Basic saja (Digest belum didukung), jadi pakai HTTPS. Sambungan baru dibuat tiap permintaan.
 * Sertifikat HTTPS yang tidak sah menurut sistem hanya diterima kalau sidik jarinya sudah dipercaya pengguna.
 */
class KlienWebdav(
    private val s: Server,
    private val sandi: String,
    private val percaya: PercayaKunci,
) : KlienDasar() {

    private val port: Int = if (s.port > 0) s.port else if (s.aman) 443 else 80
    private val tm = PercayaSertifikat(s.id, s.host, percaya)
    private var host: String = s.host
    private var aman: Boolean = s.aman
    private var portAktif: Int = port

    private class Respon(
        val kode: Int,
        val header: Map<String, String>,
        val badan: InputStream,
        private val soket: Socket,
    ) : java.io.Closeable {
        override fun close() {
            try {
                soket.close()
            } catch (e: Exception) {
                // Sudah tertutup
            }
        }
    }

    // ---------- HTTP dasar ----------

    private fun bacaBaris(masuk: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val b = masuk.read()
            if (b < 0) {
                if (sb.isEmpty()) throw EOFException("Server menutup sambungan")
                break
            }
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 16 * 1024) throw IOException("Baris respons server terlalu panjang")
        }
        return sb.toString()
    }

    private class BatasMasuk(private val d: InputStream, private var sisa: Long) : InputStream() {
        override fun read(): Int {
            if (sisa <= 0) return -1
            val r = d.read()
            if (r < 0) throw EOFException("Respons server terpotong")
            sisa--
            return r
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (sisa <= 0) return -1
            val n = d.read(b, off, minOf(len.toLong(), sisa).toInt())
            if (n < 0) throw EOFException("Respons server terpotong")
            sisa -= n
            return n
        }
    }

    private inner class ChunkedMasuk(private val d: InputStream) : InputStream() {
        private var sisa = 0L
        private var selesai = false

        private fun chunkBerikut() {
            val baris = bacaBaris(d).substringBefore(';').trim()
            sisa = baris.toLongOrNull(16) ?: throw IOException("Respons server tidak sah")
            if (sisa == 0L) {
                while (bacaBaris(d).isNotEmpty()) {
                    // Lewati trailer
                }
                selesai = true
            }
        }

        override fun read(): Int {
            val b = ByteArray(1)
            val n = read(b, 0, 1)
            return if (n < 0) -1 else b[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (selesai) return -1
            if (sisa == 0L) {
                chunkBerikut()
                if (selesai) return -1
            }
            val n = d.read(b, off, minOf(len.toLong(), sisa).toInt())
            if (n < 0) throw EOFException("Respons server terpotong")
            sisa -= n
            if (sisa == 0L) bacaBaris(d)
            return n
        }
    }

    private fun encJalur(jalur: String): String {
        val j = JalurJauh.rapikan(jalur)
        val enc = j.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        return if (jalur.endsWith("/") && !enc.endsWith("/")) "$enc/" else enc
    }

    private fun hostHeader(): String {
        val bawaan = if (aman) 443 else 80
        return if (portAktif == bawaan) host else "$host:$portAktif"
    }

    private fun urlLengkap(jalur: String): String = (if (aman) "https" else "http") + "://" + hostHeader() + encJalur(jalur)

    private fun buka(): Socket {
        val polos = Socket()
        try {
            polos.connect(InetSocketAddress(host, portAktif), 15_000)
            polos.soTimeout = 30_000
            if (!aman) return polos
            val ssl = tm.konteks().socketFactory.createSocket(polos, host, portAktif, true) as SSLSocket
            ssl.soTimeout = 30_000
            ssl.startHandshake()
            return ssl
        } catch (e: Exception) {
            try {
                polos.close()
            } catch (x: Exception) {
                // Sudah tertutup
            }
            val t = tm.terjemahkan(e)
            if (t != null) throw t
            throw GagalJaringan(pesanJaringan(e), e)
        }
    }

    private fun kirim(
        metode: String,
        jalur: String,
        header: Map<String, String> = emptyMap(),
        badan: ByteArray? = null,
        aliran: InputStream? = null,
        panjang: Long = -1L,
        k: Kemajuan? = null,
        sisaAlih: Int = 4,
    ): Respon {
        val soket = buka()
        try {
            val keluar = soket.getOutputStream()
            val sb = StringBuilder()
            sb.append(metode).append(' ').append(encJalur(jalur)).append(" HTTP/1.1\r\n")
            sb.append("Host: ").append(hostHeader()).append("\r\n")
            sb.append("User-Agent: RFile\r\n")
            sb.append("Connection: close\r\n")
            if (s.pengguna.isNotBlank()) {
                val kred = Base64.getEncoder().encodeToString("${s.pengguna}:$sandi".toByteArray(Charsets.UTF_8))
                sb.append("Authorization: Basic ").append(kred).append("\r\n")
            }
            for ((n, v) in header) sb.append(n).append(": ").append(v).append("\r\n")
            val adaBadan = badan != null || aliran != null
            if (adaBadan) sb.append("Content-Length: ").append(badan?.size?.toLong() ?: panjang).append("\r\n")
            else if (metode == "PUT" || metode == "POST" || metode == "PROPFIND" || metode == "MKCOL") sb.append("Content-Length: 0\r\n")
            sb.append("\r\n")
            keluar.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
            if (badan != null) keluar.write(badan)
            if (aliran != null) {
                val buf = ByteArray(64 * 1024)
                var terkirim = 0L
                while (true) {
                    if (k?.batal == true) throw IOException("dibatalkan")
                    val n = aliran.read(buf)
                    if (n < 0) break
                    keluar.write(buf, 0, n)
                    terkirim += n
                    if (k != null) k.byteSelesai += n
                }
                // Server menunggu jumlah byte yang dinyatakan; kalau berkas berubah, jangan dibiarkan menggantung
                if (panjang >= 0 && terkirim != panjang) throw GagalJaringan("Ukuran berkas berubah saat diunggah. Coba unggah lagi.")
            }
            keluar.flush()

            val masuk = BufferedInputStream(soket.getInputStream(), 64 * 1024)
            var baris = bacaBaris(masuk)
            // Lewati respons 1xx sementara
            var kode = baris.split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Respons server tidak sah: $baris")
            val hdr = LinkedHashMap<String, String>()
            while (true) {
                while (true) {
                    val h = bacaBaris(masuk)
                    if (h.isEmpty()) break
                    val i = h.indexOf(':')
                    if (i > 0) {
                        val nama = h.substring(0, i).trim().lowercase()
                        val nilai = h.substring(i + 1).trim()
                        hdr[nama] = if (hdr.containsKey(nama)) hdr[nama] + ", " + nilai else nilai
                    }
                }
                if (kode in 100..199) {
                    hdr.clear()
                    baris = bacaBaris(masuk)
                    kode = baris.split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Respons server tidak sah: $baris")
                    continue
                }
                break
            }

            // Pengalihan: hanya ke host yang sama, dan hanya kalau badan permintaan bisa dikirim ulang
            if (kode in setOf(301, 302, 303, 307, 308) && aliran == null) {
                val lokasi = hdr["location"]
                if (lokasi != null && sisaAlih > 0) {
                    soket.close()
                    val u = try {
                        URI(lokasi)
                    } catch (e: Exception) {
                        throw GagalJaringan("Server mengalihkan ke alamat yang tidak sah.")
                    }
                    if (u.host != null && !u.host.equals(host, ignoreCase = true)) {
                        throw GagalJaringan("Server mengalihkan ke alamat lain (${u.host}). RFile tidak mengikuti agar kata sandi tidak terkirim ke sana.")
                    }
                    if (u.scheme != null) {
                        val baru = u.scheme.equals("https", true)
                        if (!baru && aman) throw GagalJaringan("Server mengalihkan dari HTTPS ke HTTP biasa. Ditolak demi keamanan.")
                        if (baru != aman) {
                            aman = baru
                            portAktif = if (u.port > 0) u.port else if (baru) 443 else 80
                        } else if (u.port > 0) {
                            portAktif = u.port
                        }
                    }
                    val tujuan = URLDecoder.decode((u.rawPath ?: "/").replace("+", "%2B"), "UTF-8")
                    return kirim(metode, tujuan, header, badan, null, panjang, k, sisaAlih - 1)
                }
            }

            val tanpaBadan = metode == "HEAD" || kode == 204 || kode == 304
            val aliranBadan: InputStream = when {
                tanpaBadan -> ByteArrayInputStream(ByteArray(0))
                hdr["transfer-encoding"]?.contains("chunked", true) == true -> ChunkedMasuk(masuk)
                hdr["content-length"]?.toLongOrNull() != null -> BatasMasuk(masuk, hdr["content-length"]!!.toLong())
                else -> masuk
            }
            return Respon(kode, hdr, aliranBadan, soket)
        } catch (e: Exception) {
            try {
                soket.close()
            } catch (x: Exception) {
                // Sudah tertutup
            }
            if (e is GagalJaringan || (e is IOException && e.message == "dibatalkan")) throw e
            val t = tm.terjemahkan(e)
            if (t != null) throw t
            throw GagalJaringan(pesanJaringan(e), e)
        }
    }

    private fun periksa(r: Respon, vararg sah: Int) {
        if (r.kode in sah) return
        val msg = when (r.kode) {
            401 -> if (r.header["www-authenticate"]?.contains("basic", true) == false && r.header["www-authenticate"]?.contains("digest", true) == true) {
                "Server hanya mendukung autentikasi Digest yang belum didukung RFile."
            } else {
                "Pengguna atau kata sandi salah."
            }
            403 -> "Server tidak mengizinkan tindakan ini (403)."
            404 -> "Berkas atau folder tidak ditemukan di server (404)."
            405 -> "Server menolak tindakan ini (405). Bisa jadi nama itu sudah ada, atau alamatnya bukan alamat WebDAV."
            409 -> "Folder induknya tidak ada di server (409)."
            412 -> "Nama itu sudah dipakai di server."
            423 -> "Berkas sedang dikunci di server (423)."
            507 -> "Ruang di server penuh (507)."
            else -> "Server menjawab dengan kode ${r.kode}."
        }
        throw GagalJaringan(msg)
    }

    // ---------- Antarmuka ----------

    override fun sambung() {
        val awal = folderAwal()
        propfind(awal).use { }
    }

    override fun close() {}

    override fun folderAwal(): String {
        val f = s.folderAwal.trim()
        return if (f.isEmpty()) "/" else JalurJauh.rapikan(f)
    }

    private val badanPropfind = (
        "<?xml version=\"1.0\" encoding=\"utf-8\"?><d:propfind xmlns:d=\"DAV:\"><d:prop>" +
            "<d:resourcetype/><d:getcontentlength/><d:getlastmodified/></d:prop></d:propfind>"
        ).toByteArray(Charsets.UTF_8)

    private fun propfind(jalur: String): Respon {
        val r = kirim(
            "PROPFIND", if (jalur.endsWith("/") || jalur == "/") jalur else "$jalur/",
            mapOf("Depth" to "1", "Content-Type" to "application/xml; charset=utf-8"), badanPropfind,
        )
        try {
            periksa(r, 207)
        } catch (e: Exception) {
            r.close()
            throw e
        }
        return r
    }

    private fun bacaSemua(r: Respon, batas: Int): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = r.badan.read(buf)
            if (n < 0) break
            o.write(buf, 0, n)
            if (o.size() > batas) throw GagalJaringan("Daftar folder dari server terlalu besar.")
        }
        return o.toByteArray()
    }

    private fun jalurDariHref(href: String): String {
        var p = href.trim()
        val i = p.indexOf("://")
        if (i > 0) {
            val awalPath = p.indexOf('/', i + 3)
            p = if (awalPath < 0) "/" else p.substring(awalPath)
        }
        p = p.substringBefore('?').substringBefore('#')
        return try {
            URLDecoder.decode(p.replace("+", "%2B"), "UTF-8")
        } catch (e: Exception) {
            p
        }
    }

    override fun daftar(jalur: String): List<BerkasJauh> {
        val r = propfind(jalur)
        val data = try {
            bacaSemua(r, 32 * 1024 * 1024)
        } catch (e: IOException) {
            throw if (e is GagalJaringan) e else GagalJaringan(pesanJaringan(e), e)
        } finally {
            r.close()
        }
        val teks = String(data, Charsets.UTF_8)
        if (teks.contains("<!DOCTYPE", true) || teks.contains("<!ENTITY", true)) {
            throw GagalJaringan("Jawaban server ditolak karena memuat definisi XML yang tidak aman.")
        }
        val dok = try {
            val f = DocumentBuilderFactory.newInstance()
            f.isNamespaceAware = true
            f.newDocumentBuilder().parse(ByteArrayInputStream(data))
        } catch (e: Exception) {
            throw GagalJaringan("Jawaban server bukan WebDAV yang sah. Cek alamat dan folder awalnya.", e)
        }
        val tanggal = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }
        val diri = JalurJauh.rapikan(jalur)
        val hasil = ArrayList<BerkasJauh>()
        val respons = dok.getElementsByTagNameNS("DAV:", "response")
        for (i in 0 until respons.length) {
            val e = respons.item(i) as Element
            val href = e.getElementsByTagNameNS("DAV:", "href").item(0)?.textContent ?: continue
            val p = JalurJauh.rapikan(jalurDariHref(href))
            if (p == diri) continue
            var folder = e.getElementsByTagNameNS("DAV:", "collection").length > 0
            val ukuran = e.getElementsByTagNameNS("DAV:", "getcontentlength").item(0)?.textContent?.trim()?.toLongOrNull() ?: 0L
            val ubah = e.getElementsByTagNameNS("DAV:", "getlastmodified").item(0)?.textContent?.trim()?.let {
                try {
                    tanggal.parse(it)?.time ?: 0L
                } catch (x: Exception) {
                    0L
                }
            } ?: 0L
            if (!folder && href.trimEnd().endsWith("/")) folder = true
            hasil.add(BerkasJauh(JalurJauh.nama(p), p, folder, if (folder) 0L else ukuran, ubah))
        }
        return hasil
    }

    override fun unduh(jalur: String, keluar: OutputStream, k: Kemajuan) {
        val r = kirim("GET", jalur)
        try {
            periksa(r, 200, 206)
            try {
                salin(r.badan, keluar, k)
            } catch (e: IOException) {
                if (e.message == "dibatalkan") throw e
                throw GagalJaringan(pesanJaringan(e), e)
            }
        } finally {
            r.close()
        }
    }

    override fun unggah(masuk: InputStream, ukuran: Long, jalur: String, k: Kemajuan) {
        if (ukuran < 0) throw GagalJaringan("Ukuran berkas tidak diketahui, jadi tidak bisa diunggah.")
        val r = kirim("PUT", jalur, mapOf("Content-Type" to "application/octet-stream"), null, masuk, ukuran, k)
        try {
            periksa(r, 200, 201, 204)
        } finally {
            r.close()
        }
    }

    override fun buatFolder(jalur: String) {
        val r = kirim("MKCOL", if (jalur.endsWith("/")) jalur else "$jalur/")
        try {
            periksa(r, 201)
        } finally {
            r.close()
        }
    }

    override fun hapusBerkas(jalur: String) {
        val r = kirim("DELETE", jalur)
        try {
            periksa(r, 200, 202, 204)
        } finally {
            r.close()
        }
    }

    override fun hapusFolderKosong(jalur: String) {
        val r = kirim("DELETE", if (jalur.endsWith("/")) jalur else "$jalur/")
        try {
            periksa(r, 200, 202, 204)
        } finally {
            r.close()
        }
    }

    override fun ganti(dari: String, ke: String) {
        val r = kirim("MOVE", dari, mapOf("Destination" to urlLengkap(ke), "Overwrite" to "F"))
        try {
            periksa(r, 201, 204)
        } finally {
            r.close()
        }
    }
}
