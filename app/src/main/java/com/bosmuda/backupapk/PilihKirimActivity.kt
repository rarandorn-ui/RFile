package com.bosmuda.backupapk

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File

/**
 * Layar "Pilih File" untuk Kirim Cepat. Ada lima tab: Aplikasi, Foto, Video, Musik, dan File.
 * Semua pilihan dikumpulkan di satu keranjang, lalu dikirim sekaligus lewat tombol KIRIM.
 * Aplikasi yang terpisah (split) digabung dulu jadi satu .apk sebelum dikirim.
 */
class PilihKirimActivity : ComponentActivity() {

    /** Satu item yang bisa dipilih: aplikasi, foto, video, musik, atau berkas lain. */
    private class Pilihan(
        val kunci: String,
        val nama: String,
        val ukuran: Long,
        val uri: Uri,
        val jenis: Int,
        val sumber: List<File> = emptyList(), // khusus aplikasi: semua APK-nya (base dan split)
        val paket: String = "",
    )

    /** Bagian tampilan satu sel, dipakai ulang oleh GridView. */
    private class Sel(
        val root: View,
        val gambar: ImageView?,
        val badge: TextView?,
        val nama: TextView,
        val ukur: TextView,
        val centang: TextView,
    )

    private val main = Handler(Looper.getMainLooper())

    private val keranjang = linkedMapOf<String, Pilihan>()
    private val isiTab = arrayOfNulls<List<Pilihan>>(5)
    private var isiAktif: List<Pilihan> = emptyList()
    private var tabAktif = JENIS_APLIKASI
    private var sedangKirim = false

    private val tabLabel = mutableListOf<TextView>()
    private val tabGaris = mutableListOf<View>()
    private lateinit var grid: GridView
    private lateinit var tvPesan: TextView
    private lateinit var tvStatus: TextView
    private lateinit var panelIzin: LinearLayout
    private lateinit var panelFile: LinearLayout
    private lateinit var tvFile: TextView
    private lateinit var tvRingkas: TextView
    private lateinit var btnKirim: TextView

    private val izinBaca = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        muatTab(tabAktif)
    }

    // Hasil dari layar File (PilihBerkasActivity) dalam mode kembali
    private val bukaFile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { hasil ->
        val paths = hasil.data?.getStringArrayListExtra(PilihBerkasActivity.EXTRA_HASIL).orEmpty()
        paths.forEach { path ->
            val berkas = File(path)
            tambahKeKeranjang(
                Pilihan(
                    kunci = "file:$path",
                    nama = berkas.name,
                    ukuran = berkas.length(),
                    uri = Uri.fromFile(berkas),
                    jenis = JENIS_FILE,
                )
            )
        }
        if (paths.isNotEmpty()) Toast.makeText(this, "${paths.size} berkas ditambahkan", Toast.LENGTH_SHORT).show()
        perbaruiBawah()
        if (tabAktif == JENIS_FILE) tampilkanPanelFile()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buatTampilan())
        perbaruiBawah()

        // Kalau dibuka dari menu Bagikan, berkas yang dibagikan langsung masuk keranjang
        val awal = intent.getStringArrayListExtra(EXTRA_AWAL).orEmpty()
        if (awal.isNotEmpty()) {
            Thread {
                val hasil = awal.map { pilihanDariUri(Uri.parse(it)) }
                main.post {
                    hasil.forEach { keranjang[it.kunci] = it }
                    perbaruiBawah()
                    Toast.makeText(this, "${hasil.size} berkas dari menu Bagikan sudah dipilih", Toast.LENGTH_SHORT).show()
                }
            }.start()
        }

        muatTab(JENIS_APLIKASI)
    }

    override fun onResume() {
        super.onResume()
        // Izin bisa saja baru diberikan dari layar pengaturan
        if (tabAktif != JENIS_FILE && isiTab[tabAktif] == null) muatTab(tabAktif)
    }

    // ---------- Tampilan ----------

    private fun dp(n: Int): Int = (n * resources.displayMetrics.density).toInt()

    private fun buatTampilan(): View {
        val akar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }

        // Bilah atas: panah kembali dan judul
        val bilah = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(12), dp(8))
        }
        bilah.addView(
            TextView(this).apply {
                text = "\u2190"
                textSize = 22f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#212121"))
                setOnClickListener { finish() }
            },
            LinearLayout.LayoutParams(dp(48), dp(48))
        )
        bilah.addView(
            TextView(this).apply {
                text = "Pilih File"
                textSize = 20f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#212121"))
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        akar.addView(bilah, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Deretan tab
        val deretan = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in NAMA_TAB.indices) {
            val kolom = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val label = TextView(this).apply {
                text = NAMA_TAB[i]
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, dp(10))
                setOnClickListener { muatTab(i) }
            }
            val garis = View(this)
            kolom.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            kolom.addView(garis, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)))
            deretan.addView(kolom, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            tabLabel.add(label)
            tabGaris.add(garis)
        }
        akar.addView(deretan, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        akar.addView(garisTipis(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))

        // Baris keterangan kecil (memuat, atau pesan gagal)
        tvStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#616161"))
            setPadding(dp(16), dp(6), dp(16), dp(6))
            visibility = View.GONE
        }
        akar.addView(tvStatus, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Isi tab: kisi, pesan, panel izin, atau panel File
        val isi = FrameLayout(this)
        grid = GridView(this).apply {
            horizontalSpacing = dp(2)
            verticalSpacing = dp(2)
            setPadding(dp(2), dp(4), dp(2), dp(4))
            setSelector(android.R.color.transparent)
            visibility = View.GONE
            setOnItemClickListener { _, _, posisi, _ ->
                isiAktif.getOrNull(posisi)?.let { gantiPilihan(it) }
            }
        }
        isi.addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        tvPesan = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(Color.parseColor("#757575"))
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
        }
        isi.addView(tvPesan, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        panelIzin = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
            addView(TextView(context).apply {
                text = "Untuk melihat foto, video, dan musik, RFile perlu izin akses semua file."
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#424242"))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(tombol("Beri izin").apply { setOnClickListener { mintaIzin() } }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        }
        isi.addView(panelIzin, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        panelFile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
        }
        tvFile = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#424242"))
        }
        panelFile.addView(tvFile, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panelFile.addView(
            tombol("Buka penjelajah file").apply {
                setOnClickListener {
                    bukaFile.launch(Intent(this@PilihKirimActivity, PilihBerkasActivity::class.java).putExtra(PilihBerkasActivity.EXTRA_KEMBALI, true))
                }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) }
        )
        isi.addView(panelFile, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        akar.addView(isi, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Bilah bawah: ringkasan pilihan dan tombol KIRIM
        akar.addView(garisTipis(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        val bawah = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(12), dp(8))
        }
        tvRingkas = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#212121"))
        }
        bawah.addView(tvRingkas, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        btnKirim = tombol("KIRIM").apply { setOnClickListener { kirimSekarang() } }
        bawah.addView(btnKirim, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        akar.addView(bawah, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        return akar
    }

    private fun garisTipis(): View = View(this).apply { setBackgroundColor(Color.parseColor("#E0E0E0")) }

    /** Tombol berbentuk kapsul biru, dipakai untuk BERI IZIN, buka penjelajah, dan KIRIM. */
    private fun tombol(teks: String): TextView = TextView(this).apply {
        text = teks
        textSize = 14f
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(11), dp(24), dp(11))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(6).toFloat()
            setColor(Color.parseColor("#1A73E8"))
        }
    }

    private fun segarkanTab() {
        for (i in tabLabel.indices) {
            val aktif = i == tabAktif
            tabLabel[i].setTextColor(Color.parseColor(if (aktif) "#212121" else "#757575"))
            tabGaris[i].setBackgroundColor(if (aktif) Color.parseColor("#1A73E8") else Color.TRANSPARENT)
        }
    }

    private fun sembunyikanIsi() {
        grid.visibility = View.GONE
        tvPesan.visibility = View.GONE
        panelIzin.visibility = View.GONE
        panelFile.visibility = View.GONE
    }

    private fun tampilkanPesan(teks: String) {
        sembunyikanIsi()
        tvPesan.text = teks
        tvPesan.visibility = View.VISIBLE
    }

    private fun tampilkanIzin() {
        sembunyikanIsi()
        panelIzin.visibility = View.VISIBLE
    }

    private fun tampilkanPanelFile() {
        sembunyikanIsi()
        val dariFile = keranjang.values.count { it.jenis == JENIS_FILE }
        tvFile.text = "Pilih berkas lewat penjelajah file.\n" +
            "Berkas yang dipilih langsung masuk ke keranjang." +
            if (dariFile > 0) "\n\nSudah ada $dariFile berkas dari tab File." else ""
        panelFile.visibility = View.VISIBLE
    }

    private fun tampilkan(isi: List<Pilihan>) {
        if (isi.isEmpty()) {
            tampilkanPesan("Tidak ada yang bisa ditampilkan di sini.")
            return
        }
        sembunyikanIsi()
        isiAktif = isi
        grid.numColumns = when (tabAktif) {
            JENIS_APLIKASI -> 4
            JENIS_MUSIK -> 1
            else -> 3
        }
        grid.adapter = AdapterIsi(isi)
        grid.visibility = View.VISIBLE
    }

    // ---------- Tab dan daftar isi ----------

    private fun muatTab(i: Int) {
        tabAktif = i
        segarkanTab()
        tvStatus.visibility = View.GONE

        if (i == JENIS_FILE) {
            tampilkanPanelFile()
            return
        }
        // Aplikasi tidak butuh izin penyimpanan. Foto, video, dan musik butuh.
        if (i != JENIS_APLIKASI && !punyaAkses()) {
            tampilkanIzin()
            return
        }

        val tersimpan = isiTab[i]
        if (tersimpan != null) {
            tampilkan(tersimpan)
            return
        }

        tampilkanPesan("Memuat...")
        Thread {
            val hasil = try {
                if (i == JENIS_APLIKASI) ambilAplikasi() else ambilMedia(i)
            } catch (e: Exception) {
                null
            }
            main.post {
                if (hasil != null) isiTab[i] = hasil
                if (tabAktif == i) {
                    if (hasil == null) tampilkanPesan("Daftar ini gagal dibaca. Coba buka tab lagi.")
                    else tampilkan(hasil)
                }
            }
        }.start()
    }

    private fun ambilAplikasi(): List<Pilihan> {
        val pm = packageManager
        return pm.getInstalledApplications(0)
            .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .map { info ->
                val sumber = mutableListOf(File(info.sourceDir))
                info.splitSourceDirs?.forEach { sumber.add(File(it)) }
                Pilihan(
                    kunci = "app:${info.packageName}",
                    nama = pm.getApplicationLabel(info).toString(),
                    ukuran = sumber.sumOf { it.length() },
                    uri = Uri.fromFile(sumber[0]),
                    jenis = JENIS_APLIKASI,
                    sumber = sumber,
                    paket = info.packageName,
                )
            }
            .sortedBy { it.nama.lowercase() }
    }

    private fun ambilMedia(i: Int): List<Pilihan> {
        val (koleksi, jenis) = when (i) {
            JENIS_FOTO -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to JENIS_FOTO
            JENIS_VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to JENIS_VIDEO
            else -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to JENIS_MUSIK
        }
        val proyeksi = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE)
        val hasil = mutableListOf<Pilihan>()
        contentResolver.query(koleksi, proyeksi, null, null, "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
            val iPath = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
            val iNama = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val iUkuran = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            while (c.moveToNext()) {
                val path = c.getString(iPath) ?: continue
                val berkas = File(path)
                if (!berkas.isFile) continue
                hasil.add(
                    Pilihan(
                        kunci = "media:$path",
                        nama = c.getString(iNama) ?: berkas.name,
                        ukuran = c.getLong(iUkuran),
                        uri = Uri.fromFile(berkas),
                        jenis = jenis,
                    )
                )
            }
        }
        return hasil
    }

    // ---------- Izin ----------

    private fun punyaAkses(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    private fun mintaIzin() {
        if (Build.VERSION.SDK_INT >= 30) {
            val pengaturan = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName"),
            )
            try {
                startActivity(pengaturan)
            } catch (e: ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            izinBaca.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    // ---------- Pilihan dan keranjang ----------

    private fun pilihanDariUri(uri: Uri): Pilihan {
        var nama = uri.lastPathSegment?.substringAfterLast('/') ?: "berkas"
        var ukuran = -1L
        if (uri.scheme == "file") {
            ukuran = File(uri.path ?: "").length()
        } else {
            try {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        nama = c.getString(0) ?: nama
                        ukuran = if (c.isNull(1)) -1L else c.getLong(1)
                    }
                }
            } catch (e: Exception) {
                // Nama dan ukuran cadangan dari alamat Uri tetap dipakai
            }
        }
        return Pilihan(
            kunci = uri.toString(),
            nama = nama.ifBlank { "berkas" },
            ukuran = ukuran,
            uri = uri,
            jenis = JENIS_FILE,
        )
    }

    private fun tambahKeKeranjang(p: Pilihan) {
        keranjang[p.kunci] = p
    }

    private fun gantiPilihan(p: Pilihan) {
        if (keranjang.containsKey(p.kunci)) keranjang.remove(p.kunci) else keranjang[p.kunci] = p
        (grid.adapter as? BaseAdapter)?.notifyDataSetChanged()
        perbaruiBawah()
    }

    private fun perbaruiBawah() {
        if (keranjang.isEmpty()) {
            tvRingkas.text = "Belum ada yang dipilih"
            btnKirim.text = "KIRIM"
            btnKirim.alpha = 0.4f
            btnKirim.isEnabled = false
        } else {
            val total = keranjang.values.sumOf { if (it.ukuran > 0) it.ukuran else 0L }
            tvRingkas.text = "${keranjang.size} dipilih, ${formatUkuran(total)}"
            btnKirim.text = "KIRIM (${keranjang.size})"
            btnKirim.alpha = 1f
            btnKirim.isEnabled = true
        }
    }

    // ---------- Sel ----------

    private fun buatSel(jenis: Int): Sel {
        val lebarLayar = resources.displayMetrics.widthPixels
        val nama = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#212121"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val ukur = TextView(this).apply {
            textSize = 10f
            setTextColor(Color.parseColor("#757575"))
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val centang = TextView(this).apply {
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        return when (jenis) {
            JENIS_MUSIK -> {
                val badge = TextView(this).apply {
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(10).toFloat()
                        setColor(Color.parseColor("#7E57C2"))
                    }
                }
                nama.gravity = Gravity.START
                ukur.gravity = Gravity.START
                val kolom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                kolom.addView(nama, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                kolom.addView(ukur, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                val baris = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                baris.addView(badge, LinearLayout.LayoutParams(dp(44), dp(44)))
                baris.addView(kolom, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
                baris.addView(centang, LinearLayout.LayoutParams(dp(22), dp(22)))
                Sel(baris, null, badge, nama, ukur, centang)
            }

            JENIS_APLIKASI -> {
                val lebarSel = (lebarLayar - dp(8)) / 4
                val gambar = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                val bingkai = FrameLayout(this)
                bingkai.addView(gambar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                bingkai.addView(centang, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.END))
                val kolom = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(2), dp(4), dp(2), dp(4))
                    layoutParams = AbsListView.LayoutParams(lebarSel, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                kolom.addView(bingkai, LinearLayout.LayoutParams(dp(56), dp(56)))
                kolom.addView(nama, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                kolom.addView(ukur, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                Sel(kolom, gambar, null, nama, ukur, centang)
            }

            else -> {
                // Foto dan video: kotak persegi dengan gambar penuh
                val kotak = (lebarLayar - dp(8)) / 3
                val gambar = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                val bingkai = FrameLayout(this).apply {
                    setBackgroundColor(Color.parseColor("#ECEFF1"))
                    layoutParams = AbsListView.LayoutParams(kotak, kotak)
                }
                bingkai.addView(gambar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                bingkai.addView(centang, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(4)
                    marginEnd = dp(4)
                })
                Sel(bingkai, gambar, null, nama, ukur, centang)
            }
        }.also { it.root.tag = it }
    }

    /** Gaya lingkaran centang: biru kalau dipilih, kosong kalau belum. */
    private fun gayaCentang(v: TextView, terpilih: Boolean, diAtasGambar: Boolean) {
        v.text = if (terpilih) "\u2713" else ""
        v.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(
                when {
                    terpilih -> Color.parseColor("#1A73E8")
                    diAtasGambar -> Color.parseColor("#66000000")
                    else -> Color.WHITE
                }
            )
            setStroke(
                dp(2),
                when {
                    terpilih || diAtasGambar -> Color.WHITE
                    else -> Color.parseColor("#BDBDBD")
                }
            )
        }
    }

    private fun muatGambar(gambar: ImageView, p: Pilihan) {
        gambar.tag = p.kunci
        gambar.setImageDrawable(null)
        IkonCache.ambil(
            "gambar:${p.kunci}",
            {
                when (p.jenis) {
                    JENIS_FOTO -> p.uri.path?.let { bitmapGambar(it, 200) }
                    JENIS_VIDEO -> p.uri.path?.let { bitmapVideo(it, 200) }
                    else -> try {
                        bitmapDariDrawable(packageManager.getApplicationIcon(p.paket), 96)
                    } catch (e: Exception) {
                        null
                    }
                }
            },
            { bmp -> if (gambar.tag == p.kunci) gambar.setImageBitmap(bmp) }
        )
    }

    private fun ekstensi(nama: String): String =
        nama.substringAfterLast('.', "").uppercase().take(4).ifBlank { "FILE" }

    private inner class AdapterIsi(private val isi: List<Pilihan>) : BaseAdapter() {
        override fun getCount(): Int = isi.size

        override fun getItem(posisi: Int): Any = isi[posisi]

        override fun getItemId(posisi: Int): Long = posisi.toLong()

        override fun getView(posisi: Int, convertView: View?, parent: ViewGroup?): View {
            val p = isi[posisi]
            val s = (convertView?.tag as? Sel) ?: buatSel(p.jenis)
            s.nama.text = p.nama
            s.ukur.text = if (p.ukuran >= 0) formatUkuran(p.ukuran) else ""
            s.badge?.text = ekstensi(p.nama)
            gayaCentang(
                s.centang,
                keranjang.containsKey(p.kunci),
                diAtasGambar = p.jenis == JENIS_FOTO || p.jenis == JENIS_VIDEO,
            )
            s.gambar?.let { muatGambar(it, p) }
            return s.root
        }
    }

    // ---------- Kirim ----------

    private fun kirimSekarang() {
        if (keranjang.isEmpty() || sedangKirim) return
        sedangKirim = true
        btnKirim.isEnabled = false
        tvStatus.text = "Menyiapkan ${keranjang.size} berkas..."
        tvStatus.visibility = View.VISIBLE

        val daftar = keranjang.values.toList()
        Thread {
            // Folder sementara dikosongkan dulu supaya file lama tidak ikut terkirim
            val dir = File(cacheDir, DIR_KIRIM)
            dir.deleteRecursively()
            dir.mkdirs()

            val jalur = ArrayList<String>()
            val gagal = ArrayList<String>()
            for (p in daftar) {
                main.post { tvStatus.text = "Menyiapkan ${p.nama}..." }
                try {
                    // Aplikasi diberi nama yang enak dibaca di HP penerima, bukan base.apk
                    val siap: File? = if (p.jenis == JENIS_APLIKASI) {
                        val tujuan = File(dir, namaAman(p.nama) + ".apk")
                        if (p.sumber.size == 1) {
                            p.sumber[0].copyTo(tujuan, overwrite = true)
                        } else {
                            // Split digabung jadi satu .apk supaya bisa langsung dipasang
                            GabungSplit.gabung(this@PilihKirimActivity, p.sumber, tujuan)
                        }
                    } else {
                        null
                    }
                    jalur.add(if (siap != null) Uri.fromFile(siap).toString() else p.uri.toString())
                } catch (e: Exception) {
                    gagal.add("${p.nama}: ${e.message ?: e.javaClass.simpleName}")
                }
            }

            main.post {
                if (jalur.isEmpty()) {
                    sedangKirim = false
                    btnKirim.isEnabled = true
                    tvStatus.text = "Tidak ada berkas yang bisa disiapkan.\n" + gagal.joinToString("\n")
                    return@post
                }
                if (gagal.isNotEmpty()) {
                    Toast.makeText(this, "${gagal.size} berkas gagal disiapkan", Toast.LENGTH_LONG).show()
                }
                startActivity(Intent(this, KirimCepatActivity::class.java).apply {
                    putExtra(KirimCepatActivity.EXTRA_MODE, KirimCepatActivity.MODE_KIRIM)
                    putStringArrayListExtra(KirimCepatActivity.EXTRA_JALUR, jalur)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                })
                finish()
            }
        }.start()
    }

    /** Nama berkas yang aman dipakai di sistem berkas: huruf, angka, spasi, titik, garis bawah, dan strip. */
    private fun namaAman(s: String): String =
        s.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").trim().take(60).ifBlank { "aplikasi" }

    companion object {
        const val EXTRA_AWAL = "awal"

        private const val JENIS_APLIKASI = 0
        private const val JENIS_FOTO = 1
        private const val JENIS_VIDEO = 2
        private const val JENIS_MUSIK = 3
        private const val JENIS_FILE = 4

        private val NAMA_TAB = arrayOf("APLIKASI", "FOTO", "VIDEO", "MUSIK", "FILE")
        private const val DIR_KIRIM = "kirim"
    }
}
