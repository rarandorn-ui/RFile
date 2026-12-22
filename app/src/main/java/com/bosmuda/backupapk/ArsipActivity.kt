package com.bosmuda.backupapk

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/** Dialog "Buat arsip" dari berkas dan folder yang dipilih. */
object BuatArsip {

    /** Ukuran satu bagian kalau "Pisah per 100 MB" dicentang. */
    private const val UKURAN_BAGIAN = 100L * 1024 * 1024

    /** Format yang bisa dibuat, urut seperti di enum: ZIP, 7z, TAR, TAR.GZ, TAR.BZ2, TAR.XZ, TAR.LZ4, TAR.ZST. */
    private val FORMAT_DIBUAT: List<FormatArsip> = FormatArsip.values().filter { it.bisaDibuat }

    fun tampil(act: Activity, sumber: List<File>, tujuan: File, selesai: () -> Unit) {
        val namaAwal = if (sumber.size == 1) sumber[0].name.substringBeforeLast('.', sumber[0].name) else "Arsip"
        var format = FormatArsip.ZIP
        Lembar.tampil(act, "Buat arsip dari ${sumber.size} item") { kolom, tutup ->
            val nama = Ui.isian(act, "Nama arsip", namaAwal)
            kolom.addView(nama, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

            val baris = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
            val sandi = Ui.isian(act, "Kata sandi (boleh dikosongkan)", sandi = true)
            val ulang = Ui.isian(act, "Ulangi kata sandi", sandi = true)
            val catatan = Ui.teks(act, "", 12.5f, act.cTeks2).apply { setLineSpacing(0f, 1.15f) }
            val akhiran = Ui.teks(act, "", 12.5f, act.cTeks3)
            val pisah = CheckBox(act).apply {
                text = "Pisah per 100 MB"
                textSize = 14f
                setTextColor(act.cTeks)
                buttonTintList = ColorStateList.valueOf(act.cAksen)
            }
            val catatanPisah = Ui.teks(
                act,
                "Pisah membuat bagian .001, .002, dan seterusnya. Arsip yang lebih kecil dari 100 MB tetap jadi satu bagian .001.",
                12f,
                act.cTeks3,
            ).apply { setLineSpacing(0f, 1.15f) }
            val hapusAsli = CheckBox(act).apply {
                text = "Hapus file asli setelah berhasil"
                textSize = 14f
                setTextColor(act.cTeks)
                buttonTintList = ColorStateList.valueOf(act.cAksen)
            }

            fun teksHasil(): String {
                val dasar = nama.text.toString().trim().ifEmpty { namaAwal }
                val akhir = if (pisah.isChecked) "${format.akhiran}.001, .002, dan seterusnya" else format.akhiran
                return "Hasil: $dasar$akhir"
            }

            fun perbarui() {
                baris.removeAllViews()
                for (f in FORMAT_DIBUAT) {
                    baris.addView(
                        Ui.chip(act, f.label, f == format) { format = f; perbarui() },
                        LinearLayout.LayoutParams(Ui.BUNGKUS, act.dp(32)).apply { marginEnd = act.dp(8) },
                    )
                }
                val zip = format == FormatArsip.ZIP
                sandi.visibility = if (zip) View.VISIBLE else View.GONE
                ulang.visibility = if (zip && sandi.text.isNotEmpty()) View.VISIBLE else View.GONE
                catatan.text = penjelasan(format)
                akhiran.text = teksHasil()
            }
            sandi.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    ulang.visibility = if (format == FormatArsip.ZIP && !s.isNullOrEmpty()) View.VISIBLE else View.GONE
                }
            })
            nama.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    akhiran.text = teksHasil()
                }
            })

            kolom.addView(Ui.teks(act, "Format", 13f, act.cTeks2), LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(14) })
            kolom.addView(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; addView(baris) }, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(8) })
            kolom.addView(sandi, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(12) })
            kolom.addView(ulang, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(8) })
            kolom.addView(catatan, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(10) })
            kolom.addView(akhiran, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(6) })
            kolom.addView(pisah, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(14) })
            kolom.addView(catatanPisah, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(2) })
            kolom.addView(hapusAsli, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(8) })
            pisah.setOnCheckedChangeListener { _, _ -> perbarui() }
            perbarui()

            kolom.addView(
                Ui.tombol(act, "Buat arsip", GayaTombol.UTAMA, Ik.archive) {
                    val n = nama.text.toString().trim().ifEmpty { namaAwal }
                    OperasiBerkas.periksaNama(n)?.let { Ui.toastPanjang(act, it); return@tombol }
                    var kataSandi: CharArray? = null
                    if (format == FormatArsip.ZIP && sandi.text.isNotEmpty()) {
                        if (sandi.text.toString() != ulang.text.toString()) {
                            Ui.toastPanjang(act, "Kata sandi dan ulangannya tidak sama")
                            return@tombol
                        }
                        kataSandi = sandi.text.toString().toCharArray()
                    }
                    val hasil = OperasiBerkas.namaBebas(tujuan, n + format.akhiran)
                    // Bagian yang sudah ada tidak boleh tertimpa diam-diam oleh Pisah
                    if (pisah.isChecked && File(hasil.parentFile, hasil.name + ".001").exists()) {
                        Ui.toastPanjang(act, "Sudah ada ${hasil.name}.001 di folder ini. Ganti nama arsip dulu.")
                        return@tombol
                    }
                    val mauPisah = pisah.isChecked
                    val mauHapus = hapusAsli.isChecked
                    val mulai = {
                        tutup()
                        jalankan(act, format, sumber, hasil, kataSandi, mauPisah, mauHapus, selesai)
                    }
                    if (mauHapus) {
                        Ui.tanyaYa(
                            act,
                            "Pindahkan berkas asli?",
                            "${sumber.size} item asli akan dipindah ke Sampah setelah arsip dibuat" +
                                (if (mauPisah) " dan dipotong" else "") +
                                ". Yang gagal dipindah akan dilaporkan. Berkas di Sampah bisa dipulihkan.",
                            "Pindahkan",
                        ) { mulai() }
                    } else {
                        mulai()
                    }
                },
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(16) },
            )
        }
    }

    private fun penjelasan(f: FormatArsip): String = when (f) {
        FormatArsip.ZIP -> "ZIP paling umum dan bisa dibuka di banyak aplikasi. Kalau diberi kata sandi, isinya dienkripsi AES-256, tapi nama berkas tetap terlihat. Pengelola ZIP bawaan Windows biasanya tidak bisa membuka ZIP terenkripsi. Kata sandi yang lupa tidak bisa dipulihkan."
        FormatArsip.SEVENZ -> "7z memampatkan paling kecil, tapi lebih lambat. Belum bisa diberi kata sandi."
        FormatArsip.TAR -> "TAR hanya menggabungkan berkas tanpa memampatkan."
        FormatArsip.TARGZ -> "TAR.GZ menggabungkan lalu memampatkan. Umum di Linux. Belum bisa diberi kata sandi."
        FormatArsip.TARBZ2 -> "TAR.BZ2 menggabungkan lalu memampatkan dengan BZip2. Biasanya lebih kecil dari TAR.GZ, tapi lebih lambat. Belum bisa diberi kata sandi."
        FormatArsip.TARXZ -> "TAR.XZ menggabungkan lalu memampatkan dengan XZ. Ukurannya kecil, tapi pembuatannya butuh waktu dan memori lebih besar. Belum bisa diberi kata sandi."
        FormatArsip.TARLZ4 -> "TAR.LZ4 menggabungkan lalu memampatkan dengan LZ4. Sangat cepat, tapi ukuran hasilnya biasanya lebih besar. Belum bisa diberi kata sandi."
        FormatArsip.TARZST -> "TAR.ZST menggabungkan lalu memampatkan dengan Zstandard. Cepat dengan ukuran kecil, tapi belum semua aplikasi bisa membukanya. Belum bisa diberi kata sandi."
        else -> "Format ini hanya bisa dibuka."
    }

    private fun jalankan(
        act: Activity,
        format: FormatArsip,
        sumber: List<File>,
        hasil: File,
        sandi: CharArray?,
        pisah: Boolean,
        hapusAsli: Boolean,
        selesai: () -> Unit,
    ) {
        val k = Kemajuan()
        val dialog = DialogKerja(act, "Membuat ${hasil.name}", k)
        dialog.tampil()
        val utama = Handler(Looper.getMainLooper())
        Executors.newSingleThreadExecutor().execute {
            var galat: String? = null
            var dibatalkan = false
            var arsipJadi = false
            var bagian: List<File> = emptyList()
            var pindah: HasilOperasi? = null
            try {
                val h = ArsipEngine.buat(format, sumber, hasil, sandi, k)
                if (h.dibatalkan) {
                    dibatalkan = true
                } else {
                    arsipJadi = true
                    // Berkas asli hanya disentuh setelah arsip dan pemisahan benar-benar selesai
                    if (pisah) {
                        k.byteSelesai = 0L
                        k.nama = "Memotong ${hasil.name} per 100 MB"
                        bagian = ArsipEngine.pisah(hasil, UKURAN_BAGIAN, k)
                    }
                    if (hapusAsli) {
                        k.nama = "Memindahkan berkas asli ke Sampah"
                        pindah = Sampah.pindahkan(act, sumber)
                    }
                }
            } catch (e: GagalOperasi) {
                galat = e.message
            } catch (e: Throwable) {
                if (k.batal) dibatalkan = true else galat = e.message ?: "Arsip gagal dibuat"
            } finally {
                sandi?.fill('\u0000')
            }
            utama.post {
                dialog.tutup()
                when {
                    galat != null -> {
                        val awal = if (arsipJadi) "${hasil.name} sudah dibuat, tapi langkah berikutnya gagal.\n\n" else ""
                        AlertDialog.Builder(act)
                            .setTitle("Arsip gagal dibuat")
                            .setMessage(awal + galat)
                            .setPositiveButton("Mengerti", null)
                            .show()
                    }
                    dibatalkan -> Ui.toast(act, if (hasil.isFile) "Dibatalkan, ${hasil.name} tetap ada" else "Dibatalkan")
                    else -> {
                        val ringkas = if (bagian.isNotEmpty()) {
                            "${hasil.name} dipotong jadi ${bagian.size} bagian"
                        } else {
                            "${hasil.name} dibuat (${formatUkuran(hasil.length())})"
                        }
                        val gagalPindah = pindah?.gagal.orEmpty()
                        if (gagalPindah.isNotEmpty()) {
                            AlertDialog.Builder(act)
                                .setTitle("Arsip sudah dibuat")
                                .setMessage("$ringkas.\n\nBerkas asli yang tidak bisa dipindah ke Sampah:\n" + gagalPindah.take(5).joinToString("\n"))
                                .setPositiveButton("Mengerti", null)
                                .show()
                        } else {
                            val tambahan = if (pindah != null) ". Berkas asli dipindah ke Sampah" else ""
                            Ui.toastPanjang(act, ringkas + tambahan)
                        }
                    }
                }
                selesai()
            }
        }
    }
}

/** Isi arsip: lihat, ekstrak semua atau sebagian, pratinjau, ubah isi, pasang APK, salin OBB, dan buka dari aplikasi lain. */
class ArsipActivity : DasarActivity() {

    companion object {
        const val EXTRA_JALUR = "jalur"
        private const val KUNCI_ARSIP = "arsip"
        private const val KUNCI_FOLDER_LUAR = "folderLuar"
        private const val UMUR_PASANG_MS = 60L * 60 * 1000
        /** Akhiran bagian pisahan: .001, .002, dan seterusnya. */
        private val POLA_BAGIAN_LUAR = Regex("\\.\\d{3}$")
        /** Pola nama OBB dari Play: main.<versi>.<paket>.obb (atau patch). */
        private val POLA_OBB = Regex(
            "(main|patch)\\.(\\d+)\\.([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+)\\.obb",
            RegexOption.IGNORE_CASE,
        )
    }

    private val utama = Handler(Looper.getMainLooper())
    private val pekerja = Executors.newSingleThreadExecutor()

    private lateinit var arsip: File
    /** Folder salinan di cache, kalau arsip disalin dari aplikasi lain. Dihapus saat layar ditutup. */
    private var folderLuar: File? = null
    private var sandi: CharArray? = null
    private var entri: List<EntriArsip> = emptyList()
    private var sedangMemuat = true
    private var dalam: String = ""
    private var tampil: List<ItemBerkas> = emptyList()
    private val dipilih = LinkedHashSet<String>()

    private lateinit var kepala: KepalaLayar
    private lateinit var barisJalur: LinearLayout
    private lateinit var gulungJalur: HorizontalScrollView
    private lateinit var daftarView: ListView
    private lateinit var teksStatus: TextView
    private lateinit var bawah: LinearLayout
    private lateinit var adapter: Daftar

    private val pilihTujuan = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val jalur = r.data?.getStringExtra(JelajahActivity.EXTRA_JALUR)
        if (r.resultCode == Activity.RESULT_OK && jalur != null) mulaiEkstrak(File(jalur), false)
    }

    private val pilihBerkasTambah = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val daftar = r.data?.getStringArrayListExtra(PilihBerkasActivity.EXTRA_HASIL).orEmpty()
        val berkas = daftar.map { File(it) }.filter { it.isFile }
        if (r.resultCode == Activity.RESULT_OK && berkas.isNotEmpty()) tambahBerkas(berkas)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val jalur = intent.getStringExtra(EXTRA_JALUR)
        // Dibuka dari aplikasi lain lewat "Buka dengan": tanpa EXTRA_JALUR, alamatnya ada di data intent
        val uriLuar = intent.data?.takeIf { jalur == null && intent.action == Intent.ACTION_VIEW }
        val tersimpan = savedInstanceState?.getString(KUNCI_ARSIP)?.let { File(it) }?.takeIf { it.isFile }
        val berkas = tersimpan ?: jalur?.let { File(it) }?.takeIf { it.isFile }
        if (berkas == null && uriLuar == null) {
            Ui.toast(this, "Arsip tidak ditemukan")
            finish()
            return
        }
        if (berkas != null) {
            arsip = berkas
            if (tersimpan != null) folderLuar = savedInstanceState?.getString(KUNCI_FOLDER_LUAR)?.let { File(it) }
        }
        bersihkanPratinjau()
        buatTampilan()
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    kembali()
                }
            },
        )
        if (berkas != null) {
            kepala.judul.text = arsip.name
            muat()
        } else if (uriLuar != null) {
            bukaDariLuar(uriLuar)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::arsip.isInitialized) outState.putString(KUNCI_ARSIP, arsip.path)
        folderLuar?.let { outState.putString(KUNCI_FOLDER_LUAR, it.path) }
    }

    override fun onDestroy() {
        super.onDestroy()
        sandi?.fill('\u0000')
        pekerja.shutdownNow()
        bersihkanPratinjau()
        if (isFinishing) folderLuar?.deleteRecursively()
    }

    private fun bersihkanPratinjau() {
        try {
            File(cacheDir, "pratinjau").deleteRecursively()
        } catch (e: Exception) {
            // Tidak penting
        }
    }

    private fun buatTampilan() {
        val akar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        kepala = KepalaLayar(this) { kembali() }
        kepala.judul.text = if (::arsip.isInitialized) arsip.name else "Arsip"
        kepala.sub.text = "Membuka…"
        akar.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        barisJalur = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(6), dp(16), dp(6)) }
        gulungJalur = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(barisJalur) }
        akar.addView(gulungJalur, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        val area = FrameLayout(this)
        adapter = Daftar()
        daftarView = ListView(this).apply {
            divider = null
            dividerHeight = 0
            selector = android.graphics.drawable.ColorDrawable(0)
            adapter = this@ArsipActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> tampil.getOrNull(pos)?.let { ketuk(it) } }
            setOnItemLongClickListener { _, _, pos, _ -> tampil.getOrNull(pos)?.let { gantiPilihan(it) }; true }
        }
        area.addView(daftarView, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))
        teksStatus = Ui.teks(this, "", 14f, cTeks2).apply {
            gravity = Gravity.CENTER
            setPadding(dp(32), 0, dp(32), 0)
            setLineSpacing(0f, 1.15f)
        }
        area.addView(teksStatus, FrameLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS, Gravity.CENTER))
        akar.addView(area, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))

        bawah = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(cPanel)
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        akar.addView(bawah, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        pasangTampilan(akar)
        perbaruiBawah()
    }

    // ---------- Buka dari aplikasi lain ----------

    /** Membuka arsip yang dikirim aplikasi lain. Berkas biasa disalin ke cache dulu. Bagian (.001) digabung. */
    private fun bukaDariLuar(uri: Uri) {
        sedangMemuat = true
        teksStatus.visibility = View.VISIBLE
        teksStatus.text = "Menyiapkan arsip…"
        val folder = File(cacheDir, "buka_luar/${System.nanoTime()}")
        folderLuar = folder
        pekerja.execute {
            var hasil: File? = null
            var pesan: String? = null
            try {
                hasil = siapkanDariLuar(uri, folder)
            } catch (e: GagalOperasi) {
                pesan = e.message
            } catch (e: SecurityException) {
                pesan = "Aplikasi pengirim tidak memberi izin membaca arsip ini"
            } catch (e: Throwable) {
                pesan = e.message ?: "Arsip tidak bisa disiapkan"
            }
            utama.post {
                if (isFinishing || isDestroyed) {
                    // Layar sudah ditutup atau diputar saat salinan selesai: salinannya tidak dipakai lagi
                    folder.deleteRecursively()
                    return@post
                }
                if (hasil != null) {
                    arsip = hasil
                    kepala.judul.text = arsip.name
                    muat()
                } else {
                    sedangMemuat = false
                    teksStatus.visibility = View.VISIBLE
                    teksStatus.text = pesan ?: "Arsip tidak bisa dibuka"
                    kepala.sub.text = "Gagal dibuka"
                }
            }
        }
    }

    /** Dipanggil di latar belakang. Mengembalikan berkas arsip yang siap dibaca. */
    private fun siapkanDariLuar(uri: Uri, folder: File): File {
        val (nama, ukuran) = infoDari(uri)
        val bagian = POLA_BAGIAN_LUAR.containsMatchIn(nama)
        val dasar = if (bagian) nama.dropLast(4) else nama
        if (!ArsipEngine.bisaDibuka(dasar)) throw GagalOperasi("Format \"$nama\" belum didukung")
        val nyata = jalurNyata(uri, nama)
        if (uri.scheme == "file") {
            val asli = nyata ?: throw GagalOperasi("Arsip tidak ditemukan")
            return if (bagian) ArsipEngine.siapkanBagian(asli, folder) else asli
        }
        if (bagian) {
            // Bagian lain tidak ikut tersalin, jadi hanya bisa digabung kalau path aslinya diketahui
            val asli = nyata ?: throw GagalOperasi(
                "Bagian arsip ini tidak bisa digabung dari sini. Salin semua bagiannya ke penyimpanan dulu, lalu buka bagian .001 dari sana.",
            )
            return ArsipEngine.siapkanBagian(asli, folder)
        }
        return salinKeCache(uri, nama, ukuran, folder)
    }

    /** Nama dan ukuran berkas dari penyedia lain. Ukuran -1 kalau tidak diketahui. */
    private fun infoDari(uri: Uri): Pair<String, Long> {
        var nama: String? = null
        var ukuran = -1L
        if (uri.scheme == "content") {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    nama = c.getString(0)
                    if (!c.isNull(1)) ukuran = c.getLong(1)
                }
            }
        }
        val cadangan = uri.lastPathSegment?.substringAfterLast('/')
        return Pair(nama?.takeIf { it.isNotBlank() } ?: cadangan?.takeIf { it.isNotBlank() } ?: "arsip", ukuran)
    }

    /** Path asli berkas di penyimpanan utama kalau bisa ditemukan. Dipakai supaya bagian lain di folder yang sama ikut terbaca. */
    private fun jalurNyata(uri: Uri, nama: String): File? {
        if (uri.scheme == "file") return uri.path?.let { File(it) }?.takeIf { it.isFile }
        if (uri.authority != "com.android.externalstorage.documents") return null
        val id = try {
            DocumentsContract.getDocumentId(uri)
        } catch (e: IllegalArgumentException) {
            return null
        }
        val pemisah = id.indexOf(':')
        if (pemisah < 0 || id.substring(0, pemisah) != "primary") return null
        return File(Environment.getExternalStorageDirectory(), id.substring(pemisah + 1))
            .takeIf { it.isFile && it.name == nama }
    }

    /** Menyalin berkas dari penyedia lain ke cache. Salinan yang gagal di tengah jalan dihapus. */
    private fun salinKeCache(uri: Uri, nama: String, ukuran: Long, folder: File): File {
        if (ukuran > cacheDir.usableSpace) {
            throw GagalOperasi("Ruang tidak cukup untuk menyalin arsip. Perlu sekitar ${formatUkuran(ukuran)}")
        }
        val aman = nama.replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { "arsip" }
        folder.mkdirs()
        val masuk = contentResolver.openInputStream(uri) ?: throw GagalOperasi("Arsip tidak bisa dibaca dari aplikasi pengirim")
        val tujuan = File(folder, aman)
        try {
            masuk.use { m -> tujuan.outputStream().use { keluar -> m.copyTo(keluar) } }
        } catch (e: IOException) {
            tujuan.delete()
            throw GagalOperasi("Arsip tidak bisa disalin: ${e.message ?: "tidak diketahui"}")
        }
        return tujuan
    }

    // ---------- Memuat ----------

    private fun muat() {
        sedangMemuat = true
        teksStatus.visibility = View.VISIBLE
        teksStatus.text = "Membaca isi arsip…"
        val s = sandi
        pekerja.execute {
            var hasil: List<EntriArsip>? = null
            var pesan: String? = null
            var perluSandi = false
            var salah = false
            try {
                hasil = ArsipEngine.daftar(arsip, s)
            } catch (e: SandiDiperlukan) {
                perluSandi = true
            } catch (e: SandiSalah) {
                perluSandi = true
                salah = true
            } catch (e: ArsipRusak) {
                pesan = e.message
            } catch (e: Throwable) {
                pesan = e.message ?: "Arsip tidak bisa dibaca"
            }
            utama.post {
                if (isFinishing) return@post
                sedangMemuat = false
                when {
                    hasil != null -> {
                        entri = hasil
                        susunTingkat()
                    }
                    perluSandi -> mintaSandi(salah) { muat() }
                    else -> {
                        teksStatus.text = pesan ?: "Arsip tidak bisa dibaca"
                        kepala.sub.text = "Gagal dibuka"
                    }
                }
            }
        }
    }

    private fun mintaSandi(salah: Boolean, lanjut: () -> Unit) {
        Ui.tanyaTeks(
            this, if (salah) "Kata sandi salah" else "Arsip ini dikunci",
            "", "Kata sandi", "Buka", sandi = true,
        ) { teks ->
            sandi?.fill('\u0000')
            sandi = if (teks.isEmpty()) null else teks.toCharArray()
            if (sandi == null) {
                teksStatus.text = "Arsip ini butuh kata sandi."
                kepala.sub.text = "Terkunci"
            } else {
                lanjut()
            }
        }
        teksStatus.text = "Arsip ini butuh kata sandi."
        kepala.sub.text = "Terkunci"
    }

    /** Menampilkan isi satu tingkat folder di dalam arsip. */
    private fun susunTingkat() {
        val awalan = if (dalam.isEmpty()) "" else "$dalam/"
        val folderTampak = LinkedHashMap<String, Long>()
        val langsung = ArrayList<ItemBerkas>()
        for (e in entri) {
            if (!e.nama.startsWith(awalan) || e.nama == dalam) continue
            val sisa = e.nama.removePrefix(awalan)
            val garis = sisa.indexOf('/')
            if (garis >= 0) {
                folderTampak[sisa.substring(0, garis)] = (folderTampak[sisa.substring(0, garis)] ?: 0L) + (if (e.folder) 0L else e.ukuran)
            } else if (e.folder) {
                folderTampak.putIfAbsent(sisa, 0L)
            } else {
                langsung.add(
                    ItemBerkas(File(awalan + sisa), false, e.ukuran, e.ubah, Kategori.dari(sisa), -1, null, true),
                )
            }
        }
        val daftarFolder = folderTampak.map { (n, u) -> ItemBerkas(File(awalan + n), true, u, 0L, Kategori.LAIN, -1, null, true) }
        tampil = daftarFolder.sortedBy { it.nama.lowercase() } + langsung.sortedBy { it.nama.lowercase() }
        dipilih.retainAll(tampil.map { it.jalur }.toSet())
        adapter.notifyDataSetChanged()
        teksStatus.visibility = if (tampil.isEmpty()) View.VISIBLE else View.GONE
        if (tampil.isEmpty()) teksStatus.text = if (entri.isEmpty()) "Arsip ini kosong" else "Folder ini kosong"
        perbaruiKepala()
        perbaruiJalur()
        perbaruiBawah()
    }

    private fun perbaruiKepala() {
        kepala.bersihAksi()
        val jumlahBerkas = entri.count { !it.folder }
        val total = entri.sumOf { it.ukuran }
        val format = ArsipEngine.formatDari(arsip.name)?.label.orEmpty()
        if (dipilih.isNotEmpty()) {
            kepala.judul.text = "${dipilih.size} dipilih"
            kepala.sub.text = "di ${arsip.name}"
            kepala.ikonKembali(Ik.x)
        } else {
            kepala.judul.text = arsip.name
            kepala.sub.text = if (sedangMemuat) "Membuka…" else "$format  •  ${formatAngka(jumlahBerkas)} berkas  •  ${formatUkuran(total)} setelah diekstrak"
            kepala.ikonKembali(Ik.back)
        }
        if (entri.any { it.terenkripsi }) kepala.aksi(Ui.ikon(this, Ik.lock, 20, cEmas).apply { layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(6) } })
        kepala.aksi(Ui.tombolIkon(this, Ik.sel) {
            if (dipilih.size == tampil.size) dipilih.clear() else tampil.forEach { dipilih.add(it.jalur) }
            adapter.notifyDataSetChanged()
            perbaruiKepala()
            perbaruiBawah()
        })
        if (aksiLainnya().isNotEmpty()) kepala.aksi(Ui.tombolIkon(this, Ik.more) { menuLainnya() })
    }

    private fun perbaruiJalur() {
        barisJalur.removeAllViews()
        val ruas = ArrayList<Pair<String, String>>()
        ruas.add(arsip.name to "")
        var jalur = ""
        for (b in dalam.split('/').filter { it.isNotEmpty() }) {
            jalur = if (jalur.isEmpty()) b else "$jalur/$b"
            ruas.add(b to jalur)
        }
        gulungJalur.visibility = if (ruas.size > 1) View.VISIBLE else View.GONE
        ruas.forEachIndexed { i, (nama, tujuan) ->
            val akhir = i == ruas.size - 1
            if (i > 0) barisJalur.addView(Ui.ikon(this, Ik.chev, 14, cTeks3), LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginStart = dp(6); marginEnd = dp(6) })
            val t = Ui.teks(this, nama, 13.5f, if (akhir) cAksen else cTeks2, tebal = akhir, satuBaris = true)
            if (!akhir) {
                t.setPadding(0, dp(4), 0, dp(4))
                t.setOnClickListener { dalam = tujuan; dipilih.clear(); susunTingkat() }
            }
            barisJalur.addView(t)
        }
    }

    private fun perbaruiBawah() {
        bawah.removeAllViews()
        if (sedangMemuat || entri.isEmpty()) {
            bawah.visibility = View.GONE
            return
        }
        bawah.visibility = View.VISIBLE
        bawah.addView(Ui.tombol(this, "Uji arsip", GayaTombol.GARIS, Ik.shield) { ujiArsip() }, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        if (dipilih.isEmpty()) {
            bawah.addView(Ui.tombol(this, "Ekstrak semua", GayaTombol.UTAMA, Ik.download) { pilihTempat(null) }, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        } else {
            bawah.addView(Ui.tombol(this, "Ekstrak ${dipilih.size} pilihan", GayaTombol.UTAMA, Ik.download) { pilihTempat(dipilih.toSet()) }, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        }
    }

    /** Membaca semua isi arsip di latar belakang, lalu melaporkan hasilnya. */
    private fun ujiArsip() {
        val kata = sandi
        Thread {
            val pesan = try {
                val jumlah = ArsipEngine.uji(arsip, kata)
                "Tidak ada error saat membaca. Semua $jumlah berkas bisa dibaca sampai habis."
            } catch (e: Exception) {
                "Ada masalah pada arsip: ${e.message ?: "tidak diketahui"}"
            }
            utama.post {
                AlertDialog.Builder(this).setTitle("Uji arsip").setMessage(pesan).setPositiveButton("Mengerti", null).show()
            }
        }.start()
    }

    // ---------- Daftar ----------

    private inner class Daftar : BaseAdapter() {
        override fun getCount(): Int = tampil.size
        override fun getItem(posisi: Int): Any = tampil[posisi]
        override fun getItemId(posisi: Int): Long = posisi.toLong()
        override fun getView(posisi: Int, convert: View?, parent: ViewGroup?): View {
            val baris = (convert as? BarisBerkas) ?: BarisBerkas(this@ArsipActivity)
            val item = tampil[posisi]
            val ket = if (item.folder) "Folder" else formatTanggal(item.ubah)
            val besar = formatUkuran(item.ukuran)
            baris.atur(item, true, item.jalur in dipilih, ket, if (item.folder && item.ukuran == 0L) "" else besar)
            return baris
        }
    }

    private fun ketuk(item: ItemBerkas) {
        if (dipilih.isNotEmpty()) {
            gantiPilihan(item)
            return
        }
        if (item.folder) {
            dalam = item.jalur
            susunTingkat()
        } else {
            pratinjau(item)
        }
    }

    private fun gantiPilihan(item: ItemBerkas) {
        if (!dipilih.add(item.jalur)) dipilih.remove(item.jalur)
        adapter.notifyDataSetChanged()
        perbaruiKepala()
        perbaruiBawah()
    }

    private fun kembali() {
        when {
            dipilih.isNotEmpty() -> {
                dipilih.clear()
                adapter.notifyDataSetChanged()
                perbaruiKepala()
                perbaruiBawah()
            }
            dalam.isNotEmpty() -> {
                dalam = dalam.substringBeforeLast('/', "")
                susunTingkat()
            }
            else -> finish()
        }
    }

    // ---------- Ekstrak ----------

    private fun pilihTempat(pilihan: Set<String>?) {
        val induk = arsip.parentFile ?: return
        val nama = ArsipEngine.namaPokok(arsip.name)
        val baru = OperasiBerkas.namaBebas(induk, nama)
        Lembar.menu(
            this, "Ekstrak ke mana?",
            listOf(
                Lembar.Pilihan(Ik.folderplus, "Folder baru \"${baru.name}\" di samping arsip") {
                    jalankanEkstrak(baru, pilihan, true)
                },
                Lembar.Pilihan(Ik.folder, "Folder ${induk.name} (langsung di sini)") {
                    jalankanEkstrak(induk, pilihan, false)
                },
                Lembar.Pilihan(Ik.search, "Pilih folder lain…") {
                    pilihanTertunda = pilihan
                    pilihTujuan.launch(JelajahActivity.pilihFolder(this, "Pilih folder tujuan", induk.path))
                },
            ),
        )
    }

    private var pilihanTertunda: Set<String>? = null

    private fun mulaiEkstrak(tujuan: File, baruDibuat: Boolean) {
        jalankanEkstrak(tujuan, pilihanTertunda, baruDibuat)
    }

    private fun jalankanEkstrak(tujuan: File, pilihan: Set<String>?, folderBaru: Boolean) {
        val k = Kemajuan()
        val dialog = DialogKerja(this, "Mengekstrak ${arsip.name}", k)
        dialog.tampil()
        val s = sandi
        pekerja.execute {
            var hasil: HasilOperasi? = null
            var pesan: String? = null
            var perluSandi = false
            var salah = false
            try {
                hasil = ArsipEngine.ekstrak(arsip, tujuan, s, pilihan, k)
            } catch (e: SandiDiperlukan) {
                perluSandi = true
            } catch (e: SandiSalah) {
                perluSandi = true
                salah = true
            } catch (e: GagalOperasi) {
                pesan = e.message
            } catch (e: ArsipRusak) {
                pesan = e.message
            } catch (e: Throwable) {
                pesan = e.message ?: "Gagal mengekstrak"
            }
            utama.post {
                dialog.tutup()
                if (isFinishing) return@post
                when {
                    perluSandi -> {
                        // Folder baru yang kosong tidak ditinggalkan kalau gagal
                        if (folderBaru) tujuan.takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
                        mintaSandi(salah) { jalankanEkstrak(tujuan, pilihan, folderBaru) }
                    }
                    pesan != null -> {
                        if (folderBaru) tujuan.takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
                        AlertDialog.Builder(this).setTitle("Tidak bisa diekstrak").setMessage(pesan).setPositiveButton("Mengerti", null).show()
                    }
                    hasil != null -> {
                        IndeksPenyimpanan.segarkan(this)
                        dipilih.clear()
                        adapter.notifyDataSetChanged()
                        perbaruiKepala()
                        perbaruiBawah()
                        laporEkstrak(tujuan, hasil)
                    }
                }
            }
        }
    }

    private fun laporEkstrak(tujuan: File, h: HasilOperasi) {
        val judul = if (h.dibatalkan) "Dibatalkan, ${h.berhasil} berkas sudah keluar" else "${h.berhasil} berkas diekstrak"
        val teks = StringBuilder("Lokasi: ${tujuan.path}")
        if (h.gagal.isNotEmpty()) teks.append("\n\nDilewati:\n").append(h.gagal.take(5).joinToString("\n"))
        AlertDialog.Builder(this)
            .setTitle(judul)
            .setMessage(teks.toString())
            .setPositiveButton("Buka folder") { _, _ -> startActivity(JelajahActivity.folder(this, tujuan.path)) }
            .setNegativeButton("Tutup", null)
            .show()
    }

    /** Mengekstrak satu berkas ke cache lalu membukanya. */
    private fun pratinjau(item: ItemBerkas) {
        val tujuan = File(cacheDir, "pratinjau/${System.nanoTime()}")
        val k = Kemajuan()
        val dialog = DialogKerja(this, "Menyiapkan ${item.nama}", k)
        dialog.tampil()
        val s = sandi
        pekerja.execute {
            var file: File? = null
            var pesan: String? = null
            var perluSandi = false
            var salah = false
            try {
                val h = ArsipEngine.ekstrak(arsip, tujuan, s, setOf(item.jalur), k)
                file = tujuan.walkTopDown().firstOrNull { it.isFile }
                if (file == null && !h.dibatalkan) pesan = "Berkas tidak bisa disiapkan"
            } catch (e: SandiDiperlukan) {
                perluSandi = true
            } catch (e: SandiSalah) {
                perluSandi = true
                salah = true
            } catch (e: Throwable) {
                pesan = e.message ?: "Gagal"
            }
            utama.post {
                dialog.tutup()
                if (isFinishing) return@post
                when {
                    perluSandi -> mintaSandi(salah) { pratinjau(item) }
                    file != null -> PembukaBerkas.buka(this, file, listOf(file))
                    pesan != null -> Ui.toastPanjang(this, pesan)
                }
            }
        }
    }

    // ---------- Aksi pada pilihan: menu ⋮ ----------

    /** Aksi untuk pilihan yang sedang dipegang. Kosong kalau tidak ada yang bisa dilakukan. */
    private fun aksiLainnya(): List<Lembar.Pilihan> {
        if (sedangMemuat || entri.isEmpty()) return emptyList()
        val daftar = ArrayList<Lembar.Pilihan>()
        val satu = if (dipilih.size == 1) tampil.firstOrNull { it.jalur in dipilih } else null
        if (satu != null && !satu.folder) {
            if (satu.nama.endsWith(".apk", ignoreCase = true)) {
                daftar.add(Lembar.Pilihan(Ik.paket, "Pasang APK") { pasangApk(satu) })
            }
            if (satu.nama.endsWith(".obb", ignoreCase = true)) {
                daftar.add(Lembar.Pilihan(Ik.copy, "Salin OBB ke Android/obb") { salinObb(satu) })
            }
        }
        if (bisaUbah()) {
            if (dipilih.isNotEmpty()) {
                daftar.add(Lembar.Pilihan(Ik.trash, "Hapus ${dipilih.size} pilihan dari arsip", cMerah) { hapusDariArsip() })
            }
            daftar.add(Lembar.Pilihan(Ik.plus, "Tambah berkas ke arsip") { pilihBerkasUntukArsip() })
        }
        return daftar
    }

    private fun menuLainnya() {
        val daftar = aksiLainnya()
        if (daftar.isEmpty()) return
        Lembar.menu(this, if (dipilih.isEmpty()) "Aksi arsip" else "${dipilih.size} pilihan", daftar)
    }

    /**
     * Arsip yang isinya bisa diubah. RAR dan format satu berkas (GZ, BZ2, XZ) hanya bisa dibuka.
     * 7z yang dikunci (kata sandi atau nama terenkripsi) tidak ditulis sama sekali, jadi menunya disembunyikan.
     */
    private fun bisaUbah(): Boolean {
        val format = ArsipEngine.formatDari(arsip.name)
        if (format == FormatArsip.SEVENZ && (sandi != null || entri.any { it.terenkripsi })) return false
        return when (format) {
            FormatArsip.ZIP, FormatArsip.SEVENZ, FormatArsip.TAR, FormatArsip.TARGZ, FormatArsip.TARBZ2,
            FormatArsip.TARXZ, FormatArsip.TARLZ4, FormatArsip.TARZST -> true
            else -> false
        }
    }

    // ---------- Pasang APK ----------

    /** Mengekstrak satu APK dari arsip ke cache, lalu menyerahkannya ke layar Pasang APK. */
    private fun pasangApk(item: ItemBerkas) {
        val k = Kemajuan()
        val folder = File(cacheDir, "pasang/${System.nanoTime()}")
        val dialog = DialogKerja(this, "Menyiapkan ${item.nama}", k)
        dialog.tampil()
        val s = sandi
        pekerja.execute {
            // APK dari sesi lama yang sudah lewat satu jam dibersihkan dulu
            File(cacheDir, "pasang").listFiles()?.forEach {
                if (System.currentTimeMillis() - it.lastModified() > UMUR_PASANG_MS) it.deleteRecursively()
            }
            var file: File? = null
            var pesan: String? = null
            var perluSandi = false
            var salah = false
            try {
                val h = ArsipEngine.ekstrak(arsip, folder, s, setOf(item.jalur), k)
                if (!h.dibatalkan) {
                    file = folder.walkTopDown().firstOrNull { it.isFile }
                    if (file == null) pesan = "APK tidak bisa disiapkan dari arsip"
                }
            } catch (e: SandiDiperlukan) {
                perluSandi = true
            } catch (e: SandiSalah) {
                perluSandi = true
                salah = true
            } catch (e: Throwable) {
                pesan = e.message ?: "APK tidak bisa disiapkan"
            }
            if (file == null) folder.deleteRecursively()
            utama.post {
                dialog.tutup()
                if (isFinishing || isDestroyed) return@post
                when {
                    perluSandi -> mintaSandi(salah) { pasangApk(item) }
                    file != null -> startActivity(
                        Intent(this, PasangApkActivity::class.java).putStringArrayListExtra(
                            PasangApkActivity.EXTRA_BERKAS,
                            arrayListOf(file.absolutePath),
                        ),
                    )
                    pesan != null -> Ui.toastPanjang(this, pesan)
                }
            }
        }
    }

    // ---------- Salin OBB ----------

    /** Menyalin OBB dari arsip ke Android/obb/<paket>/ di penyimpanan utama, dengan nama yang sama. */
    private fun salinObb(item: ItemBerkas) {
        val cocok = POLA_OBB.matchEntire(item.nama)
        if (cocok == null) {
            Ui.toastPanjang(this, "Nama OBB harus berpola main.<versi>.<paket>.obb")
            return
        }
        val folderObb = File(Environment.getExternalStorageDirectory(), "Android/obb/${cocok.groupValues[3]}")
        val tujuan = File(folderObb, item.nama)
        if (tujuan.exists()) {
            Ui.tanyaYa(
                this,
                "Timpa berkas OBB?",
                "${tujuan.name} sudah ada di ${folderObb.path}. Timpa dengan berkas dari arsip ini?",
                "Timpa",
            ) { kerjakanObb(item, folderObb, tujuan, true) }
        } else {
            kerjakanObb(item, folderObb, tujuan, false)
        }
    }

    /**
     * Mengekstrak OBB ke folder sementara di dalam Android/obb, lalu memberinya nama akhir.
     * Keduanya satu penyimpanan, jadi pemindahan nama tidak menyalin isinya lagi.
     */
    private fun kerjakanObb(item: ItemBerkas, folderObb: File, tujuan: File, timpa: Boolean) {
        val k = Kemajuan()
        val dialog = DialogKerja(this, "Menyalin ${item.nama}", k)
        dialog.tampil()
        val s = sandi
        pekerja.execute {
            val sementara = File(folderObb, ".salin-${System.nanoTime()}")
            var berhasil = false
            var dibatalkan = false
            var pesan: String? = null
            var perluSandi = false
            var salah = false
            try {
                if (!folderObb.isDirectory && !folderObb.mkdirs()) {
                    throw IOException("Sistem menolak membuat ${folderObb.path}")
                }
                val h = ArsipEngine.ekstrak(arsip, sementara, s, setOf(item.jalur), k)
                val hasil = sementara.walkTopDown().firstOrNull { it.isFile }
                if (h.dibatalkan) {
                    dibatalkan = true
                } else if (hasil == null) {
                    pesan = "OBB tidak bisa disiapkan dari arsip"
                } else if (tujuan.exists() && !timpa) {
                    pesan = "${tujuan.name} sudah ada dan tidak ditimpa"
                } else if (!hasil.renameTo(tujuan)) {
                    pesan = "Sistem menolak menyimpan ${tujuan.name} di ${folderObb.path}"
                } else {
                    berhasil = true
                }
            } catch (e: SandiDiperlukan) {
                perluSandi = true
            } catch (e: SandiSalah) {
                perluSandi = true
                salah = true
            } catch (e: SecurityException) {
                pesan = "Sistem menolak menulis ke ${folderObb.path}: ${e.message ?: "izin ditolak"}"
            } catch (e: IOException) {
                pesan = "Gagal menulis ke ${folderObb.path}: ${e.message ?: "tidak diketahui"}"
            } catch (e: Throwable) {
                pesan = e.message ?: "OBB gagal disalin"
            }
            sementara.deleteRecursively()
            utama.post {
                dialog.tutup()
                if (isFinishing || isDestroyed) return@post
                when {
                    perluSandi -> mintaSandi(salah) { kerjakanObb(item, folderObb, tujuan, timpa) }
                    dibatalkan -> Ui.toast(this, "Dibatalkan")
                    berhasil -> AlertDialog.Builder(this)
                        .setTitle("OBB tersalin")
                        .setMessage("${tujuan.name}\n\nLokasi: ${tujuan.path}")
                        .setPositiveButton("Mengerti", null)
                        .show()
                    else -> AlertDialog.Builder(this)
                        .setTitle("OBB belum tersalin")
                        .setMessage(pesan ?: "OBB gagal disalin")
                        .setPositiveButton("Mengerti", null)
                        .show()
                }
            }
        }
    }

    // ---------- Ubah isi arsip ----------

    /** Menghapus pilihan dari arsip, termasuk isi folder. Arsip ditulis ulang, jadi tidak ada cadangan. */
    private fun hapusDariArsip() {
        val pilihan = dipilih.toSet()
        Ui.tanyaYa(
            this,
            "Hapus dari arsip?",
            "${pilihan.size} item akan dihapus dari ${arsip.name}, termasuk isi foldernya. Isi arsip langsung berubah dan tidak bisa dikembalikan.",
            "Hapus",
        ) { jalankanUbah(emptyList(), "", pilihan) }
    }

    private fun pilihBerkasUntukArsip() {
        pilihBerkasTambah.launch(
            Intent(this, PilihBerkasActivity::class.java).putExtra(PilihBerkasActivity.EXTRA_KEMBALI, true),
        )
    }

    /** Menambah berkas ke folder yang sedang dibuka di dalam arsip. Nama yang sama diganti setelah ditanya. */
    private fun tambahBerkas(berkas: List<File>) {
        val awalan = if (dalam.isEmpty()) "" else "$dalam/"
        val bentrok = berkas
            .map { awalan + it.name }
            .filter { t -> entri.any { it.nama == t || it.nama.startsWith("$t/") } }
        if (bentrok.isEmpty()) {
            jalankanUbah(berkas, dalam, emptySet())
            return
        }
        Ui.tanyaYa(
            this,
            "Ganti berkas di arsip?",
            "${bentrok.size} berkas dengan nama sama sudah ada di arsip dan akan diganti:\n" +
                bentrok.take(5).joinToString("\n") { it.substringAfterLast('/') },
            "Ganti",
        ) { jalankanUbah(berkas, dalam, bentrok.toSet()) }
    }

    /** Menjalankan perubahan isi arsip di latar belakang, lalu membaca ulang daftarnya. */
    private fun jalankanUbah(tambah: List<File>, folderDalam: String, hapus: Set<String>) {
        val k = Kemajuan()
        val dialog = DialogKerja(this, "Mengubah ${arsip.name}", k)
        dialog.tampil()
        val s = sandi
        pekerja.execute {
            var hasil: HasilOperasi? = null
            var pesan: String? = null
            var perluSandi = false
            var salah = false
            try {
                hasil = ArsipEngine.ubahIsi(arsip, s, tambah, folderDalam, hapus, k)
            } catch (e: SandiDiperlukan) {
                perluSandi = true
            } catch (e: SandiSalah) {
                perluSandi = true
                salah = true
            } catch (e: GagalOperasi) {
                pesan = e.message
            } catch (e: ArsipRusak) {
                pesan = e.message
            } catch (e: Throwable) {
                pesan = e.message ?: "Arsip gagal diubah"
            }
            utama.post {
                dialog.tutup()
                if (isFinishing || isDestroyed) return@post
                when {
                    perluSandi -> mintaSandi(salah) { jalankanUbah(tambah, folderDalam, hapus) }
                    pesan != null -> {
                        // Sebagian perubahan bisa sudah tersimpan sebelum gagal, jadi daftar dibaca ulang
                        AlertDialog.Builder(this)
                            .setTitle("Arsip tidak bisa diubah")
                            .setMessage(pesan)
                            .setPositiveButton("Mengerti", null)
                            .show()
                        dipilih.clear()
                        muat()
                    }
                    hasil != null && hasil.dibatalkan -> {
                        Ui.toastPanjang(this, "Dibatalkan. Isi arsip dibaca ulang sesuai keadaan terakhir")
                        dipilih.clear()
                        muat()
                    }
                    else -> {
                        Ui.toast(this, "Arsip diperbarui")
                        dipilih.clear()
                        muat()
                    }
                }
            }
        }
    }
}
