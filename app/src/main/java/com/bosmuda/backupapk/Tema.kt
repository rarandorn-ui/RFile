package com.bosmuda.backupapk

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.StateListDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity

/**
 * Warna RFile. Nilainya ikut tema gelap atau terang (res/values dan res/values-night).
 * Kalau tema E-Ink aktif, warnanya diganti hitam putih lewat [warnaTema]. Layar yang sudah terbuka
 * baru berganti setelah dibuka ulang.
 */
private fun Context.warnaTema(res: Int, eink: Int): Int = if (Tema.eink(this)) eink else getColor(res)

val Context.cBg: Int get() = warnaTema(R.color.rf_bg, 0xFFFFFFFF.toInt())
val Context.cPanel: Int get() = warnaTema(R.color.rf_panel, 0xFFF1F1F1.toInt())
val Context.cPanel2: Int get() = warnaTema(R.color.rf_panel2, 0xFFE6E6E6.toInt())
val Context.cGaris: Int get() = warnaTema(R.color.rf_line, 0xFF9A9A9A.toInt())
val Context.cJalur: Int get() = warnaTema(R.color.rf_track, 0xFFD0D0D0.toInt())
val Context.cTeks: Int get() = warnaTema(R.color.rf_tx, 0xFF000000.toInt())
val Context.cTeks2: Int get() = warnaTema(R.color.rf_tx2, 0xFF2B2B2B.toInt())
val Context.cTeks3: Int get() = warnaTema(R.color.rf_tx3, 0xFF5E5E5E.toInt())
val Context.cAksen: Int get() = warnaTema(R.color.rf_acc, 0xFF000000.toInt())
val Context.cAksenLembut: Int get() = warnaTema(R.color.rf_accsoft, 0xFFD9D9D9.toInt())
val Context.cDiAksen: Int get() = warnaTema(R.color.rf_onacc, 0xFFFFFFFF.toInt())
val Context.cEmas: Int get() = warnaTema(R.color.rf_gold, 0xFF000000.toInt())
val Context.cEmasLembut: Int get() = warnaTema(R.color.rf_goldsoft, 0xFFE2E2E2.toInt())
val Context.cMerah: Int get() = warnaTema(R.color.rf_red, 0xFF000000.toInt())
val Context.cMerahLembut: Int get() = warnaTema(R.color.rf_redsoft, 0xFFE2E2E2.toInt())
val Context.cHijau: Int get() = warnaTema(R.color.rf_ok, 0xFF000000.toInt())
val Context.cRedup: Int get() = warnaTema(R.color.rf_dim, 0xFF5E5E5E.toInt())

fun Context.dp(n: Int): Int = (n * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dpf(n: Float): Float = n * resources.displayMetrics.density

/** Pilihan tema: ikut HP, selalu gelap, atau selalu terang. Disimpan di berkas pengaturan. */
object Tema {
    private const val PREF = "pengaturan"
    private const val KUNCI = "tema"
    const val IKUTI = 0
    const val GELAP = 1
    const val TERANG = 2

    fun mode(ctx: Context): Int = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getInt(KUNCI, IKUTI)

    fun atur(ctx: Context, mode: Int) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putInt(KUNCI, mode).apply()
    }

    private const val KUNCI_EINK = "tema_eink"

    /** Tema E-Ink: latar putih, teks hitam, tanpa latar bertitik, dan tanpa animasi pindah layar. */
    fun eink(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KUNCI_EINK, false)

    fun aturEink(ctx: Context, aktif: Boolean) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KUNCI_EINK, aktif).apply()
    }

    /** Memaksa gelap atau terang kalau pengguna memilihnya. Kalau "ikut HP", konteks dibiarkan apa adanya. */
    fun bungkus(base: Context): Context {
        // E-Ink selalu terang, supaya kontrol bawaan Android (dialog, kotak centang) ikut putih dan hitam
        val pilihan = if (eink(base)) TERANG else mode(base)
        if (pilihan == IKUTI) return base
        val cfg = Configuration(base.resources.configuration)
        val malam = if (pilihan == GELAP) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        cfg.uiMode = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or malam
        val pembungkus = ContextThemeWrapper(base, R.style.Theme_Rfile)
        pembungkus.applyOverrideConfiguration(cfg)
        return pembungkus
    }
}

/** Dasar semua layar baru RFile: menerapkan pilihan tema dan latar bertitik. */
abstract class DasarActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(Tema.bungkus(newBase))
    }

    /** Tema E-Ink tanpa animasi: perpindahan antar layar langsung, tanpa efek geser. */
    override fun startActivity(intent: Intent?) {
        super.startActivity(intent)
        if (Tema.eink(this)) overridePendingTransition(0, 0)
    }

    override fun finish() {
        super.finish()
        if (Tema.eink(this)) overridePendingTransition(0, 0)
    }

    /** Memasang tampilan dengan latar RFile (warna dasar, titik-titik halus, dan cahaya di atas). */
    protected fun pasangTampilan(isi: View) {
        isi.background = LatarRfile(this)
        setContentView(isi)
    }
}

/** Latar halaman: warna dasar, titik-titik halus tiap 16dp, dan cahaya tipis di bagian atas. */
class LatarRfile(private val ctx: Context) : Drawable() {
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val titik = Paint(Paint.ANTI_ALIAS_FLAG)
    private val jarak = ctx.dpf(16f)
    private val eink = Tema.eink(ctx)
    private val warnaDasar = ctx.cBg
    private val warnaTitik = ctx.getColor(R.color.rf_grid)
    private val warnaCahaya = ctx.getColor(R.color.rf_topglow)

    override fun draw(canvas: Canvas) {
        val b = bounds
        cat.shader = null
        cat.color = warnaDasar
        canvas.drawRect(b, cat)
        // E-Ink: latar rata putih, tanpa cahaya dan titik
        if (eink) return
        cat.shader = RadialGradient(
            b.exactCenterX(), b.top - b.height() * 0.04f, b.width() * 0.75f,
            warnaCahaya, 0x00000000, Shader.TileMode.CLAMP,
        )
        canvas.drawRect(b, cat)
        titik.color = warnaTitik
        val r = ctx.dpf(0.7f)
        var y = b.top + jarak / 2
        while (y < b.bottom) {
            var x = b.left + jarak / 2
            while (x < b.right) {
                canvas.drawCircle(x, y, r, titik)
                x += jarak
            }
            y += jarak
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/**
 * Bentuk panel RFile: persegi dengan sudut kiri atas dan kanan bawah dipotong miring.
 * [isi] dan [garis] boleh 0 (tidak digambar).
 */
class BentukPanel(
    private val potong: Float,
    private val isi: Int,
    private val garis: Int,
    private val tebal: Float,
) : Drawable() {
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val jalur = Path()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val s = if (garis != 0) tebal / 2f else 0f
        val l = bounds.left + s
        val t = bounds.top + s
        val r = bounds.right - s
        val b = bounds.bottom - s
        val c = potong
        jalur.reset()
        jalur.moveTo(l + c, t)
        jalur.lineTo(r, t)
        jalur.lineTo(r, b - c)
        jalur.lineTo(r - c, b)
        jalur.lineTo(l, b)
        jalur.lineTo(l, t + c)
        jalur.close()
    }

    override fun draw(canvas: Canvas) {
        if (isi != 0) {
            cat.style = Paint.Style.FILL
            cat.color = isi
            canvas.drawPath(jalur, cat)
        }
        if (garis != 0) {
            cat.style = Paint.Style.STROKE
            cat.strokeWidth = tebal
            cat.strokeJoin = Paint.Join.MITER
            cat.color = garis
            canvas.drawPath(jalur, cat)
        }
    }

    override fun setAlpha(alpha: Int) {
        cat.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        cat.colorFilter = colorFilter
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Gaya tombol: utama (cyan), emas (pembersihan), merah (hapus), atau garis (batal). */
enum class GayaTombol { UTAMA, EMAS, MERAH, GARIS }

/** Pembantu membuat tampilan bergaya RFile lewat kode. */
object Ui {
    fun lp(w: Int, h: Int, bobot: Float = 0f): LinearLayout.LayoutParams =
        if (bobot > 0f) LinearLayout.LayoutParams(w, h, bobot) else LinearLayout.LayoutParams(w, h)

    const val ISI = ViewGroup.LayoutParams.MATCH_PARENT
    const val BUNGKUS = ViewGroup.LayoutParams.WRAP_CONTENT

    fun panel(ctx: Context, isi: Int = ctx.cPanel, garis: Int = ctx.cGaris, potong: Int = 10): Drawable =
        BentukPanel(ctx.dpf(potong.toFloat()), isi, garis, ctx.dpf(1f))

    /** Latar panel yang berubah warna garisnya saat ditekan. */
    fun panelTekan(ctx: Context, isi: Int = ctx.cPanel, potong: Int = 10): Drawable {
        val sl = StateListDrawable()
        sl.addState(intArrayOf(android.R.attr.state_pressed), panel(ctx, ctx.cAksenLembut, ctx.cAksen, potong))
        sl.addState(intArrayOf(), panel(ctx, isi, ctx.cGaris, potong))
        return sl
    }

    fun teks(
        ctx: Context,
        isi: CharSequence,
        sp: Float = 14f,
        warna: Int = ctx.cTeks,
        tebal: Boolean = false,
        ringan: Boolean = false,
        satuBaris: Boolean = false,
    ): TextView = TextView(ctx).apply {
        text = isi
        textSize = sp
        setTextColor(warna)
        if (tebal) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        if (ringan) typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        if (satuBaris) {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        includeFontPadding = false
    }

    fun ikon(ctx: Context, res: Int, ukuranDp: Int = 22, warna: Int = ctx.cTeks): ImageView =
        ImageView(ctx).apply {
            setImageResource(res)
            setColorFilter(warna)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(ctx.dp(ukuranDp), ctx.dp(ukuranDp))
        }

    fun tombol(ctx: Context, isi: String, gaya: GayaTombol = GayaTombol.UTAMA, ikon: Int? = null, aksi: () -> Unit): View {
        val (isiWarna, garis, tulisan) = when (gaya) {
            GayaTombol.UTAMA -> Triple(ctx.cAksen, 0, ctx.cDiAksen)
            GayaTombol.EMAS -> Triple(ctx.cEmas, 0, ctx.cDiAksen)
            GayaTombol.MERAH -> Triple(ctx.cMerah, 0, 0xFFFFFFFF.toInt())
            GayaTombol.GARIS -> Triple(ctx.cPanel, ctx.cGaris, ctx.cTeks)
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumHeight = ctx.dp(46)
            setPadding(ctx.dp(16), 0, ctx.dp(16), 0)
            background = panel(ctx, isiWarna, garis, 10)
            if (ikon != null) {
                addView(ikon(ctx, ikon, 18, tulisan))
                addView(View(ctx), LinearLayout.LayoutParams(ctx.dp(8), 1))
            }
            addView(teks(ctx, isi, 14f, tulisan, tebal = true))
            isClickable = true
            isFocusable = true
            setOnClickListener { aksi() }
            alpha = 1f
        }
    }

    fun tombolIkon(ctx: Context, res: Int, warna: Int = ctx.cTeks, aksi: () -> Unit): FrameLayout =
        FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ctx.dp(40), ctx.dp(40)).apply { marginStart = ctx.dp(6) }
            background = panelTekan(ctx, ctx.cPanel, 9)
            addView(ikon(ctx, res, 21, warna), FrameLayout.LayoutParams(ctx.dp(21), ctx.dp(21), Gravity.CENTER))
            isClickable = true
            isFocusable = true
            setOnClickListener { aksi() }
        }

    fun chip(ctx: Context, isi: String, aktif: Boolean, aksi: () -> Unit): TextView =
        TextView(ctx).apply {
            text = isi
            textSize = 12.5f
            gravity = Gravity.CENTER
            setPadding(ctx.dp(12), 0, ctx.dp(12), 0)
            minHeight = ctx.dp(30)
            maxLines = 1
            setTextColor(if (aktif) ctx.cAksen else ctx.cTeks2)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = if (aktif) panel(ctx, ctx.cAksenLembut, ctx.cAksen, 6) else panel(ctx, ctx.cPanel, ctx.cGaris, 6)
            isClickable = true
            isFocusable = true
            setOnClickListener { aksi() }
        }

    fun garisPemisah(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(ctx.cGaris)
        layoutParams = LinearLayout.LayoutParams(ISI, 1)
    }

    fun jarak(ctx: Context, dpTinggi: Int): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(1, ctx.dp(dpTinggi))
    }

    fun toast(ctx: Context, pesan: String) {
        Toast.makeText(ctx, pesan, Toast.LENGTH_SHORT).show()
    }

    fun toastPanjang(ctx: Context, pesan: String) {
        Toast.makeText(ctx, pesan, Toast.LENGTH_LONG).show()
    }

    /** Dialog satu kolom isian. [lanjut] menerima teks yang diketik. */
    fun tanyaTeks(
        ctx: Context,
        judul: String,
        awal: String,
        petunjuk: String,
        tombolOk: String,
        sandi: Boolean = false,
        lanjut: (String) -> Unit,
    ) {
        val kolom = EditText(ctx).apply {
            setText(awal)
            hint = petunjuk
            setSingleLine(true)
            inputType = if (sandi) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT
            }
            setTextColor(ctx.cTeks)
            setHintTextColor(ctx.cTeks3)
            setSelection(awal.length)
        }
        val bungkus = FrameLayout(ctx).apply {
            setPadding(ctx.dp(20), ctx.dp(8), ctx.dp(20), 0)
            addView(kolom, FrameLayout.LayoutParams(ISI, BUNGKUS))
        }
        AlertDialog.Builder(ctx)
            .setTitle(judul)
            .setView(bungkus)
            .setPositiveButton(tombolOk) { _, _ -> lanjut(kolom.text.toString()) }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Dialog konfirmasi dengan dua tombol. */
    fun tanyaYa(ctx: Context, judul: String, pesan: String, tombolYa: String, lanjut: () -> Unit) {
        AlertDialog.Builder(ctx)
            .setTitle(judul)
            .setMessage(pesan)
            .setPositiveButton(tombolYa) { _, _ -> lanjut() }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Pengelompokan isi dalam panel bersudut potong. Mengembalikan panel dan kolom isinya. */
    fun kartu(ctx: Context, potong: Int = 10, isi: Int = ctx.cPanel): Pair<LinearLayout, LinearLayout> {
        val dalam = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val luar = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = panel(ctx, isi, ctx.cGaris, potong)
            addView(dalam, LinearLayout.LayoutParams(ISI, BUNGKUS))
        }
        return luar to dalam
    }
}

/**
 * Tombol Android yang ikut gaya RFile. Utama: latar aksen. Sekunder: panel berbingkai.
 * Saat nonaktif, latar dan tulisan ikut redup supaya kelihatan tidak bisa ditekan.
 */
fun Button.gayaUtama() {
    val c = context
    background = StateListDrawable().apply {
        addState(intArrayOf(-android.R.attr.state_enabled), Ui.panel(c, c.cPanel2, c.cGaris, 10))
        addState(intArrayOf(), Ui.panel(c, c.cAksen, c.cAksen, 10))
    }
    setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(c.cTeks3, c.cDiAksen)))
    isAllCaps = false
    stateListAnimator = null
}

fun Button.gayaGaris() {
    val c = context
    background = StateListDrawable().apply {
        addState(intArrayOf(-android.R.attr.state_enabled), Ui.panel(c, c.cPanel2, c.cGaris, 10))
        addState(intArrayOf(), Ui.panel(c, c.cPanel, c.cGaris, 10))
    }
    setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(c.cTeks3, c.cTeks)))
    isAllCaps = false
    stateListAnimator = null
}
