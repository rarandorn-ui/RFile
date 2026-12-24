package com.bosmuda.backupapk

import android.app.AlertDialog
import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import java.io.File
import java.io.FileInputStream
import java.util.Calendar
import java.util.concurrent.Executors

/**
 * Jelajah penyimpanan: folder, daftar per kategori, atau daftar berkas tertentu (misalnya hasil analisis).
 * Mendukung pilih banyak, salin, potong, tempel, ganti nama, hapus, arsipkan, bagikan, dan pencarian cepat.
 */
class JelajahActivity : DasarActivity(), IndeksPenyimpanan.Pantau {

    companion object {
        const val EXTRA_JALUR = "jalur"
        const val EXTRA_KATEGORI = "kategori"
        const val EXTRA_DAFTAR = "daftar"
        const val EXTRA_JUDUL = "judul"
        const val EXTRA_PILIH_SEMUA = "pilihSemua"
        const val EXTRA_CARI = "cari"
        const val EXTRA_PILIH_FOLDER = "pilihFolder"
        const val EXTRA_AKAR_LEPAS = "akarLepas"
        const val EXTRA_TERBARU = "terbaru"
        private const val PREF = "pengaturan"
        private const val KUNCI_TERSEMBUNYI = "jelajah_tersembunyi"
        private const val KUNCI_FAVORIT = "jelajah_favorit"
        /** Awalan kunci pilihan Daftar atau Grid per folder: grid:<jalur folder>. */
        private const val KUNCI_GRID = "grid:"

        fun terbaru(ctx: Context): Intent =
            Intent(ctx, JelajahActivity::class.java).putExtra(EXTRA_TERBARU, true)

        fun folder(ctx: Context, jalur: String?): Intent =
            Intent(ctx, JelajahActivity::class.java).apply { if (jalur != null) putExtra(EXTRA_JALUR, jalur) }

        fun kategori(ctx: Context, k: Kategori): Intent =
            Intent(ctx, JelajahActivity::class.java).putExtra(EXTRA_KATEGORI, k.name)

        fun cari(ctx: Context): Intent =
            Intent(ctx, JelajahActivity::class.java).putExtra(EXTRA_CARI, true)

        /** Kartu SD atau USB dibuka dari Beranda. Kalau kartunya dicabut, layar ini memberi tahu dan menutup diri. */
        fun kartuSd(ctx: Context, akar: String): Intent =
            folder(ctx, akar).putExtra(EXTRA_AKAR_LEPAS, akar)

        /** Mode memilih folder: hasilnya dikembalikan lewat setResult dengan [EXTRA_JALUR]. */
        fun pilihFolder(ctx: Context, judul: String, awal: String?): Intent =
            Intent(ctx, JelajahActivity::class.java)
                .putExtra(EXTRA_PILIH_FOLDER, true)
                .putExtra(EXTRA_JUDUL, judul)
                .apply { if (awal != null) putExtra(EXTRA_JALUR, awal) }

        fun daftar(ctx: Context, judul: String, jalur: List<String>, pilihSemua: Boolean): Intent =
            Intent(ctx, JelajahActivity::class.java)
                .putExtra(EXTRA_JUDUL, judul)
                .putStringArrayListExtra(EXTRA_DAFTAR, ArrayList(jalur))
                .putExtra(EXTRA_PILIH_SEMUA, pilihSemua)
    }

    private enum class Mode { FOLDER, KATEGORI, DAFTAR, TERBARU }

    private val utama = Handler(Looper.getMainLooper())
    private val pemuat = Executors.newSingleThreadExecutor()
    private val pekerja = Executors.newSingleThreadExecutor()

    private lateinit var mode: Mode
    private var kategoriTetap: Kategori? = null
    private var judulDaftar: String = ""
    private var daftarJalur: List<String> = emptyList()
    private var pilihSemuaAwal = false
    private var pilihFolder = false

    private var volume: List<Volume> = emptyList()
    private var folder: File? = null

    private var semua: List<ItemBerkas> = emptyList()
    private var tampil: List<ItemBerkas> = emptyList()
    private val dipilih = LinkedHashSet<String>()
    private var filterJenis: Kategori? = null
    private var cariTeks: String = ""
    private var urut = 0
    private var naik = true
    private var tampilTersembunyi = false
    private var versiMuat = 0
    private var memuat = false
    private var menungguIndeks = false

    private lateinit var kepala: KepalaLayar
    private lateinit var kolomCari: LinearLayout
    private lateinit var isianCari: EditText
    private lateinit var barisChip: LinearLayout
    private lateinit var gulungChip: HorizontalScrollView
    private lateinit var barisJalur: LinearLayout
    private lateinit var gulungJalur: HorizontalScrollView
    private lateinit var panelIzin: LinearLayout
    private lateinit var daftarView: ListView
    private lateinit var kisi: GridView
    private lateinit var kisiAdapter: DaftarKisi
    private lateinit var barisTampilan: LinearLayout
    private var tampilGrid = false
    private lateinit var teksKosong: TextView
    private lateinit var tombolFab: FrameLayout
    private lateinit var bawah: FrameLayout
    private lateinit var adapter: Daftar
    private var pencarianTertunda: Runnable? = null

    private val modePilih: Boolean get() = dipilih.isNotEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tampilTersembunyi = getSharedPreferences(PREF, MODE_PRIVATE).getBoolean(KUNCI_TERSEMBUNYI, false)
        volume = Penyimpanan.daftar(this)

        pilihFolder = intent.getBooleanExtra(EXTRA_PILIH_FOLDER, false)
        if (pilihFolder) judulDaftar = intent.getStringExtra(EXTRA_JUDUL).orEmpty()
        val kat = intent.getStringExtra(EXTRA_KATEGORI)
        val dft = intent.getStringArrayListExtra(EXTRA_DAFTAR)
        when {
            kat != null -> {
                mode = Mode.KATEGORI
                kategoriTetap = Kategori.values().firstOrNull { it.name == kat } ?: Kategori.LAIN
                urut = 1
                naik = false
            }
            dft != null && !pilihFolder -> {
                mode = Mode.DAFTAR
                daftarJalur = dft
                judulDaftar = intent.getStringExtra(EXTRA_JUDUL).orEmpty()
                pilihSemuaAwal = intent.getBooleanExtra(EXTRA_PILIH_SEMUA, false)
                urut = 2
                naik = false
            }
            intent.getBooleanExtra(EXTRA_TERBARU, false) -> {
                mode = Mode.TERBARU
                urut = 1
                naik = false
            }
            else -> {
                mode = Mode.FOLDER
                val awal = intent.getStringExtra(EXTRA_JALUR)?.let { File(it) }
                val akarLepas = intent.getStringExtra(EXTRA_AKAR_LEPAS)
                // Kartu SD/USB dari Beranda: kalau kartunya sudah tidak terpasang, jangan diam-diam pindah ke Memori internal
                if (akarLepas != null && (awal == null || !awal.isDirectory || volume.none { it.akar.path == akarLepas })) {
                    Ui.toast(this, "Kartu SD sudah dicabut")
                    finish()
                    return
                }
                folder = if (awal != null && awal.isDirectory) awal else volume.first().akar
            }
        }

        bacaGrid()
        buatTampilan()

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    kembali()
                }
            },
        )
        if (intent.getBooleanExtra(EXTRA_CARI, false)) tampilkanCari(true)
    }

    override fun onResume() {
        super.onResume()
        IndeksPenyimpanan.pasang(this)
        val ada = Penyimpanan.punyaAkses(this)
        val akarLepas = intent.getStringExtra(EXTRA_AKAR_LEPAS)
        if (ada && akarLepas != null && Penyimpanan.daftar(this).none { it.akar.path == akarLepas }) {
            Ui.toast(this, "Kartu SD sudah dicabut")
            finish()
            return
        }
        panelIzin.visibility = if (ada) View.GONE else View.VISIBLE
        perbaruiTampilan()
        if (ada) {
            IndeksPenyimpanan.mulai(this)
            volume = Penyimpanan.daftar(this)
            muat()
        }
    }

    override fun onPause() {
        super.onPause()
        IndeksPenyimpanan.lepas(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        pemuat.shutdownNow()
    }

    override fun indeksBerubah(sedang: Boolean, jumlahTerbaca: Int) {
        // Daftar kategori dan pencarian bergantung pada indeks; muat ulang kalau menunggunya
        if (!sedang && menungguIndeks) {
            menungguIndeks = false
            muat()
        } else if (menungguIndeks) {
            teksKosong.text = "Menyiapkan indeks… ${formatAngka(jumlahTerbaca)} berkas terbaca"
        }
    }

    // ---------- Tampilan ----------

    private fun buatTampilan() {
        val akar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        kepala = KepalaLayar(this) { kembali() }
        akar.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        // Kolom pencarian
        isianCari = EditText(this).apply {
            hint = "Cari nama, ekstensi (.pdf), atau kategori"
            setHintTextColor(cTeks3)
            setTextColor(cTeks)
            textSize = 14.5f
            setSingleLine(true)
            background = null
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    cariTeks = s?.toString().orEmpty().trim()
                    pencarianTertunda?.let { utama.removeCallbacks(it) }
                    val r = Runnable { muat() }
                    pencarianTertunda = r
                    utama.postDelayed(r, 250)
                }
            })
        }
        kolomCari = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.panel(this@JelajahActivity, cPanel, cGaris, 9)
            setPadding(dp(12), dp(2), dp(4), dp(2))
            visibility = View.GONE
            addView(Ui.ikon(this@JelajahActivity, Ik.search, 20, cTeks3))
            addView(isianCari, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(10) })
            addView(
                Ui.ikon(this@JelajahActivity, Ik.x, 20, cTeks2).apply {
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                    setOnClickListener { tampilkanCari(false) }
                },
            )
        }
        akar.addView(kolomCari, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { marginStart = dp(16); marginEnd = dp(16); topMargin = dp(4) })

        // Chip kategori
        barisChip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(16), dp(8), dp(16), dp(4)) }
        gulungChip = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(barisChip)
        }
        akar.addView(gulungChip, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        // Jalur folder
        barisJalur = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(6), dp(16), dp(6)) }
        gulungJalur = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(barisJalur)
        }
        akar.addView(gulungJalur, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        // Pilihan tampilan Daftar atau Grid (hanya di folder)
        barisTampilan = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(2), dp(16), dp(6))
        }
        akar.addView(barisTampilan, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        // Isi: daftar, teks kosong, panel izin, dan tombol tambah
        val area = FrameLayout(this)
        adapter = Daftar()
        daftarView = ListView(this).apply {
            divider = null
            dividerHeight = 0
            selector = android.graphics.drawable.ColorDrawable(0)
            adapter = this@JelajahActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> ketuk(tampil.getOrNull(pos) ?: return@setOnItemClickListener) }
            setOnItemLongClickListener { _, _, pos, _ ->
                tampil.getOrNull(pos)?.let { tekanLama(it) }
                true
            }
            clipToPadding = false
            setPadding(0, 0, 0, dp(84))
        }
        area.addView(daftarView, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))
        kisiAdapter = DaftarKisi()
        kisi = GridView(this).apply {
            numColumns = 3
            verticalSpacing = dp(8)
            horizontalSpacing = dp(8)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            setPadding(dp(12), dp(4), dp(12), dp(84))
            clipToPadding = false
            selector = android.graphics.drawable.ColorDrawable(0)
            adapter = kisiAdapter
            setOnItemClickListener { _, _, pos, _ -> tampil.getOrNull(pos)?.let { ketuk(it) } }
            setOnItemLongClickListener { _, _, pos, _ ->
                tampil.getOrNull(pos)?.let { tekanLama(it) }
                true
            }
            visibility = View.GONE
        }
        area.addView(kisi, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))
        teksKosong = Ui.teks(this, "", 14f, cTeks2).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(32), 0, dp(32), 0)
            setLineSpacing(0f, 1.15f)
        }
        area.addView(teksKosong, FrameLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS, Gravity.CENTER))
        panelIzin = buatPanelIzin()
        area.addView(panelIzin, FrameLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS, Gravity.CENTER).apply { marginStart = dp(16); marginEnd = dp(16) })
        tombolFab = Ui.fab(this, Ik.plus) { menuTambah() }
        area.addView(tombolFab, FrameLayout.LayoutParams(dp(58), dp(58), Gravity.BOTTOM or Gravity.END).apply { marginEnd = dp(18); bottomMargin = dp(18) })
        akar.addView(area, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))

        bawah = FrameLayout(this).apply { visibility = View.GONE }
        akar.addView(bawah, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        pasangTampilan(akar)
        perbaruiChip()
        perbaruiTampilan()
        perbaruiKepala()
    }

    private fun buatPanelIzin(): LinearLayout {
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = Ui.panel(this@JelajahActivity, cPanel, cEmas, 12)
            setPadding(dp(20), dp(22), dp(20), dp(20))
            visibility = View.GONE
        }
        p.addView(Ui.ikon(this, Ik.shield, 34, cEmas))
        p.addView(
            Ui.teks(this, "RFile perlu izin Akses ke semua file", 16f, cTeks, tebal = true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(12) },
        )
        p.addView(
            Ui.teks(this, "Tanpa izin ini RFile tidak bisa melihat isi memori internal, kartu SD, atau USB. RFile tidak mengirim berkas apa pun ke internet saat menjelajah.", 13f, cTeks2).apply {
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.15f)
            },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(8) },
        )
        p.addView(
            Ui.tombol(this, "Buka pengaturan izin", GayaTombol.EMAS) { Penyimpanan.bukaPengaturanAkses(this) },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(16) },
        )
        return p
    }

    private fun perbaruiChip() {
        barisChip.removeAllViews()
        val tampilChip = mode != Mode.KATEGORI && !pilihFolder
        gulungChip.visibility = if (tampilChip) View.VISIBLE else View.GONE
        if (!tampilChip) return
        val pilihan = listOf<Kategori?>(null, Kategori.GAMBAR, Kategori.VIDEO, Kategori.MUSIK, Kategori.DOKUMEN, Kategori.ARSIP, Kategori.APK)
        for (k in pilihan) {
            val chip = Ui.chip(this, k?.label ?: "Semua", filterJenis == k) {
                filterJenis = k
                perbaruiChip()
                if (mode == Mode.FOLDER) muat() else terapkan()
            }
            barisChip.addView(chip, LinearLayout.LayoutParams(Ui.BUNGKUS, dp(32)).apply { marginEnd = dp(8) })
        }
    }

    private fun perbaruiJalur() {
        barisJalur.removeAllViews()
        val f = folder
        gulungJalur.visibility = if (mode == Mode.FOLDER && f != null) View.VISIBLE else View.GONE
        if (mode != Mode.FOLDER || f == null) return
        val vol = volume.filter { f.path == it.akar.path || f.path.startsWith(it.akar.path + "/") }.maxByOrNull { it.akar.path.length }
        val ruas = ArrayList<Pair<String, File>>()
        if (vol != null) {
            ruas.add(vol.label to vol.akar)
            var jalur = vol.akar
            for (bagian in f.path.removePrefix(vol.akar.path).split('/').filter { it.isNotEmpty() }) {
                jalur = File(jalur, bagian)
                ruas.add(bagian to jalur)
            }
        } else {
            ruas.add(f.name to f)
        }
        ruas.forEachIndexed { i, (nama, tujuan) ->
            val terakhir = i == ruas.size - 1
            if (i > 0) barisJalur.addView(Ui.ikon(this, Ik.chev, 14, cTeks3), LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginStart = dp(6); marginEnd = dp(6) })
            val t = Ui.teks(this, nama, 13.5f, if (terakhir) cAksen else cTeks2, tebal = terakhir, satuBaris = true)
            if (!terakhir) {
                t.setOnClickListener { bukaFolder(tujuan) }
                t.setPadding(0, dp(4), 0, dp(4))
            }
            barisJalur.addView(t)
        }
        gulungJalur.post { gulungJalur.fullScroll(View.FOCUS_RIGHT) }
    }

    private fun perbaruiKepala() {
        kepala.bersihAksi()
        if (modePilih) {
            kepala.judul.text = "${dipilih.size} dipilih"
            val ukuranTotal = tampil.filter { it.jalur in dipilih && !it.folder }.sumOf { it.ukuran }
            kepala.sub.text = "${formatUkuran(ukuranTotal)} di ${namaTempat()}"
            kepala.ikonKembali(Ik.x)
            kepala.aksi(Ui.tombolIkon(this, Ik.sel) { pilihSemuaToggle() })
            kepala.aksi(Ui.tombolIkon(this, Ik.more) { menuPilihan() })
        } else {
            kepala.ikonKembali(Ik.back)
            kepala.judul.text = when (mode) {
                Mode.FOLDER -> if (pilihFolder && judulDaftar.isNotEmpty()) judulDaftar else folder?.let { f -> volume.firstOrNull { it.akar.path == f.path }?.label ?: f.name } ?: "Penyimpanan"
                Mode.KATEGORI -> kategoriTetap?.label.orEmpty()
                Mode.DAFTAR -> judulDaftar
                Mode.TERBARU -> "Berkas terbaru"
            }
            val jumlah = tampil.count { it.penanda == null }
            kepala.sub.text = when {
                memuat -> "Memuat…"
                cariTeks.isNotEmpty() -> "${formatAngka(jumlah)} hasil"
                mode == Mode.FOLDER -> "${formatAngka(jumlah)} item"
                else -> "${formatAngka(jumlah)} berkas • ${formatUkuran(tampil.sumOf { it.ukuran })}"
            }
            kepala.aksi(Ui.tombolIkon(this, Ik.search) { tampilkanCari(kolomCari.visibility != View.VISIBLE) })
            kepala.aksi(Ui.tombolIkon(this, Ik.more) { menuUmum() })
        }
        perbaruiBawah()
        tombolFab.visibility = if (mode == Mode.FOLDER && folder != null && !modePilih && cariTeks.isEmpty() && pengaturan("aksi_cepat", true)) View.VISIBLE else View.GONE
        if (pilihFolder) tombolFab.visibility = if (folder != null) View.VISIBLE else View.GONE
    }

    private fun namaTempat(): String = when (mode) {
        Mode.FOLDER -> folder?.name ?: "penyimpanan"
        Mode.KATEGORI -> kategoriTetap?.label.orEmpty()
        Mode.DAFTAR -> judulDaftar
        Mode.TERBARU -> "berkas terbaru"
    }

    private fun perbaruiBawah() {
        bawah.removeAllViews()
        if (pilihFolder) {
            val f = folder
            val baris = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(cPanel)
                setPadding(dp(16), dp(10), dp(16), dp(10))
            }
            baris.addView(
                Ui.teks(this, f?.name ?: "Pilih penyimpanan dulu", 13.5f, cTeks2, satuBaris = true),
                LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginEnd = dp(10) },
            )
            if (f != null && f.canWrite()) {
                baris.addView(Ui.tombol(this, "Pilih folder ini", GayaTombol.UTAMA) {
                    setResult(RESULT_OK, Intent().putExtra(EXTRA_JALUR, f.path))
                    finish()
                })
            }
            bawah.addView(baris, FrameLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
            bawah.visibility = View.VISIBLE
        } else if (modePilih) {
            val bilah = BilahAksi(this)
            val satu = dipilih.size == 1
            bilah.isi(
                listOf(
                    BilahAksi.Butir(Ik.copy, "Salin") { salinPotong(false) },
                    BilahAksi.Butir(Ik.scissors, "Potong") { salinPotong(true) },
                    BilahAksi.Butir(Ik.edit, "Ganti nama", aktif = satu) { gantiNama() },
                    BilahAksi.Butir(Ik.archive, "Arsipkan") { arsipkan() },
                    BilahAksi.Butir(Ik.upload, "Ke Drive") { keDrive() },
                    BilahAksi.Butir(Ik.trash, "Hapus", merah = true) { hapus() },
                ),
            )
            bawah.addView(bilah, FrameLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
            bawah.visibility = View.VISIBLE
        } else if (!Papan.kosong && mode == Mode.FOLDER && folder != null) {
            val baris = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(cPanel)
                setPadding(dp(16), dp(10), dp(16), dp(10))
            }
            val kata = if (Papan.potong) "Pindahkan" else "Salin"
            baris.addView(
                Ui.teks(this, "${Papan.berkas.size} item siap ${if (Papan.potong) "dipindah" else "disalin"}", 13.5f, cTeks2),
                LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f),
            )
            baris.addView(Ui.tombol(this, "Batal", GayaTombol.GARIS) { Papan.kosongkan(); perbaruiBawah() }, LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { marginEnd = dp(8) })
            baris.addView(Ui.tombol(this, "$kata di sini", GayaTombol.UTAMA) { tempel() })
            bawah.addView(baris, FrameLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
            bawah.visibility = View.VISIBLE
        } else {
            bawah.visibility = View.GONE
        }
    }

    private fun tampilkanCari(aktif: Boolean) {
        kolomCari.visibility = if (aktif) View.VISIBLE else View.GONE
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (aktif) {
            isianCari.requestFocus()
            imm.showSoftInput(isianCari, InputMethodManager.SHOW_IMPLICIT)
        } else {
            isianCari.setText("")
            imm.hideSoftInputFromWindow(isianCari.windowToken, 0)
        }
    }

    // ---------- Memuat daftar ----------

    private fun bukaFolder(f: File) {
        folder = f
        bacaGrid()
        perbaruiTampilan()
        dipilih.clear()
        if (cariTeks.isNotEmpty()) isianCari.setText("") else muat()
        perbaruiJalur()
        perbaruiKepala()
    }

    private fun punyaTersembunyi(nama: String): Boolean = nama.startsWith(".")

    /** Membaca ulang isi layar di thread latar belakang. Pencarian memakai indeks, bukan membaca folder. */
    private fun muat() {
        if (!Penyimpanan.punyaAkses(this)) return
        val versi = ++versiMuat
        memuat = true
        val cari = cariTeks
        val f = folder
        val m = mode
        val tampilkanTersembunyi = tampilTersembunyi
        val daftarSumber = daftarJalur
        val kat = kategoriTetap
        val semuaVolume = volume
        // Filter kategori di folder: ambil berkas jenis itu dari seluruh isi folder lewat indeks
        val jenisFolder = if (m == Mode.FOLDER && !pilihFolder) filterJenis else null
        perbaruiKepala()
        pemuat.execute {
            var perluIndeks = false
            val hasil: List<ItemBerkas> = try {
                if (cari.isNotEmpty() || m == Mode.KATEGORI || m == Mode.TERBARU || jenisFolder != null) {
                    val idx = IndeksPenyimpanan.hasil
                    if (idx == null) {
                        perluIndeks = true
                        emptyList()
                    } else {
                        dariIndeks(idx, m, f, kat, daftarSumber, cari, tampilkanTersembunyi, semuaVolume, jenisFolder)
                    }
                } else if (m == Mode.DAFTAR) {
                    daftarSumber.map { File(it) }.filter { it.exists() }.map { itemDari(it) }
                } else if (f == null) {
                    semuaVolume.map { v ->
                        ItemBerkas(v.akar, true, 0, 0, Kategori.LAIN, -1, "${formatUkuran(v.terpakai)} dari ${formatUkuran(v.total)}")
                    }
                } else {
                    val isi = f.listFiles()
                    if (isi == null) emptyList() else isi.filter { tampilkanTersembunyi || !punyaTersembunyi(it.name) }.map { itemDari(it) }
                }
            } catch (e: Throwable) {
                emptyList()
            }
            utama.post {
                if (versi != versiMuat || isFinishing) return@post
                memuat = false
                menungguIndeks = perluIndeks
                semua = hasil
                dipilih.retainAll(hasil.map { it.jalur }.toSet())
                if (pilihSemuaAwal && hasil.isNotEmpty()) {
                    pilihSemuaAwal = false
                    hasil.forEach { dipilih.add(it.jalur) }
                }
                terapkan()
                if (perluIndeks) {
                    teksKosong.text = "Menyiapkan indeks pencarian…"
                    teksKosong.visibility = View.VISIBLE
                    IndeksPenyimpanan.mulai(this)
                }
                hitungIsiFolder(versi)
            }
        }
    }

    private fun itemDari(f: File): ItemBerkas {
        val dir = f.isDirectory
        return ItemBerkas(f, dir, if (dir) 0L else f.length(), f.lastModified(), if (dir) Kategori.LAIN else Kategori.dari(f.name))
    }

    /** Menghitung jumlah isi tiap folder di layar, supaya daftar muncul lebih dulu. */
    private fun hitungIsiFolder(versi: Int) {
        val folderItem = semua.filter { it.folder && it.jumlahIsi < 0 && it.lokasi == null }.take(400)
        if (folderItem.isEmpty()) return
        pemuat.execute {
            for (it in folderItem) {
                if (versi != versiMuat) return@execute
                it.jumlahIsi = it.file.list()?.size ?: 0
            }
            utama.post { if (versi == versiMuat) segarDaftar() }
        }
    }

    private fun dariIndeks(
        idx: HasilPindai,
        m: Mode,
        f: File?,
        kat: Kategori?,
        daftarSumber: List<String>,
        cari: String,
        tersembunyi: Boolean,
        semuaVolume: List<Volume>,
        jenisPaksa: Kategori?,
    ): List<ItemBerkas> {
        val istilah = cari.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val ekstensi = istilah.filter { it.length > 1 && it.startsWith(".") }.map { it.substring(1) }
        val jenis = istilah.mapNotNull { t -> Kategori.values().firstOrNull { it != Kategori.LAIN && (it.label.lowercase() == t || it.name.lowercase() == t) } }
        val kata = istilah.filter { t -> !t.contains('*') && !t.contains('?') && !(t.length > 1 && t.startsWith(".")) && Kategori.values().none { it != Kategori.LAIN && (it.label.lowercase() == t || it.name.lowercase() == t) } }
        // Pola wildcard: * berarti sembarang teks, ? berarti satu karakter. Contoh: *.zip, foto_*
        val pola = istilah.filter { it.contains('*') || it.contains('?') }
        // Berkas terbaru: diubah dalam 7 hari terakhir
        val batasTerbaru = System.currentTimeMillis() - 7L * Sampah.MS_SEHARI
        val awalan = if (m == Mode.FOLDER && f != null) f.path + "/" else null
        val batasDaftar = if (m == Mode.DAFTAR) daftarSumber.toHashSet() else null
        val hasil = ArrayList<ItemBerkas>()

        fun lokasiDari(jalur: String): String {
            val induk = jalur.substringBeforeLast('/')
            val vol = semuaVolume.filter { induk == it.akar.path || induk.startsWith(it.akar.path + "/") }.maxByOrNull { it.akar.path.length }
            return if (vol != null) vol.label + induk.removePrefix(vol.akar.path) else induk
        }

        for (e in idx.entri) {
            if (hasil.size >= 3000) break
            if (m == Mode.KATEGORI && e.jenis != kat) continue
            if (m == Mode.TERBARU && e.ubah < batasTerbaru) continue
            if (jenisPaksa != null && e.jenis != jenisPaksa) continue
            if (awalan != null && !e.jalur.startsWith(awalan)) continue
            if (batasDaftar != null && e.jalur !in batasDaftar) continue
            if (!tersembunyi && (e.nama.startsWith(".") || e.jalur.contains("/."))) continue
            if (jenis.isNotEmpty() && e.jenis !in jenis) continue
            if (pola.isNotEmpty() && pola.any { !cocokPola(e.nama.lowercase(), it) }) continue
            if (ekstensi.isNotEmpty() && ekstensi.none { Kategori.ekstensiDari(e.nama) == it }) continue
            if (kata.isNotEmpty()) {
                val n = e.nama.lowercase()
                if (!kata.all { n.contains(it) }) continue
            }
            hasil.add(ItemBerkas(e.file, false, e.ukuran, e.ubah, e.jenis, -1, lokasiDari(e.jalur)))
        }
        // Nama folder ikut dicari kalau pencarian hanya berisi kata biasa
        if (m == Mode.FOLDER && cari.isNotEmpty() && kata.isNotEmpty() && ekstensi.isEmpty() && jenis.isEmpty()) {
            for (p in idx.semuaFolder) {
                if (hasil.size >= 3000) break
                if (awalan != null && !p.startsWith(awalan)) continue
                val nama = p.substringAfterLast('/')
                if (!tersembunyi && nama.startsWith(".")) continue
                val n = nama.lowercase()
                if (kata.all { n.contains(it) }) {
                    val file = File(p)
                    hasil.add(ItemBerkas(file, true, 0, file.lastModified(), Kategori.LAIN, -1, lokasiDari(p)))
                }
            }
        }
        return hasil
    }

    /** Menyaring menurut jenis dan mengurutkan, lalu menampilkan. */
    private fun terapkan() {
        var daftar = if (pilihFolder) semua.filter { it.folder } else semua
        val jenis = if (pilihFolder) null else filterJenis
        if (jenis != null && mode != Mode.KATEGORI) {
            // Folder disembunyikan saat filter aktif; yang tampil hanya berkas dengan jenis itu
            daftar = daftar.filter { !it.folder && it.jenis == jenis }
        }
        val pembanding: Comparator<ItemBerkas> = when (urut) {
            1 -> compareBy { it.ubah }
            2 -> compareBy { it.ukuran }
            3 -> compareBy({ it.jenis.ordinal }, { it.nama.lowercase() })
            else -> Comparator { a, b -> bandingAlami(a.nama, b.nama) }
        }
        val arah = if (naik) pembanding else pembanding.reversed()
        val urutan = daftar.sortedWith(compareBy<ItemBerkas> { !it.folder }.then(arah))
        tampil = if (mode == Mode.TERBARU) beriPenanda(urutan) else urutan
        segarDaftar()
        val kosong = tampil.isEmpty() && !memuat && !menungguIndeks
        teksKosong.visibility = if (kosong || (menungguIndeks && tampil.isEmpty())) View.VISIBLE else View.GONE
        if (kosong) {
            teksKosong.text = when {
                cariTeks.isNotEmpty() -> "Tidak ada hasil untuk \"$cariTeks\""
                jenis != null && mode == Mode.FOLDER -> "Tidak ada ${jenis.label.lowercase()} di folder ini.\nKetuk Semua untuk melihat folder dan berkas lain."
                mode == Mode.FOLDER && folder?.listFiles() == null && folder != null -> "Folder ini tidak bisa dibuka"
                mode == Mode.FOLDER -> "Folder ini kosong"
                mode == Mode.TERBARU -> "Tidak ada berkas baru dalam 7 hari terakhir"
                else -> "Tidak ada berkas"
            }
        }
        perbaruiKepala()
        perbaruiJalur()
    }

    /** Urutan nama yang memperlakukan angka sebagai angka: foto2 sebelum foto10. */
    private fun bandingAlami(a: String, b: String): Int {
        var i = 0
        var j = 0
        val x = a.lowercase()
        val y = b.lowercase()
        while (i < x.length && j < y.length) {
            if (x[i].isDigit() && y[j].isDigit()) {
                var i2 = i
                var j2 = j
                while (i2 < x.length && x[i2].isDigit()) i2++
                while (j2 < y.length && y[j2].isDigit()) j2++
                val n1 = x.substring(i, i2).trimStart('0')
                val n2 = y.substring(j, j2).trimStart('0')
                if (n1.length != n2.length) return n1.length - n2.length
                val c = n1.compareTo(n2)
                if (c != 0) return c
                i = i2
                j = j2
            } else {
                if (x[i] != y[j]) return x[i].compareTo(y[j])
                i++
                j++
            }
        }
        return (x.length - i) - (y.length - j)
    }

    // ---------- Daftar ----------

    private inner class Daftar : BaseAdapter() {
        override fun getCount(): Int = tampil.size
        override fun getItem(posisi: Int): Any = tampil[posisi]
        override fun getItemId(posisi: Int): Long = posisi.toLong()
        override fun getView(posisi: Int, convert: View?, parent: ViewGroup?): View {
            val baris = (convert as? BarisBerkas) ?: BarisBerkas(this@JelajahActivity)
            val item = tampil[posisi]
            // Judul grup di Berkas terbaru
            item.penanda?.let { judulGrup ->
                return TextView(this@JelajahActivity).apply {
                    text = judulGrup
                    textSize = 11f
                    setTextColor(cTeks3)
                    setPadding(dp(4), dp(14), dp(4), dp(6))
                }
            }
            val ket = when {
                item.lokasi != null && item.folder -> item.lokasi
                item.lokasi != null -> "${item.lokasi}  •  ${formatTanggal(item.ubah)}"
                item.folder -> if (item.jumlahIsi >= 0) "${formatAngka(item.jumlahIsi)} item" else " "
                else -> formatTanggal(item.ubah)
            }
            val besar = if (item.folder) "" else formatUkuran(item.ukuran)
            baris.atur(item, modePilih, item.jalur in dipilih, ket.orEmpty(), besar)
            return baris
        }
    }

    /** Grid untuk satu folder: berkas tampil sebagai ubin tiga kolom. */
    private inner class DaftarKisi : BaseAdapter() {
        override fun getCount(): Int = tampil.size
        override fun getItem(posisi: Int): Any = tampil[posisi]
        override fun getItemId(posisi: Int): Long = posisi.toLong()
        override fun getView(posisi: Int, convert: View?, parent: ViewGroup?): View {
            val kubus = (convert as? KubusBerkas) ?: KubusBerkas(this@JelajahActivity)
            val item = tampil[posisi]
            kubus.atur(item, item.jalur in dipilih)
            return kubus
        }
    }

    private fun ketuk(item: ItemBerkas) {
        if (item.penanda != null) return
        if (modePilih) {
            gantiPilihan(item)
            return
        }
        if (pilihFolder && !item.folder) return
        if (item.folder) {
            if (mode == Mode.FOLDER) {
                if (cariTeks.isNotEmpty()) isianCari.setText("")
                bukaFolder(item.file)
            } else {
                // Dari daftar kategori atau hasil analisis, folder dibuka di layar baru
                startActivity(folder(this, item.jalur))
            }
            return
        }
        val saudara = tampil.filter { !it.folder }.map { it.file }
        PembukaBerkas.buka(this, item.file, saudara)
    }

    // Posisi item terakhir yang dipilih, dipakai sebagai awal untuk pilih rentang
    private var jangkarPilih = -1

    private fun tekanLama(item: ItemBerkas) {
        if (pilihFolder || item.penanda != null) return
        if (item.lokasi != null && item.folder && mode == Mode.FOLDER && folder == null) return
        val pos = tampil.indexOfFirst { it.jalur == item.jalur }
        val jangkar = jangkarPilih
        // Tekan lama item lain setelah ada pilihan: pilih semua item di antara keduanya
        if (pos >= 0 && jangkar in tampil.indices && jangkar != pos && tampil[jangkar].jalur in dipilih) {
            for (i in minOf(jangkar, pos)..maxOf(jangkar, pos)) dipilih.add(tampil[i].jalur)
            jangkarPilih = pos
            segarDaftar()
            perbaruiKepala()
            return
        }
        gantiPilihan(item)
    }

    private fun gantiPilihan(item: ItemBerkas) {
        if (!dipilih.add(item.jalur)) dipilih.remove(item.jalur)
        jangkarPilih = if (item.jalur in dipilih) tampil.indexOfFirst { it.jalur == item.jalur } else -1
        segarDaftar()
        perbaruiKepala()
    }

    /**
     * Shortcut keyboard: Ctrl+A pilih semua, Ctrl+C salin, Ctrl+X potong, Ctrl+V tempel, dan Del hapus.
     * Tidak aktif saat kolom cari sedang diketik, supaya tombol itu tetap bisa dipakai untuk mengetik.
     */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (currentFocus is android.widget.EditText || pilihFolder) return super.onKeyDown(keyCode, event)
        // Tombol bookmark di remote TV atau box: buka daftar favorit
        if (keyCode == android.view.KeyEvent.KEYCODE_BOOKMARK && pengaturan("remote_bookmark", true)) {
            menuFavorit()
            return true
        }
        if (!pengaturan("kb_pintas", true)) return super.onKeyDown(keyCode, event)
        val ctrl = event?.isCtrlPressed == true
        when {
            ctrl && keyCode == android.view.KeyEvent.KEYCODE_A -> {
                pilihSemuaTampil()
                segarDaftar()
                perbaruiKepala()
                return true
            }
            ctrl && keyCode == android.view.KeyEvent.KEYCODE_C && dipilih.isNotEmpty() -> {
                salinPotong(false)
                return true
            }
            ctrl && keyCode == android.view.KeyEvent.KEYCODE_X && dipilih.isNotEmpty() -> {
                salinPotong(true)
                return true
            }
            ctrl && keyCode == android.view.KeyEvent.KEYCODE_V -> {
                tempel()
                return true
            }
            (keyCode == android.view.KeyEvent.KEYCODE_DEL || keyCode == android.view.KeyEvent.KEYCODE_FORWARD_DEL) && dipilih.isNotEmpty() -> {
                hapus()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun pilihSemuaToggle() {
        if (dipilih.size == tampil.count { it.penanda == null }) dipilih.clear() else pilihSemuaTampil()
        segarDaftar()
        perbaruiKepala()
    }

    private fun kembali() {
        when {
            modePilih -> {
                dipilih.clear()
                segarDaftar()
                perbaruiKepala()
            }
            kolomCari.visibility == View.VISIBLE -> tampilkanCari(false)
            mode == Mode.FOLDER && folder != null -> {
                val f = folder!!
                val akarIni = volume.any { it.akar.path == f.path }
                val induk = f.parentFile
                when {
                    akarIni || induk == null || !induk.canRead() -> finish()
                    else -> bukaFolder(induk)
                }
            }
            else -> finish()
        }
    }

    // ---------- Menu ----------

    private fun menuUmum() {
        val pilihan = ArrayList<Lembar.Pilihan>()
        pilihan.add(Lembar.Pilihan(Ik.sort, "Urutkan") { menuUrut() })
        if (mode == Mode.FOLDER) {
            pilihan.add(
                Lembar.Pilihan(Ik.eye, if (tampilTersembunyi) "Sembunyikan berkas tersembunyi" else "Tampilkan berkas tersembunyi") {
                    tampilTersembunyi = !tampilTersembunyi
                    getSharedPreferences(PREF, MODE_PRIVATE).edit().putBoolean(KUNCI_TERSEMBUNYI, tampilTersembunyi).apply()
                    muat()
                },
            )
            if (folder != null) pilihan.add(Lembar.Pilihan(Ik.folderplus, "Folder baru") { folderBaru() })
            folder?.let { f ->
                val sudah = f.path in ambilFavorit()
                pilihan.add(Lembar.Pilihan(Ik.heart, if (sudah) "Hapus dari favorit" else "Tambah ke favorit") { ubahFavorit(f.path, !sudah) })
            }
        }
        pilihan.add(Lembar.Pilihan(Ik.heart, "Favorit") { menuFavorit() })
        if (mode != Mode.TERBARU) pilihan.add(Lembar.Pilihan(Ik.spark, "Berkas terbaru") { startActivity(terbaru(this)) })
        pilihan.add(Lembar.Pilihan(Ik.trash, "Sampah") { startActivity(Intent(this, SampahActivity::class.java)) })
        pilihan.add(Lembar.Pilihan(Ik.sel, "Pilih semua") { pilihSemuaTampil(); segarDaftar(); perbaruiKepala() })
        pilihan.add(Lembar.Pilihan(Ik.refresh, "Muat ulang") { IndeksPenyimpanan.segarkan(this); muat() })
        Lembar.menu(this, null, pilihan)
    }

    /** Daftar folder favorit, disimpan di perangkat ini. Satu jalur per baris. */
    private fun ambilFavorit(): List<String> =
        getSharedPreferences(PREF, MODE_PRIVATE).getString(KUNCI_FAVORIT, null)
            ?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()

    private fun ubahFavorit(jalur: String, tambah: Boolean) {
        val daftar = ambilFavorit().toMutableList()
        if (tambah) {
            if (jalur !in daftar) daftar.add(jalur)
        } else {
            daftar.remove(jalur)
        }
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString(KUNCI_FAVORIT, daftar.joinToString("\n")).apply()
        Ui.toast(this, if (tambah) "Ditambahkan ke favorit" else "Dihapus dari favorit")
    }

    private fun menuFavorit() {
        val daftar = ambilFavorit().filter { File(it).isDirectory }
        if (daftar.isEmpty()) {
            Ui.toast(this, "Belum ada folder favorit. Buka folder, lalu pilih Tambah ke favorit.")
            return
        }
        val pilihan = daftar.map { p ->
            Lembar.Pilihan(Ik.folder, File(p).name.ifEmpty { p }) { startActivity(JelajahActivity.folder(this, p)) }
        }
        Lembar.menu(this, "Favorit", pilihan)
    }

    private fun menuUrut() {
        val nama = listOf("Nama", "Tanggal", "Ukuran", "Jenis")
        Lembar.tampil(this, "Urutkan berdasarkan") { kolom, tutup ->
            nama.forEachIndexed { i, n ->
                val aktif = urut == i
                val baris = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(4), dp(13), dp(4), dp(13))
                    isClickable = true
                    setOnClickListener {
                        if (urut == i) naik = !naik else { urut = i; naik = i == 0 || i == 3 }
                        tutup()
                        terapkan()
                    }
                }
                baris.addView(Ui.teks(this, n, 15f, if (aktif) cAksen else cTeks, tebal = aktif), LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
                if (aktif) baris.addView(Ui.teks(this, if (naik) "A ke Z / lama ke baru" else "Z ke A / baru ke lama", 12f, cTeks2))
                kolom.addView(baris)
                kolom.addView(Ui.garisPemisah(this))
            }
        }
    }

    private fun menuTambah() {
        if (folder == null) return
        Lembar.menu(
            this, "Buat di sini",
            listOf(
                Lembar.Pilihan(Ik.folderplus, "Folder baru") { folderBaru() },
                Lembar.Pilihan(Ik.doc, "Berkas kosong") { berkasKosong() },
            ),
        )
    }

    private fun menuPilihan() {
        val terpilih = pilihanFile()
        val pilihan = ArrayList<Lembar.Pilihan>()
        pilihan.add(Lembar.Pilihan(Ik.share, "Bagikan") { PembukaBerkas.bagikan(this, terpilih) })
        pilihan.add(Lembar.Pilihan(Ik.info, "Detail") { detail(terpilih) })
        val satu = terpilih.singleOrNull()
        if (satu != null && !satu.isDirectory && Kategori.dari(satu.name) == Kategori.GAMBAR) {
            pilihan.add(Lembar.Pilihan(Ik.image, "Set sebagai wallpaper") { setWallpaper(satu) })
        }
        if (satu != null) {
            pilihan.add(Lembar.Pilihan(Ik.home, "Pintasan ke layar utama") { pintasan(satu) })
        }
        if (satu != null && !satu.isDirectory) {
            pilihan.add(Lembar.Pilihan(Ik.shield, "Cek checksum") { startActivity(ChecksumActivity.buat(this, satu.path)) })
        }
        if (satu != null && !satu.isDirectory && satu.extension.equals("apk", ignoreCase = true)) {
            pilihan.add(Lembar.Pilihan(Ik.trash, "Uninstall aplikasi", cMerah) { uninstall(satu) })
        }
        if (terpilih.size == 1 && mode != Mode.FOLDER) {
            pilihan.add(Lembar.Pilihan(Ik.folder, "Buka folder induk") { terpilih[0].parentFile?.let { startActivity(folder(this, it.path)) } })
        }
        pilihan.add(Lembar.Pilihan(Ik.lock, "Pindahkan ke Brankas") {
            startActivity(Intent(this, BrankasActivity::class.java).putStringArrayListExtra(BrankasActivity.EXTRA_MASUKKAN, ArrayList(terpilih.map { it.path })))
        })
        Lembar.menu(this, null, pilihan)
    }

    private fun pilihanFile(): List<File> = tampil.filter { it.jalur in dipilih }.map { it.file }

    // ---------- Operasi ----------

    /** Membuka layar Drive dengan berkas yang dipilih. Folder tujuan dipilih di sana, lalu diunggah. */
    private fun keDrive() {
        val f = pilihanFile()
        if (f.isEmpty()) return
        startActivity(
            Intent(this, DriveJelajahActivity::class.java)
                .putStringArrayListExtra(EXTRA_DRIVE_BERKAS_LOKAL, ArrayList(f.map { it.absolutePath })),
        )
        dipilih.clear()
        segarDaftar()
        perbaruiKepala()
    }

    private fun salinPotong(potong: Boolean) {
        val f = pilihanFile()
        if (f.isEmpty()) return
        Papan.isi(f, potong)
        dipilih.clear()
        segarDaftar()
        perbaruiKepala()
        val kata = if (potong) "siap dipindah" else "disalin"
        val tambahan = if (mode == Mode.FOLDER) "Buka folder tujuan, lalu tekan tombol di bawah." else "Buka layar Jelajah folder, lalu tempel di sana."
        Ui.toastPanjang(this, "${f.size} item $kata. $tambahan")
    }

    private fun tempel() {
        val tujuan = folder ?: return
        val sumber = Papan.berkas
        val potong = Papan.potong
        if (sumber.isEmpty()) return
        val k = Kemajuan()
        val dialog = DialogKerja(this, if (potong) "Memindahkan ${sumber.size} item" else "Menyalin ${sumber.size} item", k)
        dialog.tampil()
        pekerja.execute {
            var galat: String? = null
            var hasil: HasilOperasi? = null
            try {
                hasil = if (potong) OperasiBerkas.pindah(sumber, tujuan, k) else OperasiBerkas.salin(sumber, tujuan, k)
            } catch (e: GagalOperasi) {
                galat = e.message
            } catch (e: Exception) {
                galat = e.message ?: "Gagal"
            }
            utama.post {
                dialog.tutup()
                if (hasil != null && potong) {
                    // Yang sudah berpindah tidak lagi ada di papan klip
                    val sisa = sumber.filter { it.exists() }
                    if (sisa.isEmpty()) Papan.kosongkan() else Papan.isi(sisa, true)
                }
                selesai(if (potong) "dipindah" else "disalin", hasil, galat)
            }
        }
    }

    /** Hapus memindahkan berkas ke Sampah, jadi masih bisa dipulihkan selama beberapa hari. */
    private fun hapus() {
        val f = pilihanFile()
        if (f.isEmpty()) return
        val pesan = if (f.size == 1) "\"${f[0].name}\" akan dipindah ke Sampah." else "${f.size} item akan dipindah ke Sampah."
        Ui.tanyaYa(
            this, "Hapus?",
            pesan + " Bisa dipulihkan selama ${Sampah.HARI_SIMPAN} hari dari Sampah. Berkas di Sampah tetap memakai ruang sampai dikosongkan.",
            "Pindahkan",
        ) {
            pekerja.execute {
                var galat: String? = null
                var hasil: HasilOperasi? = null
                try {
                    hasil = Sampah.pindahkan(this, f)
                } catch (e: Exception) {
                    galat = e.message ?: "Gagal"
                }
                utama.post {
                    dipilih.clear()
                    selesai("dipindah ke Sampah", hasil, galat)
                }
            }
        }
    }

    // ---------- Grid, terbaru, dan aksi berkas ----------

    /** Memperbarui daftar dan grid sekaligus, karena keduanya menampilkan daftar yang sama. */
    private fun segarDaftar() {
        adapter.notifyDataSetChanged()
        if (::kisiAdapter.isInitialized) kisiAdapter.notifyDataSetChanged()
    }

    private fun pengaturan(kunci: String, awal: Boolean): Boolean =
        getSharedPreferences(PREF, MODE_PRIVATE).getBoolean(kunci, awal)

    /** Membaca pilihan Daftar atau Grid untuk folder yang sedang dibuka. */
    private fun bacaGrid() {
        val f = folder
        tampilGrid = f != null && getSharedPreferences(PREF, MODE_PRIVATE).getBoolean(KUNCI_GRID + f.path, false)
    }

    private fun simpanGrid(aktif: Boolean) {
        val f = folder ?: return
        tampilGrid = aktif
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putBoolean(KUNCI_GRID + f.path, aktif).apply()
        perbaruiTampilan()
    }

    /** Daftar atau Grid. Grid hanya untuk folder biasa, dan pilihannya diingat per folder. */
    private fun perbaruiTampilan() {
        if (!::daftarView.isInitialized || !::kisi.isInitialized || !::barisTampilan.isInitialized) return
        val bisaGrid = mode == Mode.FOLDER && !pilihFolder && folder != null
        val pakaiGrid = bisaGrid && tampilGrid
        val akses = Penyimpanan.punyaAkses(this)
        daftarView.visibility = if (akses && !pakaiGrid) View.VISIBLE else View.GONE
        kisi.visibility = if (akses && pakaiGrid) View.VISIBLE else View.GONE
        barisTampilan.visibility = if (bisaGrid) View.VISIBLE else View.GONE
        barisTampilan.removeAllViews()
        if (!bisaGrid) return
        barisTampilan.addView(
            Ui.chip(this, "Daftar", !pakaiGrid) { simpanGrid(false) },
            LinearLayout.LayoutParams(Ui.BUNGKUS, dp(32)).apply { marginEnd = dp(8) },
        )
        barisTampilan.addView(
            Ui.chip(this, "Grid", pakaiGrid) { simpanGrid(true) },
            LinearLayout.LayoutParams(Ui.BUNGKUS, dp(32)),
        )
    }

    private fun pilihSemuaTampil() {
        tampil.filter { it.penanda == null }.forEach { dipilih.add(it.jalur) }
    }

    /** Berkas terbaru dikelompokkan: HARI INI, KEMARIN, lalu LEBIH LAMA. Judulnya tidak bisa dipilih. */
    private fun beriPenanda(daftar: List<ItemBerkas>): List<ItemBerkas> {
        val kalender = Calendar.getInstance()
        kalender.set(Calendar.HOUR_OF_DAY, 0)
        kalender.set(Calendar.MINUTE, 0)
        kalender.set(Calendar.SECOND, 0)
        kalender.set(Calendar.MILLISECOND, 0)
        val awalHariIni = kalender.timeInMillis
        val awalKemarin = awalHariIni - Sampah.MS_SEHARI
        val hasil = ArrayList<ItemBerkas>()
        var grupSebelumnya: String? = null
        for (item in daftar) {
            val grup = when {
                item.ubah >= awalHariIni -> "HARI INI"
                item.ubah >= awalKemarin -> "KEMARIN"
                else -> "LEBIH LAMA"
            }
            if (grup != grupSebelumnya) {
                hasil.add(ItemBerkas(file = File("/penanda/$grup"), folder = false, ukuran = 0L, ubah = 0L, jenis = Kategori.LAIN, penanda = grup))
                grupSebelumnya = grup
            }
            hasil.add(item)
        }
        return hasil
    }

    /** Buat berkas kosong: nama ditulis lengkap dengan ekstensinya, dan chip ekstensi menggantinya. Berkas lama tidak ditimpa. */
    private fun berkasKosong() {
        val f = folder ?: return
        val kolom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val isian = Ui.isian(this, "Nama berkas", "catatan.txt")
        kolom.addView(isian, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        val baris = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(6))
        }
        kolom.addView(baris, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        val ekstensi = listOf("txt", "md", "json", "csv")
        fun segarChip(aktif: String) {
            baris.removeAllViews()
            for (e in ekstensi) {
                baris.addView(
                    Ui.chip(this, ".$e", e == aktif) {
                        val nama = isian.text.toString().trim()
                        val dasar = if (nama.contains('.')) nama.substringBeforeLast('.') else nama
                        isian.setText("$dasar.$e")
                        isian.setSelection(isian.text.length)
                        segarChip(e)
                    },
                    LinearLayout.LayoutParams(Ui.BUNGKUS, dp(32)).apply { marginEnd = dp(6) },
                )
            }
        }
        segarChip("txt")

        val dialog = AlertDialog.Builder(this)
            .setTitle("Buat berkas kosong")
            .setView(kolom)
            .setPositiveButton("Buat", null)
            .setNegativeButton("Batal", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val nama = isian.text.toString().trim()
                try {
                    OperasiBerkas.periksaNama(nama)?.let { throw GagalOperasi(it) }
                    val baru = File(f, nama)
                    if (baru.exists()) throw GagalOperasi("Sudah ada \"${baru.name}\". Berkas lama tidak ditimpa.")
                    if (!baru.createNewFile()) throw GagalOperasi("Berkas tidak bisa dibuat")
                    dialog.dismiss()
                    IndeksPenyimpanan.segarkan(this)
                    muat()
                } catch (e: Exception) {
                    Ui.toastPanjang(this, e.message ?: "Gagal")
                }
            }
        }
        dialog.show()
    }

    /** Set wallpaper dari gambar. Dikerjakan di thread latar belakang karena gambar bisa besar. */
    private fun setWallpaper(f: File) {
        pekerja.execute {
            try {
                FileInputStream(f).use { WallpaperManager.getInstance(this).setStream(it) }
                utama.post { Ui.toast(this, "Wallpaper diganti") }
            } catch (e: Exception) {
                utama.post { Ui.toastPanjang(this, "Wallpaper gagal diganti: ${e.message ?: "berkas tidak bisa dibaca"}") }
            }
        }
    }

    /** Pintasan ke layar utama. Tergantung launcher: ada launcher yang tidak mendukungnya. */
    private fun pintasan(f: File) {
        val sm = getSystemService(ShortcutManager::class.java)
        if (sm == null || !sm.isRequestPinShortcutSupported) {
            Ui.toastPanjang(this, "Launcher di perangkat ini tidak mendukung pintasan ke layar utama")
            return
        }
        val info = ShortcutInfo.Builder(this, "rfile_" + f.path.hashCode())
            .setShortLabel(f.name.take(40))
            .setLongLabel(f.name)
            .setIcon(Icon.createWithResource(this, if (f.isDirectory) Ik.folder else Ik.file))
            .setIntent(
                Intent(this, PintasanActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .putExtra(PintasanActivity.EXTRA_JALUR, f.path),
            )
            .build()
        sm.requestPinShortcut(info, null)
        Ui.toast(this, "Pintasan diminta. Konfirmasi di layar utama bila diminta.")
    }

    /** Uninstall lewat konfirmasi sistem Android. Data aplikasinya ikut terhapus. */
    private fun uninstall(f: File) {
        val pkg = packageManager.getPackageArchiveInfo(f.path, 0)?.packageName
        if (pkg == null || !sudahTerpasang(pkg)) {
            Ui.toastPanjang(this, "Aplikasi dari berkas ini belum terpasang")
            return
        }
        startActivity(Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:$pkg")))
    }

    private fun sudahTerpasang(pkg: String): Boolean = try {
        packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
        false
    }

    private fun gantiNama() {
        val f = pilihanFile().singleOrNull() ?: return
        Ui.tanyaTeks(this, "Ganti nama", f.name, "Nama baru", "Ganti") { nama ->
            try {
                OperasiBerkas.gantiNama(f, nama)
                dipilih.clear()
                IndeksPenyimpanan.segarkan(this)
                muat()
            } catch (e: GagalOperasi) {
                Ui.toastPanjang(this, e.message ?: "Gagal")
            }
        }
    }

    private fun folderBaru() {
        val induk = folder ?: return
        Ui.tanyaTeks(this, "Folder baru", "", "Nama folder", "Buat") { nama ->
            try {
                val baru = OperasiBerkas.buatFolder(induk, nama)
                IndeksPenyimpanan.segarkan(this)
                if (cariTeks.isEmpty()) bukaFolder(baru.parentFile ?: induk) else muat()
            } catch (e: GagalOperasi) {
                Ui.toastPanjang(this, e.message ?: "Gagal")
            }
        }
    }

    private fun arsipkan() {
        val f = pilihanFile()
        if (f.isEmpty()) return
        val tujuan = if (mode == Mode.FOLDER && folder != null) folder!! else (f[0].parentFile ?: return)
        BuatArsip.tampil(this, f, tujuan) {
            dipilih.clear()
            IndeksPenyimpanan.segarkan(this)
            muat()
        }
    }

    private fun detail(f: List<File>) {
        if (f.isEmpty()) return
        pekerja.execute {
            val (byte, jumlah) = OperasiBerkas.hitung(f)
            val teks = StringBuilder()
            if (f.size == 1) {
                val x = f[0]
                teks.append("Nama: ${x.name}\n")
                teks.append("Lokasi: ${x.parent}\n")
                teks.append("Jenis: ${if (x.isDirectory) "Folder" else Kategori.dari(x.name).label}\n")
                teks.append("Ukuran: ${formatUkuran(byte)}")
                if (x.isDirectory) teks.append(" ($jumlah berkas)")
                teks.append("\nDiubah: ${formatTanggalJam(x.lastModified())}")
            } else {
                teks.append("${f.size} item\nTotal ukuran: ${formatUkuran(byte)}\nBerkas di dalamnya: $jumlah")
            }
            utama.post {
                if (!isFinishing) AlertDialog.Builder(this).setTitle("Detail").setMessage(teks.toString()).setPositiveButton("Tutup", null).show()
            }
        }
    }

    /** Menutup pekerjaan: segarkan layar dan indeks, lalu kabarkan hasilnya apa adanya. */
    private fun selesai(kata: String, hasil: HasilOperasi?, galat: String?) {
        IndeksPenyimpanan.segarkan(this)
        muat()
        perbaruiBawah()
        if (galat != null) {
            AlertDialog.Builder(this).setTitle("Tidak bisa dilanjutkan").setMessage(galat).setPositiveButton("Mengerti", null).show()
            return
        }
        if (hasil == null) return
        when {
            hasil.gagal.isNotEmpty() -> {
                val d = hasil.gagal.take(6).joinToString("\n") + if (hasil.gagal.size > 6) "\n… dan ${hasil.gagal.size - 6} lagi" else ""
                AlertDialog.Builder(this)
                    .setTitle("${hasil.berhasil} item $kata, ${hasil.gagal.size} gagal")
                    .setMessage(d)
                    .setPositiveButton("Mengerti", null)
                    .show()
            }
            hasil.dibatalkan -> Ui.toastPanjang(this, "Dibatalkan. ${hasil.berhasil} item sudah $kata")
            else -> Ui.toast(this, "${hasil.berhasil} item $kata")
        }
    }
}

/** Mencocokkan nama berkas dengan pola wildcard: * sembarang teks, ? satu karakter. Karakter lain dicocokkan apa adanya. */
private fun cocokPola(nama: String, pola: String): Boolean {
    val regex = buildString {
        for (c in pola) append(
            when (c) {
                '*' -> ".*"
                '?' -> "."
                else -> Regex.escape(c.toString())
            }
        )
    }
    return Regex(regex).matches(nama)
}

/** Satu berkas di mode grid: kotak ikon di atas, nama dan keterangan di bawah. */
private class KubusBerkas(private val ctx: Context) : LinearLayout(ctx) {
    private val kotak = TextView(ctx).apply {
        gravity = Gravity.CENTER
        textSize = 10f
        typeface = Typeface.DEFAULT_BOLD
    }
    private val nama = TextView(ctx).apply {
        textSize = 12f
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
    }
    private val keterangan = TextView(ctx).apply {
        textSize = 10f
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
    }

    init {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(6), ctx.dp(6))
        addView(kotak, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(52)))
        addView(
            nama,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(6) },
        )
        addView(keterangan, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun atur(item: ItemBerkas, dipilih: Boolean) {
        val gambar = !item.folder && item.jenis == Kategori.GAMBAR
        kotak.text = if (item.folder) "DIR" else item.file.extension.uppercase().take(4).ifEmpty { "FILE" }
        kotak.setTextColor(if (gambar) ctx.cAksen else ctx.cTeks3)
        kotak.setBackgroundColor(if (gambar) redupkan(ctx.cAksen) else ctx.cPanel2)
        nama.text = item.nama
        nama.setTextColor(ctx.cTeks)
        keterangan.text = if (item.folder) (if (item.jumlahIsi >= 0) "${item.jumlahIsi} item" else "") else formatUkuran(item.ukuran)
        keterangan.setTextColor(ctx.cTeks2)
        background = Ui.panel(ctx, ctx.cPanel, if (dipilih) ctx.cAksen else ctx.cGaris, 9)
    }
}
