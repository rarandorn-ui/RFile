package com.bosmuda.backupapk

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.doAfterTextChanged
import java.io.File
import java.util.Calendar
import java.util.Locale

/**
 * Layar utama RFile: pembuka singkat, lalu tiga tab (Beranda, Jaringan, Pengaturan). Aksi Kirim Cepat ada di Beranda.
 * Beranda menampilkan pemakaian penyimpanan, kategori berkas, dan pintasan ke Analisis dan Brankas.
 */
class BerandaActivity : DasarActivity(), IndeksPenyimpanan.Pantau {

    companion object {
        private const val LINK_DUKUNG = "https://saweria.co/RizkyAhmad9"
        private const val SPLASH_MS = 950L
        private const val BATAS_BESAR = 100L * 1024 * 1024
        private const val TAB_BERANDA = 0
        private const val TAB_JARINGAN = 1
        private const val TAB_PENGATURAN = 2

        @Volatile private var splashSudahTampil = false
        @Volatile private var tabTerakhir = TAB_BERANDA
    }

    private val utama = Handler(Looper.getMainLooper())
    private val urutKategori = listOf(Kategori.GAMBAR, Kategori.VIDEO, Kategori.MUSIK, Kategori.DOKUMEN, Kategori.APK)
    private val urutTile = listOf(Kategori.GAMBAR, Kategori.VIDEO, Kategori.MUSIK, Kategori.DOKUMEN, Kategori.ARSIP, Kategori.APK)

    private lateinit var sapa: TextView
    private lateinit var wadahTab: FrameLayout
    private lateinit var barisNav: LinearLayout
    private val navIkon = ArrayList<ImageView>()
    private val navLabel = ArrayList<TextView>()
    private val navBilah = ArrayList<View>()
    private val tab = arrayOfNulls<View>(3)
    private var tabAktif = -1

    // Beranda
    private lateinit var cincin: CincinView
    private lateinit var teksAngka: TextView
    private lateinit var teksSatuan: TextView
    private lateinit var teksDari: TextView
    private lateinit var teksPindai: TextView
    private lateinit var wadahLegenda: LinearLayout
    private lateinit var teksBersih: TextView
    private lateinit var wadahVolume: LinearLayout
    private val teksJumlahKat = HashMap<Kategori, TextView>()
    private lateinit var teksBrankas: TextView

    // Jaringan
    private lateinit var wadahServer: LinearLayout
    private lateinit var teksKosongServer: TextView
    private var statusDrive: TextView? = null
    private val formSambungDrive = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        segarStatusDrive()
    }
    private val formServer = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        segarJaringan()
    }

    // Pengaturan
    private lateinit var wadahTema: LinearLayout
    private lateinit var wadahSambung: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val akar = FrameLayout(this)
        val kolomUtama = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val kepala = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(10), dp(6))
        }
        kepala.addView(ImageView(this).apply { setImageResource(R.drawable.logo_rfile); scaleType = ImageView.ScaleType.FIT_CENTER }, LinearLayout.LayoutParams(dp(46), dp(46)))
        val kolomJudul = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        kolomJudul.addView(Ui.teks(this, "RFile", 21f, cTeks, tebal = true, satuBaris = true))
        sapa = Ui.teks(this, "", 12.5f, cTeks2, satuBaris = true)
        kolomJudul.addView(sapa)
        kepala.addView(kolomJudul, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
        kepala.addView(Ui.tombolIkon(this, Ik.search, cTeks) { startActivity(JelajahActivity.cari(this)) }, LinearLayout.LayoutParams(dp(46), dp(46)))
        val tombolMenuBaru = Ui.tombolIkon(this, Ik.more, cTeks) { tampilMenu() }
        tombolMenu = tombolMenuBaru
        kepala.addView(tombolMenuBaru, LinearLayout.LayoutParams(dp(46), dp(46)))
        kolomUtama.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        wadahTab = FrameLayout(this)
        kolomUtama.addView(wadahTab, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))

        kolomUtama.addView(Ui.garisPemisah(this), LinearLayout.LayoutParams(Ui.ISI, dp(1)))
        barisNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(6))
        }
        val namaNav = listOf("Beranda", "Jaringan", "Pengaturan")
        val ikonNav = listOf(Ik.home, Ik.wifi, Ik.sliders)
        for (i in 0 until 3) {
            val sel = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                isFocusable = true
                setOnClickListener { pilihTab(i) }
            }
            val bilah = View(this).apply { setBackgroundColor(cAksen) }
            sel.addView(bilah, LinearLayout.LayoutParams(dp(28), dp(3)))
            val ikon = Ui.ikon(this, ikonNav[i], 22, cTeks3)
            sel.addView(ikon, LinearLayout.LayoutParams(dp(24), dp(24)).apply { topMargin = dp(6) })
            val label = Ui.teks(this, namaNav[i], 11f, cTeks3).apply { gravity = Gravity.CENTER }
            sel.addView(label, LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { topMargin = dp(2) })
            navIkon.add(ikon)
            navLabel.add(label)
            navBilah.add(bilah)
            barisNav.addView(sel, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
        }
        kolomUtama.addView(barisNav, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        akar.addView(kolomUtama, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))
        tab[TAB_BERANDA] = buatTabBeranda()
        tab[TAB_JARINGAN] = buatTabJaringan()
        tab[TAB_PENGATURAN] = buatTabPengaturan()
        pasangTampilan(akar)

        if (!splashSudahTampil) {
            splashSudahTampil = true
            tampilSplash(akar)
        }
        perbaruiSapa()
        pilihTab(tabTerakhir)
    }

    override fun onResume() {
        super.onResume()
        perbaruiSapa()
        segarStatusDrive()
        IndeksPenyimpanan.pasang(this)
        if (Penyimpanan.punyaAkses(this)) IndeksPenyimpanan.mulai(this)
        if (tabAktif == TAB_BERANDA) perbaruiBeranda()
        if (tabAktif == TAB_JARINGAN) segarJaringan()
    }

    override fun onPause() {
        super.onPause()
        menuTerbuka?.dismiss()
        IndeksPenyimpanan.lepas(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        utama.removeCallbacksAndMessages(null)
    }

    private fun hidup(): Boolean = !isFinishing && !isDestroyed

    override fun indeksBerubah(sedang: Boolean, jumlahTerbaca: Int) {
        if (tabAktif == TAB_BERANDA) perbaruiBeranda()
    }

    // =====================================================================================
    // Pembuka
    // =====================================================================================

    private fun tampilSplash(akar: FrameLayout) {
        val lapis = FrameLayout(this).apply {
            setBackgroundColor(cBg)
            isClickable = true
        }
        val kolom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        kolom.addView(
            ImageView(this).apply { setImageResource(R.drawable.logo_rfile); scaleType = ImageView.ScaleType.FIT_CENTER },
            LinearLayout.LayoutParams(dp(120), dp(120)),
        )
        kolom.addView(
            Ui.teks(this, "RFile", 28f, cTeks, tebal = true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { topMargin = dp(14) },
        )
        val segmen = GarisSegmen(this, 24)
        kolom.addView(segmen, LinearLayout.LayoutParams(dp(180), dp(6)).apply { topMargin = dp(28) })
        lapis.addView(kolom, FrameLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS, Gravity.CENTER))
        akar.addView(lapis, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))

        ValueAnimator.ofFloat(0f, 100f).apply {
            duration = 800
            addUpdateListener { segmen.persen = it.animatedValue as Float }
            start()
        }
        utama.postDelayed({
            if (!hidup()) return@postDelayed
            lapis.animate().alpha(0f).setDuration(220).withEndAction {
                if (hidup()) akar.removeView(lapis)
            }.start()
        }, SPLASH_MS)
    }

    private fun salam(): String {
        val jam = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when (jam) {
            in 4..10 -> "Selamat pagi"
            in 11..14 -> "Selamat siang"
            in 15..17 -> "Selamat sore"
            else -> "Selamat malam"
        }
    }

    private fun perbaruiSapa() {
        sapa.text = "${salam()}, Bos Muda"
    }

    // =====================================================================================
    // Tab
    // =====================================================================================

    private fun pilihTab(i: Int) {
        if (i == tabAktif) return
        tabAktif = i
        tabTerakhir = i
        wadahTab.removeAllViews()
        tab[i]?.let { wadahTab.addView(it, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI)) }
        for (j in 0 until 3) {
            val aktif = j == i
            navBilah[j].visibility = if (aktif) View.VISIBLE else View.INVISIBLE
            val warna = if (aktif) cAksen else cTeks3
            navIkon[j].setColorFilter(warna)
            navLabel[j].setTextColor(warna)
        }
        when (i) {
            TAB_BERANDA -> perbaruiBeranda()
            TAB_JARINGAN -> segarJaringan()
            TAB_PENGATURAN -> segarPengaturan()
        }
    }

    private fun kolom(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun label(teks: String): TextView =
        Ui.teks(this, teks, 13f, cTeks2).apply { setPadding(0, dp(18), 0, dp(8)) }

    private fun judulTab(teks: String): LinearLayout {
        val b = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        b.addView(Ui.teks(this, teks, 21f, cTeks, tebal = true, satuBaris = true), LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
        b.addView(Ui.tombolIkon(this, Ik.search, cTeks) { startActivity(JelajahActivity.cari(this)) }, LinearLayout.LayoutParams(dp(46), dp(46)))
        return b
    }

    /** Baris menu dengan ikon, judul, keterangan, dan elemen kanan opsional. */
    private fun barisMenu(ikon: Int, judul: String, sub: String, kanan: View?, warnaIkon: Int = cAksen, aksi: (() -> Unit)?): LinearLayout {
        val b = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Ui.panel(this@BerandaActivity, cPanel, cGaris, 10)
            if (aksi != null) {
                isClickable = true
                isFocusable = true
                setOnClickListener { aksi() }
            }
        }
        b.addView(Ui.ikon(this, ikon, 22, warnaIkon))
        val tengah = kolom()
        tengah.addView(Ui.teks(this, judul, 15f, cTeks, tebal = true, satuBaris = true))
        if (sub.isNotEmpty()) {
            tengah.addView(Ui.teks(this, sub, 12.5f, cTeks2).apply { setLineSpacing(0f, 1.1f) }, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(3) })
        }
        b.addView(tengah, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginStart = dp(12) })
        kanan?.let { b.addView(it) }
        return b
    }

    // =====================================================================================
    // Menu ⋮ di header (sama di semua tab)
    // =====================================================================================

    private var tombolMenu: View? = null
    private var menuTerbuka: PopupWindow? = null

    private fun tampilMenu() {
        val jangkar = tombolMenu ?: return
        menuTerbuka?.dismiss()
        val lebar = dp(260)
        val isi = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = Ui.panel(this@BerandaActivity, cPanel, cAksen, 12)
        }
        val popup = PopupWindow(isi, lebar, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.isOutsideTouchable = true
        popup.elevation = dpf(8f)
        popup.setOnDismissListener { if (menuTerbuka === popup) menuTerbuka = null }
        menuTerbuka = popup

        fun baris(ikon: Int, judul: String, sub: String?, aktif: Boolean = false, aksi: () -> Unit) {
            val b = LinearLayout(this@BerandaActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(9), dp(10), dp(9))
                val tekan = TypedValue()
                this@BerandaActivity.theme.resolveAttribute(android.R.attr.selectableItemBackground, tekan, true)
                setBackgroundResource(tekan.resourceId)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    popup.dismiss()
                    aksi()
                }
            }
            val warnaKotak = if (aktif) cAksen else cAksenLembut
            val kotak = FrameLayout(this@BerandaActivity).apply {
                background = Ui.panel(this@BerandaActivity, warnaKotak, warnaKotak, 7)
                addView(
                    Ui.ikon(this@BerandaActivity, if (aktif) Ik.check else ikon, 18, if (aktif) cDiAksen else cAksen),
                    FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER),
                )
            }
            val tengah = LinearLayout(this@BerandaActivity).apply { orientation = LinearLayout.VERTICAL }
            tengah.addView(Ui.teks(this@BerandaActivity, judul, 15f, if (aktif) cAksen else cTeks, satuBaris = true))
            if (sub != null) {
                tengah.addView(
                    Ui.teks(this@BerandaActivity, sub, 12.5f, cTeks2, satuBaris = true),
                    LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(2) },
                )
            }
            b.addView(kotak, LinearLayout.LayoutParams(dp(34), dp(34)))
            b.addView(tengah, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginStart = dp(12) })
            isi.addView(b, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        }

        baris(Ik.search, "Cari berkas", "Cari di semua penyimpanan") {
            startActivity(JelajahActivity.cari(this))
        }
        val diPengaturan = tabAktif == TAB_PENGATURAN
        baris(
            Ik.sliders,
            "Pengaturan",
            if (diPengaturan) "Sedang dibuka" else "Tema, nama HP, folder tujuan",
            aktif = diPengaturan,
        ) {
            pilihTab(TAB_PENGATURAN)
        }
        isi.addView(
            View(this).apply { setBackgroundColor(cGaris) },
            LinearLayout.LayoutParams(Ui.ISI, dp(1)).apply { setMargins(dp(10), dp(6), dp(10), dp(6)) },
        )
        baris(Ik.heart, "Dukung pengembang", null) { bukaDukungPengembang() }
        baris(Ik.info, "Tentang RFile", "Versi ${versiAplikasi()}") { tampilTentang() }

        // Rata kanan dengan tombol ⋮, tepat di bawah header.
        popup.showAsDropDown(jangkar, jangkar.width - lebar, dp(4))
    }

    private fun bukaDukungPengembang() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(LINK_DUKUNG)))
        } catch (e: Exception) {
            Ui.toast(this, "Tidak ada browser untuk membuka link")
        }
    }

    private fun tampilTentang() {
        AlertDialog.Builder(this)
            .setTitle("Tentang RFile")
            .setMessage("RFile ${versiAplikasi()}")
            .setPositiveButton("Tutup", null)
            .show()
    }

    private fun chevron(): ImageView = Ui.ikon(this, Ik.chev, 18, cTeks2).apply {
        layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(8) }
    }

    private fun ukuranBesar(b: Long): Pair<String, String> {
        val gb = 1024.0 * 1024 * 1024
        val mb = 1024.0 * 1024
        return when {
            b >= gb -> String.format(Locale.US, "%.1f", b / gb).replace('.', ',') to "GB"
            b >= mb -> String.format(Locale.US, "%.1f", b / mb).replace('.', ',') to "MB"
            else -> String.format(Locale.US, "%.0f", b / 1024.0).replace('.', ',') to "KB"
        }
    }

    // =====================================================================================
    // Beranda
    // =====================================================================================

    private fun buatTabBeranda(): View {
        val gulung = ScrollView(this)
        val isi = kolom().apply { setPadding(dp(16), dp(4), dp(16), dp(24)) }

        // Kartu utama: cincin, angka, dan rincian per jenis
        val kartu = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = Ui.panel(this@BerandaActivity, cPanel, cGaris, 12)
        }
        cincin = CincinView(this)
        kartu.addView(cincin, LinearLayout.LayoutParams(dp(142), dp(142)))
        val kanan = kolom()
        kanan.addView(Ui.teks(this, "Memori internal", 13f, cTeks2))
        val baris = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        teksAngka = Ui.teks(this, "-", 36f, cTeks, ringan = true)
        baris.addView(teksAngka)
        teksSatuan = Ui.teks(this, "", 14f, cTeks2).apply { setPadding(dp(6), 0, 0, dp(6)) }
        baris.addView(teksSatuan)
        kanan.addView(baris)
        teksDari = Ui.teks(this, "", 12.5f, cTeks2)
        kanan.addView(teksDari)
        teksPindai = Ui.teks(this, "", 11.5f, cTeks3).apply { setPadding(0, dp(4), 0, dp(6)) }
        teksPindai.setOnClickListener { if (!Penyimpanan.punyaAkses(this)) Penyimpanan.bukaPengaturanAkses(this) }
        kanan.addView(teksPindai)
        wadahLegenda = kolom()
        kanan.addView(wadahLegenda)
        kartu.addView(kanan, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
        isi.addView(kartu, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        // Pita emas: yang bisa dibersihkan
        val pita = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Ui.panel(this@BerandaActivity, cEmasLembut, cEmas, 10)
            isClickable = true
            isFocusable = true
            setOnClickListener { startActivity(Intent(this@BerandaActivity, AnalisisActivity::class.java)) }
        }
        pita.addView(Ui.ikon(this, Ik.spark, 20, cEmas))
        teksBersih = Ui.teks(this, "Memindai…", 14.5f, cEmas, tebal = true, satuBaris = true)
        pita.addView(teksBersih, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginStart = dp(10) })
        pita.addView(Ui.teks(this, "Analisis", 13f, cEmas, tebal = true))
        pita.addView(chevron().apply { setColorFilter(cEmas) })
        isi.addView(pita, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(10) })

        // Aksi cepat: dulu ada di tab Kirim Cepat, sekarang langsung di Beranda
        val aksiCepat = listOf(
            AksiCepat(Ik.send, "Kirim file", "Ke HP lain di sekitar") {
                startActivity(Intent(this, PilihKirimActivity::class.java))
            },
            AksiCepat(Ik.download, "Terima file", "Berkas masuk ke folder tujuan") {
                startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_AKSI, MainActivity.AKSI_TERIMA))
            },
            AksiCepat(Ik.archive, "Cadangkan aplikasi", "Simpan APK aplikasi terpasang") {
                startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_HALAMAN, 0))
            },
            AksiCepat(Ik.paket, "Pasang APK", "Pilih .apk lalu pasang") {
                startActivity(Intent(this, PilihBerkasActivity::class.java).putExtra(PilihBerkasActivity.EXTRA_PASANG, true))
            },
        )
        isi.addView(label("Aksi cepat"))
        for (pasang in aksiCepat.chunked(2)) {
            val baris = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (a in pasang) baris.addView(tileAksi(a), LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            isi.addView(baris, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { setMargins(-dp(4), 0, -dp(4), 0) })
        }

        // Kartu SD dan USB, hanya kalau ada
        wadahVolume = kolom()
        isi.addView(wadahVolume, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        isi.addView(label("Kategori"))
        for (pasang in urutTile.chunked(3)) {
            val baris = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in pasang) baris.addView(tileKategori(k), LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            isi.addView(baris, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { setMargins(-dp(4), 0, -dp(4), 0) })
        }

        // Brankas: keterangannya berubah sesuai keadaan (belum dibuat atau sudah ada)
        isi.addView(label("Keamanan"))
        teksBrankas = Ui.teks(this, "", 12.5f, cTeks2).apply { setLineSpacing(0f, 1.1f) }
        val brankas = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Ui.panel(this@BerandaActivity, cPanel, cGaris, 10)
            isClickable = true
            isFocusable = true
            setOnClickListener { startActivity(Intent(this@BerandaActivity, BrankasActivity::class.java)) }
        }
        brankas.addView(Ui.ikon(this, Ik.lock, 22, cAksen))
        val kolomBrankas = kolom()
        kolomBrankas.addView(Ui.teks(this, "Brankas", 15f, cTeks, tebal = true, satuBaris = true))
        kolomBrankas.addView(teksBrankas, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(3) })
        brankas.addView(kolomBrankas, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginStart = dp(12) })
        brankas.addView(chevron())
        isi.addView(brankas, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        gulung.addView(isi)
        return gulung
    }

    private fun tileKategori(k: Kategori): View {
        val t = kolom().apply {
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = Ui.panel(this@BerandaActivity, cPanel, cGaris, 10)
            isClickable = true
            isFocusable = true
            setOnClickListener { startActivity(JelajahActivity.kategori(this@BerandaActivity, k)) }
        }
        val warna = k.warna(this)
        val kotakIkon = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(6f)
                setColor(redupkan(warna, 0x33))
            }
            addView(Ui.ikon(this@BerandaActivity, k.ikon, 20, warna), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        }
        t.addView(kotakIkon, LinearLayout.LayoutParams(dp(34), dp(34)))
        t.addView(Ui.teks(this, if (k == Kategori.APK) "APK" else k.label, 14f, cTeks, tebal = true, satuBaris = true).apply { setPadding(0, dp(10), 0, 0) })
        val jumlah = Ui.teks(this, "…", 12f, cTeks2, satuBaris = true)
        teksJumlahKat[k] = jumlah
        t.addView(jumlah)
        return t
    }

    private class AksiCepat(val ikon: Int, val judul: String, val sub: String, val aksi: () -> Unit)

    private fun tileAksi(a: AksiCepat): View {
        val t = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = Ui.panel(this@BerandaActivity, cPanel, cGaris, 10)
            isClickable = true
            isFocusable = true
            setOnClickListener { a.aksi() }
        }
        t.addView(Ui.ikon(this, a.ikon, 22, cAksen))
        val tengah = kolom()
        tengah.addView(Ui.teks(this, a.judul, 14f, cTeks, tebal = true, satuBaris = true))
        tengah.addView(
            Ui.teks(this, a.sub, 11.5f, cTeks2).apply { setLineSpacing(0f, 1.05f) },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(2) },
        )
        t.addView(tengah, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginStart = dp(8) })
        return t
    }

    private fun perbaruiBeranda() {
        val volume = Penyimpanan.daftar(this)
        val internal = volume.firstOrNull { it.jenis == Volume.Jenis.INTERNAL }
        val hasil = IndeksPenyimpanan.hasil
        val izin = Penyimpanan.punyaAkses(this)
        val total = internal?.total ?: 0L
        val terpakai = internal?.terpakai ?: 0L
        val persen = if (total > 0) (terpakai * 100 / total).toInt() else 0

        val perKategori = urutKategori.associateWith { hasil?.total(it) ?: 0L }
        val lainnya = (terpakai - perKategori.values.sum()).coerceAtLeast(0L)
        val segmen = ArrayList<Pair<Float, Int>>()
        if (hasil != null) {
            for (k in urutKategori) segmen.add(perKategori.getValue(k).toFloat() to k.warna(this))
            segmen.add(lainnya.toFloat() to Kategori.LAIN.warna(this))
        }
        cincin.atur(segmen, total.toFloat().coerceAtLeast(1f), "$persen%", "terpakai")

        val (angka, satuan) = ukuranBesar(terpakai)
        teksAngka.text = angka
        teksSatuan.text = satuan
        teksDari.text = "dari ${formatUkuran(total)}"

        teksPindai.text = when {
            !izin -> "Ketuk untuk memberi izin akses file"
            IndeksPenyimpanan.sedang -> "Memindai… ${formatAngka(hasil?.entri?.size ?: 0)} berkas"
            hasil != null -> "${formatAngka(hasil.entri.size)} berkas dianalisis"
            else -> "Memindai isi penyimpanan…"
        }
        teksPindai.setTextColor(if (!izin) cEmas else cTeks3)

        wadahLegenda.removeAllViews()
        val legenda = urutKategori.map { (if (it == Kategori.APK) "APK" else it.label) to (perKategori.getValue(it) to it.warna(this)) } +
            listOf("Lainnya" to (lainnya to Kategori.LAIN.warna(this)))
        for ((nama, nilai) in legenda) {
            val baris = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(3), 0, dp(3))
            }
            baris.addView(View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(nilai.second) } }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
            baris.addView(Ui.teks(this, nama, 12.5f, cTeks2), LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
            baris.addView(Ui.teks(this, if (hasil == null) "…" else formatUkuran(nilai.first), 12.5f, cTeks, tebal = true))
            wadahLegenda.addView(baris)
        }

        val besarTotal = hasil?.entri?.filter { it.ukuran > BATAS_BESAR }?.sumOf { it.ukuran }
        teksBersih.text = when {
            !izin -> "Izin akses diperlukan"
            besarTotal == null -> "Memindai isi penyimpanan…"
            besarTotal == 0L -> "Tidak ada file besar"
            else -> "${formatUkuran(besarTotal)} bisa dibersihkan"
        }

        wadahVolume.removeAllViews()
        for (v in volume.filter { it.jenis != Volume.Jenis.INTERNAL }) {
            // Kartu SD dan USB ikut tampil hanya kalau benar-benar terpasang
            val pct = if (v.total > 0) (v.terpakai * 100 / v.total).toInt() else 0
            val kartu = kolom().apply {
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = Ui.panel(this@BerandaActivity, cPanel, cGaris, 10)
            }
            val judul = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            judul.addView(
                Ui.ikon(this, if (v.jenis == Volume.Jenis.USB) Ik.plug else Ik.sd, 18, cAksen),
                LinearLayout.LayoutParams(dp(18), dp(18)),
            )
            judul.addView(Ui.teks(this, v.label, 13.5f, cTeks, tebal = true, satuBaris = true), LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginStart = dp(8) })
            judul.addView(Ui.teks(this, "$pct%", 12.5f, cTeks2))
            kartu.addView(judul)
            kartu.addView(Ui.teks(this, "${formatUkuran(v.terpakai)} dari ${formatUkuran(v.total)}", 12f, cTeks2).apply { setPadding(0, dp(3), 0, dp(6)) })
            kartu.addView(GarisSegmen(this, 30).also { it.persen = pct.toFloat() }, LinearLayout.LayoutParams(Ui.ISI, dp(6)))
            wadahVolume.addView(kartu, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(10) })
        }

        for (k in urutTile) {
            teksJumlahKat[k]?.text = if (hasil == null) "…" else "${formatAngka(hasil.jumlah(k))} berkas"
        }

        teksBrankas.text = if (BrankasEngine(File(filesDir, "brankas")).sudahDibuat) {
            "Terkunci PIN atau sidik jari"
        } else {
            "Belum dibuat. Ketuk untuk membuat"
        }
    }

    // =====================================================================================
    // Jaringan
    // =====================================================================================

    private fun buatTabJaringan(): View {
        val frame = FrameLayout(this)
        val gulung = ScrollView(this)
        val isi = kolom().apply { setPadding(dp(16), dp(4), dp(16), dp(96)) }
        isi.addView(judulTab("Jaringan dan awan"), LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        isi.addView(label("Penyimpanan awan"))
        for (pasang in listOf(listOf("Google Drive", "Dropbox"), listOf("OneDrive", "Box"))) {
            val baris = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (nama in pasang) {
                val tile = if (nama == "Google Drive") tileDrive() else tileAwan(nama)
                baris.addView(tile, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            }
            isi.addView(baris, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { setMargins(-dp(4), 0, -dp(4), 0) })
        }

        isi.addView(label("Server dan perangkat lain"))
        wadahServer = kolom()
        isi.addView(wadahServer, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        teksKosongServer = Ui.teks(this, "Belum ada server. Ketuk + untuk menambah SMB, FTP, FTPS, SFTP, atau WebDAV.", 13f, cTeks3).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        }
        isi.addView(teksKosongServer, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        gulung.addView(isi)
        frame.addView(gulung, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))
        frame.addView(
            Ui.fab(this, Ik.plus) { formServer.launch(Intent(this, ServerFormActivity::class.java)) },
            FrameLayout.LayoutParams(dp(58), dp(58), Gravity.BOTTOM or Gravity.END).apply { marginEnd = dp(18); bottomMargin = dp(18) },
        )
        return frame
    }

    /** Tile Google Drive: membuka layar sambung, dan menampilkan akun yang tersambung. */
    private fun tileDrive(): View {
        val t = kolom().apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Ui.panel(this@BerandaActivity, cPanel, cGaris, 10)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                formSambungDrive.launch(Intent(this@BerandaActivity, SambungDriveActivity::class.java))
            }
        }
        t.addView(Ui.ikon(this, Ik.cloud, 24, cAksen))
        t.addView(Ui.teks(this, "Google Drive", 14.5f, cTeks, tebal = true, satuBaris = true).apply { setPadding(0, dp(10), 0, 0) })
        statusDrive = Ui.teks(this, "Belum tersambung", 12.5f, cTeks3, satuBaris = true)
        t.addView(statusDrive)
        return t
    }

    private fun segarStatusDrive() {
        val tv = statusDrive ?: return
        val email = DriveAkun.emailTersambung(this)
        if (email != null) {
            tv.text = "Tersambung · $email"
            tv.setTextColor(cHijau)
        } else {
            tv.text = "Belum tersambung"
            tv.setTextColor(cTeks3)
        }
    }

    private fun tileAwan(nama: String): View {
        val t = kolom().apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Ui.panel(this@BerandaActivity, cPanel, cGaris, 10)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                AlertDialog.Builder(this@BerandaActivity)
                    .setTitle(nama)
                    .setMessage(
                        "$nama belum bisa dipakai. Akses ke layanan ini butuh pendaftaran aplikasi resmi di pengembangnya (OAuth) " +
                            "dan belum dikerjakan. Sementara itu, pakai server SMB, FTP, SFTP, atau WebDAV di bawah.",
                    )
                    .setPositiveButton("Mengerti", null)
                    .show()
            }
        }
        t.addView(Ui.ikon(this, Ik.cloud, 24, cAksen))
        t.addView(Ui.teks(this, nama, 14.5f, cTeks, tebal = true, satuBaris = true).apply { setPadding(0, dp(10), 0, 0) })
        t.addView(Ui.teks(this, "Segera hadir", 12.5f, cEmas))
        return t
    }

    private fun warnaJenis(j: JenisServer): Int = when (j) {
        JenisServer.SMB -> cAksen
        JenisServer.FTP, JenisServer.FTPS -> cEmas
        JenisServer.SFTP -> Kategori.VIDEO.warna(this)
        JenisServer.WEBDAV -> Kategori.DOKUMEN.warna(this)
    }

    private fun segarJaringan() {
        if (!this::wadahServer.isInitialized) return
        val store = ServerStore(this)
        val semua = store.daftar()
        wadahServer.removeAllViews()
        teksKosongServer.visibility = if (semua.isEmpty()) View.VISIBLE else View.GONE
        for (s in semua) {
            val warnaJenis = warnaJenis(s.jenis)
            val lencana = Ui.teks(this, s.jenis.label, 11f, warnaJenis, tebal = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(5), dp(8), dp(5))
                background = Ui.panel(this@BerandaActivity, cPanel, warnaJenis, 4)
            }
            val kolomTeks = kolom()
            kolomTeks.addView(Ui.teks(this, s.nama, 15f, cTeks, tebal = true, satuBaris = true))
            kolomTeks.addView(Ui.teks(this, s.alamat(), 12f, cTeks2, satuBaris = true).apply { setPadding(0, dp(2), 0, 0) })
            val warnaStatus = when (s.status) {
                1 -> Kategori.APK.warna(this)
                2 -> cMerah
                else -> cTeks3
            }
            val titik = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(warnaStatus) } }
            val baris = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(12), dp(14), dp(12))
                background = Ui.panel(this@BerandaActivity, cPanel, cGaris, 10)
                isClickable = true
                isFocusable = true
                setOnClickListener { startActivity(JelajahServerActivity.buka(this@BerandaActivity, s.id)) }
                setOnLongClickListener { menuServer(s); true }
            }
            baris.addView(lencana, LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { marginEnd = dp(12) })
            baris.addView(kolomTeks, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
            baris.addView(titik, LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginStart = dp(8) })
            wadahServer.addView(baris, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { bottomMargin = dp(8) })
        }
    }

    private fun menuServer(s: Server) {
        Lembar.menu(
            this, s.nama,
            listOf(
                Lembar.Pilihan(Ik.edit, "Ubah") {
                    formServer.launch(Intent(this, ServerFormActivity::class.java).putExtra(ServerFormActivity.EXTRA_ID, s.id))
                },
                Lembar.Pilihan(Ik.trash, "Hapus", cMerah) {
                    Ui.tanyaYa(
                        this, "Hapus ${s.nama}?",
                        "Server dan kata sandinya dihapus dari HP. Berkas di server tidak ikut terhapus.",
                        "Hapus",
                    ) {
                        ServerStore(this).hapus(s.id)
                        segarJaringan()
                    }
                },
            ),
        )
    }

    // =====================================================================================
    // Pengaturan
    // =====================================================================================

    private fun buatTabPengaturan(): View {
        val gulung = ScrollView(this)
        val isi = kolom().apply { setPadding(dp(16), dp(4), dp(16), dp(24)) }
        isi.addView(judulTab("Pengaturan"), LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        isi.addView(label("Tampilan"))
        wadahTema = kolom()
        isi.addView(wadahTema, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        isi.addView(label("Kirim Cepat"))
        val kartuNama = kolom().apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Ui.panel(this@BerandaActivity, cPanel, cGaris, 10)
        }
        kartuNama.addView(Ui.teks(this, "Nama HP", 15f, cTeks, tebal = true))
        kartuNama.addView(Ui.teks(this, "Nama ini terlihat oleh HP lain saat kirim.", 12.5f, cTeks2).apply { setPadding(0, dp(2), 0, dp(8)) })
        val etNama = Ui.isian(this, android.os.Build.MODEL.orEmpty().ifBlank { "HP Android" }, PengaturanKirim.namaTersimpan(this))
        etNama.doAfterTextChanged { PengaturanKirim.simpanNama(this@BerandaActivity, it?.toString().orEmpty()) }
        kartuNama.addView(etNama, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        isi.addView(kartuNama, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        wadahSambung = kolom()
        isi.addView(wadahSambung, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(8) })

        isi.addView(label("Penyimpanan"))
        isi.addView(
            barisMenu(Ik.folder, "Folder tujuan", "Atur folder tujuan di memori internal atau kartu SD", chevron(), aksi = {
                startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_HALAMAN, 2))
            }),
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS),
        )
        isi.addView(
            barisMenu(Ik.scissors, "Analisis penyimpanan", "Lihat yang bisa dibersihkan dan folder terbesar", chevron(), aksi = {
                startActivity(Intent(this, AnalisisActivity::class.java))
            }),
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(8) },
        )

        isi.addView(label("Lainnya"))
        isi.addView(
            barisMenu(Ik.heart, "Dukung pengembang", "Traktir kopi lewat Saweria", chevron(), warnaIkon = cEmas, aksi = {
                bukaDukungPengembang()
            }),
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS),
        )
        isi.addView(
            Ui.teks(this, "RFile ${versiAplikasi()}", 12.5f, cTeks3).apply { gravity = Gravity.CENTER; setPadding(0, dp(18), 0, 0) },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS),
        )

        gulung.addView(isi)
        return gulung
    }

    @Suppress("DEPRECATION")
    private fun versiAplikasi(): String = try {
        val info = packageManager.getPackageInfo(packageName, 0)
        "${info.versionName} (build ${info.versionCode})"
    } catch (e: Exception) {
        ""
    }

    private fun segarPengaturan() {
        if (!this::wadahTema.isInitialized) return
        val mode = Tema.mode(this)
        wadahTema.removeAllViews()
        val baris = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val pilihan = listOf("Ikuti HP" to Tema.IKUTI, "Gelap" to Tema.GELAP, "Terang" to Tema.TERANG)
        for ((nama, nilai) in pilihan) {
            baris.addView(
                Ui.chip(this, nama, nilai == mode) {
                    if (nilai != mode) {
                        Tema.atur(this, nilai)
                        recreate()
                    }
                },
                LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { setMargins(0, 0, dp(8), 0) },
            )
        }
        wadahTema.addView(baris, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        wadahSambung.removeAllViews()
        val aktif = PengaturanKirim.sambungLangsung(this)
        wadahSambung.addView(
            barisMenu(Ik.wifi, "Sambung langsung", "Nyalakan kalau HP penerima tidak satu Wi-Fi", null, aksi = null).also { b ->
                b.addView(
                    Ui.chip(this, if (aktif) "Aktif" else "Mati", aktif) {
                        PengaturanKirim.aturSambungLangsung(this, !aktif)
                        segarPengaturan()
                    },
                )
            },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS),
        )
    }

}
