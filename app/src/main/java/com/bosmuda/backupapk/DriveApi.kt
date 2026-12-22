package com.bosmuda.backupapk

import android.content.Context
import com.google.android.gms.auth.GoogleAuthException
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.Scope
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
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

/**
 * Membaca daftar folder dan berkas dari Google Drive lewat REST API v3.
 * Semua fungsi di sini memblokir, jadi harus dipanggil dari thread latar belakang.
 * Token diambil dari layanan Google di HP setiap kali dibutuhkan. Token tidak disimpan RFile.
 */
object DriveApi {
    const val MIME_FOLDER = "application/vnd.google-apps.folder"
    private const val BASE = "https://www.googleapis.com/drive/v3/files"
    private const val MAKS_HALAMAN = 20
    private const val FIELDS = "nextPageToken,files(id,name,mimeType,size,modifiedTime)"

    /** Semua isi [induk] (folder), folder di atas, lalu urut nama. [induk] = "root" untuk Drive saya. */
    fun daftarIsi(ctx: Context, induk: String): List<BerkasDrive> {
        val hasil = ArrayList<BerkasDrive>()
        val kueri = "'" + induk.replace("\\", "\\\\").replace("'", "\\'") + "' in parents and trashed = false"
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

    /** Memanggil Drive. Kalau token ditolak (401), token dibuang dan diambil ulang sekali. */
    private fun panggil(ctx: Context, parameter: String): JSONObject {
        val alamat = "$BASE?$parameter"
        var token = ambilToken(ctx)
        for (percobaan in 0..1) {
            val (kode, isi) = kirim(alamat, token)
            if (kode == 401) {
                if (percobaan == 1) break
                try {
                    GoogleAuthUtil.clearToken(ctx, token)
                } catch (e: Exception) {
                    // Gagal membuang token lama tidak menghentikan percobaan ulang.
                }
                token = ambilToken(ctx)
                continue
            }
            if (kode !in 200..299) throw IOException("Drive menjawab kode $kode.")
            return JSONObject(isi)
        }
        throw SesiHabisException("Izin Google sudah habis.")
    }

    private fun kirim(alamat: String, token: String): Pair<Int, String> {
        val kon = URL(alamat).openConnection() as HttpURLConnection
        try {
            kon.connectTimeout = 15000
            kon.readTimeout = 20000
            kon.setRequestProperty("Authorization", "Bearer $token")
            kon.setRequestProperty("Accept", "application/json")
            val kode = kon.responseCode
            val aliran = if (kode in 200..299) kon.inputStream else kon.errorStream
            val isi = aliran?.bufferedReader()?.use { it.readText() } ?: ""
            return kode to isi
        } finally {
            kon.disconnect()
        }
    }
}
