package com.bosmuda.backupapk

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Checksum MD5 dan SHA-256 untuk satu berkas. Dihitung dalam satu kali baca, di thread latar belakang. */
class ChecksumActivity : DasarActivity() {

    companion object {
        const val EXTRA_JALUR = "jalur"

        fun buat(ctx: Context, jalur: String): Intent =
            Intent(ctx, ChecksumActivity::class.java).putExtra(EXTRA_JALUR, jalur)
    }

    private val utama = Handler(Looper.getMainLooper())
    private val pekerja = Executors.newSingleThreadExecutor()
    @Volatile private var md5: String? = null
    @Volatile private var sha256: String? = null
    private lateinit var teksMd5: TextView
    private lateinit var teksSha256: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val f = intent.getStringExtra(EXTRA_JALUR)?.let { File(it) }
        if (f == null || !f.isFile) {
            Ui.toast(this, "Berkas tidak ditemukan")
            finish()
            return
        }

        val akar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val kepala = KepalaLayar(this) { finish() }
        kepala.judul.text = "Checksum"
        kepala.sub.text = f.name
        akar.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        val isi = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        teksMd5 = blok(isi, "MD5")
        teksSha256 = blok(isi, "SHA-256")
        akar.addView(ScrollView(this).apply { addView(isi) }, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))

        val bawah = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(16))
        }
        bawah.addView(
            Ui.tombol(this, "Salin MD5", GayaTombol.UTAMA) { salin("MD5", md5) },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS),
        )
        bawah.addView(
            Ui.tombol(this, "Salin SHA-256", GayaTombol.GARIS) { salin("SHA-256", sha256) },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(8) },
        )
        akar.addView(bawah, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        pasangTampilan(akar)

        hitung(f)
    }

    private fun blok(induk: LinearLayout, label: String): TextView {
        val kotak = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.panel(this@ChecksumActivity, cPanel, cGaris, 9)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        kotak.addView(Ui.teks(this, label, 12f, cTeks2, tebal = true))
        val nilai = Ui.teks(this, "Menghitung…", 13f, cTeks)
        nilai.setTextIsSelectable(true)
        kotak.addView(nilai, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(4) })
        induk.addView(kotak, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { bottomMargin = dp(10) })
        return nilai
    }

    private fun hitung(f: File) {
        pekerja.execute {
            try {
                val md = MessageDigest.getInstance("MD5")
                val sha = MessageDigest.getInstance("SHA-256")
                BufferedInputStream(FileInputStream(f)).use { masuk ->
                    val penyangga = ByteArray(64 * 1024)
                    while (true) {
                        val n = masuk.read(penyangga)
                        if (n < 0) break
                        md.update(penyangga, 0, n)
                        sha.update(penyangga, 0, n)
                    }
                }
                md5 = hex(md.digest())
                sha256 = hex(sha.digest())
                utama.post {
                    if (!isFinishing) {
                        teksMd5.text = md5
                        teksSha256.text = sha256
                    }
                }
            } catch (e: Exception) {
                utama.post {
                    if (!isFinishing) {
                        teksMd5.text = "Gagal dihitung: ${e.message ?: "berkas tidak bisa dibaca"}"
                        teksSha256.text = "-"
                    }
                }
            }
        }
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun salin(label: String, nilai: String?) {
        if (nilai == null) {
            Ui.toast(this, "Masih dihitung")
            return
        }
        val papan = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        papan.setPrimaryClip(ClipData.newPlainText(label, nilai))
        Ui.toast(this, "$label disalin")
    }

    override fun onDestroy() {
        super.onDestroy()
        pekerja.shutdownNow()
    }
}
