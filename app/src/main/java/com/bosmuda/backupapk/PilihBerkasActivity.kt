package com.bosmuda.backupapk

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.io.File

/**
 * Pemilih berkas untuk "Kirim file lain", seperti ShareIt:
 * ketuk file untuk mencentang, ketuk folder untuk masuk, lalu tekan KIRIM.
 * Bisa memilih banyak file dari beberapa folder sebelum dikirim.
 */
class PilihBerkasActivity : DasarActivity() {

    private lateinit var tvJalur: TextView
    private lateinit var panelIzin: LinearLayout
    private lateinit var list: ListView
    private lateinit var tvRingkas: TextView
    private lateinit var btnKirim: Button

    // null berarti daftar lokasi penyimpanan (Memori internal, Kartu SD)
    private var folder: File? = null
    private var lokasi: List<Pair<String, File>> = emptyList()
    private val entri = mutableListOf<Entri>()
    private val dipilih = linkedMapOf<String, File>()
    private var sudahMuat = false

    // True kalau layar ini dibuka dari "Pasang APK": hanya APK yang ditampilkan, dan tombolnya PASANG
    private var modePasang = false

    private val daftar = Daftar()

    private val izinBaca = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        perbaruiIzin()
    }

    // True kalau dibuka dari tab File di Pilih File: hasilnya dikembalikan, tidak langsung dikirim
    private var modeKembali = false

    companion object {
        const val EXTRA_PASANG = "pasang"
        const val EXTRA_KEMBALI = "kembali"
        const val EXTRA_HASIL = "hasil"
    }

    private class Entri(val file: File, val label: String, val isDir: Boolean, val lokasi: Boolean)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        modePasang = intent.getBooleanExtra(EXTRA_PASANG, false)
        modeKembali = intent.getBooleanExtra(EXTRA_KEMBALI, false)
        pasangTampilan(buatTampilan())
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                naikKeAtas()
            }
        })
        list.adapter = daftar
        list.setOnItemClickListener { _, _, posisi, _ ->
            val e = entri.getOrNull(posisi) ?: return@setOnItemClickListener
            when {
                e.isDir -> {
                    folder = e.file
                    muatIsi()
                }
                else -> gantiPilihan(e.file)
            }
        }
        btnKirim.setOnClickListener { kirimPilihan() }
        perbaruiBawah()
    }

    override fun onResume() {
        super.onResume()
        perbaruiIzin()
    }

    // ---------- Izin akses berkas ----------

    private fun punyaAkses(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    private fun perbaruiIzin() {
        if (punyaAkses()) {
            panelIzin.visibility = View.GONE
            if (!sudahMuat) {
                sudahMuat = true
                muatIsi()
            }
        } else {
            panelIzin.visibility = View.VISIBLE
            sudahMuat = false
        }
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

    // ---------- Isi folder ----------

    private fun lokasiPenyimpanan(): List<Pair<String, File>> {
        val hasil = mutableListOf<Pair<String, File>>()
        val utama = Environment.getExternalStorageDirectory()
        hasil.add("Memori internal" to utama)
        getExternalFilesDirs(null).filterNotNull().forEach { dir ->
            // Dari .../Android/data/paket/files dicari akar kartu SD-nya
            val akar = File(dir.absolutePath.substringBefore("/Android/"))
            val sudahAda = hasil.any { it.second.canonicalPath == akar.canonicalPath }
            if (akar.exists() && !sudahAda) hasil.add("Kartu SD" to akar)
        }
        return hasil
    }

    private fun muatIsi() {
        val f = folder
        entri.clear()
        if (f == null) {
            lokasi = lokasiPenyimpanan()
            lokasi.forEach { (nama, file) -> entri.add(Entri(file, nama, true, true)) }
            tvJalur.text = "Pilih lokasi penyimpanan"
        } else {
            val isi = f.listFiles()
            if (isi == null) {
                tvJalur.text = "${f.absolutePath}\nFolder ini tidak bisa dibuka"
            } else {
                tvJalur.text = f.absolutePath
                isi.filter { !it.name.startsWith(".") }
                    .filter { !modePasang || it.isDirectory || it.name.endsWith(".apk", ignoreCase = true) }
                    .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
                    .forEach { entri.add(Entri(it, it.name, it.isDirectory, false)) }
            }
        }
        daftar.notifyDataSetChanged()
        list.setSelection(0)
    }

    private fun naikKeAtas() {
        val f = folder
        if (f == null) {
            finish()
            return
        }
        val induk = f.parentFile
        val adalahLokasi = lokasi.any { it.second.canonicalPath == f.canonicalPath }
        folder = if (adalahLokasi || induk == null) null else induk
        muatIsi()
    }

    // ---------- Pilihan ----------

    private fun gantiPilihan(file: File) {
        if (dipilih.containsKey(file.path)) {
            dipilih.remove(file.path)
        } else {
            dipilih[file.path] = file
        }
        daftar.notifyDataSetChanged()
        perbaruiBawah()
    }

    private fun perbaruiBawah() {
        if (dipilih.isEmpty()) {
            tvRingkas.text = "Belum ada yang dipilih"
            btnKirim.text = labelTombol()
            btnKirim.isEnabled = false
        } else {
            val total = dipilih.values.sumOf { it.length() }
            tvRingkas.text = "${dipilih.size} dipilih, total ${formatUkuran(total)}"
            btnKirim.text = labelTombol() + " (${dipilih.size})"
            btnKirim.isEnabled = true
        }
    }

    private fun labelTombol(): String = when {
        modePasang -> "PASANG"
        modeKembali -> "PILIH"
        else -> "KIRIM"
    }

    private fun kirimPilihan() {
        if (dipilih.isEmpty()) return
        if (modeKembali) {
            // Dari tab File di Pilih File: kembalikan daftar path, lalu layar pemanggil yang mengirim
            setResult(
                RESULT_OK,
                Intent().putStringArrayListExtra(EXTRA_HASIL, ArrayList(dipilih.values.map { it.absolutePath }))
            )
            finish()
            return
        }
        if (modePasang) {
            startActivity(Intent(this, PasangApkActivity::class.java).apply {
                putStringArrayListExtra(
                    PasangApkActivity.EXTRA_BERKAS,
                    ArrayList(dipilih.values.map { it.absolutePath }),
                )
            })
            finish()
            return
        }
        startActivity(Intent(this, KirimCepatActivity::class.java).apply {
            putExtra(KirimCepatActivity.EXTRA_MODE, KirimCepatActivity.MODE_KIRIM)
            putStringArrayListExtra(
                KirimCepatActivity.EXTRA_JALUR,
                ArrayList(dipilih.values.map { Uri.fromFile(it).toString() }),
            )
        })
        finish()
    }

    private fun formatUkuran(b: Long): String = when {
        b < 1024L -> "$b B"
        b < 1024L * 1024 -> "%.1f KB".format(b / 1024.0)
        b < 1024L * 1024 * 1024 -> "%.1f MB".format(b / 1048576.0)
        else -> "%.2f GB".format(b / 1073741824.0)
    }

    // ---------- Tampilan ----------

    private fun dp(n: Int): Int = (n * resources.displayMetrics.density).toInt()

    private fun buatTampilan(): View {
        val akar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Judul di header RFile. Tombol kembali naik satu tingkat, sama seperti tombol Kembali di HP.
        val kepala = KepalaLayar(this) { naikKeAtas() }
        kepala.judul.text = if (modePasang) "Pilih APK untuk dipasang" else "Pilih file"
        akar.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        tvJalur = Ui.teks(this, "", 12f, cTeks2).apply { setPadding(dp(16), dp(2), dp(16), dp(6)) }
        akar.addView(tvJalur)

        panelIzin = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.panel(this@PilihBerkasActivity, cPanel, cEmas, 12)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            visibility = View.GONE
            addView(
                Ui.teks(this@PilihBerkasActivity, "Untuk melihat file di HP, RFile perlu izin akses semua file. Setelah diizinkan, kembali ke sini.", 13f, cTeks2)
                    .apply { setLineSpacing(0f, 1.15f) },
            )
            addView(
                Ui.tombol(this@PilihBerkasActivity, "Izinkan akses file", GayaTombol.EMAS) { mintaIzin() },
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(12) },
            )
        }
        akar.addView(panelIzin, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { setMargins(dp(16), dp(8), dp(16), 0) })

        list = ListView(this).apply {
            choiceMode = ListView.CHOICE_MODE_NONE
            divider = null
            selector = android.graphics.drawable.ColorDrawable(0)
        }
        akar.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bawah = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(cPanel)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        tvRingkas = Ui.teks(this, "", 14f, cTeks)
        bawah.addView(tvRingkas, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        btnKirim = Button(this).apply {
            text = "KIRIM"
            gayaUtama()
            isAllCaps = true
        }
        bawah.addView(btnKirim)
        akar.addView(bawah)

        return akar
    }

    /** Satu baris daftar: ikon (gambar, video, APK, atau lencana jenis), kotak centang untuk berkas, panah untuk folder. */
    private class Pegangan(ctx: Context) {
        val baris = LinearLayout(ctx)
        val cb = CheckBox(ctx)
        val kotakIkon = FrameLayout(ctx)
        val lencana = TextView(ctx)
        val gambar = ImageView(ctx)
        val nama = TextView(ctx)
        val ket = TextView(ctx)
        val panah = TextView(ctx)

        init {
            val d = ctx.resources.displayMetrics.density
            fun px(n: Int) = (n * d).toInt()
            val ukuranIkon = px(48)
            baris.orientation = LinearLayout.HORIZONTAL
            baris.gravity = Gravity.CENTER_VERTICAL
            baris.setPadding(px(12), px(10), px(12), px(10))
            cb.isClickable = false
            cb.isFocusable = false
            baris.addView(cb)

            lencana.gravity = Gravity.CENTER
            lencana.textSize = 11f
            lencana.setTextColor(0xFFFFFFFF.toInt())
            lencana.setTypeface(null, Typeface.BOLD)
            kotakIkon.addView(lencana, FrameLayout.LayoutParams(ukuranIkon, ukuranIkon))
            gambar.scaleType = ImageView.ScaleType.CENTER_CROP
            gambar.visibility = View.GONE
            kotakIkon.addView(gambar, FrameLayout.LayoutParams(ukuranIkon, ukuranIkon))
            baris.addView(kotakIkon, LinearLayout.LayoutParams(ukuranIkon, ukuranIkon).apply { marginStart = px(8) })

            val kolom = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            nama.textSize = 15f
            nama.setTextColor(ctx.cTeks)
            nama.maxLines = 1
            nama.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            ket.textSize = 12f
            ket.setTextColor(ctx.cTeks2)
            kolom.addView(nama)
            kolom.addView(ket)
            baris.addView(kolom, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = px(12)
            })

            panah.text = "\u203A"
            panah.textSize = 20f
            panah.setTextColor(ctx.cTeks3)
            baris.addView(panah)
        }
    }

    private fun pasangLencana(p: Pegangan, teks: String, warna: Int) {
        p.lencana.text = teks
        p.lencana.setBackgroundColor(warna)
    }

    private fun muatGambar(p: Pegangan, file: File, ext: String) {
        val kunci = "f:${file.path}"
        p.gambar.tag = kunci
        IkonCache.ambil(kunci, {
            when {
                ext in EXT_GAMBAR -> bitmapGambar(file.path, 96)
                ext in EXT_VIDEO -> bitmapVideo(file.path, 96)
                else -> bitmapApk(packageManager, file.path, 96)
            }
        }) { bmp ->
            if (p.gambar.tag == kunci) {
                p.gambar.setImageBitmap(bmp)
                p.gambar.visibility = View.VISIBLE
            }
        }
    }

    private inner class Daftar : BaseAdapter() {
        override fun getCount(): Int = entri.size
        override fun getItem(posisi: Int): Any = entri[posisi]
        override fun getItemId(posisi: Int): Long = posisi.toLong()

        override fun getView(posisi: Int, convert: View?, parent: ViewGroup?): View {
            val e = entri[posisi]
            val p = (convert?.tag as? Pegangan) ?: Pegangan(this@PilihBerkasActivity).also { it.baris.tag = it }
            p.nama.text = e.label
            p.gambar.setImageDrawable(null)
            p.gambar.visibility = View.GONE
            p.gambar.tag = null
            when {
                e.lokasi -> {
                    p.ket.text = "Lokasi penyimpanan"
                    pasangLencana(p, "DIR", 0xFF1A73E8.toInt())
                    p.cb.visibility = View.INVISIBLE
                    p.panah.visibility = View.VISIBLE
                }
                e.isDir -> {
                    p.ket.text = "Folder"
                    pasangLencana(p, "DIR", 0xFFE0A100.toInt())
                    p.cb.visibility = View.INVISIBLE
                    p.panah.visibility = View.VISIBLE
                }
                else -> {
                    val ext = e.file.name.substringAfterLast('.', "").lowercase()
                    p.ket.text = formatUkuran(e.file.length())
                    p.cb.visibility = View.VISIBLE
                    p.cb.isChecked = dipilih.containsKey(e.file.path)
                    p.panah.visibility = View.INVISIBLE
                    when {
                        ext in EXT_GAMBAR -> {
                            pasangLencana(p, "IMG", 0xFF43A047.toInt())
                            muatGambar(p, e.file, ext)
                        }
                        ext in EXT_VIDEO -> {
                            pasangLencana(p, "VID", 0xFFE53935.toInt())
                            muatGambar(p, e.file, ext)
                        }
                        ext == "apk" -> {
                            pasangLencana(p, "APK", 0xFF00897B.toInt())
                            muatGambar(p, e.file, ext)
                        }
                        ext in EXT_MUSIK -> pasangLencana(p, ext.uppercase(), 0xFF8E24AA.toInt())
                        else -> pasangLencana(p, if (ext.isEmpty()) "FILE" else ext.take(4).uppercase(), 0xFF757575.toInt())
                    }
                }
            }
            return p.baris
        }
    }
}

private val EXT_GAMBAR = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
private val EXT_VIDEO = setOf("mp4", "mkv", "3gp", "webm", "mov", "avi")
private val EXT_MUSIK = setOf("mp3", "m4a", "wav", "ogg", "flac", "aac")
