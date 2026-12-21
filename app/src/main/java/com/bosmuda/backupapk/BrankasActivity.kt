package com.bosmuda.backupapk

import android.animation.ObjectAnimator
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Layar Brankas: PIN 6 angka (dan sidik jari kalau HP mendukung), daftar berkas terenkripsi, memasukkan,
 * membuka, mengeluarkan, dan menghapus berkas. Semua kriptografi ada di [BrankasEngine].
 *
 * - Layar ini tidak bisa di-screenshot (FLAG_SECURE).
 * - Brankas terkunci lagi kalau RFile ditinggal lebih dari 60 detik, atau kalau layar ditutup.
 * - Salinan sementara berkas yang dibuka disimpan di cache dan dihapus saat brankas dikunci.
 */
class BrankasActivity : DasarActivity() {

    companion object {
        /** Daftar jalur berkas yang mau dimasukkan ke brankas (ArrayList<String>). */
        const val EXTRA_MASUKKAN = "masukkan"
        private const val PREF = "brankas"
        private const val K_IV = "sidik_iv"
        private const val K_DATA = "sidik_data"
        private const val ALIAS = "rfile_brankas_sidik"
        private const val TENGGANG_MS = 60_000L
        private const val PANJANG_PIN = 6

        // Sesi dipegang di luar activity supaya tidak terkunci hanya karena layar diputar
        @Volatile private var sesiAktif: SesiBrankas? = null
        @Volatile private var terakhirTampak = 0L
        private val pekerjaanJalan = java.util.concurrent.atomic.AtomicInteger(0)

        private const val STATUS_TIDAK_ADA = 0
        private const val STATUS_BELUM_DAFTAR = 1
        private const val STATUS_SIAP = 2
    }

    private enum class Tahap { BUAT1, BUAT2, MASUK, UBAH1, UBAH2 }

    private val utama = Handler(Looper.getMainLooper())
    private val pekerja = Executors.newSingleThreadExecutor()
    private lateinit var mesin: BrankasEngine
    private lateinit var tempFolder: File

    private lateinit var kepala: KepalaLayar
    private lateinit var area: FrameLayout

    // Layar PIN
    private var tahap = Tahap.MASUK
    private val pin = CharArray(PANJANG_PIN)
    private var pinPanjang = 0
    private var pinPertama: CharArray? = null
    private var sibukPin = false
    private var terkunciSementara = false
    private var sudahCobaSidik = false
    private var layarPin = false
    private lateinit var lingkar: LingkarKunci
    private lateinit var judulPin: TextView
    private lateinit var subPin: TextView
    private lateinit var titik: TitikPin

    // Layar isi
    private var isi: List<ItemBrankas> = emptyList()
    private var memuat = false
    private var teksRusak: TextView? = null
    private var adapter: DaftarBrankas? = null
    private var masukkanTertunda: List<File> = emptyList()

    // Mengeluarkan berkas
    private var rencanaKeluar: List<ItemBrankas> = emptyList()
    private var keluarHapus = false
    private val pilihTujuan = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val jalur = r.data?.getStringExtra(JelajahActivity.EXTRA_JALUR)
        if (r.resultCode == RESULT_OK && jalur != null) jalankanKeluar(File(jalur))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        mesin = BrankasEngine(File(filesDir, "brankas"))
        tempFolder = File(cacheDir, "brankas_tmp")
        if (sesiAktif == null) bersihkanSementara()
        masukkanTertunda = intent.getStringArrayListExtra(EXTRA_MASUKKAN).orEmpty().map { File(it) }

        val akar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        kepala = KepalaLayar(this) { kembali() }
        kepala.judul.text = "Brankas"
        akar.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        area = FrameLayout(this)
        akar.addView(area, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))
        pasangTampilan(akar)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    kembali()
                }
            },
        )

        periksaKunciOtomatis()
        tampilkan()
    }

    override fun onStart() {
        super.onStart()
        if (periksaKunciOtomatis() || (!layarPin && sesiAktif == null)) {
            // Terkunci karena ditinggal lama, atau sesinya sudah ditutup oleh layar Brankas lain
            tampilkan()
        } else if (!layarPin && sesiAktif != null && !memuat) {
            // Isi brankas mungkin berubah selagi layar ini di belakang
            memuatDaftar()
        }
    }

    override fun onStop() {
        super.onStop()
        terakhirTampak = SystemClock.elapsedRealtime()
    }

    override fun onDestroy() {
        super.onDestroy()
        utama.removeCallbacksAndMessages(null)
        wipe(pin)
        pinPertama?.let { wipe(it) }
        if (isFinishing && pekerjaanJalan.get() == 0) kunciSesi()
        pekerja.shutdown()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (layarPin) {
            val angka = when (keyCode) {
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
                in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> keyCode - KeyEvent.KEYCODE_NUMPAD_0
                else -> -1
            }
            if (angka >= 0) {
                ketik('0' + angka)
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_DEL) {
                hapusAngka()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun hidup(): Boolean = !isFinishing && !isDestroyed

    private fun wipe(c: CharArray) {
        c.fill('\u0000')
    }

    private fun kembali() {
        when {
            tahap == Tahap.BUAT2 && layarPin -> {
                pinPertama?.let { wipe(it) }
                pinPertama = null
                tahap = Tahap.BUAT1
                kosongkanPin()
                aturTeksTahap()
            }
            (tahap == Tahap.UBAH1 || tahap == Tahap.UBAH2) && layarPin -> {
                pinPertama?.let { wipe(it) }
                pinPertama = null
                tampilkan()
            }
            else -> finish()
        }
    }

    /** Mengunci kalau RFile sudah ditinggal terlalu lama. Mengembalikan true kalau tadi terkunci. */
    private fun periksaKunciOtomatis(): Boolean {
        if (sesiAktif == null || pekerjaanJalan.get() > 0) return false
        if (SystemClock.elapsedRealtime() - terakhirTampak > TENGGANG_MS) {
            kunciSesi()
            return true
        }
        return false
    }

    private fun kunciSesi() {
        sesiAktif?.tutup()
        sesiAktif = null
        bersihkanSementara()
    }

    private fun bersihkanSementara() {
        try {
            tempFolder.deleteRecursively()
        } catch (e: Exception) {
            // Berkas sementara yang tersisa akan dibersihkan lain kali
        }
    }

    private fun tampilkan() {
        utama.removeCallbacks(detakKunci)
        isi = emptyList()
        when {
            sesiAktif != null -> tampilkanIsi()
            !mesin.sudahDibuat -> {
                tahap = Tahap.BUAT1
                tampilkanPin()
            }
            else -> {
                tahap = Tahap.MASUK
                tampilkanPin()
            }
        }
    }

    // =====================================================================================
    // Layar PIN
    // =====================================================================================

    private fun tampilkanPin() {
        layarPin = true
        sibukPin = false
        terkunciSementara = false
        kosongkanPin()
        kepala.judul.text = "Brankas"
        kepala.sub.text = ""
        kepala.sub.visibility = View.GONE
        kepala.bersihAksi()
        area.removeAllViews()

        val gulung = ScrollView(this).apply { isFillViewport = true }
        val kolom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(10), dp(24), dp(24))
        }
        lingkar = LingkarKunci(this)
        kolom.addView(lingkar, LinearLayout.LayoutParams(dp(104), dp(104)).apply { topMargin = dp(10); bottomMargin = dp(14) })
        judulPin = Ui.teks(this, "", 19f, cTeks, tebal = true).apply { gravity = Gravity.CENTER }
        kolom.addView(judulPin, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        subPin = Ui.teks(this, "", 12.5f, cTeks2).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.1f) }
        kolom.addView(subPin, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(4); bottomMargin = dp(20) })
        titik = TitikPin(this)
        kolom.addView(titik, LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS))
        kolom.addView(buatPapanAngka(), LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { topMargin = dp(22) })

        val catatan = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        catatan.addView(Ui.ikon(this, Ik.alert, 16, cEmas))
        catatan.addView(
            Ui.teks(this, "Kalau PIN lupa atau RFile dihapus, isi brankas tidak bisa dipulihkan.", 13f, cEmas).apply { setLineSpacing(0f, 1.1f) },
            LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginStart = dp(10) },
        )
        kolom.addView(catatan, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(22); marginStart = dp(6); marginEnd = dp(6) })

        if (tahap == Tahap.MASUK) {
            kolom.addView(
                Ui.teks(this, "Lupa PIN? Hapus brankas", 13f, cTeks2).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { tanyaHapusBrankas(lupaPin = true) }
                },
                LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { topMargin = dp(10) },
            )
        }

        gulung.addView(kolom, ViewGroup.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        area.addView(gulung, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))

        aturTeksTahap()
        if (tahap == Tahap.MASUK) {
            detakKunci.run()
            if (!terkunciSementara && !sudahCobaSidik && sidikAktif() && sidikStatus() == STATUS_SIAP) {
                sudahCobaSidik = true
                utama.postDelayed({ if (hidup() && layarPin && tahap == Tahap.MASUK) masukDenganSidik() }, 350)
            }
        }
    }

    private fun aturTeksTahap() {
        lingkar.ikon(Ik.lock)
        lingkar.warnaBusur = cAksen
        judulPin.setTextColor(cTeks)
        subPin.setTextColor(cTeks2)
        when (tahap) {
            Tahap.BUAT1 -> {
                judulPin.text = "Buat PIN brankas"
                subPin.text = "6 angka. Dipakai tiap kali membuka brankas"
            }
            Tahap.BUAT2 -> {
                judulPin.text = "Ulangi PIN"
                subPin.text = "Ketik PIN yang sama sekali lagi"
            }
            Tahap.MASUK -> {
                judulPin.text = "Masukkan PIN"
                subPin.text = if (sidikAktif() && sidikStatus() != STATUS_TIDAK_ADA) "atau sentuh sensor sidik jari" else "6 angka PIN brankas"
            }
            Tahap.UBAH1 -> {
                judulPin.text = "PIN baru"
                subPin.text = "6 angka pengganti PIN yang lama"
            }
            Tahap.UBAH2 -> {
                judulPin.text = "Ulangi PIN baru"
                subPin.text = "Ketik PIN baru yang sama sekali lagi"
            }
        }
    }

    private fun buatPapanAngka(): View {
        val papan = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val u = dp(64)
        fun baris(sel: List<View>) {
            val b = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            for (v in sel) b.addView(v, LinearLayout.LayoutParams(u, u).apply { marginStart = dp(14); marginEnd = dp(14); topMargin = dp(7); bottomMargin = dp(7) })
            papan.addView(b)
        }
        for (r in 0 until 3) {
            baris((1..3).map { c -> tombolAngka((r * 3 + c).toString()) { ketik('0' + (r * 3 + c)) } })
        }
        val sidik: View = if (tahap == Tahap.MASUK && sidikAktif() && sidikStatus() != STATUS_TIDAK_ADA) {
            tombolIkonPapan(Ik.finger, cAksen, 30) { masukDenganSidik() }
        } else {
            View(this)
        }
        baris(listOf(sidik, tombolAngka("0") { ketik('0') }, tombolIkonPapan(Ik.bksp, cTeks2, 24) { hapusAngka() }))
        return papan
    }

    private fun bulat(isi: Int, garis: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(isi)
        setStroke(dp(1), garis)
    }

    private fun tombolAngka(label: String, aksi: () -> Unit): View = TextView(this).apply {
        text = label
        textSize = 24f
        gravity = Gravity.CENTER
        setTextColor(cTeks)
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        includeFontPadding = false
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), bulat(cAksenLembut, cAksen))
            addState(intArrayOf(android.R.attr.state_focused), bulat(cPanel, cAksen))
            addState(intArrayOf(), bulat(cPanel, cGaris))
        }
        isClickable = true
        isFocusable = true
        setOnClickListener { aksi() }
    }

    private fun tombolIkonPapan(res: Int, warna: Int, ukuran: Int, aksi: () -> Unit): View = FrameLayout(this).apply {
        addView(Ui.ikon(this@BrankasActivity, res, ukuran, warna), FrameLayout.LayoutParams(dp(ukuran), dp(ukuran), Gravity.CENTER))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), bulat(0, cAksen))
            addState(intArrayOf(android.R.attr.state_pressed), bulat(cAksenLembut, 0))
        }
        isClickable = true
        isFocusable = true
        setOnClickListener { aksi() }
    }

    private fun kosongkanPin() {
        wipe(pin)
        pinPanjang = 0
        if (layarPin && this::titik.isInitialized) titik.isi = 0
    }

    private fun ketik(d: Char) {
        if (!layarPin || sibukPin || terkunciSementara || pinPanjang >= PANJANG_PIN) return
        pin[pinPanjang++] = d
        titik.isi = pinPanjang
        if (pinPanjang == PANJANG_PIN) {
            sibukPin = true
            utama.postDelayed({ if (hidup()) lanjutPin() }, 140)
        }
    }

    private fun hapusAngka() {
        if (!layarPin || sibukPin || pinPanjang == 0) return
        pin[--pinPanjang] = '\u0000'
        titik.isi = pinPanjang
    }

    private fun salah(pesan: String) {
        titik.galat = true
        lingkar.warnaBusur = cMerah
        subPin.text = pesan
        subPin.setTextColor(cMerah)
        ObjectAnimator.ofFloat(titik, View.TRANSLATION_X, 0f, dpf(14f), -dpf(14f), dpf(9f), -dpf(9f), 0f).setDuration(380).start()
        utama.postDelayed({
            if (hidup() && layarPin) {
                titik.galat = false
                kosongkanPin()
                sibukPin = false
                if (!terkunciSementara) lingkar.warnaBusur = cAksen
            }
        }, 520)
    }

    private fun terlaluMudah(p: CharArray): Boolean {
        val s = String(p)
        return s.all { it == s[0] } || s == "123456" || s == "654321" || s == "012345" || s == "123123"
    }

    private fun lanjutPin() {
        val salinan = pin.copyOf()
        when (tahap) {
            Tahap.BUAT1, Tahap.UBAH1 -> {
                if (terlaluMudah(salinan)) {
                    wipe(salinan)
                    salah("PIN terlalu mudah ditebak. Pilih angka yang lain.")
                    return
                }
                pinPertama = salinan
                kosongkanPin()
                tahap = if (tahap == Tahap.BUAT1) Tahap.BUAT2 else Tahap.UBAH2
                sibukPin = false
                aturTeksTahap()
            }
            Tahap.BUAT2, Tahap.UBAH2 -> {
                val pertama = pinPertama
                if (pertama == null || !pertama.contentEquals(salinan)) {
                    wipe(salinan)
                    pertama?.let { wipe(it) }
                    pinPertama = null
                    tahap = if (tahap == Tahap.BUAT2) Tahap.BUAT1 else Tahap.UBAH1
                    salah("PIN tidak sama. Ulangi dari awal.")
                    utama.postDelayed({ if (hidup() && layarPin) { judulPin.text = if (tahap == Tahap.BUAT1) "Buat PIN brankas" else "PIN baru" } }, 530)
                    return
                }
                wipe(pertama)
                pinPertama = null
                if (tahap == Tahap.BUAT2) buatBrankas(salinan) else gantiPin(salinan)
            }
            Tahap.MASUK -> masukDenganPin(salinan)
        }
    }

    private fun kerja(blok: () -> Unit) {
        pekerjaanJalan.incrementAndGet()
        pekerja.execute {
            try {
                blok()
            } finally {
                pekerjaanJalan.decrementAndGet()
            }
        }
    }

    private fun buatBrankas(p: CharArray) {
        subPin.text = "Menyiapkan brankas…"
        kerja {
            var sesi: SesiBrankas? = null
            var galat: String? = null
            try {
                sesi = mesin.buat(p)
            } catch (e: Exception) {
                galat = e.message ?: "gagal"
            } finally {
                wipe(p)
            }
            utama.post {
                if (!hidup()) {
                    sesi?.tutup()
                    return@post
                }
                if (sesi != null) {
                    bukaSesi(sesi)
                } else {
                    sibukPin = false
                    kosongkanPin()
                    tahap = Tahap.BUAT1
                    aturTeksTahap()
                    gagalDialog("Brankas gagal dibuat", galat ?: "Coba lagi.")
                }
            }
        }
    }

    private fun gantiPin(p: CharArray) {
        val s = sesiAktif
        if (s == null) {
            wipe(p)
            tampilkan()
            return
        }
        subPin.text = "Menyimpan PIN baru…"
        kerja {
            var galat: String? = null
            try {
                mesin.ubahPin(s, p)
            } catch (e: Exception) {
                galat = e.message ?: "gagal"
            } finally {
                wipe(p)
            }
            utama.post {
                if (!hidup()) return@post
                if (galat == null) Ui.toast(this, "PIN brankas sudah diganti") else gagalDialog("PIN gagal diganti", galat)
                tampilkan()
            }
        }
    }

    private fun masukDenganPin(p: CharArray) {
        subPin.text = "Memeriksa PIN…"
        subPin.setTextColor(cTeks2)
        kerja {
            var sesi: SesiBrankas? = null
            var sisa = -1
            var kunciDetik = 0L
            var rusak: String? = null
            try {
                sesi = mesin.buka(p)
            } catch (e: PinSalah) {
                sisa = e.sisaSebelumKunci
            } catch (e: BrankasTerkunci) {
                kunciDetik = e.detik
            } catch (e: BrankasRusak) {
                rusak = e.message ?: "Brankas rusak"
            } catch (e: Exception) {
                rusak = e.message ?: "Gagal membuka brankas"
            } finally {
                wipe(p)
            }
            utama.post {
                if (!hidup()) {
                    sesi?.tutup()
                    return@post
                }
                when {
                    sesi != null -> bukaSesi(sesi)
                    sisa >= 0 -> salah("PIN salah. Sisa $sisa percobaan sebelum dikunci sementara.")
                    kunciDetik > 0 -> {
                        salah("PIN salah.")
                        utama.postDelayed({ if (hidup() && layarPin) detakKunci.run() }, 560)
                    }
                    else -> {
                        sibukPin = false
                        kosongkanPin()
                        aturTeksTahap()
                        gagalDialog("Brankas tidak bisa dibuka", (rusak ?: "Gagal") + "\n\nKalau berkasnya memang rusak, brankas bisa dihapus lewat \"Lupa PIN? Hapus brankas\".")
                    }
                }
            }
        }
    }

    private fun detikTeks(s: Long): String =
        if (s >= 60) "${s / 60}:${String.format("%02d", s % 60)} menit" else "$s detik"

    private val detakKunci = object : Runnable {
        override fun run() {
            if (!hidup() || !layarPin || tahap != Tahap.MASUK) return
            val s = mesin.sisaKunci()
            if (s > 0) {
                terkunciSementara = true
                sibukPin = true
                lingkar.warnaBusur = cMerah
                judulPin.text = "Brankas dikunci sementara"
                judulPin.setTextColor(cEmas)
                subPin.text = "Terlalu banyak PIN salah. Coba lagi dalam ${detikTeks(s)}"
                subPin.setTextColor(cEmas)
                kosongkanPin()
                utama.removeCallbacks(this)
                utama.postDelayed(this, 1000)
            } else if (terkunciSementara) {
                terkunciSementara = false
                sibukPin = false
                aturTeksTahap()
            }
        }
    }

    private fun bukaSesi(s: SesiBrankas) {
        sesiAktif = s
        terakhirTampak = SystemClock.elapsedRealtime()
        tampilkan()
    }

    // =====================================================================================
    // Layar isi brankas
    // =====================================================================================

    private fun tampilkanIsi() {
        layarPin = false
        kepala.judul.text = "Brankas"
        kepala.sub.visibility = View.VISIBLE
        kepala.sub.text = "Terbuka"
        kepala.bersihAksi()
        kepala.aksi(Ui.tombolIkon(this, Ik.lock, cAksen) { kunciSesi(); tampilkan() })
        kepala.aksi(Ui.tombolIkon(this, Ik.more, cTeks) { menuUtama() })
        area.removeAllViews()
        memuatDaftar()
    }

    private fun memuatDaftar() {
        val s = sesiAktif ?: return
        memuat = true
        perbaruiIsi()
        kerja {
            val rusak = ArrayList<String>()
            val hasil = try {
                mesin.daftar(s, rusak)
            } catch (e: Exception) {
                emptyList()
            }
            utama.post {
                if (!hidup() || sesiAktif !== s) return@post
                memuat = false
                isi = hasil
                perbaruiIsi(rusak.size)
                if (masukkanTertunda.isNotEmpty()) tanyaMasukkan()
            }
        }
    }

    private fun perbaruiIsi(jumlahRusak: Int = 0) {
        area.removeAllViews()
        adapter = null
        teksRusak = null
        if (sesiAktif == null) return
        val total = isi.sumOf { it.ukuran }
        kepala.sub.text = when {
            memuat -> "Membuka…"
            isi.isEmpty() -> "Terbuka  •  kosong"
            else -> "Terbuka  •  ${formatAngka(isi.size)} berkas, ${formatUkuran(total)}"
        }
        if (memuat) {
            area.addView(
                Ui.teks(this, "Membaca isi brankas…", 14f, cTeks2).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS, Gravity.CENTER),
            )
            return
        }
        if (isi.isEmpty() && jumlahRusak == 0) {
            area.addView(buatKosong(), FrameLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS, Gravity.CENTER))
            return
        }
        val kolom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (jumlahRusak > 0) {
            val t = Ui.teks(this, "$jumlahRusak berkas di brankas rusak dan tidak bisa dibaca.", 13f, cEmas).apply {
                setPadding(dp(16), dp(10), dp(16), dp(10))
            }
            teksRusak = t
            kolom.addView(t, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        }
        val a = DaftarBrankas()
        adapter = a
        val lv = ListView(this).apply {
            divider = null
            dividerHeight = 0
            selector = android.graphics.drawable.ColorDrawable(0)
            adapter = a
            clipToPadding = false
            setPadding(0, 0, 0, dp(84))
            setOnItemClickListener { _, _, pos, _ -> isi.getOrNull(pos)?.let { menuItem(it) } }
            setOnItemLongClickListener { _, _, pos, _ -> isi.getOrNull(pos)?.let { menuItem(it) }; true }
        }
        kolom.addView(lv, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))
        area.addView(kolom, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))
        area.addView(
            Ui.fab(this, Ik.plus) { tambahBerkas() },
            FrameLayout.LayoutParams(dp(58), dp(58), Gravity.BOTTOM or Gravity.END).apply { marginEnd = dp(18); bottomMargin = dp(18) },
        )
    }

    private fun buatKosong(): View {
        val k = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32), 0, dp(32), 0)
        }
        val l = LingkarKunci(this)
        l.ikon(Ik.unlock)
        k.addView(l, LinearLayout.LayoutParams(dp(104), dp(104)))
        k.addView(
            Ui.teks(this, "Brankas masih kosong", 18f, cTeks, tebal = true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(16) },
        )
        k.addView(
            Ui.teks(this, "Pilih berkas di penjelajah, lalu pilih \"Pindahkan ke Brankas\". Berkasnya dienkripsi dan disembunyikan dari aplikasi lain.", 13f, cTeks2).apply {
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.15f)
            },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(8) },
        )
        k.addView(
            Ui.tombol(this, "Pilih berkas", GayaTombol.UTAMA, Ik.folder) { tambahBerkas() },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(20) },
        )
        return k
    }

    private fun tambahBerkas() {
        Ui.toastPanjang(this, "Pilih berkasnya, lalu ketuk \"Pindahkan ke Brankas\"")
        startActivity(JelajahActivity.folder(this, null))
    }

    private inner class DaftarBrankas : BaseAdapter() {
        override fun getCount(): Int = isi.size
        override fun getItem(position: Int): Any = isi[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val baris = (convertView as? BarisBerkas) ?: BarisBerkas(this@BrankasActivity)
            val b = isi[position]
            val item = ItemBerkas(File(b.namaBerkas), false, b.ukuran, b.ubah, Kategori.dari(b.namaBerkas), dalamArsip = true)
            baris.atur(item, false, false, "Masuk ${formatTanggal(b.ditambahkan)}", formatUkuran(b.ukuran))
            return baris
        }
    }

    // ---------- Menu ----------

    private fun menuUtama() {
        val p = ArrayList<Lembar.Pilihan>()
        p.add(Lembar.Pilihan(Ik.lock, "Kunci sekarang") { kunciSesi(); tampilkan() })
        p.add(Lembar.Pilihan(Ik.edit, "Ubah PIN") {
            tahap = Tahap.UBAH1
            tampilkanPin()
        })
        if (sidikStatus() != STATUS_TIDAK_ADA) {
            if (sidikAktif()) {
                p.add(Lembar.Pilihan(Ik.finger, "Matikan sidik jari") {
                    matikanSidik()
                    Ui.toast(this, "Sidik jari dimatikan. Brankas dibuka dengan PIN")
                })
            } else {
                p.add(Lembar.Pilihan(Ik.finger, "Aktifkan sidik jari") { aktifkanSidik() })
            }
        }
        if (isi.isNotEmpty()) {
            p.add(Lembar.Pilihan(Ik.download, "Keluarkan semua ke folder…") {
                Ui.tanyaYa(
                    this, "Keluarkan semua berkas?",
                    "${formatAngka(isi.size)} berkas didekripsi ke folder yang Bos Muda pilih, lalu dihapus dari brankas.",
                    "Pilih folder",
                ) {
                    rencanaKeluar = isi
                    keluarHapus = true
                    pilihTujuan.launch(JelajahActivity.pilihFolder(this, "Keluarkan ke folder", null))
                }
            })
        }
        p.add(Lembar.Pilihan(Ik.trash, "Hapus brankas dan isinya", cMerah) { tanyaHapusBrankas(lupaPin = false) })
        Lembar.menu(this, "Brankas", p)
    }

    private fun menuItem(b: ItemBrankas) {
        Lembar.menu(
            this, b.namaBerkas,
            listOf(
                Lembar.Pilihan(Ik.eye, "Buka") { bukaItem(b) },
                Lembar.Pilihan(Ik.download, "Keluarkan ke folder…") {
                    rencanaKeluar = listOf(b)
                    keluarHapus = true
                    pilihTujuan.launch(JelajahActivity.pilihFolder(this, "Keluarkan ke folder", null))
                },
                Lembar.Pilihan(Ik.copy, "Salin ke folder (tetap di brankas)…") {
                    rencanaKeluar = listOf(b)
                    keluarHapus = false
                    pilihTujuan.launch(JelajahActivity.pilihFolder(this, "Salin ke folder", null))
                },
                Lembar.Pilihan(Ik.trash, "Hapus dari brankas", cMerah) {
                    Ui.tanyaYa(
                        this, "Hapus dari brankas?",
                        "\"${b.namaBerkas}\" dihapus permanen dari brankas dan tidak bisa dipulihkan.",
                        "Hapus",
                    ) {
                        mesin.hapus(b.id)
                        memuatDaftar()
                    }
                },
            ),
        )
    }

    private fun tanyaHapusBrankas(lupaPin: Boolean) {
        val pesan = if (lupaPin) {
            "PIN yang lupa tidak bisa dipulihkan, jadi satu-satunya jalan adalah menghapus brankas. SEMUA berkas di dalamnya hilang permanen, lalu Bos Muda bisa membuat brankas baru dengan PIN baru."
        } else {
            "SEMUA berkas di brankas dihapus permanen dan tidak bisa dipulihkan. Keluarkan dulu berkas yang masih dibutuhkan."
        }
        Ui.tanyaYa(this, "Hapus brankas?", pesan, "Hapus semuanya") {
            kunciSesi()
            mesin.hapusSemua()
            matikanSidik()
            bersihkanSementara()
            Ui.toast(this, "Brankas dihapus")
            sudahCobaSidik = false
            tampilkan()
        }
    }

    // ---------- Memasukkan ----------

    private fun tanyaMasukkan() {
        val semua = masukkanTertunda
        masukkanTertunda = emptyList()
        intent.removeExtra(EXTRA_MASUKKAN)
        val berkas = semua.filter { it.isFile }
        val folder = semua.count { it.isDirectory }
        if (berkas.isEmpty()) {
            gagalDialog("Tidak ada yang dimasukkan", "Folder belum bisa dimasukkan langsung. Arsipkan dulu jadi ZIP, lalu masukkan ZIP-nya.")
            return
        }
        val total = berkas.sumOf { it.length() }
        val sisaRuang = filesDir.usableSpace
        if (sisaRuang < total + 64L * 1024 * 1024) {
            gagalDialog(
                "Ruang di HP kurang",
                "Brankas menyimpan salinan terenkripsi di memori internal HP. Butuh sekitar ${formatUkuran(total)}, sisa ruang ${formatUkuran(sisaRuang)}.",
            )
            return
        }
        val pesan = buildString {
            append("Masukkan ${formatAngka(berkas.size)} berkas (${formatUkuran(total)}) ke brankas?\n\n")
            append("Pindahkan: berkas asli dihapus setelah salinan terenkripsinya diperiksa utuh.\n")
            append("Salin: berkas asli tetap ada di tempatnya.")
            if (folder > 0) append("\n\n$folder folder dilewati. Arsipkan dulu jadi ZIP.")
        }
        AlertDialog.Builder(this)
            .setTitle("Masukkan ke brankas")
            .setMessage(pesan)
            .setPositiveButton("Pindahkan") { _, _ -> jalankanMasukkan(berkas, true) }
            .setNeutralButton("Salin") { _, _ -> jalankanMasukkan(berkas, false) }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun jalankanMasukkan(berkas: List<File>, hapusAsli: Boolean) {
        val s = sesiAktif ?: return
        val k = Kemajuan().apply {
            berkasTotal = berkas.size
            byteTotal = berkas.sumOf { it.length() }
        }
        val dialog = DialogKerja(this, "Memasukkan ke brankas", k)
        dialog.tampil()
        kerja {
            var masuk = 0
            val gagal = ArrayList<String>()
            for (f in berkas) {
                if (k.batal) break
                try {
                    mesin.masukkan(s, f, f.name, hapusAsli, k)
                    masuk++
                } catch (e: GagalOperasi) {
                    // Sudah masuk dengan aman; hanya berkas aslinya yang tidak bisa dihapus
                    masuk++
                    gagal.add(e.message ?: "Berkas asli tidak bisa dihapus: ${f.name}")
                } catch (e: Exception) {
                    if (!k.batal) gagal.add("${f.name}: ${e.message ?: "gagal"}")
                }
            }
            val batal = k.batal
            utama.post {
                dialog.tutup()
                IndeksPenyimpanan.segarkan(applicationContext)
                if (!hidup()) return@post
                memuatDaftar()
                val judul = if (batal) "Dibatalkan" else if (gagal.isEmpty()) "Selesai" else "Selesai dengan catatan"
                val teks = buildString {
                    append("$masuk dari ${berkas.size} berkas masuk ke brankas.")
                    if (batal) append("\nSisanya tidak diproses.")
                    if (gagal.isNotEmpty()) append("\n\n" + gagal.take(5).joinToString("\n") + if (gagal.size > 5) "\n…dan ${gagal.size - 5} lainnya" else "")
                }
                gagalDialog(judul, teks)
            }
        }
    }

    // ---------- Membuka dan mengeluarkan ----------

    private fun bukaItem(b: ItemBrankas) {
        val s = sesiAktif ?: return
        val dir = File(tempFolder, b.id.take(8))
        val k = Kemajuan().apply {
            berkasTotal = 1
            byteTotal = b.ukuran
        }
        val dialog = DialogKerja(this, "Membuka ${b.namaBerkas}", k)
        dialog.tampil()
        kerja {
            var hasil: File? = null
            var galat: String? = null
            try {
                hasil = mesin.keluarkan(s, b.id, dir, k)
            } catch (e: Exception) {
                if (!k.batal) galat = e.message ?: "gagal"
            }
            utama.post {
                dialog.tutup()
                if (!hidup()) return@post
                if (hasil != null) {
                    Ui.toast(this, "Salinan sementara dihapus saat brankas dikunci")
                    PembukaBerkas.buka(this, hasil)
                } else if (galat != null) {
                    gagalDialog("Tidak bisa membuka", galat)
                }
            }
        }
    }

    private fun jalankanKeluar(tujuan: File) {
        val s = sesiAktif ?: return
        val daftar = rencanaKeluar
        val hapusSetelah = keluarHapus
        if (daftar.isEmpty()) return
        val total = daftar.sumOf { it.ukuran }
        if (tujuan.usableSpace < total + 16L * 1024 * 1024) {
            gagalDialog("Ruang tujuan kurang", "Butuh sekitar ${formatUkuran(total)}, sisa ruang ${formatUkuran(tujuan.usableSpace)}.")
            return
        }
        val k = Kemajuan().apply {
            berkasTotal = daftar.size
            byteTotal = total
        }
        val dialog = DialogKerja(this, if (hapusSetelah) "Mengeluarkan dari brankas" else "Menyalin dari brankas", k)
        dialog.tampil()
        kerja {
            var ok = 0
            val gagal = ArrayList<String>()
            for (b in daftar) {
                if (k.batal) break
                try {
                    val f = mesin.keluarkan(s, b.id, tujuan, k)
                    if (f.length() != b.ukuran) {
                        f.delete()
                        throw IOException("ukuran hasil tidak sama dengan aslinya")
                    }
                    if (hapusSetelah) mesin.hapus(b.id)
                    ok++
                } catch (e: Exception) {
                    if (!k.batal) gagal.add("${b.namaBerkas}: ${e.message ?: "gagal"}")
                }
            }
            val batal = k.batal
            utama.post {
                dialog.tutup()
                IndeksPenyimpanan.segarkan(applicationContext)
                if (!hidup()) return@post
                memuatDaftar()
                val teks = buildString {
                    append("$ok dari ${daftar.size} berkas ${if (hapusSetelah) "dikeluarkan" else "disalin"} ke ${tujuan.name}.")
                    if (batal) append("\nSisanya tidak diproses.")
                    if (gagal.isNotEmpty()) append("\n\n" + gagal.take(5).joinToString("\n") + if (gagal.size > 5) "\n…dan ${gagal.size - 5} lainnya" else "")
                }
                AlertDialog.Builder(this)
                    .setTitle(if (batal) "Dibatalkan" else if (gagal.isEmpty()) "Selesai" else "Selesai dengan catatan")
                    .setMessage(teks)
                    .setPositiveButton("Buka folder") { _, _ -> startActivity(JelajahActivity.folder(this, tujuan.path)) }
                    .setNegativeButton("Tutup", null)
                    .show()
            }
        }
    }

    private fun gagalDialog(judul: String, pesan: String) {
        if (!hidup()) return
        AlertDialog.Builder(this).setTitle(judul).setMessage(pesan).setPositiveButton("Mengerti", null).show()
    }

    // =====================================================================================
    // Sidik jari: kunci utama brankas dibungkus kunci Android Keystore yang hanya terbuka lewat sidik jari
    // =====================================================================================

    private fun sidikStatus(): Int {
        if (Build.VERSION.SDK_INT < 28) return STATUS_TIDAK_ADA
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)) return STATUS_TIDAK_ADA
        if (Build.VERSION.SDK_INT >= 29) {
            val bm = getSystemService(BiometricManager::class.java) ?: return STATUS_TIDAK_ADA
            return when (bm.canAuthenticate()) {
                BiometricManager.BIOMETRIC_SUCCESS -> STATUS_SIAP
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> STATUS_BELUM_DAFTAR
                else -> STATUS_TIDAK_ADA
            }
        }
        return STATUS_SIAP
    }

    private fun prefs() = getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun sidikAktif(): Boolean = prefs().contains(K_DATA) && prefs().contains(K_IV)

    private fun matikanSidik() {
        prefs().edit().remove(K_DATA).remove(K_IV).apply()
        try {
            val ks = KeyStore.getInstance("AndroidKeyStore")
            ks.load(null)
            if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
        } catch (e: Exception) {
            // Kunci Keystore yang tersisa tidak berbahaya tanpa data pembungkusnya
        }
    }

    private fun kunciKeystore(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        return ks.getKey(ALIAS, null) as SecretKey
    }

    private fun buatKunciKeystore() {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .build()
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(spec)
        gen.generateKey()
    }

    /** Menampilkan dialog sidik jari sistem. [hasil] menerima Cipher yang sudah diotorisasi, atau null kalau gagal atau dibatalkan. */
    private fun mintaSidik(cipher: Cipher, judul: String, sub: String, hasil: (Cipher?) -> Unit) {
        if (Build.VERSION.SDK_INT < 28) {
            hasil(null)
            return
        }
        var selesai = false
        fun akhiri(c: Cipher?) {
            if (selesai) return
            selesai = true
            hasil(c)
        }
        try {
            val prompt = BiometricPrompt.Builder(this)
                .setTitle(judul)
                .setSubtitle(sub)
                .setNegativeButton("Pakai PIN", mainExecutor) { _, _ -> akhiri(null) }
                .build()
            prompt.authenticate(
                BiometricPrompt.CryptoObject(cipher),
                CancellationSignal(),
                mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        akhiri(result.cryptoObject?.cipher)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        // 5 dibatalkan sistem, 10 dibatalkan pengguna, 13 tombol negatif
                        if (!selesai && errorCode != 5 && errorCode != 10 && errorCode != 13 && hidup()) {
                            Ui.toast(this@BrankasActivity, errString?.toString() ?: "Sidik jari tidak bisa dipakai")
                        }
                        akhiri(null)
                    }
                },
            )
        } catch (e: Exception) {
            Ui.toast(this, "Sidik jari tidak bisa dipakai: ${e.message ?: "gagal"}")
            akhiri(null)
        }
    }

    private fun aktifkanSidik() {
        val s = sesiAktif ?: return
        if (sidikStatus() == STATUS_BELUM_DAFTAR) {
            gagalDialog("Belum ada sidik jari", "Daftarkan dulu sidik jari di Pengaturan HP, lalu aktifkan lagi di sini.")
            return
        }
        try {
            buatKunciKeystore()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, kunciKeystore())
            mintaSidik(cipher, "Aktifkan sidik jari", "Sentuh sensor untuk mengaktifkan") { c ->
                if (c == null) {
                    matikanSidik()
                    return@mintaSidik
                }
                val mentah = mesin.kunciMentah(s)
                try {
                    val data = c.doFinal(mentah)
                    prefs().edit()
                        .putString(K_IV, Base64.encodeToString(c.iv, Base64.NO_WRAP))
                        .putString(K_DATA, Base64.encodeToString(data, Base64.NO_WRAP))
                        .apply()
                    Ui.toast(this, "Sidik jari aktif. PIN tetap jadi cadangan")
                } catch (e: Exception) {
                    matikanSidik()
                    Ui.toast(this, "Sidik jari gagal diaktifkan: ${e.message ?: "gagal"}")
                } finally {
                    mentah.fill(0)
                }
            }
        } catch (e: Exception) {
            matikanSidik()
            Ui.toast(this, "Sidik jari tidak bisa diaktifkan: ${e.message ?: "gagal"}")
        }
    }

    private fun masukDenganSidik() {
        if (!sidikAktif() || sibukPin || terkunciSementara) return
        val ivB64 = prefs().getString(K_IV, null)
        val dataB64 = prefs().getString(K_DATA, null)
        if (ivB64 == null || dataB64 == null) {
            matikanSidik()
            return
        }
        val iv = Base64.decode(ivB64, Base64.NO_WRAP)
        val data = Base64.decode(dataB64, Base64.NO_WRAP)
        val cipher: Cipher
        try {
            cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, kunciKeystore(), GCMParameterSpec(128, iv))
        } catch (e: KeyPermanentlyInvalidatedException) {
            matikanSidik()
            subPin.text = "Sidik jari di HP berubah. Masuk dengan PIN, lalu aktifkan sidik jari lagi."
            subPin.setTextColor(cEmas)
            return
        } catch (e: Exception) {
            matikanSidik()
            subPin.text = "Kunci sidik jari tidak bisa dipakai lagi. Masuk dengan PIN."
            subPin.setTextColor(cEmas)
            return
        }
        mintaSidik(cipher, "Buka brankas", "Sentuh sensor sidik jari") { c ->
            if (c == null || !hidup()) return@mintaSidik
            try {
                val mentah = c.doFinal(data)
                val sesi = mesin.bukaDenganKunci(mentah)
                mentah.fill(0)
                if (sesi != null) {
                    bukaSesi(sesi)
                } else {
                    matikanSidik()
                    subPin.text = "Kunci sidik jari tidak cocok lagi. Masuk dengan PIN."
                    subPin.setTextColor(cEmas)
                }
            } catch (e: Exception) {
                subPin.text = "Sidik jari gagal. Masuk dengan PIN."
                subPin.setTextColor(cEmas)
            }
        }
    }
}

/** Lingkaran gembok besar di layar PIN: cincin tipis, busur menyala, dan lingkaran titik di dalam. */
private class LingkarKunci(ctx: Context) : FrameLayout(ctx) {
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val kotak = RectF()
    private val simbol = ImageView(ctx)

    var warnaBusur: Int = ctx.cAksen
        set(nilai) {
            field = nilai
            simbol.setColorFilter(nilai)
            invalidate()
        }

    init {
        setWillNotDraw(false)
        simbol.setImageResource(Ik.lock)
        simbol.setColorFilter(ctx.cAksen)
        addView(simbol, LayoutParams(ctx.dp(38), ctx.dp(38), Gravity.CENTER))
    }

    fun ikon(res: Int) {
        simbol.setImageResource(res)
    }

    override fun onDraw(canvas: Canvas) {
        val k = width / 104f
        val cx = width / 2f
        val cy = height / 2f
        cat.style = Paint.Style.FILL
        cat.shader = RadialGradient(cx, cy, 58f * k, (warnaBusur and 0x00FFFFFF) or 0x22000000, 0x00000000, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, 58f * k, cat)
        cat.shader = null
        cat.style = Paint.Style.STROKE
        cat.strokeWidth = 1.5f * k
        cat.color = context.cGaris
        canvas.drawCircle(cx, cy, 48f * k, cat)
        kotak.set(cx - 48f * k, cy - 48f * k, cx + 48f * k, cy + 48f * k)
        cat.strokeWidth = 2.5f * k
        cat.strokeCap = Paint.Cap.ROUND
        cat.color = warnaBusur
        canvas.drawArc(kotak, -70f, 107f, false, cat)
        cat.strokeCap = Paint.Cap.BUTT
        cat.strokeWidth = 1f * k
        cat.color = context.cGaris
        cat.pathEffect = DashPathEffect(floatArrayOf(2f * k, 5f * k), 0f)
        canvas.drawCircle(cx, cy, 38f * k, cat)
        cat.pathEffect = null
    }
}

/** Enam titik PIN: kosong berupa cincin, terisi cyan (merah kalau PIN salah). */
private class TitikPin(ctx: Context) : View(ctx) {
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG)

    var isi: Int = 0
        set(nilai) {
            field = nilai
            invalidate()
        }

    var galat: Boolean = false
        set(nilai) {
            field = nilai
            invalidate()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(context.dp(6 * 13 + 5 * 17), context.dp(22))
    }

    override fun onDraw(canvas: Canvas) {
        val r = context.dpf(6.5f)
        val jarak = context.dpf(17f)
        val cy = height / 2f
        for (i in 0 until 6) {
            val cx = r + i * (r * 2 + jarak)
            if (i < isi) {
                val w = if (galat) context.cMerah else context.cAksen
                cat.style = Paint.Style.FILL
                cat.color = (w and 0x00FFFFFF) or 0x33000000
                canvas.drawCircle(cx, cy, r + context.dpf(3f), cat)
                cat.color = w
                canvas.drawCircle(cx, cy, r, cat)
            } else {
                cat.style = Paint.Style.STROKE
                cat.strokeWidth = context.dpf(1.5f)
                cat.color = context.cTeks3
                canvas.drawCircle(cx, cy, r - context.dpf(0.75f), cat)
            }
        }
    }
}
