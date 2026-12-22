package com.bosmuda.backupapk

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

/** Warna dan ikon tiap kategori berkas. */
fun Kategori.warna(ctx: Context): Int = ctx.getColor(
    when (this) {
        Kategori.GAMBAR -> R.color.rf_c_gambar
        Kategori.VIDEO -> R.color.rf_c_video
        Kategori.MUSIK -> R.color.rf_c_musik
        Kategori.DOKUMEN -> R.color.rf_c_dokumen
        Kategori.ARSIP -> R.color.rf_c_arsip
        Kategori.APK -> R.color.rf_c_apk
        Kategori.LAIN -> R.color.rf_c_lain
    },
)

val Kategori.ikon: Int
    get() = when (this) {
        Kategori.GAMBAR -> Ik.image
        Kategori.VIDEO -> Ik.video
        Kategori.MUSIK -> Ik.music
        Kategori.DOKUMEN -> Ik.doc
        Kategori.ARSIP -> Ik.archive
        Kategori.APK -> Ik.paket
        Kategori.LAIN -> Ik.file
    }

/** Warna dasar redup (sekitar 15%) dari sebuah warna, untuk latar ubin ikon. */
fun redupkan(warna: Int, alfa: Int = 0x26): Int = (warna and 0x00FFFFFF) or (alfa shl 24)

/** Satu baris di daftar berkas: berkas, folder, atau hasil pencarian. */
class ItemBerkas(
    val file: File,
    val folder: Boolean,
    val ukuran: Long,
    val ubah: Long,
    val jenis: Kategori,
    /** Jumlah isi folder, -1 kalau belum dihitung. */
    var jumlahIsi: Int = -1,
    /** Keterangan tambahan, misalnya lokasi induk pada hasil pencarian. */
    val lokasi: String? = null,
    /** Entri di dalam arsip: tidak ada berkas nyata, jadi tanpa gambar mini. */
    val dalamArsip: Boolean = false,
    /** Judul grup di mode Berkas terbaru (HARI INI, KEMARIN). Null untuk berkas biasa. */
    val penanda: String? = null,
) {
    val nama: String get() = file.name
    val jalur: String get() = file.path
}

/** Ubin ikon bersudut potong. Menampilkan ikon berwarna, atau gambar mini untuk foto dan video. */
class KotakIkon(ctx: Context, ukuranDp: Int = 44) : KotakPotong(ctx, ctx.dpf(8f)) {
    private val gambar = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val simbol = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val tulisan = TextView(ctx).apply {
        textSize = 8.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
    }
    private val putar = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setImageResource(Ik.play)
        visibility = View.GONE
    }
    private val u = ctx.dp(ukuranDp)
    var kunci: String? = null

    init {
        addView(gambar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(simbol, LayoutParams(ctx.dp(ukuranDp * 5 / 11), ctx.dp(ukuranDp * 5 / 11), Gravity.CENTER))
        addView(tulisan, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = ctx.dp(4) })
        addView(putar, LayoutParams(ctx.dp(18), ctx.dp(18), Gravity.CENTER))
        layoutParams = LinearLayout.LayoutParams(u, u)
    }

    fun ikon(res: Int, warna: Int, teks: String? = null) {
        gambar.setImageDrawable(null)
        putar.visibility = View.GONE
        setBackgroundColor(redupkan(warna))
        simbol.visibility = View.VISIBLE
        simbol.setImageResource(res)
        simbol.setColorFilter(warna)
        val ada = !teks.isNullOrEmpty()
        tulisan.visibility = if (ada) View.VISIBLE else View.GONE
        if (ada) {
            tulisan.text = teks
            tulisan.setTextColor(warna)
        }
        simbol.translationY = if (ada) -context.dpf(4f) else 0f
    }

    fun gambarMini(bmp: Bitmap, video: Boolean) {
        simbol.visibility = View.GONE
        tulisan.visibility = View.GONE
        gambar.setImageBitmap(bmp)
        putar.visibility = if (video) View.VISIBLE else View.GONE
        if (video) {
            putar.setColorFilter(Color.WHITE)
            putar.setBackgroundColor(0x99000000.toInt())
            putar.setPadding(context.dp(3), context.dp(3), context.dp(3), context.dp(3))
        }
    }

    /** Memasang ikon yang sesuai dengan berkas ini dan memuat gambar mini kalau ada. */
    fun untuk(item: ItemBerkas) {
        val ctx = context
        val k = "${item.jalur}|${item.ubah}"
        kunci = k
        if (item.folder) {
            ikon(Ik.folder, ctx.cEmas)
            setBackgroundColor(ctx.cEmasLembut)
            return
        }
        val ext = Kategori.ekstensiDari(item.nama)
        val label = if (ext.length in 1..4) ext.uppercase() else null
        if (item.dalamArsip) {
            ikon(item.jenis.ikon, item.jenis.warna(ctx), if (item.jenis == Kategori.GAMBAR || item.jenis == Kategori.VIDEO) null else label)
            return
        }
        when (item.jenis) {
            Kategori.GAMBAR -> {
                ikon(Ik.image, item.jenis.warna(ctx))
                IkonCache.ambil("g:$k", { bitmapGambar(item.jalur, 160) }) { bmp ->
                    if (kunci == k) gambarMini(bmp, false)
                }
            }
            Kategori.VIDEO -> {
                ikon(Ik.video, item.jenis.warna(ctx))
                IkonCache.ambil("v:$k", { bitmapVideo(item.jalur, 160) }) { bmp ->
                    if (kunci == k) gambarMini(bmp, true)
                }
            }
            Kategori.APK -> {
                ikon(Ik.paket, item.jenis.warna(ctx), "APK")
                if (ext == "apk") {
                    val pm = ctx.packageManager
                    IkonCache.ambil("a:$k", { bitmapApk(pm, item.jalur, 120) }) { bmp ->
                        if (kunci == k) {
                            gambarMini(bmp, false)
                            setBackgroundColor(redupkan(item.jenis.warna(ctx)))
                        }
                    }
                }
            }
            Kategori.MUSIK, Kategori.DOKUMEN, Kategori.ARSIP -> ikon(item.jenis.ikon, item.jenis.warna(ctx), label)
            Kategori.LAIN -> ikon(Ik.file, item.jenis.warna(ctx), label)
        }
    }
}

/** Baris berkas: ubin ikon, nama, keterangan, ukuran, dan lingkaran centang saat mode pilih. */
class BarisBerkas(ctx: Context) : FrameLayout(ctx) {
    private val kotak = KotakIkon(ctx)
    private val nama = Ui.teks(ctx, "", 15f, ctx.cTeks)
    private val sub = Ui.teks(ctx, "", 12.5f, ctx.cTeks2, satuBaris = true)
    private val ukuran = Ui.teks(ctx, "", 13f, ctx.cTeks2, satuBaris = true)
    private val cek = LingkarCek(ctx)
    private val garis = View(ctx)
    private val penanda = View(ctx)

    init {
        nama.maxLines = 1
        nama.ellipsize = TextUtils.TruncateAt.MIDDLE
        val isi = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(16), ctx.dp(10), ctx.dp(16), ctx.dp(10))
        }
        isi.addView(kotak)
        val kolom = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        kolom.addView(nama)
        kolom.addView(sub, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = ctx.dp(4) })
        isi.addView(kolom, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginStart = ctx.dp(14) })
        isi.addView(ukuran, LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { marginStart = ctx.dp(8) })
        isi.addView(cek, LinearLayout.LayoutParams(ctx.dp(22), ctx.dp(22)).apply { marginStart = ctx.dp(14) })
        addView(isi, LayoutParams(Ui.ISI, Ui.BUNGKUS))
        garis.setBackgroundColor(ctx.cGaris)
        addView(garis, LayoutParams(Ui.ISI, 1, Gravity.BOTTOM).apply { marginStart = ctx.dp(16); marginEnd = ctx.dp(16) })
        penanda.setBackgroundColor(ctx.cAksen)
        addView(penanda, LayoutParams(ctx.dp(3), Ui.ISI, Gravity.START).apply { topMargin = ctx.dp(2); bottomMargin = ctx.dp(2) })
        minimumHeight = ctx.dp(66)
    }

    fun atur(item: ItemBerkas, modePilih: Boolean, dipilih: Boolean, keterangan: String, besar: String) {
        val ctx = context
        kotak.untuk(item)
        nama.text = item.nama
        sub.text = keterangan
        ukuran.text = besar
        cek.visibility = if (modePilih) View.VISIBLE else View.GONE
        cek.aktif = dipilih
        penanda.visibility = if (dipilih) View.VISIBLE else View.GONE
        setBackgroundColor(if (dipilih) redupkan(ctx.cAksen, 0x1C) else Color.TRANSPARENT)
        ukuran.visibility = if (besar.isEmpty()) View.GONE else View.VISIBLE
    }
}

/** Kepala layar: tombol kembali, judul dengan keterangan, dan tombol aksi di kanan. */
class KepalaLayar(ctx: Context, kembali: (() -> Unit)?) : LinearLayout(ctx) {
    val judul = Ui.teks(ctx, "", 21f, ctx.cTeks, tebal = true, satuBaris = true)
    val sub = Ui.teks(ctx, "", 12.5f, ctx.cTeks2, satuBaris = true)
    private val kanan = LinearLayout(ctx).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val kembaliTombol: View?

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.dp(16), ctx.dp(10), ctx.dp(16), ctx.dp(6))
        if (kembali != null) {
            kembaliTombol = Ui.tombolIkon(ctx, Ik.back, ctx.cTeks) { kembali() }.apply {
                layoutParams = LayoutParams(ctx.dp(42), ctx.dp(42))
            }
            addView(kembaliTombol)
        } else {
            kembaliTombol = null
        }
        val kolom = LinearLayout(ctx).apply { orientation = VERTICAL }
        kolom.addView(judul)
        kolom.addView(sub, LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = ctx.dp(3) })
        addView(kolom, LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginStart = if (kembali != null) ctx.dp(12) else 0; marginEnd = ctx.dp(8) })
        addView(kanan)
    }

    fun aksi(v: View) {
        kanan.addView(v)
    }

    fun bersihAksi() {
        kanan.removeAllViews()
    }

    fun ikonKembali(res: Int) {
        ((kembaliTombol as? FrameLayout)?.getChildAt(0) as? ImageView)?.setImageResource(res)
    }
}

/** Bilah di bawah layar: beberapa tombol ikon dengan tulisan. */
class BilahAksi(ctx: Context) : LinearLayout(ctx) {
    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        setBackgroundColor(ctx.cPanel)
        setPadding(ctx.dp(4), ctx.dp(8), ctx.dp(4), ctx.dp(8))
    }

    fun isi(butir: List<Butir>) {
        removeAllViews()
        val ctx = context
        for (b in butir) {
            val sel = LinearLayout(ctx).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                setPadding(ctx.dp(4), ctx.dp(4), ctx.dp(4), ctx.dp(4))
                isClickable = true
                isFocusable = true
                alpha = if (b.aktif) 1f else 0.4f
                setOnClickListener { if (b.aktif) b.aksi() }
            }
            val warna = if (b.merah) ctx.cMerah else ctx.cTeks2
            sel.addView(Ui.ikon(ctx, b.ikon, 22, warna))
            sel.addView(Ui.teks(ctx, b.label, 11f, warna, satuBaris = true).apply { gravity = Gravity.CENTER }, LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { topMargin = ctx.dp(4) })
            addView(sel, LayoutParams(0, Ui.BUNGKUS, 1f))
        }
    }

    class Butir(val ikon: Int, val label: String, val merah: Boolean = false, val aktif: Boolean = true, val aksi: () -> Unit)
}

/** Lembar bawah (bottom sheet) sederhana bergaya RFile. */
object Lembar {

    /** Membuat dialog yang menempel di bawah layar. [isi] diisi pemanggil; tombol "tutup" diberikan. */
    fun tampil(act: Context, judul: String?, isi: (LinearLayout, () -> Unit) -> Unit): Dialog {
        val dlg = Dialog(act)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val kolom = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = BentukPanel(act.dpf(14f), act.cPanel, act.cGaris, act.dpf(1f))
            setPadding(act.dp(18), act.dp(14), act.dp(18), act.dp(18))
        }
        val pegangan = View(act).apply { setBackgroundColor(act.cGaris) }
        kolom.addView(pegangan, LinearLayout.LayoutParams(act.dp(40), act.dp(3)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = act.dp(12) })
        if (judul != null) {
            kolom.addView(Ui.teks(act, judul, 17f, act.cTeks, tebal = true), LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { bottomMargin = act.dp(12) })
        }
        isi(kolom) { dlg.dismiss() }
        val gulung = ScrollView(act).apply { isFillViewport = false; addView(kolom) }
        dlg.setContentView(gulung)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dlg.show()
        return dlg
    }

    class Pilihan(val ikon: Int, val label: String, val warna: Int? = null, val aksi: () -> Unit)

    fun menu(act: Context, judul: String?, pilihan: List<Pilihan>): Dialog =
        tampil(act, judul) { kolom, tutup ->
            for (p in pilihan) {
                val w = p.warna ?: act.cTeks
                val baris = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(act.dp(4), act.dp(13), act.dp(4), act.dp(13))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { tutup(); p.aksi() }
                }
                baris.addView(Ui.ikon(act, p.ikon, 22, w))
                baris.addView(Ui.teks(act, p.label, 15f, w), LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginStart = act.dp(16) })
                kolom.addView(baris)
                kolom.addView(Ui.garisPemisah(act))
            }
        }
}

/**
 * Dialog kemajuan untuk pekerjaan berkas yang berjalan di thread lain. Menampilkan batang bersegmen,
 * nama berkas yang sedang diproses, dan tombol Batal. Dibaca tiap 150 ms dari [Kemajuan].
 */
class DialogKerja(private val act: Activity, judul: String, private val k: Kemajuan) {
    private val dlg = Dialog(act)
    private val batang = GarisSegmen(act, 28)
    private val baris1 = Ui.teks(act, "", 13f, act.cTeks, satuBaris = true)
    private val baris2 = Ui.teks(act, "", 12f, act.cTeks2, satuBaris = true)
    private val utama = Handler(Looper.getMainLooper())
    private var jalan = true
    private val ketuk = object : Runnable {
        override fun run() {
            if (!jalan) return
            val persen = when {
                k.byteTotal > 0 -> (k.byteSelesai * 100f / k.byteTotal)
                k.berkasTotal > 0 -> (k.berkasSelesai * 100f / k.berkasTotal)
                else -> 0f
            }
            batang.persen = persen
            baris1.text = k.nama
            baris2.text = if (k.byteTotal > 0) {
                "${formatUkuran(k.byteSelesai)} dari ${formatUkuran(k.byteTotal)}  •  ${persen.toInt()}%"
            } else {
                "${k.berkasSelesai} dari ${k.berkasTotal}"
            }
            utama.postDelayed(this, 150)
        }
    }

    init {
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(false)
        val kolom = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = BentukPanel(act.dpf(12f), act.cPanel, act.cAksen, act.dpf(1f))
            setPadding(act.dp(20), act.dp(18), act.dp(20), act.dp(16))
        }
        kolom.addView(Ui.teks(act, judul, 16f, act.cTeks, tebal = true))
        kolom.addView(batang, LinearLayout.LayoutParams(Ui.ISI, act.dp(8)).apply { topMargin = act.dp(16) })
        kolom.addView(baris1, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(14) })
        kolom.addView(baris2, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(4) })
        kolom.addView(
            Ui.tombol(act, "Batal", GayaTombol.GARIS) { k.batal = true },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(16) },
        )
        dlg.setContentView(kolom)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout((act.resources.displayMetrics.widthPixels * 0.88f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }

    fun tampil() {
        if (act.isFinishing) return
        dlg.show()
        act.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        utama.post(ketuk)
    }

    fun tutup() {
        jalan = false
        utama.removeCallbacks(ketuk)
        act.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        try {
            if (dlg.isShowing) dlg.dismiss()
        } catch (e: Exception) {
            // Layar sudah tertutup
        }
    }
}

/** Baris menu untuk halaman Beranda, Pengaturan, dan daftar-daftar lain: ubin ikon, judul, keterangan, panah. */
fun Ui.barisMenu(
    ctx: Context,
    ikon: Int,
    judul: String,
    keterangan: String?,
    warna: Int = ctx.cAksen,
    panah: Boolean = true,
    aksi: () -> Unit,
): View {
    val baris = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(14), ctx.dp(12))
        background = panelTekan(ctx, ctx.cPanel, 10)
        isClickable = true
        isFocusable = true
        setOnClickListener { aksi() }
    }
    val ubin = KotakIkon(ctx, 40)
    ubin.ikon(ikon, warna)
    baris.addView(ubin)
    val kolom = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    kolom.addView(teks(ctx, judul, 15f, ctx.cTeks, tebal = true))
    if (!keterangan.isNullOrEmpty()) {
        kolom.addView(teks(ctx, keterangan, 12.5f, ctx.cTeks2).apply { setLineSpacing(0f, 1.1f) }, LinearLayout.LayoutParams(ISI, BUNGKUS).apply { topMargin = ctx.dp(3) })
    }
    baris.addView(kolom, LinearLayout.LayoutParams(0, BUNGKUS, 1f).apply { marginStart = ctx.dp(14) })
    if (panah) baris.addView(ikon(ctx, Ik.chev, 18, ctx.cTeks3))
    return baris
}

/** Tombol bulat besar bersudut potong di pojok kanan bawah, untuk aksi utama layar. */
fun Ui.fab(ctx: Context, ikon: Int, aksi: () -> Unit): FrameLayout = FrameLayout(ctx).apply {
    background = BentukPanel(ctx.dpf(12f), ctx.cAksen, 0, 0f)
    addView(ikon(ctx, ikon, 26, ctx.cDiAksen), FrameLayout.LayoutParams(ctx.dp(26), ctx.dp(26), Gravity.CENTER))
    isClickable = true
    isFocusable = true
    elevation = ctx.dpf(6f)
    setOnClickListener { aksi() }
}

/** Kolom isian bergaya RFile. Bisa untuk kata sandi (teks disamarkan dengan tombol lihat). */
fun Ui.isian(ctx: Context, petunjuk: String, awal: String = "", sandi: Boolean = false, angka: Boolean = false): android.widget.EditText =
    android.widget.EditText(ctx).apply {
        hint = petunjuk
        setText(awal)
        setHintTextColor(ctx.cTeks3)
        setTextColor(ctx.cTeks)
        textSize = 15f
        setSingleLine(true)
        background = panel(ctx, ctx.cPanel2, ctx.cGaris, 8)
        setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(14), ctx.dp(12))
        inputType = when {
            sandi && angka -> android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            sandi -> android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            angka -> android.text.InputType.TYPE_CLASS_NUMBER
            else -> android.text.InputType.TYPE_CLASS_TEXT
        }
        setSelection(text.length)
    }
