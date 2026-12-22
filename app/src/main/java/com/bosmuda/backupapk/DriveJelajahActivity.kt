package com.bosmuda.backupapk

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Menjelajah isi Google Drive: daftar folder dan berkas, masuk ke folder, dan kembali naik.
 * Bisa unggah dari HP, unduh ke HP, buat folder, dan pindah ke Sampah Drive.
 * Ganti nama dan pindah folder belum tersedia di tahap ini.
 */
class DriveJelajahActivity : DasarActivity() {

    private data class Pijakan(val id: String, val nama: String)

    private data class Aksi(val teks: String, val gaya: GayaTombol, val kerjakan: () -> Unit)

    /** Jalur folder dari Drive saya sampai folder yang sedang dibuka. */
    private val tumpukan = ArrayList<Pijakan>()
    private var isi: List<BerkasDrive> = emptyList()
    private var nomorMuat = 0

    /** Hanya satu tugas unggah, unduh, atau buat folder yang berjalan dalam satu waktu. */
    @Volatile private var tugasAktif = false
    @Volatile private var batalTugas = false

    private lateinit var kepala: KepalaLayar
    private lateinit var jalurView: TextView
    private lateinit var kartuKerja: LinearLayout
    private lateinit var kartuNama: TextView
    private lateinit var kartuSub: TextView
    private lateinit var kartuBar: ProgressBar
    private lateinit var aksiBar: LinearLayout
    private lateinit var pesanBox: LinearLayout
    private lateinit var daftar: ListView

    private val masukUlang = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { hasil ->
        runCatching {
            GoogleSignIn.getSignedInAccountFromIntent(hasil.data).getResult(ApiException::class.java)
        }.getOrNull()?.email?.let { DriveAkun.simpan(this, it) }
        muat()
    }

    private val pilihBerkas = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) mulaiUnggah(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tumpukan.add(Pijakan("root", "Drive saya"))

        val akar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        kepala = KepalaLayar(this) { naik() }
        kepala.judul.text = "Google Drive"
        kepala.sub.text = "Akun tersambung"
        akar.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        jalurView = Ui.teks(this, "", 12f, cTeks2, satuBaris = true).apply {
            ellipsize = TextUtils.TruncateAt.START
            setPadding(dp(16), dp(2), dp(16), dp(10))
        }
        akar.addView(jalurView, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        kartuNama = Ui.teks(this, "", 13f, cTeks, tebal = true, satuBaris = true)
        kartuSub = Ui.teks(this, "", 11.5f, cTeks2, satuBaris = true).apply { setPadding(0, dp(3), 0, 0) }
        kartuBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(cAksen)
            progressBackgroundTintList = ColorStateList.valueOf(cGaris)
        }
        kartuKerja = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Ui.panel(this@DriveJelajahActivity, cPanel, cGaris, 10)
            visibility = View.GONE
        }
        kartuKerja.addView(kartuNama)
        kartuKerja.addView(kartuSub)
        kartuKerja.addView(kartuBar, LinearLayout.LayoutParams(Ui.ISI, dp(6)).apply { topMargin = dp(8) })
        kartuKerja.addView(
            Ui.tombol(this, "Batal", GayaTombol.GARIS) { batalTugas = true },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(10) },
        )
        akar.addView(kartuKerja, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply {
            leftMargin = dp(14)
            rightMargin = dp(14)
            bottomMargin = dp(6)
        })

        aksiBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(14), dp(4), dp(14), dp(10))
        }
        aksiBar.addView(
            Ui.tombol(this, "Unggah", GayaTombol.UTAMA) { pilihUnggah() },
            LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginEnd = dp(4) },
        )
        aksiBar.addView(
            Ui.tombol(this, "Folder baru", GayaTombol.GARIS) { tanyaFolderBaru() },
            LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginStart = dp(4) },
        )
        akar.addView(aksiBar, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        pesanBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(28), dp(18), dp(24))
            visibility = View.GONE
        }
        akar.addView(pesanBox, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        daftar = ListView(this).apply {
            divider = ColorDrawable(cGaris)
            dividerHeight = dp(1)
            visibility = View.GONE
            adapter = Daftar()
            setOnItemClickListener { _, _, posisi, _ -> bukaBaris(isi[posisi]) }
            setOnItemLongClickListener { _, _, posisi, _ ->
                tampilMenu(isi[posisi])
                true
            }
        }
        akar.addView(daftar, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))

        akar.addView(
            Ui.teks(this, "Ganti nama dan pindah folder belum tersedia di tahap ini.", 11.5f, cTeks3).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(8), dp(16), dp(12))
            },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS),
        )
        pasangTampilan(akar)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    naik()
                }
            },
        )
        muat()
    }

    /** Naik satu tingkat. Di Drive saya, layar ditutup. Ditahan selama ada tugas yang berjalan. */
    private fun naik() {
        if (tugasMasihJalan()) return
        if (tumpukan.size <= 1) {
            finish()
            return
        }
        tumpukan.removeAt(tumpukan.size - 1)
        muat()
    }

    /** True kalau ada tugas yang masih berjalan. Pengguna diberi tahu supaya tidak keluar di tengah tugas. */
    private fun tugasMasihJalan(): Boolean {
        if (tugasAktif) Ui.toast(this, "Tunggu tugas selesai, atau tekan Batal dulu.")
        return tugasAktif
    }

    /** Memuat isi folder yang sedang dibuka di latar belakang. Hasil yang sudah basi dibuang. */
    private fun muat() {
        val nomor = ++nomorMuat
        val induk = tumpukan.last().id
        perbaruiJalur()
        aksiBar.visibility = View.VISIBLE
        tampilPesan("Memuat daftar file", "Mohon tunggu sebentar.", emptyList())
        Thread {
            val hasil = runCatching { DriveApi.daftarIsi(this@DriveJelajahActivity, induk) }
            runOnUiThread {
                if (nomor != nomorMuat || isFinishing || isDestroyed) return@runOnUiThread
                val galat = hasil.exceptionOrNull()
                if (galat == null) {
                    tampilIsi(hasil.getOrDefault(emptyList<BerkasDrive>()))
                } else if (galat is SesiHabisException) {
                    tampilSesiHabis()
                } else {
                    tampilGagal(galat)
                }
            }
        }.start()
    }

    private fun tampilIsi(daftarBaru: List<BerkasDrive>) {
        isi = daftarBaru
        val sub = if (tumpukan.size == 1) "Akun tersambung" else "${tumpukan.last().nama} · ${formatAngka(isi.size)} item"
        kepala.sub.text = sub
        if (isi.isEmpty()) {
            tampilPesan("Folder ini kosong", "Belum ada file atau folder di sini. Pakai tombol Unggah atau Folder baru.", emptyList())
            return
        }
        pesanBox.visibility = View.GONE
        daftar.visibility = View.VISIBLE
        (daftar.adapter as BaseAdapter).notifyDataSetChanged()
        daftar.setSelection(0)
    }

    private fun tampilSesiHabis() {
        kepala.sub.text = "Belum bisa dibuka"
        aksiBar.visibility = View.GONE
        tampilPesan(
            "Sesi Google sudah habis",
            "Daftar file tidak bisa dimuat. Sambungkan ulang akun Google untuk melanjutkan. Tidak ada kata sandi yang disimpan di RFile.",
            listOf(
                Aksi("Sambungkan ulang", GayaTombol.UTAMA) { masukUlang.launch(DriveAkun.klien(this).signInIntent) },
                Aksi("Kembali", GayaTombol.GARIS) { naik() },
            ),
        )
    }

    private fun tampilGagal(galat: Throwable) {
        kepala.sub.text = "Belum bisa dibuka"
        tampilPesan(
            "Daftar file tidak bisa dimuat",
            "Periksa koneksi internet, lalu coba lagi. Detail: ${galat.message ?: galat.javaClass.simpleName}",
            listOf(
                Aksi("Coba lagi", GayaTombol.UTAMA) { muat() },
                Aksi("Kembali", GayaTombol.GARIS) { naik() },
            ),
        )
    }

    /** Menampilkan pesan di tengah layar, dengan tombol bila ada. Daftar disembunyikan. */
    private fun tampilPesan(judul: String, rincian: String, aksi: List<Aksi>) {
        daftar.visibility = View.GONE
        pesanBox.removeAllViews()
        pesanBox.addView(
            Ui.teks(this, judul, 15f, cTeks, tebal = true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS),
        )
        pesanBox.addView(
            Ui.teks(this, rincian, 13f, cTeks2).apply {
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.15f)
            },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(6) },
        )
        for (a in aksi) {
            pesanBox.addView(
                Ui.tombol(this, a.teks, a.gaya) { a.kerjakan() },
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(10) },
            )
        }
        pesanBox.visibility = View.VISIBLE
    }

    private fun bukaBaris(b: BerkasDrive) {
        if (b.isFolder) {
            if (tugasMasihJalan()) return
            tumpukan.add(Pijakan(b.id, b.nama))
            muat()
        } else {
            tampilMenu(b)
        }
    }

    /** Menu untuk satu berkas atau folder: unduh (berkas saja) dan pindah ke Sampah Drive. */
    private fun tampilMenu(b: BerkasDrive) {
        val pilihan = ArrayList<Lembar.Pilihan>()
        if (!b.isFolder) {
            pilihan.add(Lembar.Pilihan(Ik.download, "Unduh ke HP") { mulaiUnduh(b) })
        }
        pilihan.add(Lembar.Pilihan(Ik.trash, "Hapus (pindah ke Sampah Drive)", cMerah) { konfirmasiHapus(b) })
        Lembar.menu(this, b.nama, pilihan)
    }

    private fun konfirmasiHapus(b: BerkasDrive) {
        if (tugasMasihJalan()) return
        val pesan = if (b.isFolder) {
            "${b.nama} dan semua isinya akan masuk Sampah Drive. Bisa dipulihkan dari Drive selama 30 hari, lalu hilang otomatis."
        } else {
            "${b.nama} akan masuk Sampah Drive. Bisa dipulihkan dari Drive selama 30 hari, lalu hilang otomatis."
        }
        Ui.tanyaYa(this, "Pindahkan ke Sampah Drive?", pesan, "Pindahkan") { hapusItem(b) }
    }

    private fun hapusItem(b: BerkasDrive) {
        Thread {
            val galat = runCatching { DriveApi.pindahKeSampah(this@DriveJelajahActivity, b.id) }.exceptionOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (galat == null) {
                    Ui.toast(this, "${b.nama} dipindah ke Sampah Drive")
                    muat()
                } else {
                    tanganiGalat(galat, "Gagal memindahkan ${b.nama}")
                }
            }
        }.start()
    }

    private fun tanganiGalat(galat: Throwable, konteks: String) {
        if (galat is SesiHabisException) {
            tampilSesiHabis()
        } else {
            Ui.toastPanjang(this, "$konteks. ${galat.message ?: galat.javaClass.simpleName}")
        }
    }

    private fun pilihUnggah() {
        if (tugasMasihJalan()) return
        pilihBerkas.launch(arrayOf("*/*"))
    }

    private fun tanyaFolderBaru() {
        if (tugasMasihJalan()) return
        Ui.tanyaTeks(this, "Folder baru", "", "Nama folder", "Buat") { nama -> buatFolder(nama.trim()) }
    }

    private fun buatFolder(nama: String) {
        if (nama.isEmpty() || nama.contains('/')) {
            Ui.toastPanjang(this, "Nama folder tidak boleh kosong atau mengandung garis miring.")
            return
        }
        val induk = tumpukan.last().id
        mulaiTugas("Membuat folder $nama")
        Thread {
            val hasil = runCatching { DriveApi.buatFolder(this@DriveJelajahActivity, induk, nama) }
            runOnUiThread {
                akhiriTugas()
                if (isFinishing || isDestroyed) return@runOnUiThread
                val galat = hasil.exceptionOrNull()
                if (galat == null) {
                    Ui.toast(this, "Folder $nama dibuat")
                    muat()
                } else {
                    tanganiGalat(galat, "Gagal membuat folder")
                }
            }
        }.start()
    }

    /** Mengunggah satu atau beberapa berkas, satu per satu, ke folder yang sedang dibuka. */
    private fun mulaiUnggah(uris: List<Uri>) {
        if (tugasMasihJalan()) return
        val induk = tumpukan.last().id
        mulaiTugas("Mengunggah ${uris.size} berkas")
        Thread {
            var selesai = 0
            var dibatalkan = false
            var sesiHabis = false
            var galat: String? = null
            for ((i, uri) in uris.withIndex()) {
                if (batalTugas) {
                    dibatalkan = true
                    break
                }
                try {
                    val (nama, ukuran) = namaDanUkuran(uri)
                    val mime = contentResolver.getType(uri) ?: "application/octet-stream"
                    val masuk = contentResolver.openInputStream(uri) ?: throw IOException("Berkas tidak bisa dibuka.")
                    var terakhir = -1
                    masuk.use { s ->
                        DriveApi.unggah(this, induk, nama, mime, ukuran, s, { terkirim, total ->
                            val pct = if (total > 0) (terkirim * 100 / total).toInt() else 0
                            if (pct != terakhir) {
                                terakhir = pct
                                val sub = if (total > 0) "${formatUkuran(terkirim)} · $pct%" else formatUkuran(terkirim)
                                runOnUiThread { perbaruiKartu("${i + 1} dari ${uris.size}: $nama", sub, pct) }
                            }
                        }, { batalTugas })
                    }
                    selesai++
                } catch (e: DibatalkanException) {
                    dibatalkan = true
                    break
                } catch (e: SesiHabisException) {
                    sesiHabis = true
                    break
                } catch (e: Exception) {
                    galat = e.message ?: e.javaClass.simpleName
                    break
                }
            }
            val akhirGalat = galat
            runOnUiThread {
                akhiriTugas()
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (sesiHabis) {
                    tampilSesiHabis()
                    return@runOnUiThread
                }
                when {
                    akhirGalat != null -> Ui.toastPanjang(this, "Gagal mengunggah. $akhirGalat. $selesai berkas sempat terunggah.")
                    dibatalkan -> Ui.toastPanjang(this, "Unggah dibatalkan. $selesai berkas sempat terunggah.")
                    else -> Ui.toast(this, "$selesai berkas berhasil diunggah")
                }
                muat()
            }
        }.start()
    }

    /** Mengunduh satu berkas ke folder Download/RFile di HP. Google Docs, Sheets, dan Slides diekspor dulu. */
    private fun mulaiUnduh(b: BerkasDrive) {
        if (tugasMasihJalan()) return
        mulaiTugas("Mengunduh ${b.nama}")
        Thread {
            val dir = File(folderDownloadRFile().path!!)
            val tujuan = OperasiBerkas.namaBebas(dir, namaUnduh(b))
            var terakhir = -1
            var selesai = false
            var dibatalkan = false
            var sesiHabis = false
            var galat: String? = null
            try {
                DriveApi.unduh(this, b, tujuan, { terkirim, total ->
                    val pct = if (total > 0) (terkirim * 100 / total).toInt() else 0
                    if (pct != terakhir) {
                        terakhir = pct
                        val sub = if (total > 0) "${formatUkuran(terkirim)} · $pct%" else formatUkuran(terkirim)
                        runOnUiThread { perbaruiKartu(b.nama, sub, pct) }
                    }
                }, { batalTugas })
                selesai = true
            } catch (e: DibatalkanException) {
                dibatalkan = true
            } catch (e: SesiHabisException) {
                sesiHabis = true
            } catch (e: Exception) {
                galat = e.message ?: e.javaClass.simpleName
            }
            if (!selesai) tujuan.delete()
            val akhirGalat = galat
            runOnUiThread {
                akhiriTugas()
                if (isFinishing || isDestroyed) return@runOnUiThread
                when {
                    sesiHabis -> tampilSesiHabis()
                    selesai -> Ui.toastPanjang(this, "Tersimpan di Download/RFile: ${tujuan.name}")
                    dibatalkan -> Ui.toast(this, "Unduhan dibatalkan")
                    else -> Ui.toastPanjang(this, "Gagal mengunduh ${b.nama}. ${akhirGalat ?: ""}")
                }
            }
        }.start()
    }

    private fun namaUnduh(b: BerkasDrive): String {
        val nama = if (b.isFormatGoogle) "${b.nama}.${DriveApi.ekspor(b.mime).second}" else b.nama
        return nama.replace('/', '_')
    }

    private fun namaDanUkuran(uri: Uri): Pair<String, Long> {
        var nama = "berkas"
        var ukuran = -1L
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val iNama = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val iUkuran = c.getColumnIndex(OpenableColumns.SIZE)
                if (iNama >= 0) c.getString(iNama)?.let { nama = it }
                if (iUkuran >= 0 && !c.isNull(iUkuran)) ukuran = c.getLong(iUkuran)
            }
        }
        return nama to ukuran
    }

    private fun mulaiTugas(judul: String) {
        tugasAktif = true
        batalTugas = false
        kartuNama.text = judul
        kartuSub.text = "Menyiapkan..."
        kartuBar.progress = 0
        kartuKerja.visibility = View.VISIBLE
    }

    private fun perbaruiKartu(nama: String, sub: String, pct: Int) {
        kartuNama.text = nama
        kartuSub.text = sub
        kartuBar.progress = pct
    }

    private fun akhiriTugas() {
        tugasAktif = false
        kartuKerja.visibility = View.GONE
    }

    /** Jalur seperti "Drive saya › Foto Liburan". Folder yang sedang dibuka ditandai warna aksen. */
    private fun perbaruiJalur() {
        val teks = SpannableStringBuilder()
        tumpukan.forEachIndexed { i, p ->
            if (i > 0) teks.append(" › ")
            val awal = teks.length
            teks.append(p.nama)
            if (i == tumpukan.lastIndex) {
                teks.setSpan(ForegroundColorSpan(cAksen), awal, teks.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                teks.setSpan(StyleSpan(Typeface.BOLD), awal, teks.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        jalurView.text = teks
    }

    /** Label jenis untuk ikon kotak di kiri baris, dan warnanya. */
    private fun jenisTampil(b: BerkasDrive): Pair<String, Int> = when {
        b.isFolder -> "DIR" to cEmas
        b.mime == "application/vnd.google-apps.document" -> "DOC" to cAksen
        b.mime == "application/vnd.google-apps.spreadsheet" -> "SHEET" to cAksen
        b.mime == "application/vnd.google-apps.presentation" -> "SLIDE" to cAksen
        b.isFormatGoogle -> "GOOG" to cAksen
        else -> {
            val titik = b.nama.lastIndexOf('.')
            val ext = if (titik >= 0) b.nama.substring(titik + 1).uppercase(Locale.ROOT) else ""
            val label = if (ext.isNotEmpty() && ext.length <= 4) ext else "FILE"
            label to (if (label == "PDF") cMerah else cAksen)
        }
    }

    private inner class Daftar : BaseAdapter() {
        override fun getCount(): Int = isi.size

        override fun getItem(position: Int): Any = isi[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convert: View?, parent: ViewGroup?): View {
            val b = isi[position]
            val (label, warna) = jenisTampil(b)

            val baris = LinearLayout(this@DriveJelajahActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
            }

            val ikon = TextView(this@DriveJelajahActivity).apply {
                text = label
                textSize = 9.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(warna)
                gravity = Gravity.CENTER
                background = ColorDrawable(redupkan(warna))
            }
            baris.addView(ikon, LinearLayout.LayoutParams(dp(34), dp(34)))

            val info = LinearLayout(this@DriveJelajahActivity).apply {
                orientation = LinearLayout.VERTICAL
            }
            info.addView(Ui.teks(this@DriveJelajahActivity, b.nama, 13f, cTeks, tebal = true, satuBaris = true))
            info.addView(
                Ui.teks(this@DriveJelajahActivity, subjudul(b), 11f, cTeks2, satuBaris = true).apply {
                    setPadding(0, dp(2), 0, 0)
                },
            )
            baris.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            })

            if (b.isFolder) {
                baris.addView(Ui.teks(this@DriveJelajahActivity, "›", 18f, cTeks3))
            } else {
                baris.addView(
                    Ui.teks(this@DriveJelajahActivity, "⋮", 18f, cTeks2).apply {
                        setPadding(dp(10), 0, dp(2), 0)
                        setOnClickListener { tampilMenu(b) }
                    },
                )
            }
            return baris
        }

        private fun subjudul(b: BerkasDrive): String = when {
            b.isFolder -> "Folder"
            b.isFormatGoogle -> "Format Google, diunduh sebagai file Office atau PDF"
            else -> {
                val ukuran = b.ukuran?.let { formatUkuran(it) }
                val tanggal = DriveApi.formatTanggal(b.diubah)
                listOfNotNull(ukuran, tanggal).joinToString(" · ").ifEmpty { "Berkas" }
            }
        }
    }
}
