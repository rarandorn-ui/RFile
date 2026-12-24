package com.bosmuda.backupapk

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Menjelajah isi Google Drive dengan susunan mirip Drive resmi: tampilan grid atau daftar,
 * tombol Baru untuk unggah dan folder baru, dan menu bawah.
 * Unggah, unduh, buat folder, dan pindah ke Sampah Drive sudah berfungsi.
 * Pencarian, urutan, tab Komputer, kamera, dan menu bawah masih nonaktif.
 */
class DriveJelajahActivity : DasarActivity() {

    private data class Pijakan(val id: String, val nama: String)

    private data class Aksi(val teks: String, val gaya: GayaTombol, val kerjakan: () -> Unit)

    /** Jalur folder dari Drive saya sampai folder yang sedang dibuka. */
    private val tumpukan = ArrayList<Pijakan>()
    private var isi: List<BerkasDrive> = emptyList()
    private var nomorMuat = 0

    /** True: tampilan grid seperti Drive resmi. False: tampilan daftar. */
    private var tampilGrid = true
    private var menuBaruTerbuka = false
    private var fotoTerpasang: String? = null
    private var berkasLokal: List<Uri> = emptyList()
    private lateinit var bannerLokal: LinearLayout
    private lateinit var teksLokal: TextView

    /** Hanya satu tugas unggah, unduh, atau buat folder yang berjalan dalam satu waktu. */
    @Volatile private var tugasAktif = false
    @Volatile private var batalTugas = false

    private lateinit var tombolKiri: FrameLayout
    private lateinit var ikonKiri: ImageView
    private lateinit var avatarView: TextView
    private lateinit var jalurView: TextView
    private lateinit var ikonMode: ImageView
    private lateinit var kartuKerja: LinearLayout
    private lateinit var kartuNama: TextView
    private lateinit var kartuSub: TextView
    private lateinit var kartuBar: ProgressBar
    private lateinit var pesanBox: LinearLayout
    private lateinit var daftar: ListView
    private lateinit var kisi: GridView
    private lateinit var fabKolom: LinearLayout
    private lateinit var fabMenu: LinearLayout
    private lateinit var fabKamera: View
    private lateinit var fabIkon: ImageView
    private lateinit var fabLabel: TextView

    private val masukUlang = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { hasil ->
        runCatching {
            GoogleSignIn.getSignedInAccountFromIntent(hasil.data).getResult(ApiException::class.java)
        }.getOrNull()?.email?.let { DriveAkun.simpan(this, it) }
        muat()
    }

    private val pilihBerkas = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) mulaiUnggah(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tumpukan.add(Pijakan("root", "Drive saya"))
        berkasLokal = intent.getStringArrayListExtra(EXTRA_DRIVE_BERKAS_LOKAL).orEmpty().map { Uri.fromFile(java.io.File(it)) }

        val akar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        akar.addView(bilahAtas(), LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        akar.addView(bilahTab(), LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        jalurView = Ui.teks(this, "", 12f, cTeks2, satuBaris = true).apply {
            ellipsize = TextUtils.TruncateAt.START
            setPadding(dp(16), dp(8), dp(16), dp(2))
            visibility = View.GONE
        }
        akar.addView(jalurView, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        akar.addView(bilahUrut(), LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        // Berkas dari tombol Ke Drive di Jelajah: pilih folder tujuan dulu, lalu diunggah
        teksLokal = Ui.teks(this, "", 13f, cTeks, tebal = true)
        bannerLokal = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Ui.panel(this@DriveJelajahActivity, cPanel, cAksen, 10)
            visibility = View.GONE
            addView(teksLokal)
            addView(
                Ui.tombol(this@DriveJelajahActivity, "Unggah ke folder ini", GayaTombol.UTAMA) { unggahLokal() },
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(10) },
            )
            addView(
                Ui.tombol(this@DriveJelajahActivity, "Batal", GayaTombol.GARIS) {
                    berkasLokal = emptyList()
                    perbaruiBannerLokal()
                },
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(8) },
            )
        }
        akar.addView(bannerLokal, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply {
            leftMargin = dp(14)
            rightMargin = dp(14)
            bottomMargin = dp(6)
        })

        kartuNama = Ui.teks(this, "", 13f, cTeks, tebal = true, satuBaris = true)
        kartuSub = Ui.teks(this, "", 11.5f, cTeks2, satuBaris = true).apply { setPadding(0, dp(3), 0, 0) }
        kartuBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(cAksen)
            progressBackgroundTintList = ColorStateList.valueOf(cGaris)
        }
        kartuKerja = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Ui.panel(this@DriveJelajahActivity, cPanel, cGaris, 10)
            visibility = View.GONE
        }
        kartuKerja.addView(kartuNama)
        kartuKerja.addView(kartuSub)
        kartuKerja.addView(kartuBar, LinearLayout.LayoutParams(Ui.ISI, dp(6)).apply { topMargin = dp(8) })
        kartuKerja.addView(
            Ui.tombol(this, "Batal", GayaTombol.GARIS) { batalTugas = true },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(10) },
        )
        akar.addView(kartuKerja, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply {
            leftMargin = dp(14)
            rightMargin = dp(14)
            bottomMargin = dp(6)
        })

        val konten = FrameLayout(this)

        daftar = ListView(this).apply {
            divider = ColorDrawable(cGaris)
            dividerHeight = dp(1)
            setClipToPadding(false)
            setPadding(0, 0, 0, dp(120))
            visibility = View.GONE
            adapter = Daftar()
            setOnItemClickListener { _, _, posisi, _ -> bukaBaris(isi[posisi]) }
            setOnItemLongClickListener { _, _, posisi, _ ->
                tampilMenu(isi[posisi])
                true
            }
        }
        konten.addView(daftar, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))

        kisi = GridView(this).apply {
            setNumColumns(2)
            setHorizontalSpacing(dp(10))
            setVerticalSpacing(dp(10))
            setStretchMode(GridView.STRETCH_COLUMN_WIDTH)
            setClipToPadding(false)
            setPadding(dp(12), dp(4), dp(12), dp(120))
            visibility = View.GONE
            adapter = Kisi()
            setOnItemClickListener { _, _, posisi, _ -> bukaBaris(isi[posisi]) }
            setOnItemLongClickListener { _, _, posisi, _ ->
                tampilMenu(isi[posisi])
                true
            }
        }
        konten.addView(kisi, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))

        pesanBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(28), dp(18), dp(24))
            visibility = View.GONE
        }
        konten.addView(pesanBox, FrameLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS, Gravity.TOP))

        fabKolom = bangunFab()
        val lpFab = FrameLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS, Gravity.END or Gravity.BOTTOM)
        lpFab.setMargins(0, 0, dp(16), dp(16))
        konten.addView(fabKolom, lpFab)

        akar.addView(konten, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))
        akar.addView(Ui.garisPemisah(this))
        akar.addView(bilahBawah(), LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        pasangTampilan(akar)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (menuBaruTerbuka) {
                        tutupMenuBaru()
                        return
                    }
                    naik()
                }
            },
        )
        tampilGrid = bacaTampilGrid()
        terapkanMode()
        perbaruiFab()
        perbaruiBannerLokal()
        muat()
    }

    // ---------- Susunan layar ----------

    /** Bilah atas: tombol menu (atau panah kembali di dalam folder), kolom cari, dan avatar akun. */
    private fun bilahAtas(): LinearLayout {
        tombolKiri = Ui.tombolIkon(this, Ik.menu, cTeks) { tekanKiri() }
        ikonKiri = tombolKiri.getChildAt(0) as ImageView

        val pencari = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            minimumHeight = dp(42)
            background = Ui.panel(this@DriveJelajahActivity, cPanel, cGaris, 10)
            addView(Ui.ikon(this@DriveJelajahActivity, Ik.search, 18, cTeks2))
            addView(
                Ui.teks(this@DriveJelajahActivity, "Telusuri di Drive", 14f, cTeks2, satuBaris = true),
                LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { marginStart = dp(10) },
            )
        }
        pencari.setOnClickListener { tanyaCari() }

        avatarView = Ui.teks(this, "?", 15f, cDiAksen, tebal = true).apply {
            gravity = Gravity.CENTER
            background = lingkaran(cAksen)
        }
        avatarView.setOnClickListener {
            val email = DriveAkun.emailTersambung(this) ?: "belum tersambung"
            Ui.toast(this, "Akun: $email")
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(10), dp(14), dp(8))
            addView(tombolKiri)
            addView(
                pencari,
                LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply {
                    marginStart = dp(4)
                    marginEnd = dp(10)
                },
            )
            addView(avatarView, LinearLayout.LayoutParams(dp(36), dp(36)))
        }
    }

    /** Dua tab: Drive Saya (aktif) dan Komputer (belum ada). */
    private fun bilahTab(): LinearLayout {
        val tabDrive = tabItem("Drive Saya", true).apply { setOnClickListener { keAkar() } }
        val tabKomputer = tabItem("Komputer", false)
        tabKomputer.visibility = View.GONE

        val deret = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(tabDrive, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
            addView(tabKomputer, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(deret, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
            addView(Ui.garisPemisah(this@DriveJelajahActivity))
        }
    }

    private fun tabItem(judul: String, aktif: Boolean): LinearLayout {
        val warna = if (aktif) cAksen else cTeks2
        val teks = Ui.teks(this, judul, 14f, warna, tebal = aktif).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(10))
        }
        val garisBawah = View(this).apply {
            setBackgroundColor(if (aktif) cAksen else 0x00000000)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(teks, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
            addView(garisBawah, LinearLayout.LayoutParams(Ui.ISI, dp(3)))
        }
    }

    /** Baris urutan dan tombol ganti tampilan grid atau daftar. */
    private fun bilahUrut(): LinearLayout {
        val urut = Ui.chip(this, "Nama ↑", false) {
            Ui.toast(this, "Daftar diurutkan menurut nama, folder dulu")
        }
        val tombolMode = Ui.tombolIkon(this, Ik.grid, cTeks2) { gantiMode() }
        ikonMode = tombolMode.getChildAt(0) as ImageView

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(8), dp(6))
            addView(urut, LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS))
            addView(View(this@DriveJelajahActivity), LinearLayout.LayoutParams(0, 0, 1f))
            addView(tombolMode)
        }
    }

    /** Menu bawah: Beranda, Berbintang, Dibagikan (belum ada), dan File (aktif, kembali ke Drive saya). */
    private fun bilahBawah(): LinearLayout {
        val beranda = itemNav(Ik.home, "Beranda", false)
        beranda.setOnClickListener { keAkar() }
        val berbintang = itemNav(Ik.star, "Berbintang", false)
        berbintang.setOnClickListener { bukaSpesial("bintang", "Berbintang") }
        val dibagikan = itemNav(Ik.user, "Dibagikan", false)
        dibagikan.setOnClickListener { bukaSpesial("dibagikan", "Dibagikan") }
        val berkasNav = itemNav(Ik.folder, "File", true)
        berkasNav.setOnClickListener { keAkar() }

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(cPanel)
            setPadding(dp(8), dp(6), dp(8), dp(8))
            addView(beranda, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
            addView(berbintang, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
            addView(dibagikan, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
            addView(berkasNav, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
        }
    }

    private fun itemNav(ikon: Int, label: String, aktif: Boolean): LinearLayout {
        val warna = if (aktif) cAksen else cTeks2
        val ikonView = Ui.ikon(this, ikon, 22, warna)
        val teks = Ui.teks(this, label, 11f, warna, tebal = aktif).apply { gravity = Gravity.CENTER }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(8), dp(4), dp(8))
            if (aktif) background = Ui.panel(this@DriveJelajahActivity, cAksenLembut, cAksen, 8)
            addView(ikonView)
            addView(teks, LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { topMargin = dp(3) })
        }
    }

    /** Tombol Baru dengan menu Unggah berkas dan Folder baru. Tombol kamera belum tersedia. */
    private fun bangunFab(): LinearLayout {
        fabMenu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = Ui.panel(this@DriveJelajahActivity, cPanel2, cGaris, 10)
            visibility = View.GONE
            addView(
                barisMenu(Ik.upload, "Unggah berkas") { pilihUnggah() },
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS),
            )
            addView(
                barisMenu(Ik.folderplus, "Folder baru") { tanyaFolderBaru() },
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS),
            )
        }

        val kamera = FrameLayout(this).apply {
            background = lingkaran(cPanel2, cGaris)
            addView(
                Ui.ikon(this@DriveJelajahActivity, Ik.camera, 22, cTeks2),
                FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER),
            )
        }
        kamera.visibility = View.GONE
        fabKamera = kamera

        fabIkon = Ui.ikon(this, Ik.plus, 20, cDiAksen)
        fabLabel = Ui.teks(this, "Baru", 14f, cDiAksen, tebal = true)
        val tombolBaru = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(50)
            setPadding(dp(16), 0, dp(20), 0)
            background = Ui.panel(this@DriveJelajahActivity, cAksen, 0, 10)
            isClickable = true
            isFocusable = true
            addView(fabIkon)
            addView(fabLabel, LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { marginStart = dp(8) })
            setOnClickListener { bukaTutupMenu() }
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            addView(fabMenu, LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { bottomMargin = dp(12) })
            addView(fabKamera, LinearLayout.LayoutParams(dp(52), dp(52)).apply { bottomMargin = dp(12) })
            addView(tombolBaru, LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS))
        }
    }

    /** Satu baris di menu Baru. Menu ditutup dulu, lalu tindakannya dijalankan. */
    private fun barisMenu(ikon: Int, label: String, aksi: () -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(46)
        setPadding(dp(12), dp(8), dp(18), dp(8))
        background = Ui.panelTekan(this@DriveJelajahActivity, cPanel2, 8)
        isClickable = true
        isFocusable = true
        addView(Ui.ikon(this@DriveJelajahActivity, ikon, 20, cTeks2))
        addView(
            Ui.teks(this@DriveJelajahActivity, label, 14f, cTeks),
            LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { marginStart = dp(12) },
        )
        setOnClickListener {
            tutupMenuBaru()
            aksi()
        }
    }

    private fun lingkaran(warna: Int, garis: Int? = null): GradientDrawable {
        val gambar = GradientDrawable()
        gambar.setShape(GradientDrawable.OVAL)
        gambar.setColor(warna)
        if (garis != null) gambar.setStroke(dp(1), garis)
        return gambar
    }

    /** Tombol yang belum ada di RFile: tampil pudar, dan kalau diketuk menjelaskan kenapa belum bisa dipakai. */
    private fun belumAda(v: View, pesan: String) {
        v.alpha = 0.55f
        v.setOnClickListener { Ui.toast(this, pesan) }
    }

    // ---------- Tampilan grid dan daftar, menu Baru, dan tombol kiri ----------

    private fun gantiMode() {
        tampilGrid = !tampilGrid
        simpanTampilGrid(tampilGrid)
        terapkanMode()
    }

    /** Membaca pilihan grid atau daftar terakhir dari penyimpanan aplikasi RFile. Default: grid. */
    private fun bacaTampilGrid(): Boolean = try {
        getSharedPreferences(PREF_DRIVE, MODE_PRIVATE).getBoolean(KUNCI_TAMPIL_GRID, true)
    } catch (e: Exception) {
        true
    }

    /** Menyimpan pilihan grid atau daftar. Kalau gagal, tampilan tetap berubah, hanya tidak diingat. */
    private fun simpanTampilGrid(nilai: Boolean) {
        try {
            getSharedPreferences(PREF_DRIVE, MODE_PRIVATE).edit().putBoolean(KUNCI_TAMPIL_GRID, nilai).apply()
        } catch (e: Exception) {
            // Tidak apa-apa: pilihan hanya tidak diingat setelah layar ditutup.
        }
    }

    private companion object {
        const val PREF_DRIVE = "drive_jelajah"
        const val KUNCI_TAMPIL_GRID = "tampil_grid"
    }

    /** Menampilkan grid atau daftar sesuai pilihan. Kalau pesan sedang tampil, keduanya tetap disembunyikan. */
    private fun terapkanMode() {
        val adaIsi = pesanBox.visibility != View.VISIBLE
        daftar.visibility = if (adaIsi && !tampilGrid) View.VISIBLE else View.GONE
        kisi.visibility = if (adaIsi && tampilGrid) View.VISIBLE else View.GONE
        ikonMode.setImageResource(if (tampilGrid) Ik.grid else Ik.list)
    }

    private fun bukaTutupMenu() {
        menuBaruTerbuka = !menuBaruTerbuka
        perbaruiFab()
    }

    private fun tutupMenuBaru() {
        menuBaruTerbuka = false
        perbaruiFab()
    }

    private fun perbaruiFab() {
        fabMenu.visibility = if (menuBaruTerbuka) View.VISIBLE else View.GONE
        fabKamera.visibility = View.GONE
        fabIkon.setImageResource(if (menuBaruTerbuka) Ik.x else Ik.plus)
        fabLabel.text = if (menuBaruTerbuka) "Tutup" else "Baru"
    }

    /** Di dalam folder, tombol kiri jadi panah kembali. Di Drive saya, tombol menu belum ada. */
    private fun perbaruiKiri() {
        val didalamFolder = tumpukan.size > 1
        ikonKiri.setImageResource(if (didalamFolder) Ik.back else Ik.menu)
        tombolKiri.alpha = 1f
    }

    private fun tekanKiri() {
        if (tumpukan.size > 1) naik() else tampilMenuAkun()
    }

    /** Kembali ke Drive saya (folder akar). Tidak bisa dipakai saat ada tugas yang berjalan. */
    private fun keAkar() {
        if (tugasMasihJalan()) return
        while (tumpukan.size > 1) tumpukan.removeAt(tumpukan.size - 1)
        muat()
    }

    /** Menampilkan email akun yang tersambung di avatar (huruf pertama). */
    private fun perbaruiAkun() {
        val email = DriveAkun.emailTersambung(this)
        avatarView.text = (email?.take(1) ?: "?").uppercase(Locale.ROOT)
        // Foto profil Google kalau akunnya sudah memberi izin profil saat masuk. Kalau tidak, tetap huruf awal.
        val foto = DriveAkun.fotoAkun(this)
        if (foto == null) {
            if (fotoTerpasang != null) {
                avatarView.background = lingkaran(cAksen)
                fotoTerpasang = null
            }
            return
        }
        if (foto == fotoTerpasang) return
        Thread {
            val bmp = runCatching {
                java.net.URL(foto).openStream().use { android.graphics.BitmapFactory.decodeStream(it) }
            }.getOrNull() ?: return@Thread
            val bulat = bulatkan(bmp)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                avatarView.text = ""
                avatarView.background = android.graphics.drawable.BitmapDrawable(resources, bulat)
                fotoTerpasang = foto
            }
        }.start()
    }

    /** Memotong gambar jadi lingkaran supaya pas di avatar. */
    private fun bulatkan(bmp: android.graphics.Bitmap): android.graphics.Bitmap {
        val keluar = android.graphics.Bitmap.createBitmap(bmp.width, bmp.height, android.graphics.Bitmap.Config.ARGB_8888)
        val kanvas = android.graphics.Canvas(keluar)
        val kuas = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        kanvas.drawCircle(bmp.width / 2f, bmp.height / 2f, bmp.width / 2f, kuas)
        kuas.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
        kanvas.drawBitmap(bmp, 0f, 0f, kuas)
        return keluar
    }

    // ---------- Navigasi dan pemuatan ----------

    /** Naik satu tingkat. Di Drive saya, layar ditutup. Ditahan selama ada tugas yang berjalan. */
    private fun naik() {
        if (tugasMasihJalan()) return
        if (tumpukan.size <= 1) {
            finish()
            return
        }
        tumpukan.removeAt(tumpukan.size - 1)
        muat()
    }

    /** True kalau ada tugas yang masih berjalan. Pengguna diberi tahu supaya tidak keluar di tengah tugas. */
    private fun tugasMasihJalan(): Boolean {
        if (tugasAktif) Ui.toast(this, "Tunggu tugas selesai, atau tekan Batal dulu.")
        return tugasAktif
    }

    /** Memuat isi folder yang sedang dibuka di latar belakang. Hasil yang sudah basi dibuang. */
    private fun muat() {
        val nomor = ++nomorMuat
        val induk = tumpukan.last().id
        perbaruiJalur()
        perbaruiKiri()
        perbaruiAkun()
        fabKolom.visibility = if (isKhusus(induk)) View.GONE else View.VISIBLE
        tampilPesan("Memuat daftar file", "Mohon tunggu sebentar.", emptyList())
        Thread {
            val hasil = runCatching { ambilIsi(induk) }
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

    /** Berbintang, Dibagikan, dan hasil cari. Tidak punya folder sendiri, jadi tidak bisa menerima unggahan baru. */
    private fun isKhusus(id: String): Boolean = id == "bintang" || id == "dibagikan" || id.startsWith("cari:")

    /** Isi folder biasa, atau hasil khusus untuk Berbintang, Dibagikan, dan pencarian. */
    private fun ambilIsi(induk: String): List<BerkasDrive> = when {
        induk == "bintang" -> DriveApi.daftarKueri(this, "starred = true and trashed = false")
        induk == "dibagikan" -> DriveApi.daftarKueri(this, "sharedWithMe = true and trashed = false")
        induk.startsWith("cari:") -> DriveApi.daftarKueri(this, DriveApi.kueriCari(induk.removePrefix("cari:")))
        else -> DriveApi.daftarIsi(this, induk)
    }

    /** Membuka layar khusus di dalam Drive saya, dengan tombol kembali ke Drive saya. */
    private fun bukaSpesial(id: String, nama: String) {
        if (tugasMasihJalan()) return
        while (tumpukan.size > 1) tumpukan.removeAt(tumpukan.size - 1)
        tumpukan.add(Pijakan(id, nama))
        muat()
    }

    /** Pencarian nama. Hasilnya tampil sebagai layar khusus, sama seperti Berbintang. */
    private fun tanyaCari() {
        val kotak = android.widget.EditText(this).apply {
            hint = "Nama berkas atau folder"
            setSingleLine(true)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Telusuri di Drive")
            .setView(kotak)
            .setPositiveButton("Cari") { _, _ ->
                val kata = kotak.text.toString().trim()
                if (kata.isNotEmpty()) bukaSpesial("cari:$kata", "Cari: $kata")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Menu di Drive saya: ganti akun atau keluar akun. */
    private fun tampilMenuAkun() {
        android.app.AlertDialog.Builder(this)
            .setTitle("Akun Drive")
            .setItems(arrayOf("Ganti akun", "Keluar akun")) { _, pilihan ->
                if (pilihan == 0) {
                    masukUlang.launch(DriveAkun.klien(this).signInIntent)
                } else {
                    DriveAkun.putus(this) { _ ->
                        if (!isFinishing && !isDestroyed) tampilSesiHabis()
                    }
                }
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    /** Banner berkas dari Jelajah: tampil sampai diunggah atau dibatalkan. */
    private fun perbaruiBannerLokal() {
        bannerLokal.visibility = if (berkasLokal.isEmpty()) View.GONE else View.VISIBLE
        teksLokal.text = "${berkasLokal.size} berkas siap diunggah. Buka folder tujuan, lalu tekan Unggah ke folder ini."
    }

    private fun unggahLokal() {
        if (tugasMasihJalan()) return
        if (isKhusus(tumpukan.last().id)) {
            Ui.toast(this, "Buka folder tujuan dulu di Drive saya")
            return
        }
        val kumpulan = berkasLokal
        berkasLokal = emptyList()
        perbaruiBannerLokal()
        mulaiUnggah(kumpulan)
    }

    private fun tampilIsi(daftarBaru: List<BerkasDrive>) {
        isi = daftarBaru
        if (isi.isEmpty()) {
            tampilPesan(
                "Folder ini kosong",
                "Belum ada file atau folder di sini. Pakai tombol Baru untuk mengunggah berkas atau membuat folder.",
                emptyList(),
            )
            return
        }
        pesanBox.visibility = View.GONE
        terapkanMode()
        (daftar.adapter as BaseAdapter).notifyDataSetChanged()
        (kisi.adapter as BaseAdapter).notifyDataSetChanged()
        daftar.setSelection(0)
        kisi.setSelection(0)
    }

    private fun tampilSesiHabis() {
        tutupMenuBaru()
        fabKolom.visibility = View.GONE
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
        tutupMenuBaru()
        fabKolom.visibility = View.GONE
        tampilPesan(
            "Daftar file tidak bisa dimuat",
            "Periksa koneksi internet, lalu coba lagi. Detail: ${galat.message ?: galat.javaClass.simpleName}",
            listOf(
                Aksi("Coba lagi", GayaTombol.UTAMA) { muat() },
                Aksi("Kembali", GayaTombol.GARIS) { naik() },
            ),
        )
    }

    /** Menampilkan pesan di tengah layar, dengan tombol bila ada. Grid dan daftar disembunyikan. */
    private fun tampilPesan(judul: String, rincian: String, aksi: List<Aksi>) {
        daftar.visibility = View.GONE
        kisi.visibility = View.GONE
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
        if (b.isFolder) {
            if (tugasMasihJalan()) return
            tumpukan.add(Pijakan(b.id, b.nama))
            muat()
        } else {
            tampilMenu(b)
        }
    }

    /** Menu untuk satu berkas atau folder: unduh (berkas saja) dan pindah ke Sampah Drive. */
    private fun tampilMenu(b: BerkasDrive) {
        val pilihan = ArrayList<Lembar.Pilihan>()
        if (!b.isFolder) {
            pilihan.add(Lembar.Pilihan(Ik.download, "Unduh ke HP") { mulaiUnduh(b) })
        }
        pilihan.add(Lembar.Pilihan(Ik.trash, "Hapus (pindah ke Sampah Drive)", cMerah) { konfirmasiHapus(b) })
        Lembar.menu(this, b.nama, pilihan)
    }

    private fun konfirmasiHapus(b: BerkasDrive) {
        if (tugasMasihJalan()) return
        val pesan = if (b.isFolder) {
            "${b.nama} dan semua isinya akan masuk Sampah Drive. Bisa dipulihkan dari Drive selama 30 hari, lalu hilang otomatis."
        } else {
            "${b.nama} akan masuk Sampah Drive. Bisa dipulihkan dari Drive selama 30 hari, lalu hilang otomatis."
        }
        Ui.tanyaYa(this, "Pindahkan ke Sampah Drive?", pesan, "Pindahkan") { hapusItem(b) }
    }

    private fun hapusItem(b: BerkasDrive) {
        Thread {
            val galat = runCatching { DriveApi.pindahKeSampah(this@DriveJelajahActivity, b.id) }.exceptionOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (galat == null) {
                    Ui.toast(this, "${b.nama} dipindah ke Sampah Drive")
                    muat()
                } else {
                    tanganiGalat(galat, "Gagal memindahkan ${b.nama}")
                }
            }
        }.start()
    }

    private fun tanganiGalat(galat: Throwable, konteks: String) {
        if (galat is SesiHabisException) {
            tampilSesiHabis()
        } else {
            Ui.toastPanjang(this, "$konteks. ${galat.message ?: galat.javaClass.simpleName}")
        }
    }

    private fun pilihUnggah() {
        if (tugasMasihJalan()) return
        pilihBerkas.launch(arrayOf("*/*"))
    }

    private fun tanyaFolderBaru() {
        if (tugasMasihJalan()) return
        Ui.tanyaTeks(this, "Folder baru", "", "Nama folder", "Buat") { nama -> buatFolder(nama.trim()) }
    }

    private fun buatFolder(nama: String) {
        if (nama.isEmpty() || nama.contains('/')) {
            Ui.toastPanjang(this, "Nama folder tidak boleh kosong atau mengandung garis miring.")
            return
        }
        val induk = tumpukan.last().id
        mulaiTugas("Membuat folder $nama")
        Thread {
            val hasil = runCatching { DriveApi.buatFolder(this@DriveJelajahActivity, induk, nama) }
            runOnUiThread {
                akhiriTugas()
                if (isFinishing || isDestroyed) return@runOnUiThread
                val galat = hasil.exceptionOrNull()
                if (galat == null) {
                    Ui.toast(this, "Folder $nama dibuat")
                    muat()
                } else {
                    tanganiGalat(galat, "Gagal membuat folder")
                }
            }
        }.start()
    }

    /** Mengunggah satu atau beberapa berkas, satu per satu, ke folder yang sedang dibuka. */
    private fun mulaiUnggah(uris: List<Uri>) {
        if (tugasMasihJalan()) return
        val induk = tumpukan.last().id
        mulaiTugas("Mengunggah ${uris.size} berkas")
        Thread {
            var selesai = 0
            var dibatalkan = false
            var sesiHabis = false
            var galat: String? = null
            for ((i, uri) in uris.withIndex()) {
                if (batalTugas) {
                    dibatalkan = true
                    break
                }
                try {
                    val (nama, ukuran) = namaDanUkuran(uri)
                    val mime = contentResolver.getType(uri) ?: "application/octet-stream"
                    val masuk = contentResolver.openInputStream(uri) ?: throw IOException("Berkas tidak bisa dibuka.")
                    var terakhir = -1
                    masuk.use { s ->
                        DriveApi.unggah(this, induk, nama, mime, ukuran, s, { terkirim, total ->
                            val pct = if (total > 0) (terkirim * 100 / total).toInt() else 0
                            if (pct != terakhir) {
                                terakhir = pct
                                val sub = if (total > 0) "${formatUkuran(terkirim)} · $pct%" else formatUkuran(terkirim)
                                runOnUiThread { perbaruiKartu("${i + 1} dari ${uris.size}: $nama", sub, pct) }
                            }
                        }, { batalTugas })
                    }
                    selesai++
                } catch (e: DibatalkanException) {
                    dibatalkan = true
                    break
                } catch (e: SesiHabisException) {
                    sesiHabis = true
                    break
                } catch (e: Exception) {
                    galat = e.message ?: e.javaClass.simpleName
                    break
                }
            }
            val akhirGalat = galat
            runOnUiThread {
                akhiriTugas()
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (sesiHabis) {
                    tampilSesiHabis()
                    return@runOnUiThread
                }
                when {
                    akhirGalat != null -> Ui.toastPanjang(this, "Gagal mengunggah. $akhirGalat. $selesai berkas sempat terunggah.")
                    dibatalkan -> Ui.toastPanjang(this, "Unggah dibatalkan. $selesai berkas sempat terunggah.")
                    else -> Ui.toast(this, "$selesai berkas berhasil diunggah")
                }
                muat()
            }
        }.start()
    }

    /** Mengunduh satu berkas ke folder Download/RFile di HP. Google Docs, Sheets, dan Slides diekspor dulu. */
    private fun mulaiUnduh(b: BerkasDrive) {
        if (tugasMasihJalan()) return
        mulaiTugas("Mengunduh ${b.nama}")
        Thread {
            val dir = File(folderDownloadRFile().path!!)
            val tujuan = OperasiBerkas.namaBebas(dir, namaUnduh(b))
            var terakhir = -1
            var selesai = false
            var dibatalkan = false
            var sesiHabis = false
            var galat: String? = null
            try {
                DriveApi.unduh(this, b, tujuan, { terkirim, total ->
                    val pct = if (total > 0) (terkirim * 100 / total).toInt() else 0
                    if (pct != terakhir) {
                        terakhir = pct
                        val sub = if (total > 0) "${formatUkuran(terkirim)} · $pct%" else formatUkuran(terkirim)
                        runOnUiThread { perbaruiKartu(b.nama, sub, pct) }
                    }
                }, { batalTugas })
                selesai = true
            } catch (e: DibatalkanException) {
                dibatalkan = true
            } catch (e: SesiHabisException) {
                sesiHabis = true
            } catch (e: Exception) {
                galat = e.message ?: e.javaClass.simpleName
            }
            if (!selesai) tujuan.delete()
            val akhirGalat = galat
            runOnUiThread {
                akhiriTugas()
                if (isFinishing || isDestroyed) return@runOnUiThread
                when {
                    sesiHabis -> tampilSesiHabis()
                    selesai -> Ui.toastPanjang(this, "Tersimpan di Download/RFile: ${tujuan.name}")
                    dibatalkan -> Ui.toast(this, "Unduhan dibatalkan")
                    else -> Ui.toastPanjang(this, "Gagal mengunduh ${b.nama}. ${akhirGalat ?: ""}")
                }
            }
        }.start()
    }

    private fun namaUnduh(b: BerkasDrive): String {
        val nama = if (b.isFormatGoogle) "${b.nama}.${DriveApi.ekspor(b.mime).second}" else b.nama
        return nama.replace('/', '_')
    }

    private fun namaDanUkuran(uri: Uri): Pair<String, Long> {
        if (uri.scheme == "file") {
            val berkas = java.io.File(uri.path ?: "")
            return berkas.name to berkas.length()
        }
        var nama = "berkas"
        var ukuran = -1L
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val iNama = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val iUkuran = c.getColumnIndex(OpenableColumns.SIZE)
                if (iNama >= 0) c.getString(iNama)?.let { nama = it }
                if (iUkuran >= 0 && !c.isNull(iUkuran)) ukuran = c.getLong(iUkuran)
            }
        }
        return nama to ukuran
    }

    private fun mulaiTugas(judul: String) {
        tugasAktif = true
        batalTugas = false
        kartuNama.text = judul
        kartuSub.text = "Menyiapkan..."
        kartuBar.progress = 0
        kartuKerja.visibility = View.VISIBLE
    }

    private fun perbaruiKartu(nama: String, sub: String, pct: Int) {
        kartuNama.text = nama
        kartuSub.text = sub
        kartuBar.progress = pct
    }

    private fun akhiriTugas() {
        tugasAktif = false
        kartuKerja.visibility = View.GONE
    }

    /** Jalur seperti "Drive saya › Foto Liburan". Hanya tampil di dalam folder. */
    private fun perbaruiJalur() {
        jalurView.visibility = if (tumpukan.size > 1) View.VISIBLE else View.GONE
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

    /** Label jenis untuk ikon kotak di kiri baris (dan di kartu grid), dan warnanya. */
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

    // ---------- Adaptor daftar dan grid ----------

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

            baris.addView(
                Ui.teks(this@DriveJelajahActivity, "⋮", 18f, cTeks2).apply {
                    setPadding(dp(10), 0, dp(2), 0)
                    setOnClickListener { tampilMenu(b) }
                },
            )
            return baris
        }

        private fun subjudul(b: BerkasDrive): String = when {
            b.isFolder -> "Folder"
            b.isFormatGoogle -> "Format Google, diunduh sebagai file Office atau PDF"
            else -> {
                val ukuran = b.ukuran?.let { formatUkuran(it) }
                val tanggal = DriveApi.formatTanggal(b.diubah)
                listOfNotNull(ukuran, tanggal).joinToString(" · ").ifEmpty { "Berkas" }
            }
        }
    }

    /** Kartu grid seperti Drive resmi: nama dan tombol ⋮ di atas, ikon di tengah. */
    private inner class Kisi : BaseAdapter() {
        override fun getCount(): Int = isi.size

        override fun getItem(position: Int): Any = isi[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convert: View?, parent: ViewGroup?): View {
            val b = isi[position]
            val (label, warna) = jenisTampil(b)
            val ctx = this@DriveJelajahActivity

            val atas = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(
                    Ui.teks(ctx, b.nama, 12.5f, ctx.cTeks, tebal = true, satuBaris = true),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
                addView(
                    Ui.teks(ctx, "⋮", 18f, ctx.cTeks2).apply {
                        setPadding(dp(6), 0, dp(6), 0)
                        setOnClickListener { tampilMenu(b) }
                    },
                )
            }

            val ikonBesar: View = if (b.isFolder) {
                Ui.ikon(ctx, Ik.folder, 60, ctx.cEmas)
            } else {
                TextView(ctx).apply {
                    text = label
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(warna)
                    gravity = Gravity.CENTER
                    background = ColorDrawable(redupkan(warna))
                    layoutParams = LinearLayout.LayoutParams(ctx.dp(56), ctx.dp(56))
                }
            }
            val area = LinearLayout(ctx).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, dp(12))
                addView(ikonBesar)
            }

            return LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(6), dp(4), dp(8))
                background = Ui.panelTekan(ctx, ctx.cPanel, 10)
                isClickable = true
                isFocusable = true
                addView(atas, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(area, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                setOnClickListener { bukaBaris(b) }
                setOnLongClickListener {
                    tampilMenu(b)
                    true
                }
            }
        }
    }
}

/** Kunci extra untuk berkas dari layar Jelajah (tombol Ke Drive). */
const val EXTRA_DRIVE_BERKAS_LOKAL = "drive_berkas_lokal"
