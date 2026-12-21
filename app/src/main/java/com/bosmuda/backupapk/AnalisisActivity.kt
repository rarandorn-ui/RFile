package com.bosmuda.backupapk

import android.app.AlertDialog
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Analisis penyimpanan: pemakaian per jenis berkas, hal yang bisa dibersihkan (file besar, file ganda, APK yang
 * sudah terpasang, folder kosong dan berkas sementara), dan folder terbesar. Tidak ada yang dihapus di layar ini:
 * pembersihan selalu lewat layar tinjau (penjelajah) yang meminta konfirmasi.
 */
class AnalisisActivity : DasarActivity(), IndeksPenyimpanan.Pantau {

    companion object {
        private const val BATAS_BESAR = 100L * 1024 * 1024
        private const val MIN_GANDA = 1L * 1024 * 1024
        private val SEMENTARA = setOf("tmp", "temp", "crdownload", "part", "partial")
        private val FOLDER_STANDAR = setOf(
            "download", "dcim", "pictures", "movies", "music", "documents", "alarms", "notifications",
            "ringtones", "podcasts", "audiobooks", "recordings", "android", "camera",
        )
    }

    private class Keadaan(
        val hasil: HasilPindai,
        val besar: List<Entri>,
        val apkTerpasang: List<Entri>,
        val sementara: List<Entri>,
        val kosong: List<String>,
    ) {
        @Volatile var duplikat: List<KelompokDuplikat>? = null
        @Volatile var kemajuanGanda: String = ""
    }

    private val utama = Handler(Looper.getMainLooper())
    private val pekerja = Executors.newSingleThreadExecutor()
    private val generasi = AtomicInteger(0)

    private lateinit var kepala: KepalaLayar
    private lateinit var isi: LinearLayout
    private lateinit var bawah: FrameLayout
    private var keadaan: Keadaan? = null
    private val dipilih = linkedSetOf("besar", "ganda")
    private var terbaca = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val akar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        kepala = KepalaLayar(this) { finish() }
        kepala.judul.text = "Analisis penyimpanan"
        kepala.aksi(Ui.tombolIkon(this, Ik.refresh, cTeks) { mulaiUlang() })
        akar.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        isi = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(24))
        }
        val gulung = ScrollView(this).apply { addView(isi) }
        akar.addView(gulung, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))
        bawah = FrameLayout(this).apply { setPadding(dp(16), dp(8), dp(16), dp(14)) }
        akar.addView(bawah, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        pasangTampilan(akar)
    }

    override fun onResume() {
        super.onResume()
        IndeksPenyimpanan.pasang(this)
        if (Penyimpanan.punyaAkses(this)) {
            IndeksPenyimpanan.mulai(this)
            if (IndeksPenyimpanan.hasil != null && !IndeksPenyimpanan.sedang) hitung() else susun()
        } else {
            susun()
        }
    }

    override fun onPause() {
        super.onPause()
        IndeksPenyimpanan.lepas(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        generasi.incrementAndGet()
        utama.removeCallbacksAndMessages(null)
        pekerja.shutdownNow()
    }

    override fun indeksBerubah(sedang: Boolean, jumlahTerbaca: Int) {
        terbaca = jumlahTerbaca
        if (!sedang && IndeksPenyimpanan.hasil != null) hitung() else susun()
    }

    private fun mulaiUlang() {
        if (!Penyimpanan.punyaAkses(this)) {
            Penyimpanan.bukaPengaturanAkses(this)
            return
        }
        keadaan = null
        IndeksPenyimpanan.segarkan(this)
        susun()
    }

    // =====================================================================================
    // Perhitungan (thread latar)
    // =====================================================================================

    @Suppress("DEPRECATION")
    private fun kodeVersi(p: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()

    private fun hitung() {
        val hasil = IndeksPenyimpanan.hasil ?: return
        val saya = generasi.incrementAndGet()
        val pm = packageManager
        pekerja.execute {
            val besar = hasil.entri.filter { it.ukuran > BATAS_BESAR }.sortedByDescending { it.ukuran }
            val sementara = hasil.entri.filter { Kategori.ekstensiDari(it.nama) in SEMENTARA }
            val apk = ArrayList<Entri>()
            for (e in hasil.entri) {
                if (generasi.get() != saya) return@execute
                if (e.jenis != Kategori.APK || Kategori.ekstensiDari(e.nama) != "apk") continue
                try {
                    val info = pm.getPackageArchiveInfo(e.jalur, 0) ?: continue
                    val terpasang = pm.getPackageInfo(info.packageName, 0)
                    // APK yang lebih baru dari yang terpasang masih berguna sebagai pembaruan
                    if (kodeVersi(info) <= kodeVersi(terpasang)) apk.add(e)
                } catch (ex: PackageManager.NameNotFoundException) {
                    // Belum terpasang: dibiarkan
                } catch (ex: Exception) {
                    // APK rusak: dibiarkan
                }
            }
            val kosong = hasil.folderKosong.filter { !dilindungi(it) }
            val k = Keadaan(hasil, besar, apk, sementara, kosong)
            utama.post {
                if (generasi.get() != saya) return@post
                keadaan = k
                k.kemajuanGanda = "Mencari…"
                susun()
            }
            val duplikat = PemindaiPenyimpanan.cariDuplikat(
                hasil.entri, MIN_GANDA,
                batal = { generasi.get() != saya },
                kabar = { selesai, total ->
                    if (total > 0 && (selesai % 10 == 0 || selesai == total)) {
                        k.kemajuanGanda = "Mencari… ${selesai * 100 / total}%"
                        utama.post { if (generasi.get() == saya && keadaan === k) susun() }
                    }
                },
            )
            if (generasi.get() != saya) return@execute
            k.duplikat = duplikat
            utama.post {
                if (generasi.get() == saya && keadaan === k) susun()
            }
        }
    }

    /** Folder bawaan di akar penyimpanan tidak ikut dihapus walau kosong. */
    private fun dilindungi(jalur: String): Boolean {
        val f = File(jalur)
        val nama = f.name.lowercase()
        if (nama !in FOLDER_STANDAR) return false
        val induk = f.parentFile ?: return false
        return Penyimpanan.daftar(this).any { it.akar.path == induk.path } || induk.name.equals("Android", true)
    }

    // =====================================================================================
    // Tampilan
    // =====================================================================================

    private fun fmt1(d: Double): String = String.format(Locale.US, "%.1f", d).replace('.', ',')

    private fun angkaSatuan(b: Long): Pair<String, String> {
        val gb = 1024.0 * 1024 * 1024
        return when {
            b >= gb -> fmt1(b / gb) to "GB"
            b >= 1024L * 1024 -> fmt1(b / (1024.0 * 1024)) to "MB"
            else -> fmt1(b / 1024.0) to "KB"
        }
    }

    private fun titik(warna: Int): View = View(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(warna) }
        layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(9) }
    }

    private fun susun() {
        if (!this::isi.isInitialized) return
        isi.removeAllViews()
        bawah.removeAllViews()
        if (!Penyimpanan.punyaAkses(this)) {
            kepala.sub.text = "Perlu izin akses file"
            isi.addView(panelIzin(), LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(40) })
            return
        }
        val volume = Penyimpanan.daftar(this)
        val total = volume.sumOf { it.total }
        val terpakai = volume.sumOf { it.terpakai }
        val bebas = volume.sumOf { it.bebas }
        val (angka, satuan) = angkaSatuan(terpakai)
        val k = keadaan
        val memindai = k == null

        kepala.sub.text = when {
            memindai -> if (terbaca > 0) "Memindai… ${formatAngka(terbaca)} berkas" else "Memindai penyimpanan…"
            else -> "${formatAngka(k!!.hasil.entri.size)} berkas dianalisis"
        }

        val atas = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        atas.addView(Ui.teks(this, angka, 54f, cTeks, ringan = true))
        atas.addView(Ui.teks(this, "$satuan terpakai", 15f, cTeks2), LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { marginStart = dp(8); bottomMargin = dp(9) })
        isi.addView(atas, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(6) })
        isi.addView(
            Ui.teks(this, "dari ${formatUkuran(total)}, sisa ${formatUkuran(bebas)}", 13f, cTeks2),
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(2) },
        )

        // Batang per jenis berkas
        val bagian = ArrayList<Pair<Float, Int>>()
        val legenda = ArrayList<Triple<String, Long, Int>>()
        if (k != null) {
            val urut = listOf(Kategori.GAMBAR, Kategori.VIDEO, Kategori.MUSIK, Kategori.DOKUMEN, Kategori.ARSIP, Kategori.APK)
            var terbacaTotal = 0L
            for (j in urut) {
                val b = k.hasil.total(j)
                terbacaTotal += b
                bagian.add(b.toFloat() to j.warna(this))
                legenda.add(Triple(if (j == Kategori.APK) "APK" else j.label, b, j.warna(this)))
            }
            // Yang dipakai tapi tidak terbaca (data aplikasi, sistem) digabung ke "Lainnya"
            val lain = k.hasil.total(Kategori.LAIN)
            val tidakTerbaca = (terpakai - terbacaTotal - lain).coerceAtLeast(0L)
            bagian.add((lain + tidakTerbaca).toFloat() to Kategori.LAIN.warna(this))
            legenda.add(Triple("Lainnya", lain + tidakTerbaca, Kategori.LAIN.warna(this)))
        }
        val batang = BatangBagian(this)
        // Sisa batang = ruang kosong, digambar dengan warna jalur supaya terlihat mana yang terpakai
        batang.atur(bagian, bebas.coerceAtLeast(0L).toFloat())
        isi.addView(batang, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(16) })

        if (k != null) {
            val kiri = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val kanan = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            legenda.forEachIndexed { i, (nama, ukuran, warna) ->
                val b = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(7), 0, dp(7))
                }
                b.addView(titik(warna))
                b.addView(Ui.teks(this, nama, 13.5f, cTeks2), LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
                b.addView(Ui.teks(this, formatUkuran(ukuran), 13.5f, cTeks, tebal = true))
                (if (i % 2 == 0) kiri else kanan).addView(b)
            }
            val dua = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            dua.addView(kiri, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginEnd = dp(12) })
            dua.addView(kanan, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginStart = dp(12) })
            isi.addView(dua, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(12) })
            isi.addView(
                Ui.teks(this, "Lainnya termasuk data aplikasi dan sistem yang tidak bisa dibaca RFile.", 11.5f, cTeks3),
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(4) },
            )
            if (k.hasil.terpotong) {
                isi.addView(
                    Ui.teks(this, "Isi penyimpanan sangat banyak, jadi hanya sebagian berkas yang dianalisis.", 12f, cEmas),
                    LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(6) },
                )
            }
        } else {
            isi.addView(
                Ui.teks(this, "Memindai isi penyimpanan. Sebentar ya, Bos Muda…", 13.5f, cTeks2).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(40) },
            )
            return
        }

        susunBersih(k)
        susunFolderTerbesar(k, volume)
    }

    private fun jumlahGanda(k: Keadaan): Pair<Int, Long>? {
        val d = k.duplikat ?: return null
        return d.sumOf { it.berkas.size - 1 } to d.sumOf { it.terbuang }
    }

    private fun susunBersih(k: Keadaan) {
        val besarUkuran = k.besar.sumOf { it.ukuran }
        val apkUkuran = k.apkTerpasang.sumOf { it.ukuran }
        val sementaraUkuran = k.sementara.sumOf { it.ukuran }
        val ganda = jumlahGanda(k)
        val gandaUkuran = ganda?.second ?: 0L
        val semuaBisa = besarUkuran + apkUkuran + sementaraUkuran + gandaUkuran

        val judul = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        judul.addView(Ui.teks(this, "Bisa dibersihkan", 15f, cTeks2, tebal = true), LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
        judul.addView(Ui.teks(this, if (k.duplikat == null) "${formatUkuran(semuaBisa)}+" else formatUkuran(semuaBisa), 15f, cEmas, tebal = true))
        isi.addView(judul, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(22); bottomMargin = dp(8) })

        isi.addView(
            barisBersih(
                "besar", Ik.hdd, cMerah, "File besar (di atas 100 MB)",
                "${formatAngka(k.besar.size)} file", besarUkuran, k.besar.isNotEmpty(),
            ) { tinjau("File besar (di atas 100 MB)", k.besar.map { it.jalur }) },
        )
        isi.addView(
            barisBersih(
                "ganda", Ik.copy, Kategori.VIDEO.warna(this), "File ganda",
                if (ganda == null) k.kemajuanGanda else "${formatAngka(ganda.first)} salinan, yang tertua dibiarkan",
                if (ganda == null) null else gandaUkuran, ganda != null && ganda.first > 0,
            ) {
                val d = k.duplikat
                if (d == null) Ui.toast(this, "Masih mencari file ganda") else tinjau("File ganda (salinan)", salinanBerlebih(d))
            },
        )
        isi.addView(
            barisBersih(
                "apk", Ik.paket, Kategori.APK.warna(this), "APK yang sudah terpasang",
                "${formatAngka(k.apkTerpasang.size)} file", apkUkuran, k.apkTerpasang.isNotEmpty(),
            ) { tinjau("APK yang sudah terpasang", k.apkTerpasang.map { it.jalur }) },
        )
        isi.addView(
            barisBersih(
                "sisa", Ik.folder, cTeks2, "Folder kosong dan berkas sementara",
                "${formatAngka(k.kosong.size)} folder, ${formatAngka(k.sementara.size)} berkas", sementaraUkuran,
                k.kosong.isNotEmpty() || k.sementara.isNotEmpty(),
            ) { menuSisa(k) },
        )
        susunTombol(k)
    }

    private fun salinanBerlebih(d: List<KelompokDuplikat>): List<String> =
        d.flatMap { kel -> kel.berkas.drop(1).map { it.jalur } }

    private fun barisBersih(
        kunci: String,
        ikon: Int,
        warna: Int,
        judul: String,
        sub: String,
        ukuran: Long?,
        ada: Boolean,
        buka: () -> Unit,
    ): View {
        val aktif = kunci in dipilih && ada
        val baris = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(10), dp(4), dp(10))
            setBackgroundColor(if (aktif) redupkan(cAksen, 0x1C) else 0)
            isClickable = true
            isFocusable = true
            setOnClickListener { if (ada) buka() }
            alpha = if (ada) 1f else 0.55f
        }
        val ubin = KotakIkon(this, 46)
        ubin.ikon(ikon, warna)
        baris.addView(ubin)
        val kolom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        kolom.addView(Ui.teks(this, judul, 15f, cTeks))
        kolom.addView(Ui.teks(this, sub, 12.5f, cTeks2), LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(3) })
        baris.addView(kolom, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginStart = dp(12) })
        baris.addView(
            Ui.teks(this, if (ukuran == null) "…" else if (!ada) "0 B" else formatUkuran(ukuran), 14f, cEmas, tebal = true),
            LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { marginStart = dp(8) },
        )
        val cek = LingkarCek(this).apply { this.aktif = aktif }
        val bungkusCek = FrameLayout(this).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (!ada) return@setOnClickListener
                if (!dipilih.add(kunci)) dipilih.remove(kunci)
                susun()
            }
            addView(cek, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        }
        baris.addView(bungkusCek, LinearLayout.LayoutParams(dp(46), dp(46)))
        val dengGaris = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dengGaris.addView(baris, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        dengGaris.addView(Ui.garisPemisah(this))
        return dengGaris
    }

    private fun ukuranDipilih(k: Keadaan): Long {
        var t = 0L
        if ("besar" in dipilih) t += k.besar.sumOf { it.ukuran }
        if ("ganda" in dipilih) t += k.duplikat?.sumOf { it.terbuang } ?: 0L
        if ("apk" in dipilih) t += k.apkTerpasang.sumOf { it.ukuran }
        if ("sisa" in dipilih) t += k.sementara.sumOf { it.ukuran }
        return t
    }

    private fun susunTombol(k: Keadaan) {
        val jumlah = ukuranDipilih(k)
        val adaKosong = "sisa" in dipilih && k.kosong.isNotEmpty()
        val adaYangDipilih = dipilih.isNotEmpty() && (jumlah > 0 || adaKosong)
        val label = when {
            !adaYangDipilih -> "Pilih yang mau dibersihkan"
            jumlah > 0 -> "Tinjau lalu bersihkan ${formatUkuran(jumlah)}"
            else -> "Tinjau folder kosong"
        }
        val t = Ui.tombol(this, label, GayaTombol.EMAS, Ik.spark) { if (adaYangDipilih) tinjauPilihan(k) }
        t.alpha = if (adaYangDipilih) 1f else 0.45f
        bawah.addView(t, FrameLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
    }

    private fun susunFolderTerbesar(k: Keadaan, volume: List<Volume>) {
        val daftar = k.hasil.folderTerbesar.take(5)
        if (daftar.isEmpty()) return
        isi.addView(
            Ui.teks(this, "Folder terbesar", 15f, cTeks2, tebal = true),
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(24); bottomMargin = dp(8) },
        )
        val maks = daftar.maxOf { it.second }.coerceAtLeast(1L)
        for ((jalur, ukuran) in daftar) {
            val akar = volume.filter { jalur.startsWith(it.akar.path + "/") }.maxByOrNull { it.akar.path.length }
            val nama = if (akar != null) jalur.removePrefix(akar.akar.path + "/") else jalur
            val sel = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(8), 0, dp(8))
                isClickable = true
                isFocusable = true
                setOnClickListener { startActivity(JelajahActivity.folder(this@AnalisisActivity, jalur)) }
            }
            val baris = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            baris.addView(Ui.teks(this, nama.replace("/", " / "), 14.5f, cTeks, satuBaris = true), LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
            baris.addView(Ui.teks(this, formatUkuran(ukuran), 13.5f, cTeks2))
            sel.addView(baris)
            val g = GarisSegmen(this, 30).apply { persen = ukuran * 100f / maks }
            sel.addView(g, LinearLayout.LayoutParams(Ui.ISI, dp(6)).apply { topMargin = dp(8) })
            isi.addView(sel, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        }
    }

    private fun panelIzin(): LinearLayout {
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = Ui.panel(this@AnalisisActivity, cPanel, cEmas, 12)
            setPadding(dp(20), dp(22), dp(20), dp(20))
        }
        p.addView(Ui.ikon(this, Ik.shield, 34, cEmas))
        p.addView(
            Ui.teks(this, "RFile perlu izin Akses ke semua file", 16f, cTeks, tebal = true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(12) },
        )
        p.addView(
            Ui.teks(this, "Tanpa izin ini RFile tidak bisa menghitung isi penyimpanan.", 13f, cTeks2).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(8) },
        )
        p.addView(
            Ui.tombol(this, "Buka pengaturan izin", GayaTombol.EMAS) { Penyimpanan.bukaPengaturanAkses(this) },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(16) },
        )
        return p
    }

    // =====================================================================================
    // Tinjau dan bersihkan
    // =====================================================================================

    private fun tinjau(judul: String, jalur: List<String>) {
        if (jalur.isEmpty()) return
        startActivity(JelajahActivity.daftar(this, judul, jalur, false))
    }

    private fun menuSisa(k: Keadaan) {
        val p = ArrayList<Lembar.Pilihan>()
        if (k.sementara.isNotEmpty()) {
            p.add(Lembar.Pilihan(Ik.file, "Tinjau ${formatAngka(k.sementara.size)} berkas sementara") {
                tinjau("Berkas sementara", k.sementara.map { it.jalur })
            })
        }
        if (k.kosong.isNotEmpty()) {
            p.add(Lembar.Pilihan(Ik.folder, "Lihat ${formatAngka(k.kosong.size)} folder kosong") { dialogFolderKosong(k, langsungLanjut = null) })
        }
        if (p.isNotEmpty()) Lembar.menu(this, "Folder kosong dan berkas sementara", p)
    }

    /** Tombol bawah: folder kosong dikonfirmasi dulu, lalu berkas yang dipilih ditinjau di penjelajah dengan semuanya tercentang. */
    private fun tinjauPilihan(k: Keadaan) {
        val jalur = LinkedHashSet<String>()
        if ("besar" in dipilih) jalur.addAll(k.besar.map { it.jalur })
        if ("ganda" in dipilih) k.duplikat?.let { jalur.addAll(salinanBerlebih(it)) }
        if ("apk" in dipilih) jalur.addAll(k.apkTerpasang.map { it.jalur })
        if ("sisa" in dipilih) jalur.addAll(k.sementara.map { it.jalur })
        val lanjut = {
            if (jalur.isNotEmpty()) startActivity(JelajahActivity.daftar(this, "Tinjau pembersihan", jalur.toList(), true))
        }
        if ("sisa" in dipilih && k.kosong.isNotEmpty()) dialogFolderKosong(k, lanjut) else lanjut()
    }

    private fun dialogFolderKosong(k: Keadaan, langsungLanjut: (() -> Unit)?) {
        val contoh = k.kosong.take(8).joinToString("\n") { "• " + it.substringAfterLast('/') }
        val lebih = if (k.kosong.size > 8) "\n…dan ${formatAngka(k.kosong.size - 8)} lainnya" else ""
        val b = AlertDialog.Builder(this)
            .setTitle("Hapus ${formatAngka(k.kosong.size)} folder kosong?")
            .setMessage("Hanya folder yang benar-benar kosong yang dihapus. Folder bawaan seperti DCIM dan Download tidak disentuh.\n\n$contoh$lebih")
            .setPositiveButton("Hapus folder kosong") { _, _ ->
                var terhapus = 0
                for (p in k.kosong) {
                    val f = File(p)
                    // Dicek lagi saat ini: hanya hapus kalau masih kosong
                    if (f.isDirectory && f.list()?.isEmpty() == true && f.delete()) terhapus++
                }
                Ui.toast(this, "$terhapus folder kosong dihapus")
                IndeksPenyimpanan.segarkan(this)
                langsungLanjut?.invoke()
            }
        if (langsungLanjut != null) {
            b.setNeutralButton("Lewati") { _, _ -> langsungLanjut() }
            b.setNegativeButton("Batal", null)
        } else {
            b.setNegativeButton("Tutup", null)
        }
        b.show()
    }
}
