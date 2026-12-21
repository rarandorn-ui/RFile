package com.bosmuda.backupapk

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Penampil bawaan: gambar (zoom dan geser), video, musik, teks, dan PDF. Berkas sejenis di folder yang sama
 * bisa dilanjutkan (geser untuk gambar, daftar di bawah pemutar untuk video dan musik).
 */
class PenampilActivity : DasarActivity() {

    companion object {
        const val EXTRA_DAFTAR = "daftar"
        const val EXTRA_POSISI = "posisi"
        private const val BATAS_TEKS = 1024 * 1024
    }

    private val utama = Handler(Looper.getMainLooper())
    private val pekerja = Executors.newSingleThreadExecutor()
    private val pekerjaPdf = Executors.newSingleThreadExecutor()

    private var daftar: List<File> = emptyList()
    private var posisi = 0
    private var versi = 0
    private var layarPenuh = false

    private lateinit var kepala: KepalaLayar
    private lateinit var isi: FrameLayout

    // Gambar
    private var zoomGambar: ZoomGambar? = null

    // Pemutar
    private class Kontrol(
        val main: () -> Boolean,
        val mulai: () -> Unit,
        val jeda: () -> Unit,
        val cari: (Int) -> Unit,
        val posisi: () -> Int,
        val durasi: () -> Int,
        val kecepatan: (Float) -> Unit,
    )

    private var kontrol: Kontrol? = null
    private var video: VideoView? = null
    private var audio: MediaPlayer? = null
    private var mpVideo: MediaPlayer? = null
    private var menyeret = false
    private var idxKecepatan = 0
    private val kecepatan = floatArrayOf(1f, 1.5f, 2f, 0.5f)
    private var seek: SeekBar? = null
    private var waktuKiri: TextView? = null
    private var waktuKanan: TextView? = null
    private var ikonMain: ImageView? = null
    private var kolomDaftar: ListView? = null
    private var blokBawah: View? = null

    // Teks
    private var teksView: TextView? = null
    private var ukuranHuruf = 13f

    // PDF
    private var pdf: PdfRenderer? = null
    private var pdfFd: ParcelFileDescriptor? = null
    private val cachePdf = object : LruCache<Int, Bitmap>(5) {}
    private val rasioPdf = HashMap<Int, Float>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        daftar = intent.getStringArrayListExtra(EXTRA_DAFTAR).orEmpty().map { File(it) }.filter { it.isFile }
        posisi = intent.getIntExtra(EXTRA_POSISI, 0).coerceIn(0, max(0, daftar.size - 1))
        if (daftar.isEmpty()) {
            Ui.toast(this, "Berkasnya tidak ditemukan")
            finish()
            return
        }
        val akar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        kepala = KepalaLayar(this) { finish() }
        kepala.aksi(Ui.tombolIkon(this, Ik.more, cTeks) { menuLain() })
        akar.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        isi = FrameLayout(this)
        akar.addView(isi, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))
        pasangTampilan(akar)
        tampil(posisi)
    }

    override fun onStop() {
        super.onStop()
        // Pemutar berhenti saat RFile ditinggal; tidak ada pemutaran di latar belakang
        kontrol?.let { k -> if (k.main()) k.jeda() }
    }

    override fun onDestroy() {
        super.onDestroy()
        utama.removeCallbacksAndMessages(null)
        lepas()
        pekerja.shutdownNow()
        pekerjaPdf.shutdown()
        pekerjaPdf.execute { tutupPdf() }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val k = kontrol
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (zoomGambar != null) { pindah(-1); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (zoomGambar != null) { pindah(1); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_SPACE ->
                if (k != null) { balikMain(); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT -> { pindah(1); return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { pindah(-1); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun hidup(): Boolean = !isFinishing && !isDestroyed

    private fun pindah(delta: Int) {
        val n = posisi + delta
        if (n in daftar.indices) tampil(n)
    }

    private fun lepas() {
        utama.removeCallbacks(ketuk)
        kontrol = null
        try {
            video?.stopPlayback()
        } catch (e: Exception) {
            // Sudah berhenti
        }
        video = null
        mpVideo = null
        try {
            audio?.release()
        } catch (e: Exception) {
            // Sudah dilepas
        }
        audio = null
        zoomGambar = null
        teksView = null
        seek = null
        kolomDaftar = null
        blokBawah = null
    }

    private fun tampil(i: Int) {
        versi++
        lepas()
        if (layarPenuh) setLayarPenuh(false)
        posisi = i
        val f = daftar[i]
        kepala.judul.text = f.name
        kepala.sub.text = formatUkuran(f.length()) + if (daftar.size > 1) "  •  ${i + 1} dari ${daftar.size}" else ""
        isi.removeAllViews()
        when (PembukaBerkas.jenisTampil(f.name)) {
            0 -> tampilGambar(f)
            1 -> tampilPemutar(f, true)
            2 -> tampilPemutar(f, false)
            4 -> tampilPdf(f)
            else -> tampilTeks(f)
        }
    }

    private fun pesanGagal(judul: String, pesan: String, f: File) {
        isi.removeAllViews()
        val k = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32), 0, dp(32), 0)
        }
        k.addView(Ui.ikon(this, Ik.alert, 36, cEmas))
        k.addView(Ui.teks(this, judul, 17f, cTeks, tebal = true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(14) })
        k.addView(
            Ui.teks(this, pesan, 13f, cTeks2).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.15f) },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(8) },
        )
        k.addView(
            Ui.tombol(this, "Buka dengan aplikasi lain", GayaTombol.UTAMA) { PembukaBerkas.bukaLuar(this, f) },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(20) },
        )
        isi.addView(k, FrameLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS, Gravity.CENTER))
    }

    // =====================================================================================
    // Gambar
    // =====================================================================================

    private fun tampilGambar(f: File) {
        val z = ZoomGambar(this)
        zoomGambar = z
        z.geser = { arah -> pindah(arah) }
        z.ketukSekali = { setLayarPenuh(!layarPenuh) }
        isi.addView(z, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))
        val teksMuat = Ui.teks(this, "Membuka gambar…", 13f, cTeks2).apply { gravity = Gravity.CENTER }
        isi.addView(teksMuat, FrameLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS, Gravity.CENTER))
        val saya = versi
        val dm = resources.displayMetrics
        val sisiMaks = min(4096, max(dm.widthPixels, dm.heightPixels) * 2)
        pekerja.execute {
            val bmp = try {
                muatBitmap(f, sisiMaks)
            } catch (e: OutOfMemoryError) {
                null
            } catch (e: Exception) {
                null
            }
            utama.post {
                if (!hidup() || saya != versi) {
                    return@post
                }
                isi.removeView(teksMuat)
                if (bmp == null) {
                    pesanGagal("Gambar tidak bisa dibuka", "Formatnya mungkin tidak didukung, atau berkasnya rusak.", f)
                } else {
                    z.pasang(bmp)
                }
            }
        }
    }

    private fun muatBitmap(f: File, sisiMaks: Int): Bitmap? {
        val batas = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, batas)
        if (batas.outWidth <= 0 || batas.outHeight <= 0) return null
        var sample = 1
        while (max(batas.outWidth, batas.outHeight) / sample > sisiMaks) sample *= 2
        val opsi = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeFile(f.path, opsi) ?: return null
        val derajat = try {
            when (android.media.ExifInterface(f.path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (e: Exception) {
            0f
        }
        if (derajat == 0f) return bmp
        val m = Matrix().apply { postRotate(derajat) }
        val putar = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (putar !== bmp) bmp.recycle()
        return putar
    }

    // =====================================================================================
    // Video dan musik
    // =====================================================================================

    private fun fmtWaktu(ms: Int): String {
        val s = max(0, ms) / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val d = s % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, d) else String.format("%d:%02d", m, d)
    }

    private val ketuk = object : Runnable {
        override fun run() {
            val k = kontrol ?: return
            val sk = seek ?: return
            if (!menyeret) {
                val p = k.posisi()
                sk.progress = p
                waktuKiri?.text = fmtWaktu(p)
            }
            ikonMain?.setImageResource(if (k.main()) Ik.pause else Ik.play)
            utama.postDelayed(this, 400)
        }
    }

    private fun balikMain() {
        val k = kontrol ?: return
        if (k.main()) k.jeda() else k.mulai()
        ikonMain?.setImageResource(if (k.main()) Ik.pause else Ik.play)
    }

    private fun tampilPemutar(f: File, adaVideo: Boolean) {
        val kolom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val media = FrameLayout(this)
        if (adaVideo) media.setBackgroundColor(Color.BLACK)
        kolom.addView(media, LinearLayout.LayoutParams(Ui.ISI, dp(if (adaVideo) 230 else 260)))

        // Bilah geser dan waktu
        val bilahSeek = SeekBar(this).apply {
            progressTintList = ColorStateList.valueOf(cAksen)
            progressBackgroundTintList = ColorStateList.valueOf(cJalur)
            thumbTintList = ColorStateList.valueOf(cAksen)
            max = 1
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) waktuKiri?.text = fmtWaktu(progress)
                }

                override fun onStartTrackingTouch(sb: SeekBar) {
                    menyeret = true
                }

                override fun onStopTrackingTouch(sb: SeekBar) {
                    kontrol?.cari?.invoke(sb.progress)
                    menyeret = false
                }
            })
        }
        seek = bilahSeek
        val kiri = Ui.teks(this, "0:00", 11.5f, cTeks2)
        val kanan = Ui.teks(this, "0:00", 11.5f, cTeks2)
        waktuKiri = kiri
        waktuKanan = kanan
        val wadahSeek = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), 0)
        }
        wadahSeek.addView(bilahSeek, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        val waktu = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        waktu.addView(kiri, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
        waktu.addView(kanan, LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS))
        wadahSeek.addView(waktu, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(2) })

        // Tombol kendali
        val chipKec = Ui.chip(this, "1x", true) {}
        chipKec.setOnClickListener {
            idxKecepatan = (idxKecepatan + 1) % kecepatan.size
            val v = kecepatan[idxKecepatan]
            chipKec.text = (if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString()) + "x"
            kontrol?.kecepatan?.invoke(v)
        }
        idxKecepatan = 0
        val bulatMain = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(cAksen) }
            isClickable = true
            isFocusable = true
            setOnClickListener { balikMain() }
        }
        val im = Ui.ikon(this, Ik.play, 24, cDiAksen)
        ikonMain = im
        bulatMain.addView(im, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        val ikonMundur = Ui.ikon(this, Ik.skb, 26, cTeks).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { kontrol?.let { k -> k.cari(max(0, k.posisi() - 10_000)) } }
        }
        val ikonMaju = Ui.ikon(this, Ik.skf, 26, cTeks).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { kontrol?.let { k -> k.cari(min(k.durasi(), k.posisi() + 10_000)) } }
        }
        val barisKendali = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        barisKendali.addView(chipKec, LinearLayout.LayoutParams(Ui.BUNGKUS, dp(30)))
        barisKendali.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        barisKendali.addView(ikonMundur, LinearLayout.LayoutParams(dp(30), dp(30)))
        barisKendali.addView(bulatMain, LinearLayout.LayoutParams(dp(54), dp(54)).apply { marginStart = dp(26); marginEnd = dp(26) })
        barisKendali.addView(ikonMaju, LinearLayout.LayoutParams(dp(30), dp(30)))
        barisKendali.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        if (adaVideo) {
            barisKendali.addView(
                Ui.ikon(this, Ik.full, 22, cTeks2).apply {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { setLayarPenuh(!layarPenuh) }
                },
                LinearLayout.LayoutParams(dp(28), dp(28)),
            )
        } else {
            barisKendali.addView(View(this), LinearLayout.LayoutParams(dp(28), dp(28)))
        }

        val bawah = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bawah.addView(wadahSeek, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        bawah.addView(barisKendali, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        blokBawah = bawah
        kolom.addView(bawah, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        // Daftar berkas berikutnya
        if (daftar.size > 1) {
            kolom.addView(
                Ui.teks(this, "Berikutnya di folder ini", 13f, cTeks2).apply { setPadding(dp(16), dp(14), dp(16), dp(6)) },
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS),
            )
            val lv = ListView(this).apply {
                divider = null
                dividerHeight = 0
                selector = android.graphics.drawable.ColorDrawable(0)
                adapter = object : BaseAdapter() {
                    override fun getCount(): Int = daftar.size
                    override fun getItem(position: Int): Any = daftar[position]
                    override fun getItemId(position: Int): Long = position.toLong()
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                        val baris = (convertView as? BarisBerkas) ?: BarisBerkas(this@PenampilActivity)
                        val b = daftar[position]
                        val item = ItemBerkas(b, false, b.length(), b.lastModified(), Kategori.dari(b.name))
                        baris.atur(item, false, position == posisi, if (position == posisi) "Sedang diputar" else Kategori.dari(b.name).label, formatUkuran(b.length()))
                        return baris
                    }
                }
                setOnItemClickListener { _, _, pos, _ -> if (pos != posisi) tampil(pos) }
                setSelection(max(0, posisi - 1))
            }
            kolomDaftar = lv
            kolom.addView(lv, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))
        }
        isi.addView(kolom, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))

        val saya = versi
        if (adaVideo) siapkanVideo(f, media, bilahSeek, kanan, saya) else siapkanAudio(f, media, bilahSeek, kanan, saya)
    }

    private fun siapkanVideo(f: File, media: FrameLayout, bilahSeek: SeekBar, kanan: TextView, saya: Int) {
        val vv = VideoView(this)
        video = vv
        media.addView(vv, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI, Gravity.CENTER))
        vv.setOnClickListener { if (layarPenuh) setLayarPenuh(false) }
        vv.setOnPreparedListener { mp ->
            if (saya != versi) return@setOnPreparedListener
            mpVideo = mp
            bilahSeek.max = max(1, vv.duration)
            kanan.text = fmtWaktu(vv.duration)
            kontrol = Kontrol(
                main = { vv.isPlaying },
                mulai = { vv.start() },
                jeda = { vv.pause() },
                cari = { vv.seekTo(it) },
                posisi = { vv.currentPosition },
                durasi = { vv.duration },
                kecepatan = { v -> aturKecepatan(mp, v, vv.isPlaying) },
            )
            vv.start()
            utama.removeCallbacks(ketuk)
            utama.post(ketuk)
        }
        vv.setOnCompletionListener {
            ikonMain?.setImageResource(Ik.play)
            bilahSeek.progress = bilahSeek.max
        }
        vv.setOnErrorListener { _, _, _ ->
            if (saya == versi) pesanGagal("Video tidak bisa diputar", "Format atau codec video ini tidak didukung pemutar bawaan HP.", f)
            true
        }
        vv.setVideoPath(f.path)
    }

    private fun aturKecepatan(mp: MediaPlayer, v: Float, sedangMain: Boolean) {
        try {
            mp.playbackParams = mp.playbackParams.setSpeed(v)
            // Sebagian HP ikut memulai pemutaran saat kecepatan diubah
            if (!sedangMain && mp.isPlaying) mp.pause()
        } catch (e: Exception) {
            Ui.toast(this, "HP ini tidak mendukung ubah kecepatan")
        }
    }

    private fun siapkanAudio(f: File, media: FrameLayout, bilahSeek: SeekBar, kanan: TextView, saya: Int) {
        val kotakArt = KotakPotong(this, dpf(14f)).apply {
            setBackgroundColor(redupkan(Kategori.MUSIK.warna(this@PenampilActivity)))
        }
        val gambar = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val simbol = Ui.ikon(this, Ik.music, 56, Kategori.MUSIK.warna(this))
        kotakArt.addView(gambar, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))
        kotakArt.addView(simbol, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
        val judul = Ui.teks(this, f.nameWithoutExtension, 17f, cTeks, tebal = true, satuBaris = true).apply { gravity = Gravity.CENTER }
        val artis = Ui.teks(this, "", 13f, cTeks2, satuBaris = true).apply { gravity = Gravity.CENTER }
        val kolom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(10), dp(24), dp(4))
        }
        kolom.addView(kotakArt, LinearLayout.LayoutParams(dp(150), dp(150)))
        kolom.addView(judul, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(14) })
        kolom.addView(artis, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(3) })
        media.addView(kolom, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI, Gravity.CENTER))

        // Sampul dan keterangan dibaca di thread lain
        pekerja.execute {
            val r = MediaMetadataRetriever()
            var art: Bitmap? = null
            var tJudul: String? = null
            var tArtis: String? = null
            try {
                r.setDataSource(f.path)
                tJudul = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                tArtis = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                r.embeddedPicture?.let { art = BitmapFactory.decodeByteArray(it, 0, it.size) }
            } catch (e: Exception) {
                // Tanpa keterangan: tampilan tetap jalan
            } finally {
                try {
                    r.release()
                } catch (e: Exception) {
                    // Sudah dilepas
                }
            }
            utama.post {
                if (!hidup() || saya != versi) return@post
                if (!tJudul.isNullOrBlank()) judul.text = tJudul
                artis.text = tArtis.orEmpty()
                art?.let {
                    gambar.setImageBitmap(it)
                    simbol.visibility = View.GONE
                }
            }
        }

        val mp = MediaPlayer()
        audio = mp
        try {
            mp.setDataSource(f.path)
            mp.setOnPreparedListener { p ->
                if (saya != versi) return@setOnPreparedListener
                bilahSeek.max = max(1, p.duration)
                kanan.text = fmtWaktu(p.duration)
                kontrol = Kontrol(
                    main = { try { p.isPlaying } catch (e: Exception) { false } },
                    mulai = { p.start() },
                    jeda = { p.pause() },
                    cari = { p.seekTo(it) },
                    posisi = { try { p.currentPosition } catch (e: Exception) { 0 } },
                    durasi = { p.duration },
                    kecepatan = { v -> aturKecepatan(p, v, p.isPlaying) },
                )
                p.start()
                utama.removeCallbacks(ketuk)
                utama.post(ketuk)
            }
            mp.setOnCompletionListener {
                if (saya != versi) return@setOnCompletionListener
                // Putar otomatis ke lagu berikutnya di folder yang sama
                if (posisi + 1 < daftar.size) pindah(1) else ikonMain?.setImageResource(Ik.play)
            }
            mp.setOnErrorListener { _, _, _ ->
                if (saya == versi) pesanGagal("Musik tidak bisa diputar", "Format audio ini tidak didukung pemutar bawaan HP.", f)
                true
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            pesanGagal("Musik tidak bisa diputar", e.message ?: "Berkasnya tidak bisa dibuka.", f)
        }
    }

    @Suppress("DEPRECATION")
    private fun setLayarPenuh(nyala: Boolean) {
        if (zoomGambar == null && video == null) return
        layarPenuh = nyala
        kepala.visibility = if (nyala) View.GONE else View.VISIBLE
        kolomDaftar?.visibility = if (nyala) View.GONE else View.VISIBLE
        window.decorView.systemUiVisibility = if (nyala) {
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        } else {
            View.SYSTEM_UI_FLAG_VISIBLE
        }
        if (video != null) {
            requestedOrientation = if (nyala) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            // Video mengisi sisa layar saat penuh; di mode biasa tingginya tetap
            val media = (video?.parent as? View)
            media?.layoutParams = (media?.layoutParams as? LinearLayout.LayoutParams)?.apply {
                if (nyala) {
                    height = 0
                    weight = 1f
                } else {
                    height = dp(230)
                    weight = 0f
                }
            }
        }
    }

    // =====================================================================================
    // Teks
    // =====================================================================================

    private fun tampilTeks(f: File) {
        val tv = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = ukuranHuruf
            setTextColor(cTeks)
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.15f)
            setPadding(dp(16), dp(8), dp(16), dp(32))
            text = "Membuka…"
        }
        teksView = tv
        val gulung = ScrollView(this).apply { addView(tv) }
        isi.addView(gulung, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))
        val saya = versi
        pekerja.execute {
            var hasil: String? = null
            var terpotong = false
            try {
                FileInputStream(f).use { masuk ->
                    val buf = ByteArray(BATAS_TEKS + 1)
                    var n = 0
                    while (n < buf.size) {
                        val r = masuk.read(buf, n, buf.size - n)
                        if (r < 0) break
                        n += r
                    }
                    terpotong = n > BATAS_TEKS
                    val panjang = min(n, BATAS_TEKS)
                    hasil = dekode(buf, panjang, terpotong)
                }
            } catch (e: Exception) {
                hasil = null
            }
            utama.post {
                if (!hidup() || saya != versi) return@post
                val t = hasil
                if (t == null) {
                    pesanGagal("Teks tidak bisa dibuka", "Berkasnya tidak bisa dibaca.", f)
                } else {
                    tv.text = if (terpotong) "$t\n\n— Hanya 1 MB pertama yang ditampilkan. Buka dengan aplikasi lain untuk membaca seluruhnya. —" else t
                }
            }
        }
    }

    /** UTF-8 kalau sah, kalau tidak dianggap ISO-8859-1. Potongan multibyte di ujung batas dibuang. */
    private fun dekode(buf: ByteArray, panjang: Int, terpotong: Boolean): String {
        var awal = 0
        if (panjang >= 3 && buf[0] == 0xEF.toByte() && buf[1] == 0xBB.toByte() && buf[2] == 0xBF.toByte()) awal = 3
        val kurang = if (terpotong) 3 else 0
        for (k in 0..kurang) {
            val akhir = panjang - k
            if (akhir < awal) break
            try {
                val dec = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                return dec.decode(ByteBuffer.wrap(buf, awal, akhir - awal)).toString()
            } catch (e: Exception) {
                // Coba lagi dengan satu byte lebih sedikit
            }
        }
        return String(buf, awal, panjang - awal, Charsets.ISO_8859_1)
    }

    private fun ubahHuruf(delta: Float) {
        ukuranHuruf = (ukuranHuruf + delta).coerceIn(9f, 30f)
        teksView?.textSize = ukuranHuruf
    }

    // =====================================================================================
    // PDF
    // =====================================================================================

    private fun tutupPdf() {
        synchronized(this) {
            try {
                pdf?.close()
            } catch (e: Exception) {
                // Sudah ditutup
            }
            try {
                pdfFd?.close()
            } catch (e: Exception) {
                // Sudah ditutup
            }
            pdf = null
            pdfFd = null
        }
    }

    private fun tampilPdf(f: File) {
        val teksMuat = Ui.teks(this, "Membuka PDF…", 13f, cTeks2).apply { gravity = Gravity.CENTER }
        isi.addView(teksMuat, FrameLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS, Gravity.CENTER))
        val saya = versi
        pekerjaPdf.execute {
            tutupPdf()
            cachePdf.evictAll()
            rasioPdf.clear()
            var jumlah = 0
            var galat: String? = null
            try {
                val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                val r = PdfRenderer(fd)
                synchronized(this) {
                    pdfFd = fd
                    pdf = r
                }
                jumlah = r.pageCount
            } catch (e: SecurityException) {
                galat = "PDF ini dikunci dengan kata sandi."
            } catch (e: Exception) {
                galat = "PDF ini tidak bisa dibuka. Berkasnya mungkin rusak."
            }
            utama.post {
                if (!hidup() || saya != versi) return@post
                isi.removeView(teksMuat)
                if (galat != null || jumlah == 0) {
                    pesanGagal("PDF tidak bisa dibuka", galat ?: "PDF ini tidak punya halaman.", f)
                } else {
                    kepala.sub.text = formatUkuran(f.length()) + "  •  $jumlah halaman"
                    pasangDaftarPdf(jumlah, saya)
                }
            }
        }
    }

    private fun pasangDaftarPdf(jumlah: Int, saya: Int) {
        val lebar = min(resources.displayMetrics.widthPixels, 1400)
        val lv = ListView(this).apply {
            divider = null
            dividerHeight = dp(8)
            selector = android.graphics.drawable.ColorDrawable(0)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            clipToPadding = false
        }
        lv.adapter = object : BaseAdapter() {
            override fun getCount(): Int = jumlah
            override fun getItem(position: Int): Any = position
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val iv = (convertView as? ImageView) ?: ImageView(this@PenampilActivity).apply {
                    scaleType = ImageView.ScaleType.FIT_XY
                    setBackgroundColor(Color.WHITE)
                }
                iv.tag = position
                val rasio = rasioPdf[position] ?: 1.414f
                val lebarKolom = resources.displayMetrics.widthPixels - dp(16)
                iv.layoutParams = AbsListViewParams(lebarKolom, (lebarKolom * rasio).toInt())
                val cache = cachePdf.get(position)
                if (cache != null) {
                    iv.setImageBitmap(cache)
                } else {
                    iv.setImageDrawable(null)
                    pekerjaPdf.execute {
                        if (saya != versi) return@execute
                        val bmp = renderHalaman(position, lebar) ?: return@execute
                        utama.post {
                            if (saya == versi && iv.tag == position) {
                                val r = rasioPdf[position] ?: 1.414f
                                iv.layoutParams = AbsListViewParams(lebarKolom, (lebarKolom * r).toInt())
                                iv.setImageBitmap(bmp)
                            }
                        }
                    }
                }
                return iv
            }
        }
        isi.addView(lv, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))
    }

    @Suppress("FunctionName")
    private fun AbsListViewParams(w: Int, h: Int): android.widget.AbsListView.LayoutParams = android.widget.AbsListView.LayoutParams(w, h)

    private fun renderHalaman(i: Int, lebar: Int): Bitmap? {
        cachePdf.get(i)?.let { return it }
        synchronized(this) {
            val r = pdf ?: return null
            return try {
                val h = r.openPage(i)
                try {
                    val rasio = h.height.toFloat() / h.width.toFloat()
                    rasioPdf[i] = rasio
                    val bmp = Bitmap.createBitmap(lebar, max(1, (lebar * rasio).toInt()), Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    h.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    cachePdf.put(i, bmp)
                    bmp
                } finally {
                    h.close()
                }
            } catch (e: Exception) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
        }
    }

    // =====================================================================================
    // Menu
    // =====================================================================================

    private fun menuLain() {
        val f = daftar[posisi]
        val p = ArrayList<Lembar.Pilihan>()
        p.add(Lembar.Pilihan(Ik.share, "Bagikan") { PembukaBerkas.bagikan(this, listOf(f)) })
        p.add(Lembar.Pilihan(Ik.eye, "Buka dengan aplikasi lain") { PembukaBerkas.bukaLuar(this, f) })
        if (teksView != null) {
            p.add(Lembar.Pilihan(Ik.spark, "Perbesar huruf") { ubahHuruf(2f) })
            p.add(Lembar.Pilihan(Ik.spark, "Perkecil huruf") { ubahHuruf(-2f) })
        }
        p.add(Lembar.Pilihan(Ik.info, "Info berkas") { infoBerkas(f) })
        Lembar.menu(this, f.name, p)
    }

    private fun infoBerkas(f: File) {
        AlertDialog.Builder(this)
            .setTitle("Info berkas")
            .setMessage(
                "Nama: ${f.name}\nUkuran: ${formatUkuran(f.length())}\nDiubah: ${formatTanggalJam(f.lastModified())}\n" +
                    "Jenis: ${PembukaBerkas.mime(f)}\nLokasi: ${f.parent}",
            )
            .setPositiveButton("Tutup", null)
            .show()
    }
}

/** Gambar yang bisa dicubit untuk zoom, digeser, dan diketuk dua kali. Geser cepat ke samping saat tidak di-zoom pindah gambar. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class ZoomGambar(ctx: Context) : ImageView(ctx) {
    private val m = Matrix()
    private val kotak = RectF()
    private var skala = 1f
    private var bmpLebar = 0
    private var bmpTinggi = 0

    /** Dipanggil dengan +1 (berikutnya) atau -1 (sebelumnya). */
    var geser: ((Int) -> Unit)? = null
    var ketukSekali: (() -> Unit)? = null

    init {
        scaleType = ScaleType.MATRIX
        setBackgroundColor(Color.BLACK)
    }

    private val detektorSkala = ScaleGestureDetector(
        ctx,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomOleh(detector.scaleFactor, detector.focusX, detector.focusY)
                return true
            }
        },
    )

    private val detektorGestur = GestureDetector(
        ctx,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (skala > 1.05f) zoomOleh(1f / skala, e.x, e.y) else zoomOleh(2.5f, e.x, e.y)
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                ketukSekali?.invoke()
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (skala > 1.02f) {
                    m.postTranslate(-distanceX, -distanceY)
                    batasi()
                    imageMatrix = m
                }
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (skala <= 1.02f && abs(velocityX) > 900f && abs(velocityX) > abs(velocityY) * 1.5f) {
                    geser?.invoke(if (velocityX < 0) 1 else -1)
                    return true
                }
                return false
            }
        },
    )

    fun pasang(bmp: Bitmap) {
        bmpLebar = bmp.width
        bmpTinggi = bmp.height
        setImageBitmap(bmp)
        aturAwal()
    }

    private fun aturAwal() {
        if (bmpLebar == 0 || width == 0) return
        val s = min(width.toFloat() / bmpLebar, height.toFloat() / bmpTinggi)
        m.reset()
        m.postScale(s, s)
        m.postTranslate((width - bmpLebar * s) / 2f, (height - bmpTinggi * s) / 2f)
        skala = 1f
        imageMatrix = m
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        aturAwal()
    }

    private fun zoomOleh(faktor: Float, fx: Float, fy: Float) {
        val baru = (skala * faktor).coerceIn(1f, 6f)
        val f = baru / skala
        m.postScale(f, f, fx, fy)
        skala = baru
        batasi()
        imageMatrix = m
    }

    /** Menjaga gambar tetap di dalam layar: dipusatkan kalau lebih kecil, tidak meninggalkan tepi kalau lebih besar. */
    private fun batasi() {
        kotak.set(0f, 0f, bmpLebar.toFloat(), bmpTinggi.toFloat())
        m.mapRect(kotak)
        var dx = 0f
        var dy = 0f
        if (kotak.width() <= width) dx = (width - kotak.width()) / 2f - kotak.left
        else if (kotak.left > 0f) dx = -kotak.left
        else if (kotak.right < width) dx = width - kotak.right
        if (kotak.height() <= height) dy = (height - kotak.height()) / 2f - kotak.top
        else if (kotak.top > 0f) dy = -kotak.top
        else if (kotak.bottom < height) dy = height - kotak.bottom
        m.postTranslate(dx, dy)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        detektorSkala.onTouchEvent(event)
        if (!detektorSkala.isInProgress) detektorGestur.onTouchEvent(event)
        return true
    }
}
