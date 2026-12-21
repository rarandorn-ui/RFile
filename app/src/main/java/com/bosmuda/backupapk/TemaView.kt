package com.bosmuda.backupapk

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.widget.FrameLayout

/** Pembungkus yang memotong isinya mengikuti bentuk panel RFile (sudut kiri atas dan kanan bawah miring). */
open class KotakPotong(ctx: Context, private val potongPx: Float) : FrameLayout(ctx) {
    private val jalur = Path()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val c = potongPx
        jalur.reset()
        jalur.moveTo(c, 0f)
        jalur.lineTo(w.toFloat(), 0f)
        jalur.lineTo(w.toFloat(), h - c)
        jalur.lineTo(w - c, h.toFloat())
        jalur.lineTo(0f, h.toFloat())
        jalur.lineTo(0f, c)
        jalur.close()
    }

    override fun draw(canvas: Canvas) {
        val simpan = canvas.save()
        canvas.clipPath(jalur)
        super.draw(canvas)
        canvas.restoreToCount(simpan)
    }
}

/** Lingkaran centang: kosong saat belum dipilih, terisi cyan dengan tanda centang saat dipilih. */
class LingkarCek(ctx: Context) : View(ctx) {
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val jalur = Path()

    var aktif: Boolean = false
        set(nilai) {
            if (field != nilai) {
                field = nilai
                invalidate()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val u = context.dp(22)
        setMeasuredDimension(u, u)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val cx = w / 2f
        val r = w / 2f - context.dpf(1f)
        if (aktif) {
            cat.style = Paint.Style.FILL
            cat.color = context.cAksen
            canvas.drawCircle(cx, cx, r, cat)
            cat.style = Paint.Style.STROKE
            cat.strokeWidth = context.dpf(2f)
            cat.strokeCap = Paint.Cap.ROUND
            cat.strokeJoin = Paint.Join.ROUND
            cat.color = context.cDiAksen
            jalur.reset()
            jalur.moveTo(w * 0.28f, w * 0.52f)
            jalur.lineTo(w * 0.44f, w * 0.67f)
            jalur.lineTo(w * 0.73f, w * 0.35f)
            canvas.drawPath(jalur, cat)
        } else {
            cat.style = Paint.Style.STROKE
            cat.strokeWidth = context.dpf(1.5f)
            cat.color = context.cTeks3
            canvas.drawCircle(cx, cx, r, cat)
        }
    }
}

/** Batang bersegmen miring seperti pada gambar contoh. [persen] bagian yang menyala. */
class GarisSegmen(ctx: Context, private val jumlah: Int = 24) : View(ctx) {
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val jalur = Path()

    var persen: Float = 0f
        set(nilai) {
            field = nilai.coerceIn(0f, 100f)
            invalidate()
        }

    var warna: Int = 0
        set(nilai) {
            field = nilai
            invalidate()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), context.dp(6))
    }

    override fun onDraw(canvas: Canvas) {
        val jarak = context.dpf(2f)
        val miring = context.dpf(2f)
        val lebar = (width - jarak * (jumlah - 1)) / jumlah
        val nyala = Math.round(jumlah * persen / 100f)
        val tinggi = height.toFloat()
        val aksen = if (warna != 0) warna else context.cAksen
        for (i in 0 until jumlah) {
            val x = i * (lebar + jarak)
            jalur.reset()
            jalur.moveTo(x + miring, 0f)
            jalur.lineTo(x + lebar, 0f)
            jalur.lineTo(x + lebar - miring, tinggi)
            jalur.lineTo(x, tinggi)
            jalur.close()
            cat.style = Paint.Style.FILL
            cat.color = if (i < nyala) aksen else context.cJalur
            canvas.drawPath(jalur, cat)
        }
    }
}

/** Batang bertumpuk berwarna: tiap bagian berbanding lurus dengan bobotnya, sisanya abu-abu. */
class BatangBagian(ctx: Context) : View(ctx) {
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val jalur = Path()
    private var bagian: List<Pair<Float, Int>> = emptyList()
    private var sisa: Float = 0f

    fun atur(bagian: List<Pair<Float, Int>>, sisa: Float) {
        this.bagian = bagian
        this.sisa = sisa
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), context.dp(12))
    }

    override fun onDraw(canvas: Canvas) {
        val semua = bagian + (sisa to context.cJalur)
        val total = semua.sumOf { it.first.toDouble() }.toFloat()
        if (total <= 0f) return
        val jarak = context.dpf(2f)
        val miring = context.dpf(3f)
        val ruang = width - jarak * (semua.size - 1)
        var x = 0f
        val tinggi = height.toFloat()
        for ((bobot, warna) in semua) {
            val lebar = ruang * bobot / total
            if (lebar > 0.5f) {
                jalur.reset()
                jalur.moveTo(x + miring, 0f)
                jalur.lineTo(x + lebar, 0f)
                jalur.lineTo(x + lebar - miring, tinggi)
                jalur.lineTo(x, tinggi)
                jalur.close()
                cat.style = Paint.Style.FILL
                cat.color = warna
                canvas.drawPath(jalur, cat)
            }
            x += lebar + jarak
        }
    }
}

/**
 * Cincin penyimpanan bergaya reaktor: skala tick di luar, busur berwarna per jenis berkas, dan angka persen di tengah.
 * Semua ukuran digambar dalam kotak 200 satuan lalu diskalakan.
 */
class CincinView(ctx: Context) : View(ctx) {
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val persegi = RectF()
    private var segmen: List<Pair<Float, Int>> = emptyList()
    private var total: Float = 1f
    private var besar: String = ""
    private var kecil: String = ""
    private val gelap: Boolean

    init {
        // Cahaya di sekitar busur hanya untuk tema gelap. Bayangan butuh lapisan perangkat lunak.
        val warnaDasar = ctx.cBg
        val terang = (android.graphics.Color.red(warnaDasar) + android.graphics.Color.green(warnaDasar) + android.graphics.Color.blue(warnaDasar)) / 3
        gelap = terang < 100
        if (gelap) setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    fun atur(segmen: List<Pair<Float, Int>>, total: Float, besar: String, kecil: String) {
        this.segmen = segmen
        this.total = if (total <= 0f) 1f else total
        this.besar = besar
        this.kecil = kecil
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val u = context.dp(142)
        setMeasuredDimension(u, u)
    }

    override fun onDraw(canvas: Canvas) {
        val skala = width / 200f
        canvas.save()
        canvas.scale(skala, skala)
        val r = 76f
        // Skala tick
        for (i in 0 until 96) {
            val sudut = Math.toRadians(i * 3.75 - 90.0)
            val utama = i % 24 == 0
            val tengah = i % 8 == 0
            val panjang = if (utama) 11f else if (tengah) 7f else 3.5f
            val luar = 97f
            val dalam = luar - panjang
            cat.style = Paint.Style.STROKE
            cat.clearShadowLayer()
            cat.strokeCap = Paint.Cap.BUTT
            cat.strokeWidth = if (utama) 2f else 1f
            cat.color = if (utama) context.cAksen else context.cTeks3
            cat.alpha = if (utama) 255 else 140
            canvas.drawLine(
                (100 + dalam * Math.cos(sudut)).toFloat(), (100 + dalam * Math.sin(sudut)).toFloat(),
                (100 + luar * Math.cos(sudut)).toFloat(), (100 + luar * Math.sin(sudut)).toFloat(), cat,
            )
        }
        cat.alpha = 255
        persegi.set(100 - r, 100 - r, 100 + r, 100 + r)
        cat.style = Paint.Style.STROKE
        cat.strokeWidth = 11f
        cat.color = context.cJalur
        canvas.drawArc(persegi, 0f, 360f, false, cat)
        // Busur per jenis berkas, mulai dari atas searah jarum jam
        var mulai = -90f
        for ((nilai, warna) in segmen) {
            val sapu = nilai / total * 360f
            if (sapu <= 0f) continue
            cat.color = warna
            if (gelap) cat.setShadowLayer(5f, 0f, 0f, warna) else cat.clearShadowLayer()
            canvas.drawArc(persegi, mulai, (sapu - 2.2f).coerceAtLeast(0.6f), false, cat)
            mulai += sapu
        }
        cat.clearShadowLayer()
        // Lingkaran putus-putus di dalam
        cat.strokeWidth = 1f
        cat.color = context.cGaris
        cat.pathEffect = android.graphics.DashPathEffect(floatArrayOf(1.5f, 4f), 0f)
        canvas.drawCircle(100f, 100f, 59f, cat)
        cat.pathEffect = null
        // Teks di tengah
        cat.style = Paint.Style.FILL
        cat.textAlign = Paint.Align.CENTER
        cat.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        cat.textSize = 40f
        cat.color = context.cTeks
        canvas.drawText(besar, 100f, 112f, cat)
        cat.typeface = Typeface.DEFAULT
        cat.textSize = 12f
        cat.color = context.cTeks2
        canvas.drawText(kecil, 100f, 130f, cat)
        canvas.restore()
    }
}
