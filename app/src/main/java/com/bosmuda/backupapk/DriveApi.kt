package com.bosmuda.backupapk

import android.content.Context
import com.google.android.gms.auth.GoogleAuthException
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.Scope
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Satu entri di Google Drive: folder atau berkas. */
data class BerkasDrive(
    val id: String,
    val nama: String,
    val mime: String,
    val ukuran: Long?,
    val diubah: String?,
) {
    val isFolder: Boolean get() = mime == DriveApi.MIME_FOLDER
    val isFormatGoogle: Boolean get() = !isFolder && mime.startsWith("application/vnd.google-apps.")
}

/** Sesi Google habis atau akun belum tersambung. Pengguna perlu menyambung ulang. */
class SesiHabisException(pesan: String) : Exception(pesan)

/** Dibatalkan oleh pengguna di tengah unggah atau unduh. */
class DibatalkanException : Exception("Dibatalkan")

/**
 * Operasi Google Drive lewat REST API v3: daftar, unggah, unduh, buat folder, dan pindah ke Sampah Drive.
 * Semua fungsi di sini memblokir, jadi harus dipanggil dari thread latar belakang.
 * Token diambil dari layanan Google di HP setiap kali dibutuhkan. Token tidak disimpan RFile.
 */
object DriveApi {
    const val MIME_FOLDER = "application/vnd.google-apps.folder"
    private const val BASE = "https://www.googleapis.com/drive/v3/files"
    private const val UNGGAH = "https://www.googleapis.com/upload/drive/v3/files"
    private const val MAKS_HALAMAN = 20
    private const val FIELDS = "nextPageToken,files(id,name,mimeType,size,modifiedTime)"

    /** Semua isi [induk] (folder), folder di atas, lalu urut nama. [induk] = "root" untuk Drive saya. */
    fun daftarIsi(ctx: Context, induk: String): List<BerkasDrive> =
        daftarKueri(ctx, "'" + induk.replace("\\", "\\\\").replace("'", "\\'") + "' in parents and trashed = false")

    /** Kueri pencarian nama. Tanda kutip dan garis miring di kata yang dicari di-escape. */
    fun kueriCari(kata: String): String =
        "name contains '" + kata.replace("\\", "\\\\").replace("'", "\\'") + "' and trashed = false"

    /** Berkas yang cocok dengan kueri Drive, per halaman. Dipakai untuk isi folder, berbintang, dibagikan, dan cari. */
    fun daftarKueri(ctx: Context, kueri: String): List<BerkasDrive> {
        val hasil = ArrayList<BerkasDrive>()
        var halaman: String? = null
        var nomor = 0
        do {
            val parameter = StringBuilder()
                .append("q=").append(enc(kueri))
                .append("&fields=").append(enc(FIELDS))
                .append("&orderBy=").append(enc("folder,name"))
                .append("&pageSize=1000")
            halaman?.let { parameter.append("&pageToken=").append(enc(it)) }

            val json = panggil(ctx, parameter.toString())
            val arr = json.optJSONArray("files") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                hasil.add(
                    BerkasDrive(
                        id = o.optString("id"),
                        nama = o.optString("name", "(tanpa nama)"),
                        mime = o.optString("mimeType"),
                        ukuran = o.optString("size").toLongOrNull(),
                        diubah = o.optString("modifiedTime").ifEmpty { null },
                    ),
                )
            }
            halaman = json.optString("nextPageToken").ifEmpty { null }
            nomor++
        } while (halaman != null && nomor < MAKS_HALAMAN)
        return hasil
    }

    /** Tanggal ISO dari Drive jadi "12 Des 2026", atau null kalau tidak bisa dibaca. */
    fun formatTanggal(iso: String?): String? = try {
        if (iso == null) null else Instant.parse(iso)
            .atZone(ZoneId.systemDefault())
            .toLocalDate()
            .format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale("id", "ID")))
    } catch (e: Exception) {
        null
    }

    /** Format ekspor untuk Google Docs, Sheets, dan Slides, beserta ekstensi berkasnya. */
    fun ekspor(mime: String): Pair<String, String> = when (mime) {
        "application/vnd.google-apps.spreadsheet" ->
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx"
        "application/vnd.google-apps.presentation" ->
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx"
        "application/vnd.google-apps.document" ->
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx"
        else -> "application/pdf" to "pdf"
    }

    /**
     * Mengunggah satu berkas ke folder [induk]. Berkas dikirim utuh lewat sesi unggah resumable.
     * [pantau] dipanggil dengan (terkirim, total). [batal] dicek di setiap potongan data.
     */
    fun unggah(
        ctx: Context,
        induk: String,
        nama: String,
        mime: String,
        ukuran: Long,
        masuk: InputStream,
        pantau: (Long, Long) -> Unit,
        batal: () -> Boolean,
    ): String {
        val badan = JSONObject()
            .put("name", nama)
            .put("parents", JSONArray().put(induk))
            .toString()
            .toByteArray(Charsets.UTF_8)
        val sesi: String = dengan(ctx, "$UNGGAH?uploadType=resumable&fields=id", "POST", { kon ->
            // Header harus diatur sebelum isi dikirim. Setelah isi ditulis, koneksi sudah tersambung
            kon.setRequestProperty("X-Upload-Content-Type", mime)
            if (ukuran >= 0) kon.setRequestProperty("X-Upload-Content-Length", ukuran.toString())
            kirimBadan(kon, badan)
        }, true) { kon, kode ->
            if (kode !in 200..299) throw IOException(pesanError(kode, bacaTeks(kon, kode)))
            kon.getHeaderField("Location") ?: throw IOException("Drive tidak memberi alamat unggah.")
        }

        // Isi berkas dikirim sekali lewat sesi. Kalau gagal di tengah, unggah diulang dari awal.
        val kon = URL(sesi).openConnection() as HttpURLConnection
        try {
            kon.requestMethod = "PUT"
            kon.doOutput = true
            kon.connectTimeout = 15000
            kon.readTimeout = 60000
            kon.setRequestProperty("Content-Type", mime)
            if (ukuran >= 0) kon.setFixedLengthStreamingMode(ukuran) else kon.setChunkedStreamingMode(64 * 1024)
            masuk.use { s -> kon.outputStream.use { k -> salin(s, k, ukuran, pantau, batal) } }
            val kode = kon.responseCode
            val isi = bacaTeks(kon, kode)
            if (kode !in 200..299) throw IOException(pesanError(kode, isi))
            return JSONObject(isi).optString("id")
        } finally {
            kon.disconnect()
        }
    }

    /**
     * Mengunduh satu berkas ke [tujuan]. Google Docs, Sheets, dan Slides diekspor ke format Office atau PDF.
     * [pantau] dipanggil dengan (terkirim, total), total -1 kalau tidak diketahui.
     */
    fun unduh(
        ctx: Context,
        berkas: BerkasDrive,
        tujuan: File,
        pantau: (Long, Long) -> Unit,
        batal: () -> Boolean,
    ) {
        val alamat = if (berkas.isFormatGoogle) {
            "$BASE/${berkas.id}/export?mimeType=" + enc(ekspor(berkas.mime).first)
        } else {
            "$BASE/${berkas.id}?alt=media"
        }
        val total = if (berkas.isFormatGoogle) -1L else (berkas.ukuran ?: -1L)
        dengan(ctx, alamat, "GET", {}, true) { kon, kode ->
            if (kode !in 200..299) throw IOException(pesanError(kode, bacaTeks(kon, kode)))
            kon.inputStream.use { masuk ->
                tujuan.outputStream().use { keluar -> salin(masuk, keluar, total, pantau, batal) }
            }
        }
    }

    /** Membuat folder baru di [induk]. Mengembalikan id folder yang dibuat. */
    fun buatFolder(ctx: Context, induk: String, nama: String): String {
        val badan = JSONObject()
            .put("name", nama)
            .put("mimeType", MIME_FOLDER)
            .put("parents", JSONArray().put(induk))
            .toString()
            .toByteArray(Charsets.UTF_8)
        return dengan(ctx, "$BASE?fields=id", "POST", { kon -> kirimBadan(kon, badan) }, true) { kon, kode ->
            val isi = bacaTeks(kon, kode)
            if (kode !in 200..299) throw IOException(pesanError(kode, isi))
            JSONObject(isi).optString("id")
        }
    }

    /**
     * Memindahkan berkas atau folder ke Sampah Drive. Isi folder ikut dipindah.
     * Drive menyimpannya selama 30 hari sebelum dihapus otomatis.
     */
    fun pindahKeSampah(ctx: Context, id: String) {
        val badan = JSONObject().put("trashed", true).toString().toByteArray(Charsets.UTF_8)
        // HttpURLConnection tidak mengizinkan metode PATCH, jadi memakai POST dengan penimpa metode.
        dengan(ctx, "$BASE/$id?fields=id", "POST", { kon ->
            kon.setRequestProperty("X-HTTP-Method-Override", "PATCH")
            kirimBadan(kon, badan)
        }, true) { kon, kode ->
            if (kode !in 200..299) throw IOException(pesanError(kode, bacaTeks(kon, kode)))
            Unit
        }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun ambilToken(ctx: Context): String {
        val akun = GoogleSignIn.getLastSignedInAccount(ctx)
        val akunAndroid = akun?.account
        if (akun == null || akunAndroid == null || !GoogleSignIn.hasPermissions(akun, Scope(DriveAkun.SCOPE_DRIVE))) {
            throw SesiHabisException("Akun Google belum tersambung.")
        }
        return try {
            GoogleAuthUtil.getToken(ctx, akunAndroid, "oauth2:" + DriveAkun.SCOPE_DRIVE)
        } catch (e: GoogleAuthException) {
            throw SesiHabisException(e.message ?: "Sesi Google habis.")
        }
    }

    private fun buangToken(ctx: Context, token: String) {
        try {
            GoogleAuthUtil.clearToken(ctx, token)
        } catch (e: Exception) {
            // Gagal membuang token lama tidak menghentikan percobaan ulang.
        }
    }

    /**
     * Satu permintaan ke Drive dengan token. Kalau token ditolak (401) dan [ulangi] true,
     * token dibuang lalu diambil ulang sekali. Permintaan yang mengirim berkas besar tidak boleh diulang.
     */
    private fun <T> dengan(
        ctx: Context,
        alamat: String,
        metode: String,
        siapkan: (HttpURLConnection) -> Unit,
        ulangi: Boolean,
        baca: (HttpURLConnection, Int) -> T,
    ): T {
        var token = ambilToken(ctx)
        for (percobaan in 0..1) {
            val kon = URL(alamat).openConnection() as HttpURLConnection
            try {
                kon.requestMethod = metode
                kon.connectTimeout = 15000
                kon.readTimeout = 60000
                kon.setRequestProperty("Authorization", "Bearer $token")
                kon.setRequestProperty("Accept", "application/json")
                siapkan(kon)
                val kode = kon.responseCode
                if (kode == 401) {
                    if (!ulangi || percobaan == 1) throw SesiHabisException("Izin Google sudah habis.")
                    buangToken(ctx, token)
                    token = ambilToken(ctx)
                    continue
                }
                return baca(kon, kode)
            } finally {
                kon.disconnect()
            }
        }
        throw SesiHabisException("Izin Google sudah habis.")
    }

    /** Membaca daftar folder dan berkas (GET) dan mengembalikan JSON-nya. */
    private fun panggil(ctx: Context, parameter: String): JSONObject =
        dengan(ctx, "$BASE?$parameter", "GET", {}, true) { kon, kode ->
            val isi = bacaTeks(kon, kode)
            if (kode !in 200..299) throw IOException(pesanError(kode, isi))
            JSONObject(isi)
        }

    private fun kirimBadan(kon: HttpURLConnection, badan: ByteArray) {
        kon.doOutput = true
        kon.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        kon.outputStream.use { it.write(badan) }
    }

    private fun bacaTeks(kon: HttpURLConnection, kode: Int): String {
        val aliran = if (kode in 200..299) kon.inputStream else kon.errorStream
        return aliran?.bufferedReader()?.use { it.readText() } ?: ""
    }

    /** Pesan galat yang bisa dibaca. Kalau Drive mengirim pesan di dalam JSON, pesan itu ikut ditampilkan. */
    private fun pesanError(kode: Int, isi: String): String {
        val pesan = try {
            JSONObject(isi).optJSONObject("error")?.optString("message")
        } catch (e: Exception) {
            null
        }
        return "Drive menjawab kode $kode" + (if (pesan.isNullOrEmpty()) "." else ": $pesan")
    }

    /** Menyalin data sambil melapor kemajuan. Berhenti dengan [DibatalkanException] kalau [batal] bernilai true. */
    private fun salin(
        masuk: InputStream,
        keluar: OutputStream,
        total: Long,
        pantau: (Long, Long) -> Unit,
        batal: () -> Boolean,
    ): Long {
        val buf = ByteArray(64 * 1024)
        var jumlah = 0L
        while (true) {
            if (batal()) throw DibatalkanException()
            val n = masuk.read(buf)
            if (n < 0) break
            keluar.write(buf, 0, n)
            jumlah += n
            pantau(jumlah, total)
        }
        return jumlah
    }
}
