package com.bosmuda.backupapk

import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import java.util.Locale

/**
 * Menjelajah isi Google Drive: daftar folder dan berkas, masuk ke folder, dan kembali naik.
 * Tahap ini hanya menampilkan. Unduh dan unggah belum tersedia.
 */
class DriveJelajahActivity : DasarActivity() {

    private data class Pijakan(val id: String, val nama: String)

    private data class Aksi(val teks: String, val gaya: GayaTombol, val kerjakan: () -> Unit)

    /** Jalur folder dari Drive saya sampai folder yang sedang dibuka. */
    private val tumpukan = ArrayList<Pijakan>()
    private var isi: List<BerkasDrive> = emptyList()
    private var nomorMuat = 0

    private lateinit var kepala: KepalaLayar
    private lateinit var jalurView: TextView
    private lateinit var pesanBox: LinearLayout
    private lateinit var daftar: ListView

    private val masukUlang = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { hasil ->
        runCatching {
            GoogleSignIn.getSignedInAccountFromIntent(hasil.data).getResult(ApiException::class.java)
        }.getOrNull()?.email?.let { DriveAkun.simpan(this, it) }
        muat()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tumpukan.add(Pijakan("root", "Drive saya"))

        val akar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        kepala = KepalaLayar(this) { naik() }
        kepala.judul.text = "Google Drive"
        kepala.sub.text = "Akun tersambung"
        akar.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        jalurView = Ui.teks(this, "", 12f, cTeks2, satuBaris = true).apply {
            ellipsize = TextUtils.TruncateAt.START
            setPadding(dp(16), dp(2), dp(16), dp(10))
        }
        akar.addView(jalurView, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        pesanBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(28), dp(18), dp(24))
            visibility = View.GONE
        }
        akar.addView(pesanBox, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        daftar = ListView(this).apply {
            divider = ColorDrawable(cGaris)
            dividerHeight = dp(1)
            visibility = View.GONE
            adapter = Daftar()
            setOnItemClickListener { _, _, posisi, _ -> bukaBaris(isi[posisi]) }
        }
        akar.addView(daftar, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))

        akar.addView(
            Ui.teks(this, "Unduh dan unggah belum tersedia di tahap ini.", 11.5f, cTeks3).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(8), dp(16), dp(12))
            },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS),
        )
        pasangTampilan(akar)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    naik()
                }
            },
        )
        muat()
    }

    /** Naik satu tingkat. Di Drive saya, layar ditutup. */
    private fun naik() {
        if (tumpukan.size <= 1) {
            finish()
            return
        }
        tumpukan.removeAt(tumpukan.size - 1)
        muat()
    }

    /** Memuat isi folder yang sedang dibuka di latar belakang. Hasil yang sudah basi dibuang. */
    private fun muat() {
        val nomor = ++nomorMuat
        val induk = tumpukan.last().id
        perbaruiJalur()
        tampilPesan("Memuat daftar file", "Mohon tunggu sebentar.", emptyList())
        Thread {
            val hasil = runCatching { DriveApi.daftarIsi(this@DriveJelajahActivity, induk) }
            runOnUiThread {
                if (nomor != nomorMuat || isFinishing || isDestroyed) return@runOnUiThread
                val galat = hasil.exceptionOrNull()
                if (galat == null) {
                    tampilIsi(hasil.getOrDefault(emptyList<BerkasDrive>()))
                } else if (galat is SesiHabisException) {
                    tampilSesiHabis()
                } else {
                    tampilGagal(galat)
                }
            }
        }.start()
    }

    private fun tampilIsi(daftarBaru: List<BerkasDrive>) {
        isi = daftarBaru
        val sub = if (tumpukan.size == 1) "Akun tersambung" else "${tumpukan.last().nama} · ${formatAngka(isi.size)} item"
        kepala.sub.text = sub
        if (isi.isEmpty()) {
            tampilPesan("Folder ini kosong", "Belum ada file atau folder di sini.", emptyList())
            return
        }
        pesanBox.visibility = View.GONE
        daftar.visibility = View.VISIBLE
        (daftar.adapter as BaseAdapter).notifyDataSetChanged()
        daftar.setSelection(0)
    }

    private fun tampilSesiHabis() {
        kepala.sub.text = "Belum bisa dibuka"
        tampilPesan(
            "Sesi Google sudah habis",
            "Daftar file tidak bisa dimuat. Sambungkan ulang akun Google untuk melanjutkan. Tidak ada kata sandi yang disimpan di RFile.",
            listOf(
                Aksi("Sambungkan ulang", GayaTombol.UTAMA) { masukUlang.launch(DriveAkun.klien(this).signInIntent) },
                Aksi("Kembali", GayaTombol.GARIS) { naik() },
            ),
        )
    }

    private fun tampilGagal(galat: Throwable) {
        kepala.sub.text = "Belum bisa dibuka"
        tampilPesan(
            "Daftar file tidak bisa dimuat",
            "Periksa koneksi internet, lalu coba lagi. Detail: ${galat.message ?: galat.javaClass.simpleName}",
            listOf(
                Aksi("Coba lagi", GayaTombol.UTAMA) { muat() },
                Aksi("Kembali", GayaTombol.GARIS) { naik() },
            ),
        )
    }

    /** Menampilkan pesan di tengah layar, dengan tombol bila ada. Daftar disembunyikan. */
    private fun tampilPesan(judul: String, rincian: String, aksi: List<Aksi>) {
        daftar.visibility = View.GONE
        pesanBox.removeAllViews()
        pesanBox.addView(
            Ui.teks(this, judul, 15f, cTeks, tebal = true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS),
        )
        pesanBox.addView(
            Ui.teks(this, rincian, 13f, cTeks2).apply {
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.15f)
            },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(6) },
        )
        for (a in aksi) {
            pesanBox.addView(
                Ui.tombol(this, a.teks, a.gaya) { a.kerjakan() },
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(10) },
            )
        }
        pesanBox.visibility = View.VISIBLE
    }

    private fun bukaBaris(b: BerkasDrive) {
        when {
            b.isFolder -> {
                tumpukan.add(Pijakan(b.id, b.nama))
                muat()
            }
            b.isFormatGoogle -> Ui.toast(this, "Format Google Docs, Sheets, dan Slides belum bisa dibuka di tahap ini.")
            else -> Ui.toast(this, "Unduh belum tersedia di tahap ini.")
        }
    }

    /** Jalur seperti "Drive saya › Foto Liburan". Folder yang sedang dibuka ditandai warna aksen. */
    private fun perbaruiJalur() {
        val teks = SpannableStringBuilder()
        tumpukan.forEachIndexed { i, p ->
            if (i > 0) teks.append(" › ")
            val awal = teks.length
            teks.append(p.nama)
            if (i == tumpukan.lastIndex) {
                teks.setSpan(ForegroundColorSpan(cAksen), awal, teks.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                teks.setSpan(StyleSpan(Typeface.BOLD), awal, teks.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        jalurView.text = teks
    }

    /** Label jenis untuk ikon kotak di kiri baris, dan warnanya. */
    private fun jenisTampil(b: BerkasDrive): Pair<String, Int> = when {
        b.isFolder -> "DIR" to cEmas
        b.mime == "application/vnd.google-apps.document" -> "DOC" to cAksen
        b.mime == "application/vnd.google-apps.spreadsheet" -> "SHEET" to cAksen
        b.mime == "application/vnd.google-apps.presentation" -> "SLIDE" to cAksen
        b.isFormatGoogle -> "GOOG" to cAksen
        else -> {
            val titik = b.nama.lastIndexOf('.')
            val ext = if (titik >= 0) b.nama.substring(titik + 1).uppercase(Locale.ROOT) else ""
            val label = if (ext.isNotEmpty() && ext.length <= 4) ext else "FILE"
            label to (if (label == "PDF") cMerah else cAksen)
        }
    }

    private inner class Daftar : BaseAdapter() {
        override fun getCount(): Int = isi.size

        override fun getItem(position: Int): Any = isi[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convert: View?, parent: ViewGroup?): View {
            val b = isi[position]
            val (label, warna) = jenisTampil(b)

            val baris = LinearLayout(this@DriveJelajahActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
            }

            val ikon = TextView(this@DriveJelajahActivity).apply {
                text = label
                textSize = 9.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(warna)
                gravity = Gravity.CENTER
                background = ColorDrawable(redupkan(warna))
            }
            baris.addView(ikon, LinearLayout.LayoutParams(dp(34), dp(34)))

            val info = LinearLayout(this@DriveJelajahActivity).apply {
                orientation = LinearLayout.VERTICAL
            }
            info.addView(Ui.teks(this@DriveJelajahActivity, b.nama, 13f, cTeks, tebal = true, satuBaris = true))
            info.addView(
                Ui.teks(this@DriveJelajahActivity, subjudul(b), 11f, cTeks2, satuBaris = true).apply {
                    setPadding(0, dp(2), 0, 0)
                },
            )
            baris.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            })

            if (b.isFolder) {
                baris.addView(Ui.teks(this@DriveJelajahActivity, "›", 18f, cTeks3))
            }
            return baris
        }

        private fun subjudul(b: BerkasDrive): String = when {
            b.isFolder -> "Folder"
            b.isFormatGoogle -> "Format Google, belum bisa dibuka"
            else -> {
                val ukuran = b.ukuran?.let { formatUkuran(it) }
                val tanggal = DriveApi.formatTanggal(b.diubah)
                listOfNotNull(ukuran, tanggal).joinToString(" · ").ifEmpty { "Berkas" }
            }
        }
    }
}
