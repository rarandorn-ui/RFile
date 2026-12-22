package com.bosmuda.backupapk

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.Checkable
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

/**
 * Cache ikon dan thumbnail. Pemuatan dikerjakan di thread latar belakang, lalu hasilnya ditampilkan di main thread.
 * Pemanggil memasang kunci ke tampilannya dan hanya memasang hasil kalau kuncinya masih sama, supaya baris
 * yang sudah didaur ulang tidak menerima gambar yang salah.
 */
object IkonCache {
    private val simpan = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(kunci: String, nilai: Bitmap): Int = nilai.byteCount
    }
    private val pekerja = Executors.newFixedThreadPool(3)
    private val utama = Handler(Looper.getMainLooper())

    fun ambil(kunci: String, muat: () -> Bitmap?, pasang: (Bitmap) -> Unit) {
        val ada = simpan.get(kunci)
        if (ada != null) {
            pasang(ada)
            return
        }
        pekerja.execute {
            val hasil = try {
                muat()
            } catch (e: Throwable) {
                null
            }
            if (hasil == null) return@execute
            simpan.put(kunci, hasil)
            utama.post { pasang(hasil) }
        }
    }
}

fun bitmapDariDrawable(d: Drawable, ukuran: Int): Bitmap {
    val bmp = Bitmap.createBitmap(ukuran, ukuran, Bitmap.Config.ARGB_8888)
    d.setBounds(0, 0, ukuran, ukuran)
    d.draw(Canvas(bmp))
    return bmp
}

/** Gambar dari berkas, diperkecil saat dibaca supaya hemat memori. */
fun bitmapGambar(path: String, ukuran: Int): Bitmap? {
    val ukur = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, ukur)
    if (ukur.outWidth <= 0 || ukur.outHeight <= 0) return null
    var skala = 1
    while (ukur.outWidth / (skala * 2) >= ukuran && ukur.outHeight / (skala * 2) >= ukuran) skala *= 2
    return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = skala })
}

/** Gambar pertama dari video. */
fun bitmapVideo(path: String, ukuran: Int): Bitmap? {
    val pengambil = MediaMetadataRetriever()
    return try {
        pengambil.setDataSource(path)
        val frame = pengambil.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
        val s = ukuran.toFloat() / maxOf(frame.width, frame.height).coerceAtLeast(1)
        Bitmap.createScaledBitmap(
            frame,
            maxOf(1, (frame.width * s).toInt()),
            maxOf(1, (frame.height * s).toInt()),
            true,
        )
    } catch (e: Exception) {
        null
    } finally {
        pengambil.release()
    }
}

/** Ikon aplikasi dari berkas APK yang belum terpasang. */
fun bitmapApk(pm: PackageManager, path: String, ukuran: Int): Bitmap? {
    val info = pm.getPackageArchiveInfo(path, 0)?.applicationInfo ?: return null
    info.sourceDir = path
    info.publicSourceDir = path
    return bitmapDariDrawable(info.loadIcon(pm), ukuran)
}

/** Baris daftar aplikasi: ikon, nama, dan kotak centang. Bisa dicentang oleh ListView seperti CheckedTextView. */
class BarisCentang(ctx: Context) : LinearLayout(ctx), Checkable {
    val ikon = ImageView(ctx)
    val nama = TextView(ctx)
    private val kotak = CheckBox(ctx)

    init {
        val d = ctx.resources.displayMetrics.density
        fun px(n: Int) = (n * d).toInt()
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(12), px(8), px(12), px(8))
        kotak.isClickable = false
        kotak.isFocusable = false
        addView(kotak)
        ikon.scaleType = ImageView.ScaleType.FIT_CENTER
        addView(ikon, LinearLayout.LayoutParams(px(40), px(40)).apply { marginStart = px(8) })
        nama.textSize = 15f
        nama.setTextColor(ctx.cTeks) // ikut tema: terang di mode gelap, gelap di mode terang
        nama.maxLines = 1
        nama.ellipsize = TextUtils.TruncateAt.END
        addView(nama, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(12) })
    }

    override fun setChecked(centang: Boolean) {
        kotak.isChecked = centang
    }

    override fun isChecked(): Boolean = kotak.isChecked

    override fun toggle() {
        kotak.toggle()
    }
}
