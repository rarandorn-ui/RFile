package com.bosmuda.backupapk

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Menjelajah server jaringan (SMB, FTP, FTPS, SFTP, WebDAV): buka folder, unduh, unggah, buat folder,
 * ganti nama, dan hapus. Semua pekerjaan jaringan berjalan di satu thread latar, satu per satu.
 */
class JelajahServerActivity : DasarActivity() {

    companion object {
        const val EXTRA_ID = "id"

        fun buka(ctx: android.content.Context, id: String): Intent =
            Intent(ctx, JelajahServerActivity::class.java).putExtra(EXTRA_ID, id)
    }

    private val utama = Handler(Looper.getMainLooper())
    private val pekerja = Executors.newSingleThreadExecutor()
    private lateinit var store: ServerStore
    private lateinit var server: Server
    private var klien: KlienJauh? = null
    private var jalur = "/"
    private var tampil: List<BerkasJauh> = emptyList()
    private var sedangMemuat = false

    private lateinit var kepala: KepalaLayar
    private lateinit var teksJalur: TextView
    private lateinit var teksStatus: TextView
    private lateinit var daftarView: ListView
    private lateinit var teksKosong: TextView
    private val adapter = DaftarJauh()

    private val pilihUnggah = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) unggahBanyak(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ServerStore(this)
        val s = intent.getStringExtra(EXTRA_ID)?.let { store.ambilServer(it) }
        if (s == null) {
            Ui.toast(this, "Server itu sudah dihapus")
            finish()
            return
        }
        server = s

        val kolom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        kepala = KepalaLayar(this) { naikAtauKeluar() }
        kepala.judul.text = server.nama
        kepala.sub.text = server.alamat()
        kepala.sub.visibility = View.VISIBLE
        kepala.aksi(Ui.tombolIkon(this, Ik.refresh, cTeks) { muat() })
        kolom.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        teksJalur = Ui.teks(this, "/", 13f, cTeks2, satuBaris = true).apply {
            setPadding(dp(18), dp(4), dp(18), dp(8))
        }
        kolom.addView(teksJalur, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        teksStatus = Ui.teks(this, "", 12.5f, cTeks2).apply {
            setPadding(dp(18), 0, dp(18), dp(8))
            visibility = View.GONE
        }
        kolom.addView(teksStatus, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        daftarView = ListView(this).apply {
            divider = null
            dividerHeight = 0
            selector = android.graphics.drawable.ColorDrawable(0)
            clipToPadding = false
            setPadding(0, 0, 0, dp(84))
            adapter = this@JelajahServerActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> tampil.getOrNull(pos)?.let { ketuk(it) } }
            setOnItemLongClickListener { _, _, pos, _ -> tampil.getOrNull(pos)?.let { menuItem(it) }; true }
        }
        kolom.addView(daftarView, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))

        val akar = FrameLayout(this)
        akar.addView(kolom, FrameLayout.LayoutParams(Ui.ISI, Ui.ISI))
        teksKosong = Ui.teks(this, "", 14f, cTeks2).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        akar.addView(teksKosong, FrameLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS, Gravity.CENTER))
        akar.addView(
            Ui.fab(this, Ik.plus) { menuTambah() },
            FrameLayout.LayoutParams(dp(58), dp(58), Gravity.BOTTOM or Gravity.END).apply { marginEnd = dp(18); bottomMargin = dp(18) },
        )
        pasangTampilan(akar)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    naikAtauKeluar()
                }
            },
        )

        sambung()
    }

    override fun onDestroy() {
        super.onDestroy()
        utama.removeCallbacksAndMessages(null)
        val k = klien
        klien = null
        pekerja.execute {
            try {
                k?.close()
            } catch (e: Exception) {
                // Sudah putus
            }
            // Salinan sementara untuk dibuka dihapus. Penampil yang masih terbuka tetap bisa membaca berkasnya.
            try {
                File(cacheDir, "jauh").deleteRecursively()
            } catch (e: Exception) {
                // Dibiarkan, akan dibersihkan lain kali
            }
        }
        pekerja.shutdown()
    }

    private fun hidup(): Boolean = !isFinishing && !isDestroyed

    private fun aturStatus(teks: String?) {
        if (teks.isNullOrEmpty()) {
            teksStatus.visibility = View.GONE
        } else {
            teksStatus.text = teks
            teksStatus.visibility = View.VISIBLE
        }
    }

    private fun naikAtauKeluar() {
        if (jalur != "/" && klien != null) {
            jalur = JalurJauh.induk(jalur)
            muat()
        } else {
            finish()
        }
    }

    private fun gagal(e: Exception) {
        if (!hidup()) return
        val pesan = pesanJaringan(e)
        AlertDialog.Builder(this)
            .setTitle("Gagal")
            .setMessage(pesan)
            .setPositiveButton("Sambung ulang") { _, _ ->
                klien?.let { k -> pekerja.execute { try { k.close() } catch (x: Exception) { } } }
                klien = null
                sambung()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    // =====================================================================================
    // Sambungan dan daftar
    // =====================================================================================

    private fun sambung() {
        aturStatus("Menyambung ke ${server.alamat()}…")
        pekerja.execute {
            val k = FabrikKlien.buat(server, store.sandi(server.id), store)
            try {
                k.sambung()
                val awal = k.folderAwal()
                utama.post {
                    if (!hidup()) {
                        pekerja.execute { try { k.close() } catch (x: Exception) { } }
                        return@post
                    }
                    klien = k
                    jalur = awal
                    store.ubahStatus(server.id, 1)
                    muat()
                }
            } catch (e: Exception) {
                try {
                    k.close()
                } catch (x: Exception) {
                    // Sudah putus
                }
                store.ubahStatus(server.id, 2)
                utama.post {
                    if (!hidup()) return@post
                    aturStatus(null)
                    if (e is KunciBaru || e is KunciBerubah) {
                        aturStatus("Menunggu persetujuan kunci server")
                        tanyaKunci(this, store, server.id, e) { sambung() }
                    } else {
                        teksKosong.text = pesanJaringan(e)
                        teksKosong.visibility = View.VISIBLE
                        gagal(e)
                    }
                }
            }
        }
    }

    private fun muat() {
        val k = klien ?: return
        val dir = jalur
        sedangMemuat = true
        aturStatus("Memuat $dir…")
        teksJalur.text = dir
        pekerja.execute {
            try {
                val isi = k.daftar(dir).sortedWith(compareBy<BerkasJauh> { !it.folder }.thenBy { it.nama.lowercase() })
                utama.post {
                    if (!hidup() || dir != jalur) return@post
                    sedangMemuat = false
                    tampil = isi
                    aturStatus(null)
                    adapter.notifyDataSetChanged()
                    teksKosong.text = if (isi.isEmpty()) "Folder ini kosong" else ""
                    teksKosong.visibility = if (isi.isEmpty()) View.VISIBLE else View.GONE
                }
            } catch (e: Exception) {
                utama.post {
                    if (!hidup()) return@post
                    sedangMemuat = false
                    aturStatus(null)
                    gagal(e)
                }
            }
        }
    }

    /** Menjalankan satu pekerjaan jaringan di thread latar dengan dialog kemajuan. */
    private fun kerja(judul: String, total: Long = 0L, blok: (KlienJauh, Kemajuan) -> Unit, selesai: () -> Unit) {
        val k = klien ?: return
        val prog = Kemajuan().apply { byteTotal = total }
        val dialog = DialogKerja(this, judul, prog)
        dialog.tampil()
        pekerja.execute {
            var galat: Exception? = null
            try {
                blok(k, prog)
            } catch (e: Exception) {
                if (!prog.batal) galat = e
            }
            utama.post {
                dialog.tutup()
                if (!hidup()) return@post
                when {
                    prog.batal -> {
                        Ui.toast(this, "Dibatalkan")
                        muat()
                    }
                    galat != null -> gagal(galat)
                    else -> selesai()
                }
            }
        }
    }

    // =====================================================================================
    // Tampilan daftar
    // =====================================================================================

    private inner class DaftarJauh : BaseAdapter() {
        override fun getCount(): Int = tampil.size
        override fun getItem(position: Int): Any = tampil[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val baris = (convertView as? BarisBerkas) ?: BarisBerkas(this@JelajahServerActivity)
            val b = tampil[position]
            val item = ItemBerkas(File(b.nama), b.folder, b.ukuran, b.ubah, Kategori.dari(b.nama), dalamArsip = true)
            val ket = if (b.folder) "Folder" else formatTanggal(b.ubah)
            val besar = if (b.folder) "" else formatUkuran(b.ukuran)
            baris.atur(item, false, false, ket, besar)
            return baris
        }
    }

    private fun ketuk(b: BerkasJauh) {
        if (b.folder) {
            jalur = b.jalur
            muat()
        } else {
            unduh(b, keCache = true)
        }
    }

    private fun menuItem(b: BerkasJauh) {
        val p = ArrayList<Lembar.Pilihan>()
        if (!b.folder) {
            p.add(Lembar.Pilihan(Ik.download, "Unduh ke HP") { unduh(b, keCache = false) })
        }
        p.add(Lembar.Pilihan(Ik.edit, "Ganti nama") { gantiNama(b) })
        p.add(Lembar.Pilihan(Ik.trash, "Hapus", cMerah) { hapus(b) })
        Lembar.menu(this, b.nama, p)
    }

    private fun menuTambah() {
        Lembar.menu(
            this, "Di folder ini",
            listOf(
                Lembar.Pilihan(Ik.upload, "Unggah berkas dari HP") { pilihUnggah.launch(arrayOf("*/*")) },
                Lembar.Pilihan(Ik.folderplus, "Folder baru") { folderBaru() },
            ),
        )
    }

    // =====================================================================================
    // Operasi
    // =====================================================================================

    private fun unikNama(dir: File, nama: String): File {
        var f = File(dir, nama)
        if (!f.exists()) return f
        val dasar = nama.substringBeforeLast('.', nama)
        val ekstensi = if (nama.contains('.')) "." + nama.substringAfterLast('.') else ""
        var n = 1
        while (f.exists()) {
            f = File(dir, "$dasar ($n)$ekstensi")
            n++
        }
        return f
    }

    private fun unduh(b: BerkasJauh, keCache: Boolean) {
        val dir = if (keCache) File(cacheDir, "jauh") else File(Environment.getExternalStorageDirectory(), "Download/RFile")
        if (!dir.isDirectory && !dir.mkdirs()) {
            Ui.toast(this, "Folder tujuan di HP tidak bisa dibuat")
            return
        }
        val tujuan = unikNama(dir, b.nama)
        val sementara = File(dir, tujuan.name + ".unduh")
        kerja("Mengunduh ${b.nama}", b.ukuran, { k, prog ->
            try {
                FileOutputStream(sementara).use { o -> k.unduh(b.jalur, o, prog) }
                if (prog.batal) throw java.io.IOException("dibatalkan")
                if (!sementara.renameTo(tujuan)) throw java.io.IOException("berkas tidak bisa disimpan di HP")
            } catch (e: Exception) {
                sementara.delete()
                throw e
            }
        }) {
            if (keCache) {
                PembukaBerkas.buka(this, tujuan)
            } else {
                Ui.toastPanjang(this, "Tersimpan di ${tujuan.path}")
            }
        }
    }

    private fun infoUri(uri: Uri): Pair<String, Long> {
        var nama = uri.lastPathSegment?.substringAfterLast('/') ?: "berkas"
        var ukuran = -1L
        try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val iNama = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (iNama >= 0) c.getString(iNama)?.let { nama = it }
                    val iUkuran = c.getColumnIndex(OpenableColumns.SIZE)
                    if (iUkuran >= 0 && !c.isNull(iUkuran)) ukuran = c.getLong(iUkuran)
                }
            }
        } catch (e: Exception) {
            // Nama dari alamat dipakai saja
        }
        return nama to ukuran
    }

    private fun unggahBanyak(uris: List<Uri>) {
        val dir = jalur
        val daftar = uris.map { uri -> val (nama, ukuran) = infoUri(uri); Triple(uri, nama, ukuran) }
        val total = daftar.sumOf { max(0L, it.third) }
        kerja("Mengunggah ${daftar.size} berkas", total, { k, prog ->
            prog.berkasTotal = daftar.size
            for ((uri, nama, ukuran) in daftar) {
                if (prog.batal) break
                prog.nama = nama
                val masuk = contentResolver.openInputStream(uri) ?: throw GagalJaringan("$nama tidak bisa dibaca dari HP")
                masuk.use { k.unggah(it, ukuran, JalurJauh.gabung(dir, nama), prog) }
                prog.berkasSelesai++
            }
        }) {
            Ui.toast(this, "Unggahan selesai")
            muat()
        }
    }

    private fun folderBaru() {
        val dir = jalur
        Ui.tanyaTeks(this, "Folder baru", "", "Nama folder", "Buat") { nama ->
            val n = nama.trim()
            if (n.isEmpty() || n.contains('/')) {
                Ui.toast(this, "Nama folder tidak boleh kosong atau mengandung /")
                return@tanyaTeks
            }
            kerja("Membuat folder", 0L, { k, _ -> k.buatFolder(JalurJauh.gabung(dir, n)) }) { muat() }
        }
    }

    private fun gantiNama(b: BerkasJauh) {
        val induk = JalurJauh.induk(b.jalur)
        Ui.tanyaTeks(this, "Ganti nama", b.nama, "Nama baru", "Ganti") { baru ->
            val n = baru.trim()
            if (n.isEmpty() || n.contains('/')) {
                Ui.toast(this, "Nama tidak boleh kosong atau mengandung /")
                return@tanyaTeks
            }
            if (n == b.nama) return@tanyaTeks
            kerja("Mengganti nama", 0L, { k, _ -> k.ganti(b.jalur, JalurJauh.gabung(induk, n)) }) { muat() }
        }
    }

    private fun hapus(b: BerkasJauh) {
        val pesan = if (b.folder) {
            "Folder \"${b.nama}\" beserta SEMUA isinya dihapus dari server. Tidak bisa dikembalikan."
        } else {
            "\"${b.nama}\" dihapus dari server. Tidak bisa dikembalikan."
        }
        Ui.tanyaYa(this, "Hapus ${b.nama}?", pesan, "Hapus") {
            kerja("Menghapus ${b.nama}", 0L, { k, _ -> k.hapus(b.jalur, b.folder) }) { muat() }
        }
    }
}
