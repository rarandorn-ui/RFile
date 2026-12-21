package com.bosmuda.backupapk

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Daftar server yang disimpan di HP. Data server disimpan sebagai JSON biasa. Kata sandi dienkripsi dengan
 * kunci AES yang tersimpan di Android Keystore, jadi tidak bisa dibaca dari luar aplikasi. Sidik jari kunci
 * server yang sudah dipercaya juga disimpan di sini.
 */
class ServerStore(ctx: Context) : PercayaKunci {

    private val app = ctx.applicationContext
    private val berkas = app.getSharedPreferences("server", Context.MODE_PRIVATE)
    private val sandiBerkas = app.getSharedPreferences("server_sandi", Context.MODE_PRIVATE)
    private val kunciBerkas = app.getSharedPreferences("server_kunci", Context.MODE_PRIVATE)

    companion object {
        private const val KUNCI_DAFTAR = "daftar"
        private const val ALIAS = "rfile_server_sandi"
    }

    fun daftar(): List<Server> {
        val teks = berkas.getString(KUNCI_DAFTAR, null) ?: return emptyList()
        return try {
            val arr = JSONArray(teks)
            (0 until arr.length()).mapNotNull { dariJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun ambilServer(id: String): Server? = daftar().firstOrNull { it.id == id }

    /**
     * Menyimpan atau memperbarui server. [sandi] null berarti kata sandi lama dibiarkan.
     * String kosong berarti kata sandi dihapus.
     */
    fun simpanServer(s: Server, sandi: String?) {
        val list = daftar().toMutableList()
        val i = list.indexOfFirst { it.id == s.id }
        if (i >= 0) list[i] = s else list.add(s)
        tulisDaftar(list)
        if (sandi != null) {
            if (sandi.isEmpty()) sandiBerkas.edit().remove(s.id).apply()
            else sandiBerkas.edit().putString(s.id, enkripsi(sandi)).apply()
        }
    }

    fun hapus(id: String) {
        tulisDaftar(daftar().filter { it.id != id })
        sandiBerkas.edit().remove(id).apply()
        hapusKunci(id)
    }

    /** Kata sandi server, atau kosong kalau belum ada atau tidak bisa dibaca. */
    fun sandi(id: String): String {
        val terenkripsi = sandiBerkas.getString(id, null) ?: return ""
        return try {
            dekripsi(terenkripsi)
        } catch (e: Exception) {
            ""
        }
    }

    fun ubahStatus(id: String, status: Int) {
        val list = daftar().map { if (it.id == id) it.also { s -> s.status = status } else it }
        tulisDaftar(list)
    }

    fun hapusKunci(id: String) {
        kunciBerkas.edit().remove(id).apply()
    }

    // ---------- Kunci server yang dipercaya ----------

    override fun ambil(idServer: String): String? = kunciBerkas.getString(idServer, null)

    override fun simpan(idServer: String, sidikJari: String) {
        kunciBerkas.edit().putString(idServer, sidikJari).apply()
    }

    // ---------- Pembantu ----------

    private fun tulisDaftar(list: List<Server>) {
        val arr = JSONArray()
        for (s in list) arr.put(keJson(s))
        berkas.edit().putString(KUNCI_DAFTAR, arr.toString()).apply()
    }

    private fun keJson(s: Server): JSONObject = JSONObject()
        .put("id", s.id)
        .put("jenis", s.jenis.name)
        .put("nama", s.nama)
        .put("host", s.host)
        .put("port", s.port)
        .put("pengguna", s.pengguna)
        .put("folder", s.folderAwal)
        .put("aman", s.aman)
        .put("status", s.status)

    private fun dariJson(o: JSONObject): Server? = try {
        Server(
            id = o.getString("id"),
            jenis = JenisServer.valueOf(o.getString("jenis")),
            nama = o.optString("nama"),
            host = o.optString("host"),
            port = o.optInt("port"),
            pengguna = o.optString("pengguna"),
            folderAwal = o.optString("folder"),
            aman = o.optBoolean("aman", true),
            status = o.optInt("status"),
        )
    } catch (e: Exception) {
        null
    }

    private fun kunciAes(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun enkripsi(teks: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, kunciAes())
        val data = c.doFinal(teks.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(data, Base64.NO_WRAP)
    }

    private fun dekripsi(terenkripsi: String): String {
        val bagian = terenkripsi.split(':')
        val iv = Base64.decode(bagian[0], Base64.NO_WRAP)
        val data = Base64.decode(bagian[1], Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, kunciAes(), GCMParameterSpec(128, iv))
        return String(c.doFinal(data), Charsets.UTF_8)
    }
}

/**
 * Menanyakan kunci server yang belum dikenal atau berubah. Kalau pengguna setuju, sidik jari dicatat lalu
 * [lanjut] dipanggil untuk mencoba lagi. Mengembalikan false kalau galatnya bukan soal kunci.
 */
fun tanyaKunci(act: Activity, store: ServerStore, idServer: String, galat: Exception, lanjut: () -> Unit): Boolean {
    when (galat) {
        is KunciBaru -> {
            AlertDialog.Builder(act)
                .setTitle("Server belum dikenal")
                .setMessage(
                    "Sidik jari kunci server ini:\n\n${galat.sidikJari}\n\n" +
                        "Pastikan sama dengan yang ditampilkan server atau admin. Kalau cocok, percaya server ini. " +
                        "Setelahnya RFile menolak sambungan kalau kuncinya berubah.",
                )
                .setPositiveButton("Percaya dan sambung") { _, _ ->
                    store.simpan(idServer, galat.sidikJari)
                    lanjut()
                }
                .setNegativeButton("Batal", null)
                .show()
            return true
        }
        is KunciBerubah -> {
            AlertDialog.Builder(act)
                .setTitle("Kunci server berubah!")
                .setMessage(
                    "Kunci yang dipercaya sebelumnya:\n${galat.lama}\n\nKunci sekarang:\n${galat.baru}\n\n" +
                        "Bisa jadi server diganti atau dipasang ulang. Bisa juga ada pihak yang menyamar. " +
                        "Percaya kunci baru HANYA kalau Bos Muda yakin.",
                )
                .setPositiveButton("Percaya kunci baru") { _, _ ->
                    store.simpan(idServer, galat.baru)
                    lanjut()
                }
                .setNegativeButton("Batal", null)
                .show()
            return true
        }
        else -> return false
    }
}
