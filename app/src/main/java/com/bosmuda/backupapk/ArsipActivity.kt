package com.bosmuda.backupapk

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import java.util.concurrent.Executors

/** Dialog "Buat arsip" dari berkas dan folder yang dipilih. */
object BuatArsip {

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

            fun perbarui() {
                baris.removeAllViews()
                for (f in listOf(FormatArsip.ZIP, FormatArsip.SEVENZ, FormatArsip.TAR, FormatArsip.TARGZ)) {
                    baris.addView(
                        Ui.chip(act, f.label, f == format) { format = f; perbarui() },
                        LinearLayout.LayoutParams(Ui.BUNGKUS, act.dp(32)).apply { marginEnd = act.dp(8) },
                    )
                }
                val zip = format == FormatArsip.ZIP
                sandi.visibility = if (zip) View.VISIBLE else View.GONE
                ulang.visibility = if (zip && sandi.text.isNotEmpty()) View.VISIBLE else View.GONE
                catatan.text = when (format) {
                    FormatArsip.ZIP -> "ZIP bisa dibuka di hampir semua perangkat. Kalau diberi kata sandi, isinya dienkripsi AES-256. Kata sandi yang lupa tidak bisa dipulihkan."
                    FormatArsip.SEVENZ -> "7z memampatkan paling kecil, tapi lebih lambat. Belum bisa diberi kata sandi."
                    FormatArsip.TAR -> "TAR hanya menggabungkan berkas tanpa memampatkan."
                    else -> "TAR.GZ menggabungkan lalu memampatkan. Umum di Linux. Belum bisa diberi kata sandi."
                }
                akhiran.text = "Hasil: ${(nama.text.toString().trim().ifEmpty { namaAwal })}${format.akhiran}"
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
                    akhiran.text = "Hasil: ${(s?.toString()?.trim().orEmpty().ifEmpty { namaAwal })}${format.akhiran}"
                }
            })

            kolom.addView(Ui.teks(act, "Format", 13f, act.cTeks2), LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(14) })
            kolom.addView(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; addView(baris) }, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(8) })
            kolom.addView(sandi, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(12) })
            kolom.addView(ulang, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(8) })
            kolom.addView(catatan, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(10) })
            kolom.addView(akhiran, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(6) })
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
                    tutup()
                    jalankan(act, format, sumber, OperasiBerkas.namaBebas(tujuan, n + format.akhiran), kataSandi, selesai)
                },
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = act.dp(16) },
            )
        }
    }

    private fun jalankan(act: Activity, format: FormatArsip, sumber: List<File>, hasil: File, sandi: CharArray?, selesai: () -> Unit) {
        val k = Kemajuan()
        val dialog = DialogKerja(act, "Membuat ${hasil.name}", k)
        dialog.tampil()
        val utama = Handler(Looper.getMainLooper())
        Executors.newSingleThreadExecutor().execute {
            var galat: String? = null
            var r: HasilOperasi? = null
            try {
                r = ArsipEngine.buat(format, sumber, hasil, sandi, k)
            } catch (e: GagalOperasi) {
                galat = e.message
            } catch (e: Throwable) {
                galat = e.message ?: "Arsip gagal dibuat"
            } finally {
                sandi?.fill('\u0000')
            }
            utama.post {
                dialog.tutup()
                if (galat != null) {
                    AlertDialog.Builder(act).setTitle("Arsip gagal dibuat").setMessage(galat).setPositiveButton("Mengerti", null).show()
                } else if (r != null && r.dibatalkan) {
                    Ui.toast(act, "Dibatalkan")
                } else {
                    Ui.toastPanjang(act, "${hasil.name} dibuat (${formatUkuran(hasil.length())})")
                }
                selesai()
            }
        }
    }
}

/** Isi arsip: lihat, ekstrak semua atau sebagian, dan pratinjau satu berkas. */
class ArsipActivity : DasarActivity() {

    companion object {
        const val EXTRA_JALUR = "jalur"
    }

    private val utama = Handler(Looper.getMainLooper())
    private val pekerja = Executors.newSingleThreadExecutor()

    private lateinit var arsip: File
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val jalur = intent.getStringExtra(EXTRA_JALUR)
        if (jalur == null || !File(jalur).isFile) {
            Ui.toast(this, "Arsip tidak ditemukan")
            finish()
            return
        }
        arsip = File(jalur)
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
        muat()
    }

    override fun onDestroy() {
        super.onDestroy()
        sandi?.fill('\u0000')
        pekerja.shutdownNow()
        bersihkanPratinjau()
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
        kepala.judul.text = arsip.name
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
}
