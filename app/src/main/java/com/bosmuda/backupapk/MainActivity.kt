package com.bosmuda.backupapk

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.doAfterTextChanged
import androidx.documentfile.provider.DocumentFile
import java.io.File

class MainActivity : DasarActivity() {

    /** Satu aplikasi yang bisa dicadangkan. [sumber] berisi jalur semua file APK-nya. */
    private data class AplikasiItem(
        val nama: String,
        val paket: String,
        val sumber: List<String>,
        val versi: String = "",
    )

    private val main = Handler(Looper.getMainLooper())

    private lateinit var kepalaLayar: KepalaLayar
    private lateinit var halamanAplikasi: LinearLayout
    private lateinit var halamanKirim: LinearLayout
    private lateinit var halamanPengaturan: LinearLayout
    private lateinit var navAplikasi: Button
    private lateinit var navKirim: Button
    private lateinit var navPengaturan: Button

    private lateinit var rgTujuan: RadioGroup
    private lateinit var rbInternal: RadioButton
    private lateinit var rbSd: RadioButton
    private lateinit var tvFolder: TextView
    private lateinit var etCari: EditText
    private lateinit var tvStatus: TextView
    private lateinit var listApp: ListView
    private lateinit var btnPilihFolder: Button
    private lateinit var btnCadangkan: Button
    private lateinit var btnKirimCepat: View
    private lateinit var btnTerimaCepat: View
    private lateinit var btnPilihBerkas: View
    private lateinit var btnPasangApk: View
    private lateinit var btnDukung: Button
    private lateinit var etNamaHp: EditText
    private lateinit var cbSambungLangsung: CheckBox
    private lateinit var adapterList: BaseAdapter

    // Panel masalah kartu SD di halaman Aplikasi: izin, kartu tidak terbaca, atau folder tidak bisa ditulis
    private lateinit var panelSd: LinearLayout
    private lateinit var tvSdJudul: TextView
    private lateinit var tvSdIsi: TextView
    private lateinit var btnSdUtama: Button
    private lateinit var btnSdKedua: Button
    private var keadaanSdTerakhir = KeadaanSd.SIAP

    // Dicatat saat minta izin kartu SD. Setelah izin diberi, cadangan lanjut sendiri.
    private var lanjutSetelahIzin = false

    // Semua aplikasi, dan hasil pencarian yang sedang ditampilkan
    private var daftar: List<AplikasiItem> = emptyList()
    private var tampil: List<AplikasiItem> = emptyList()

    // Nama paket yang dicentang. Tetap tersimpan walaupun daftarnya sedang disaring.
    private val dicentang = mutableSetOf<String>()

    // Folder tujuan dipilih terpisah untuk memori internal dan kartu SD
    private var folderInternal: Uri? = null
    private var folderSd: Uri? = null

    // Dicatat saat tombol pilih folder ditekan, supaya hasil pemilihan masuk ke tujuan yang benar
    private var sedangPilihSd = false
    private var sedangJalan = false

    // Pekerjaan yang menunggu folder tujuan. Dijalankan setelah folder dipilih.
    private var lanjutSetelahFolder: (() -> Unit)? = null

    // Pemilih folder sistem. Bisa dipakai untuk memori internal maupun kartu SD.
    private val pilihFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) {
            // Pemilihan dibatalkan, pekerjaan yang menunggu folder ikut dibatalkan
            lanjutSetelahFolder = null
            return@registerForActivityResult
        }
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: SecurityException) {
            // Izin tidak bisa disimpan permanen, tetap lanjut untuk sesi ini
        }
        // LOST.DIR dibuat sistem kartu SD untuk berkas yang dipulihkan, bukan untuk simpanan
        if (DocumentFile.fromTreeUri(this, uri)?.name.equals("LOST.DIR", ignoreCase = true)) {
            Toast.makeText(
                this,
                "LOST.DIR itu folder pemulihan sistem. Pilih folder lain, misalnya Download atau buat folder baru.",
                Toast.LENGTH_LONG
            ).show()
            lanjutSetelahFolder = null
            return@registerForActivityResult
        }

        // Folder RFile dibuat otomatis di dalam folder yang dipilih, kecuali folder yang dipilih memang RFile
        val tujuan = buatFolderRFileDi(uri) ?: run {
            Toast.makeText(this, "Folder RFile tidak bisa dibuat di sini. Berkas disimpan langsung di folder ini.", Toast.LENGTH_LONG).show()
            uri
        }
        val kunci = if (sedangPilihSd) KUNCI_SD else KUNCI_INTERNAL
        getSharedPreferences(PREF, MODE_PRIVATE)
            .edit()
            .putString(kunci, tujuan.toString())
            .apply()

        if (sedangPilihSd) folderSd = tujuan else folderInternal = tujuan
        tampilkanFolder()

        // Kalau ada pekerjaan yang menunggu folder ini, langsung dilanjutkan
        val lanjut = lanjutSetelahFolder
        lanjutSetelahFolder = null
        lanjut?.invoke()
    }

    // Pemilih berkas untuk "Simpan file dari HP": satu atau lebih berkas apa saja
    private val pilihBerkas = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) tanyaSimpanTerima(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Header RFile di atas, isi halaman dari layout di bawahnya. Judulnya berganti mengikuti halaman.
        kepalaLayar = KepalaLayar(this) { finish() }
        val akarLayar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        akarLayar.addView(kepalaLayar, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        akarLayar.addView(
            layoutInflater.inflate(R.layout.activity_main, akarLayar, false),
            LinearLayout.LayoutParams(Ui.ISI, 0, 1f),
        )
        pasangTampilan(akarLayar)

        halamanAplikasi = findViewById(R.id.halamanAplikasi)
        halamanKirim = findViewById(R.id.halamanKirim)
        halamanPengaturan = findViewById(R.id.halamanPengaturan)
        navAplikasi = findViewById(R.id.navAplikasi)
        navKirim = findViewById(R.id.navKirim)
        navPengaturan = findViewById(R.id.navPengaturan)

        rgTujuan = findViewById(R.id.rgTujuan)
        rbInternal = findViewById(R.id.rbInternal)
        rbSd = findViewById(R.id.rbSd)
        tvFolder = findViewById(R.id.tvFolder)
        etCari = findViewById(R.id.etCari)
        tvStatus = findViewById(R.id.tvStatus)
        listApp = findViewById(R.id.listApp)
        btnPilihFolder = findViewById(R.id.btnPilihFolder)
        btnCadangkan = findViewById(R.id.btnCadangkan)
        btnKirimCepat = findViewById(R.id.btnKirimCepat)
        btnTerimaCepat = findViewById(R.id.btnTerimaCepat)
        btnPilihBerkas = findViewById(R.id.btnPilihBerkas)
        btnPasangApk = findViewById(R.id.btnPasangApk)
        btnDukung = findViewById(R.id.btnDukung)
        btnCadangkan.gayaUtama()
        btnPilihFolder.gayaGaris()
        btnDukung.gayaGaris()
        findViewById<View>(R.id.tvJudul).visibility = View.GONE // judul sudah ada di header RFile
        etNamaHp = findViewById(R.id.etNamaHp)
        cbSambungLangsung = findViewById(R.id.cbSambungLangsung)

        // Pengaturan Kirim Cepat: nama HP dan sambung langsung. Disimpan setiap kali berubah.
        etNamaHp.hint = android.os.Build.MODEL.orEmpty().ifBlank { "HP Android" }
        etNamaHp.setText(PengaturanKirim.namaTersimpan(this))
        etNamaHp.doAfterTextChanged { PengaturanKirim.simpanNama(this, it?.toString().orEmpty()) }
        cbSambungLangsung.isChecked = PengaturanKirim.sambungLangsung(this)
        cbSambungLangsung.setOnCheckedChangeListener { _, aktif -> PengaturanKirim.aturSambungLangsung(this, aktif) }
        pasangPengaturanTambahan()

        navAplikasi.setOnClickListener { tampilkanHalaman(0) }
        navKirim.setOnClickListener { tampilkanHalaman(1) }
        navPengaturan.setOnClickListener { tampilkanHalaman(2) }
        tampilkanHalaman(0)

        listApp.choiceMode = ListView.CHOICE_MODE_MULTIPLE
        adapterList = DaftarAplikasi()
        listApp.adapter = adapterList

        // Mencatat centang ke daftar paket, supaya tidak hilang saat daftar disaring
        listApp.setOnItemClickListener { _, _, posisi, _ ->
            val paket = tampil.getOrNull(posisi)?.paket ?: return@setOnItemClickListener
            if (listApp.isItemChecked(posisi)) dicentang.add(paket) else dicentang.remove(paket)
            perbaruiStatus()
        }

        etCari.doAfterTextChanged { terapkanPencarian() }

        buatPanelSd()

        val prefs = getSharedPreferences(PREF, MODE_PRIVATE)
        folderInternal = prefs.getString(KUNCI_INTERNAL, null)?.let { Uri.parse(it) }
        folderSd = prefs.getString(KUNCI_SD, null)?.let { Uri.parse(it) }
        // Pilihan "Simpan ke" diingat, supaya tidak kembali ke Memori internal setiap aplikasi dibuka
        if (prefs.getBoolean(KUNCI_PILIH_SD, false)) rbSd.isChecked = true else rbInternal.isChecked = true
        tampilkanFolder()

        rgTujuan.setOnCheckedChangeListener { _, _ ->
            getSharedPreferences(PREF, MODE_PRIVATE).edit().putBoolean(KUNCI_PILIH_SD, rbSd.isChecked).apply()
            tampilkanFolder()
        }
        btnPilihFolder.setOnClickListener {
            sedangPilihSd = rbSd.isChecked
            if (sedangPilihSd) pilihKartuSd() else bukaPemilihFolder()
        }
        // Pertama kali dibuka dan belum ada tujuan: tanya sekali. Bisa diganti kapan saja di sini.
        if (folderInternal == null && folderSd == null && !prefs.getBoolean(KUNCI_SUDAH_TANYA, false)) {
            prefs.edit().putBoolean(KUNCI_SUDAH_TANYA, true).apply()
            tanyaFolderTujuan()
        }
        btnCadangkan.setOnClickListener { cadangkan() }
        btnKirimCepat.setOnClickListener { bukaPilihKirim() }
        btnTerimaCepat.setOnClickListener { terimaCepat() }
        // Pasang APK langsung lewat pemasang Android, tanpa file manager. Alasan gagal ditampilkan apa adanya.
        btnPasangApk.setOnClickListener {
            if (!sedangJalan) {
                startActivity(
                    Intent(this, PilihBerkasActivity::class.java)
                        .putExtra(PilihBerkasActivity.EXTRA_PASANG, true)
                )
            }
        }
        btnPilihBerkas.setOnClickListener { pilihBerkas.launch(arrayOf("*/*")) }
        btnDukung.setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(LINK_DUKUNG)))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, "Tidak ada browser untuk membuka link", Toast.LENGTH_SHORT).show()
            }
        }

        // Kalau aplikasi ini dibuka lewat menu Bagikan dari aplikasi lain, langsung tawarkan simpan
        val masuk = ambilBerkasDariIntent()
        if (masuk.isNotEmpty()) {
            main.post { bukaPilihKirim(masuk) }
        } else if (intent?.action == Intent.ACTION_SEND || intent?.action == Intent.ACTION_SEND_MULTIPLE) {
            Toast.makeText(this, "Yang dibagikan itu teks. Hanya berkas yang bisa disimpan", Toast.LENGTH_LONG).show()
        }

        // Pertama kali dibuka: folder tujuan ditanyakan sekali. Setelah itu langsung dipakai.
        // Dibuka dari Beranda (ada halaman atau aksi): tidak perlu tanya folder dua kali.
        // Terima Cepat menanyakan folder sendiri, Cadangkan memakai folder otomatis, dan Pengaturan punya pilihan folder.
        val dariBeranda = intent?.hasExtra(EXTRA_HALAMAN) == true || intent?.getStringExtra(EXTRA_AKSI) != null
        if (masuk.isEmpty() && !dariBeranda && folderAktif() == null) main.post { tanyaFolderTujuan() }

        // Android 13 ke atas: izin notifikasi supaya notifikasi progres salin bisa tampil
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            izinNotifikasi.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }

        // Centang dikembalikan kalau layar dibuat ulang (mis. setelah tema E-Ink diganti)
        savedInstanceState?.getStringArrayList(KUNCI_CENTANG)?.let { dicentang.addAll(it) }
        muatDaftarAplikasi()

        // Dari layar Beranda: buka halaman tertentu, atau langsung Terima Cepat
        if (intent?.hasExtra(EXTRA_HALAMAN) == true) tampilkanHalaman(intent.getIntExtra(EXTRA_HALAMAN, 0))
        if (intent?.getStringExtra(EXTRA_AKSI) == AKSI_TERIMA) main.post { terimaCepat() }
    }

    private val izinNotifikasi = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(KUNCI_CENTANG, ArrayList(dicentang))
    }

    override fun onResume() {
        super.onResume()
        // Lanjut otomatis hanya kalau pengguna baru saja minta izin kartu SD dari panel
        val lanjut = lanjutSetelahIzin
        lanjutSetelahIzin = false
        perbaruiPanelSd()
        if (lanjut && keadaanSdTerakhir == KeadaanSd.SIAP) cadangkan()
    }

    /** Menampilkan satu halaman saja. Tombol halaman yang aktif dibuat lebih terang. */
    private fun tampilkanHalaman(nomor: Int) {
        val halaman = listOf(halamanAplikasi, halamanKirim, halamanPengaturan)
        val tombol = listOf(navAplikasi, navKirim, navPengaturan)
        halaman.forEachIndexed { i, v -> v.visibility = if (i == nomor) View.VISIBLE else View.GONE }
        tombol.forEachIndexed { i, b -> if (i == nomor) b.gayaUtama() else b.gayaGaris() }
        kepalaLayar.judul.text = listOf("Cadangkan aplikasi", "Kirim & Terima", "Pengaturan")[nomor]
    }

    /** Folder tujuan yang sedang dipilih di pilihan "Simpan ke". */
    private fun folderAktif(): Uri? = if (rbSd.isChecked) folderSd else folderInternal

    /**
     * Kartu SD: membuat folder RFile sendiri di akar kartu SD. Butuh izin Akses ke semua file.
     * Mengembalikan null kalau izin belum ada atau kartu SD tidak ditemukan.
     */
    private fun folderSdOtomatis(): Uri? {
        if (!punyaAksesSemuaFile()) return null
        val akar = akarKartuSd() ?: return null
        val dir = File(akar, "RFile")
        if (!dir.exists() && !dir.mkdirs()) return null
        val uri = Uri.fromFile(dir)
        folderSd = uri
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString(KUNCI_SD, uri.toString()).apply()
        tampilkanFolder()
        Toast.makeText(this, "Dipakai folder RFile di kartu SD. Bisa diganti di Pengaturan.", Toast.LENGTH_LONG).show()
        return uri
    }

    private fun punyaAksesSemuaFile(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            android.os.Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    /** Akar kartu SD (bukan memori internal). Null kalau tidak ada kartu SD. */
    private fun akarKartuSd(): File? {
        val internal = android.os.Environment.getExternalStorageDirectory().canonicalPath
        return getExternalFilesDirs(null).filterNotNull()
            .map { File(it.absolutePath.substringBefore("/Android/")) }
            .firstOrNull { it.isDirectory && it.canWrite() && it.canonicalPath != internal }
    }

    /**
     * Kalau folder memori internal belum dipilih, pakai Download/RFile otomatis supaya tidak bertanya berulang.
     * Kartu SD tidak bisa otomatis, jadi tetap harus dipilih. Mengembalikan null kalau tidak bisa.
     */
    private fun folderCadanganOtomatis(): Uri? {
        if (rbSd.isChecked) return folderSdOtomatis()
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q &&
            checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) return null
        val uri = folderDownloadRFile()
        folderInternal = uri
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString(KUNCI_INTERNAL, uri.toString()).apply()
        tampilkanFolder()
        Toast.makeText(this, "Dipakai folder Download/RFile. Bisa diganti di Pengaturan.", Toast.LENGTH_LONG).show()
        return uri
    }

    /**
     * Membuka pemilih folder sistem. Di sebagian STB/Android TV, pemilih ini tidak ada,
     * jadi tidak boleh membuat app tertutup: cukup beri tahu pengguna.
     */
    private fun bukaPemilihFolder() {
        try {
            pilihFolder.launch(folderAktif() ?: akarPenyimpananUntuk(rbSd.isChecked))
        } catch (e: ActivityNotFoundException) {
            tawarkanFolderDownload()
        } catch (e: SecurityException) {
            tawarkanFolderDownload()
        }
    }

    // Dipakai kalau pemilih folder tidak ada: tawarkan Download/RFile sebagai gantinya
    private fun tawarkanFolderDownload() {
        if (sedangPilihSd) {
            lanjutSetelahFolder = null
            Toast.makeText(this, "Kartu SD tidak bisa dipilih di perangkat ini", Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Pemilih folder tidak ada")
            .setMessage("Perangkat ini tidak punya pemilih folder. Berkas disimpan di Download/RFile di memori internal.")
            .setPositiveButton("Pakai Download/RFile") { _, _ -> pakaiFolderDownload() }
            .setNegativeButton("Batal") { _, _ -> lanjutSetelahFolder = null }
            .setOnCancelListener { lanjutSetelahFolder = null }
            .show()
    }

    // Di Android 10 ke bawah, menulis ke folder Download butuh izin penyimpanan biasa
    private val izinTulis = registerForActivityResult(ActivityResultContracts.RequestPermission()) { diberi ->
        if (diberi) {
            simpanFolderDownload()
        } else {
            lanjutSetelahFolder = null
            Toast.makeText(this, "Izin penyimpanan dibutuhkan untuk Download/RFile", Toast.LENGTH_LONG).show()
        }
    }

    private fun pakaiFolderDownload() {
        val perluIzin = Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q &&
            checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        if (perluIzin) {
            izinTulis.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            simpanFolderDownload()
        }
    }

    private fun simpanFolderDownload() {
        val uri = folderDownloadRFile()
        folderInternal = uri
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString(KUNCI_INTERNAL, uri.toString()).apply()
        tampilkanFolder()
        val lanjut = lanjutSetelahFolder
        lanjutSetelahFolder = null
        lanjut?.invoke()
    }

    /**
     * Akar penyimpanan yang dibuka pertama kali di pemilih folder, sesuai pilihan Kartu SD atau Memori internal.
     * Tanpa ini pemilih membuka lokasi terakhir yang dipakai sistem, sering kali LOST.DIR di kartu SD.
     */
    private fun akarPenyimpananUntuk(sd: Boolean): Uri? {
        val penyedia = "com.android.externalstorage.documents"
        if (!sd) return DocumentsContract.buildDocumentUri(penyedia, "primary:")
        // Folder aplikasi di kartu SD berbentuk /storage/XXXX-XXXX/Android/..., dari situ diambil ID volumenya
        val dirSd = getExternalFilesDirs(null).filterNotNull()
            .firstOrNull { !it.absolutePath.startsWith("/storage/emulated") } ?: return null
        val volume = dirSd.absolutePath.substringAfter("/storage/", "").substringBefore("/")
        if (volume.isEmpty()) return null
        return DocumentsContract.buildDocumentUri(penyedia, "$volume:")
    }

    private fun namaTujuan(): String = if (rbSd.isChecked) "kartu SD" else "memori internal"

    /**
     * Menanyakan folder tujuan. Ditanyakan sekali saat pertama kali dibuka, dan juga saat folder belum ada
     * sementara ada pekerjaan yang perlu disimpan. Setelah dipilih, folder itu dipakai terus tanpa ditanya lagi.
     */
    private fun tanyaFolderTujuan(lanjut: (() -> Unit)? = null) {
        lanjutSetelahFolder = lanjut
        AlertDialog.Builder(this)
            .setTitle("Pilih folder tujuan")
            .setMessage(
                "Pilih folder tempat berkas disimpan di ${namaTujuan()}.\n\n" +
                    "Pilihan ini cuma ditanyakan sekali. Setelah itu berkas langsung disimpan ke folder yang sama. Bisa diganti nanti di halaman Pengaturan."
            )
            .setPositiveButton("Pilih folder") { _, _ ->
                sedangPilihSd = rbSd.isChecked
                if (sedangPilihSd) pilihKartuSd() else bukaPemilihFolder()
            }
            .setNegativeButton("Nanti") { _, _ -> lanjutSetelahFolder = null }
            .setOnCancelListener { lanjutSetelahFolder = null }
            .show()
    }

    /**
     * Membuat folder RFile di dalam folder yang dipilih. Kalau sudah ada, dipakai ulang.
     * Kalau folder yang dipilih sendiri bernama RFile, langsung dipakai. Null kalau gagal.
     */
    private fun buatFolderRFileDi(pilihan: Uri): Uri? {
        val folder = DocumentFile.fromTreeUri(this, pilihan) ?: return null
        if (folder.name.equals("RFile", ignoreCase = true)) return folder.uri
        folder.findFile("RFile")?.takeIf { it.isDirectory }?.let { return it.uri }
        return folder.createDirectory("RFile")?.uri
    }

    /**
     * Kartu SD: RFile langsung dibuat di akar kartu, tanpa folder perantara. Pemilih folder Android
     * tidak mengizinkan akar kartu dipilih, jadi butuh izin Akses ke semua file.
     */
    private fun pilihKartuSd() {
        if (!Penyimpanan.punyaAkses(this)) {
            lanjutSetelahFolder = null
            Toast.makeText(this, "Izinkan Akses ke semua file dulu, lalu kembali ke RFile.", Toast.LENGTH_LONG).show()
            Penyimpanan.bukaPengaturanAkses(this)
            return
        }
        val uri = folderSdOtomatis()
        if (uri == null) {
            lanjutSetelahFolder = null
            Toast.makeText(this, "Kartu SD tidak ditemukan atau tidak bisa ditulis.", Toast.LENGTH_LONG).show()
            return
        }
        val lanjut = lanjutSetelahFolder
        lanjutSetelahFolder = null
        lanjut?.invoke()
    }

    private fun tampilkanFolder() {
        val uri = folderAktif()
        tvFolder.text = if (uri == null) {
            if (rbSd.isChecked) {
                "Folder di kartu SD belum dipilih. Di halaman Pengaturan, pilih folder tujuan."
            } else {
                "Folder di memori internal belum dipilih. Di halaman Pengaturan, pilih folder tujuan."
            }
        } else {
            val nama = try {
                dokumenTujuan(this, uri)?.name
            } catch (e: Exception) {
                null
            }
            "Folder di ${namaTujuan()}: ${nama ?: "(tidak diketahui)"}"
        }
        perbaruiPanelSd()
    }

    /** Mengambil daftar aplikasi pengguna (bukan aplikasi bawaan HP) di latar belakang. */
    private fun muatDaftarAplikasi() {
        tvStatus.text = "Memuat daftar aplikasi..."
        Thread {
            val pm = packageManager
            val hasil = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 && it.packageName != packageName }
                .map { info ->
                    val sumber = mutableListOf(info.sourceDir)
                    info.splitSourceDirs?.forEach { sumber.add(it) }
                    AplikasiItem(
                        nama = pm.getApplicationLabel(info).toString(),
                        paket = info.packageName,
                        sumber = sumber,
                        versi = runCatching { pm.getPackageInfo(info.packageName, 0).versionName }
                            .getOrNull().orEmpty(),
                    )
                }
                .sortedBy { it.nama.lowercase() }

            main.post {
                daftar = hasil
                terapkanPencarian()
            }
        }.start()
    }

    /** Menyaring daftar sesuai isi kolom cari, lalu memasang kembali centang yang sudah ada. */
    private fun terapkanPencarian() {
        val kata = etCari.text?.toString()?.trim()?.lowercase().orEmpty()
        tampil = if (kata.isEmpty()) {
            daftar
        } else {
            daftar.filter { it.nama.lowercase().contains(kata) || it.paket.lowercase().contains(kata) }
        }

        adapterList.notifyDataSetChanged()

        listApp.clearChoices()
        tampil.forEachIndexed { i, app -> listApp.setItemChecked(i, app.paket in dicentang) }

        perbaruiStatus()
    }

    /** Baris daftar aplikasi dengan ikon. Centang tetap dicatat oleh ListView dan di [dicentang]. */
    private inner class DaftarAplikasi : BaseAdapter() {
        override fun getCount(): Int = tampil.size
        override fun getItem(posisi: Int): Any = tampil[posisi]
        override fun getItemId(posisi: Int): Long = posisi.toLong()

        override fun getView(posisi: Int, convert: View?, parent: ViewGroup?): View {
            val app = tampil[posisi]
            val baris = (convert as? BarisCentang) ?: BarisCentang(this@MainActivity)
            baris.nama.text = app.nama
            baris.setChecked(app.paket in dicentang)
            baris.ikon.setImageDrawable(null)
            val kunci = "app:${app.paket}"
            baris.ikon.tag = kunci
            IkonCache.ambil(kunci, { bitmapDariDrawable(packageManager.getApplicationIcon(app.paket), 96) }) { bmp ->
                if (baris.ikon.tag == kunci) baris.ikon.setImageBitmap(bmp)
            }
            return baris
        }
    }

    private fun perbaruiStatus() {
        tvStatus.text = "Menampilkan ${tampil.size} dari ${daftar.size} aplikasi. Dipilih: ${dicentang.size}"
    }

    private fun cadangkan() {
        if (sedangJalan) return

        // Kartu SD dicek dulu. Kalau belum siap, panel di halaman Aplikasi yang menjelaskan langkahnya
        perbaruiPanelSd()
        if (keadaanSdTerakhir != KeadaanSd.SIAP) return

        val uri = folderAktif() ?: folderCadanganOtomatis()
        if (uri == null) {
            tanyaFolderTujuan { cadangkan() }
            return
        }

        val terpilih = daftar.filter { it.paket in dicentang }
        if (terpilih.isEmpty()) {
            Toast.makeText(this, "Centang aplikasi yang mau dicadangkan", Toast.LENGTH_SHORT).show()
            return
        }

        val lokasi = namaTujuan()

        kunciTombol(true)
        SalinLayanan.mulai(this, "Menyalin cadangan...")

        Thread {
            val root = try {
                dokumenTujuan(this@MainActivity, uri)
            } catch (e: Exception) {
                null
            }
            if (root == null || !root.canWrite()) {
                main.post { selesai("Folder tujuan tidak bisa ditulis. Pilih ulang folder tujuan.") }
                return@Thread
            }

            var berhasil = 0
            val gagal = mutableListOf<String>()

            terpilih.forEachIndexed { i, app ->
                val teksSalin = "Menyalin ${app.nama} (${i + 1}/${terpilih.size}) ke $lokasi..."
                main.post {
                    tvStatus.text = teksSalin
                    SalinLayanan.perbarui(this@MainActivity, teksSalin)
                }
                try {
                    val dasarNama = namaBerkasAplikasi(app)
                    if (app.sumber.size == 1) {
                        // Aplikasi biasa: satu file .apk, langsung bisa dipasang
                        val tujuanFile = BerkasUtil.buatBerkas(root, "$dasarNama.apk") ?: throw IllegalStateException("file tujuan tidak bisa dibuat di folder ini")
                        val out = contentResolver.openOutputStream(tujuanFile.uri)
                            ?: throw IllegalStateException("file tujuan tidak bisa dibuka untuk ditulis")
                        File(app.sumber[0]).inputStream().use { masuk ->
                            out.use { keluar -> masuk.copyTo(keluar) }
                        }
                    } else {
                        // Aplikasi terpisah (split): semua bagian disalin apa adanya ke folder sendiri, tidak digabung
                        // dan tidak ditandatangani ulang, supaya tanda tangan asli tetap utuh dan bisa dipasang bersamaan
                        val bagian = app.sumber.map { File(it) }
                        val folderApp = CadanganSplit.folderUnik(root, dasarNama)
                        try {
                            CadanganSplit.salinBagian(this@MainActivity, folderApp, bagian)
                            // info.txt ditulis paling akhir: penanda bahwa folder ini sudah lengkap
                            val dasarApk = bagian.firstOrNull { it.name == "base.apk" } ?: bagian[0]
                            CadanganSplit.tulisInfo(
                                this@MainActivity,
                                folderApp,
                                app.nama,
                                app.paket,
                                app.versi,
                                CadanganSplit.sidikJari(dasarApk),
                                bagian.map { it.name },
                            )
                        } catch (e: Exception) {
                            runCatching { folderApp.delete() }
                            throw e
                        }
                    }
                    berhasil++
                } catch (e: Exception) {
                    gagal.add("${app.nama}: ${alasanGagal(e)}")
                }
            }

            val ringkasan = "Selesai di $lokasi. Berhasil: $berhasil dari ${terpilih.size}."
            val pesan = if (gagal.isEmpty()) {
                ringkasan
            } else {
                ringkasan + "\nGagal:\n" + gagal.joinToString("\n")
            }
            main.post { selesai(pesan) }
        }.start()
    }

    /** Tombol Kirim Cepat dan berkas yang dibagikan dari aplikasi lain: buka layar Pilih File. */
    private fun bukaPilihKirim(awal: List<Uri> = emptyList()) {
        if (sedangJalan) return
        startActivity(Intent(this, PilihKirimActivity::class.java).apply {
            if (awal.isNotEmpty()) {
                putStringArrayListExtra(PilihKirimActivity.EXTRA_AWAL, ArrayList(awal.map { it.toString() }))
            }
        })
    }

    /** Terima Cepat: buka layar penerima. Berkas yang masuk disimpan ke folder tujuan. */
    private fun terimaCepat() {
        if (sedangJalan) return

        val folder = folderAktif()
        if (folder == null) {
            tanyaFolderTujuan { terimaCepat() }
            return
        }

        startActivity(Intent(this, KirimCepatActivity::class.java).apply {
            putExtra(KirimCepatActivity.EXTRA_MODE, KirimCepatActivity.MODE_TERIMA)
            putExtra(KirimCepatActivity.EXTRA_FOLDER, folder.toString())
        })
    }

    /** Berkas yang masuk dari menu Bagikan aplikasi lain. */
    @Suppress("DEPRECATION")
    private fun ambilBerkasDariIntent(): List<Uri> {
        val masuk = intent ?: return emptyList()
        return when (masuk.action) {
            Intent.ACTION_SEND -> listOfNotNull(masuk.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> masuk.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> emptyList()
        }
    }

    /** Nama berkas asli dari penyedia file. Kalau tidak ada, dicoba dari alamat Uri-nya. */
    private fun namaBerkas(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0).orEmpty()
            }
        } catch (e: Exception) {
            // Lanjut ke cara cadangan di bawah
        }
        return uri.lastPathSegment?.substringAfterLast('/').orEmpty()
    }

    /** Mengambil nama tiap berkas, lalu minta konfirmasi sebelum disimpan. Berkas apa saja diterima. */
    private fun tanyaSimpanTerima(uris: List<Uri>) {
        if (sedangJalan) {
            Toast.makeText(this, "Tunggu proses sebelumnya selesai", Toast.LENGTH_SHORT).show()
            return
        }
        if (folderAktif() == null) {
            tanyaFolderTujuan { tanyaSimpanTerima(uris) }
            return
        }

        val diterima = uris.mapIndexed { i, uri ->
            uri to namaBerkas(uri).ifBlank { "berkas_${i + 1}" }
        }

        val lokasi = namaTujuan()
        val daftarNama = diterima.take(10).joinToString("\n") { "• ${it.second}" }
        val sisa = if (diterima.size > 10) "\n...dan ${diterima.size - 10} berkas lain" else ""

        AlertDialog.Builder(this)
            .setTitle("Simpan ${diterima.size} berkas?")
            .setMessage("Berkas akan disalin ke $lokasi:\n$daftarNama$sisa")
            .setPositiveButton("Simpan") { _, _ -> simpanTerima(diterima, lokasi) }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Menyalin berkas yang diterima ke folder tujuan yang sedang dipilih. */
    private fun simpanTerima(berkas: List<Pair<Uri, String>>, lokasi: String) {
        val uri = folderAktif() ?: return
        kunciTombol(true)
        tvStatus.text = "Menyalin ${berkas.size} berkas ke $lokasi..."

        Thread {
            val root = try {
                dokumenTujuan(this@MainActivity, uri)
            } catch (e: Exception) {
                null
            }
            if (root == null || !root.canWrite()) {
                main.post { selesai("Folder tujuan tidak bisa ditulis. Pilih ulang folder tujuan.") }
                return@Thread
            }

            var berhasil = 0
            val gagal = mutableListOf<String>()

            berkas.forEachIndexed { i, (sumberBerkas, nama) ->
                main.post { tvStatus.text = "Menyalin $nama (${i + 1}/${berkas.size}) ke $lokasi..." }
                try {
                    val bersih = BerkasUtil.namaAman(nama)
                    val tujuanFile = BerkasUtil.buatBerkas(root, bersih)
                        ?: throw IllegalStateException("file tujuan tidak bisa dibuat di folder ini")
                    val masuk = contentResolver.openInputStream(sumberBerkas)
                        ?: throw IllegalStateException("tidak bisa membaca berkas")
                    val keluar = contentResolver.openOutputStream(tujuanFile.uri)
                        ?: throw IllegalStateException("file tujuan tidak bisa dibuka untuk ditulis")
                    masuk.use { a -> keluar.use { b -> a.copyTo(b) } }
                    berhasil++
                } catch (e: Exception) {
                    gagal.add("$nama: ${alasanGagal(e)}")
                }
            }

            val ringkasan = "Selesai di $lokasi. Berhasil: $berhasil dari ${berkas.size}."
            val pesan = if (gagal.isEmpty()) {
                ringkasan
            } else {
                ringkasan + "\nGagal:\n" + gagal.joinToString("\n")
            }
            main.post { selesai(pesan) }
        }.start()
    }

    /** Mengatur tombol-tombol saat ada proses yang sedang berjalan. */
    private fun kunciTombol(kunci: Boolean) {
        sedangJalan = kunci
        btnCadangkan.isEnabled = !kunci && keadaanSdTerakhir == KeadaanSd.SIAP
        // Baris menu bukan Button, jadi diredupkan sendiri saat terkunci
        for (baris in listOf(btnKirimCepat, btnTerimaCepat, btnPilihBerkas, btnPasangApk)) {
            baris.isEnabled = !kunci
            baris.alpha = if (kunci) 0.4f else 1f
        }
        btnPilihFolder.isEnabled = !kunci
        rbInternal.isEnabled = !kunci
        rbSd.isEnabled = !kunci
    }

    private fun selesai(pesan: String) {
        kunciTombol(false)
        perbaruiPanelSd()
        tvStatus.text = pesan
        SalinLayanan.berhenti(this)
    }

    /** Membuang karakter yang tidak boleh ada di nama file atau folder. */
    private fun namaAman(nama: String): String =
        nama.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120)

    /** Nama berkas cadangan: "Nama Aplikasi 1.2.3". Kalau versi tidak terbaca, cukup nama aplikasi. */
    private fun namaBerkasAplikasi(app: AplikasiItem): String =
        namaAman(if (app.versi.isNotBlank()) "${app.nama} ${app.versi}" else app.nama)

    /** Keadaan kartu SD untuk tombol Cadangkan. Tiap keadaan punya panel sendiri di halaman Aplikasi. */
    private enum class KeadaanSd { SIAP, IZIN, TIDAK_TERBACA, TULIS_GAGAL }

    // Kartu SD terpasang dan dikenali sistem. Tidak butuh izin, cukup cek status volumenya.
    private fun kartuSdTerpasang(): Boolean =
        getExternalFilesDirs(null).filterNotNull()
            .filter { !it.absolutePath.startsWith("/storage/emulated") }
            .any { android.os.Environment.getExternalStorageState(it) == android.os.Environment.MEDIA_MOUNTED }

    /**
     * Mengecek kartu SD sebelum cadangan: izin, kartu terbaca, lalu folder bisa ditulis.
     * Folder yang dipilih lewat pemilih sistem (content://) tidak butuh izin Akses ke semua file.
     */
    private fun keadaanSd(): KeadaanSd {
        val folder = folderSd
        val buatSendiri = folder == null || folder.scheme == "file"
        if (buatSendiri && !punyaAksesSemuaFile()) return KeadaanSd.IZIN
        if (!kartuSdTerpasang()) return KeadaanSd.TIDAK_TERBACA
        if (folder == null) {
            return if (akarKartuSd() != null) KeadaanSd.SIAP else KeadaanSd.TIDAK_TERBACA
        }
        if (folder.scheme == "file") {
            // Folder RFile yang dibuat sendiri. Kalau sudah hilang, dibuat ulang dulu
            val dir = File(folder.path.orEmpty())
            if (!dir.exists()) dir.mkdirs()
            return if (dir.isDirectory && dir.canWrite()) KeadaanSd.SIAP else KeadaanSd.TULIS_GAGAL
        }
        val dok = try {
            dokumenTujuan(this, folder)
        } catch (e: Exception) {
            null
        }
        return if (dok?.canWrite() == true) KeadaanSd.SIAP else KeadaanSd.TULIS_GAGAL
    }

    /** Panel kartu SD di halaman Aplikasi. Isinya diganti oleh [perbaruiPanelSd] sesuai keadaan kartu. */
    private fun buatPanelSd() {
        tvSdJudul = Ui.teks(this, "", 16f, cTeks, tebal = true)
        tvSdIsi = Ui.teks(this, "", 14f, cTeks2)
        btnSdUtama = Button(this).apply { gayaUtama() }
        btnSdKedua = Button(this).apply { gayaGaris() }

        panelSd = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.panel(this@MainActivity, cPanel, cEmas, 10)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            visibility = View.GONE
            addView(tvSdJudul)
            addView(tvSdIsi, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(6) })
            addView(btnSdUtama, LinearLayout.LayoutParams(Ui.ISI, dp(46)).apply { topMargin = dp(10) })
            addView(btnSdKedua, LinearLayout.LayoutParams(Ui.ISI, dp(46)).apply { topMargin = dp(8) })
        }
        // Panel diletakkan tepat di bawah tulisan folder tujuan
        halamanAplikasi.addView(
            panelSd,
            halamanAplikasi.indexOfChild(tvFolder) + 1,
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { setMargins(0, dp(8), 0, dp(4)) },
        )
    }

    /**
     * Menyesuaikan panel kartu SD dan tombol Cadangkan dengan keadaan kartu saat ini.
     * Untuk memori internal, panel disembunyikan dan tombol Cadangkan tetap bisa dipakai.
     */
    private fun perbaruiPanelSd() {
        keadaanSdTerakhir = if (rbSd.isChecked) keadaanSd() else KeadaanSd.SIAP
        val keadaan = keadaanSdTerakhir
        panelSd.visibility = if (keadaan == KeadaanSd.SIAP) View.GONE else View.VISIBLE
        when (keadaan) {
            KeadaanSd.SIAP -> Unit
            KeadaanSd.IZIN -> {
                tvSdJudul.text = "Perlu izin dulu"
                tvSdIsi.text = "RFile butuh izin untuk membuat folder di kartu SD. Di Android 11 ke atas itu izin Akses ke semua file, di Android 10 izin penyimpanan. Setelah diizinkan, aplikasi kembali ke halaman ini dan langsung melanjutkan cadangan."
                btnSdUtama.text = "Izinkan akses kartu SD"
                btnSdUtama.setOnClickListener { mintaIzinSd() }
                btnSdKedua.visibility = View.GONE
            }
            KeadaanSd.TIDAK_TERBACA -> {
                tvSdJudul.text = "Kartu SD tidak terbaca"
                tvSdIsi.text = "Perangkat ini tidak memberi akses tulis ke kartu SD. Cabut lalu pasang lagi kartunya, lalu coba lagi."
                btnSdUtama.text = "Coba lagi"
                btnSdUtama.setOnClickListener { cobaLagiSd() }
                btnSdKedua.text = "Simpan ke memori internal"
                btnSdKedua.setOnClickListener { rbInternal.isChecked = true }
                btnSdKedua.visibility = View.VISIBLE
            }
            KeadaanSd.TULIS_GAGAL -> {
                tvSdJudul.text = "Folder tidak bisa ditulis"
                tvSdIsi.text = "Izinnya biasanya hilang setelah aplikasi ditutup. Pilih ulang folder supaya cadangan bisa disimpan."
                btnSdUtama.text = "Pilih ulang folder SD"
                btnSdUtama.setOnClickListener {
                    sedangPilihSd = true
                    bukaPemilihFolder()
                }
                btnSdKedua.visibility = View.GONE
            }
        }
        btnCadangkan.isEnabled = !sedangJalan && keadaan == KeadaanSd.SIAP
    }

    /** Tombol Coba lagi di panel kartu SD: cek ulang, lalu langsung cadangkan kalau sudah siap. */
    private fun cobaLagiSd() {
        perbaruiPanelSd()
        if (keadaanSdTerakhir == KeadaanSd.SIAP) {
            cadangkan()
        } else {
            Toast.makeText(this, "Kartu SD belum terbaca. Cabut lalu pasang lagi, lalu coba lagi.", Toast.LENGTH_LONG).show()
        }
    }

    // Izin penyimpanan untuk kartu SD di Android 10 ke bawah. Hasilnya dicek ulang lewat perbaruiPanelSd.
    private val izinSdTulis = registerForActivityResult(ActivityResultContracts.RequestPermission()) { diberi ->
        if (!diberi) {
            lanjutSetelahIzin = false
            Toast.makeText(this, "Izin penyimpanan dibutuhkan untuk menyimpan ke kartu SD", Toast.LENGTH_LONG).show()
        }
        perbaruiPanelSd()
    }

    /**
     * Tombol Izinkan di panel kartu SD. Android 11 ke atas dibawa ke pengaturan Akses ke semua file,
     * Android 10 ke bawah diminta izin penyimpanan biasa.
     */
    private fun mintaIzinSd() {
        lanjutSetelahIzin = true
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(
                    Intent(
                        android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: ActivityNotFoundException) {
                lanjutSetelahIzin = false
                Toast.makeText(this, "Pengaturan izin tidak bisa dibuka di perangkat ini", Toast.LENGTH_LONG).show()
            }
        } else {
            izinSdTulis.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    /** Alasan gagal yang mudah dibaca, dari jenis error sistem. */
    private fun alasanGagal(e: Exception): String {
        val pesan = e.message.orEmpty()
        return when {
            e is SecurityException -> "izin ditolak sistem. Izinkan akses penyimpanan, lalu coba lagi"
            e is java.io.FileNotFoundException -> "berkas aplikasi di HP tidak bisa dibaca"
            pesan.contains("ENOSPC") || pesan.contains("No space left", ignoreCase = true) ->
                "ruang di penyimpanan tujuan sudah penuh"
            pesan.contains("EROFS") || pesan.contains("Read-only", ignoreCase = true) ->
                "penyimpanan tujuan hanya bisa dibaca"
            pesan.isNotBlank() -> pesan
            else -> e.javaClass.simpleName
        }
    }

    /** Satu baris setelan: judul dan keterangan di kiri, sakelar di kanan. [simpan] dipanggil tiap kali sakelar diubah. */
    private fun tambahSakelar(judul: String, keterangan: String, awal: Boolean, simpan: (Boolean) -> Unit): LinearLayout {
        val kiri = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(Ui.teks(this@MainActivity, judul, 16f, cTeks))
            addView(Ui.teks(this@MainActivity, keterangan, 13f, cTeks2).apply { setPadding(0, dp(2), 0, 0) })
        }
        val sakelar = Switch(this).apply {
            isChecked = awal
            setOnCheckedChangeListener { _, aktif -> simpan(aktif) }
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
            addView(kiri, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
            addView(sakelar, LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { marginStart = dp(12) })
        }
    }

    private fun judulBagian(teks: String): TextView =
        Ui.teks(this, teks, 13f, cAksen, tebal = true).apply { setPadding(0, dp(22), 0, dp(4)) }

    private fun bacaPengaturan(kunci: String): Boolean =
        getSharedPreferences(PREF, MODE_PRIVATE).getBoolean(kunci, true)

    private fun simpanPengaturan(kunci: String, aktif: Boolean) {
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putBoolean(kunci, aktif).apply()
    }

    /**
     * Isi bagian Tampilan, serta keyboard, remote, dan aksi cepat. Semua default-nya aktif (true),
     * kecuali Tema E-Ink yang default-nya mati.
     */
    private fun pasangPengaturanTambahan() {
        val bagian = findViewById<LinearLayout>(R.id.bagianTambahan)
        fun tambah(v: View) = bagian.addView(v, Ui.lp(Ui.ISI, Ui.BUNGKUS))

        tambah(judulBagian("Tampilan"))
        tambah(
            tambahSakelar(
                "Tema E-Ink",
                "Latar putih, teks hitam, dan tanpa animasi. Layar lain ikut berubah saat dibuka lagi.",
                Tema.eink(this),
            ) { aktif ->
                Tema.aturEink(this, aktif)
                // Layar dibuat ulang supaya warnanya langsung berganti. Tetap di halaman Pengaturan
                setIntent(Intent(this, MainActivity::class.java).putExtra(EXTRA_HALAMAN, 2))
                recreate()
            }
        )

        tambah(judulBagian("Keyboard, remote, dan aksi cepat"))
        tambah(
            tambahSakelar(
                "Shortcut keyboard",
                "Ctrl+C, Ctrl+V, Ctrl+X, Ctrl+A, dan Del di layar Jelajah. Matikan kalau tidak memakai keyboard.",
                bacaPengaturan("kb_pintas"),
            ) { simpanPengaturan("kb_pintas", it) }
        )
        tambah(
            tambahSakelar(
                "Tombol bookmark remote",
                "Untuk TV box dan remote: tombol bookmark membuka daftar favorit.",
                bacaPengaturan("remote_bookmark"),
            ) { simpanPengaturan("remote_bookmark", it) }
        )
        tambah(
            tambahSakelar(
                "Tampilkan tombol aksi cepat",
                "Tombol melayang di pojok kanan bawah Jelajah.",
                bacaPengaturan("aksi_cepat"),
            ) { simpanPengaturan("aksi_cepat", it) }
        )
    }

    companion object {
        private const val PREF = "pengaturan"
        private const val KUNCI_INTERNAL = "folder_internal"
        private const val KUNCI_SD = "folder_sd"
        private const val KUNCI_PILIH_SD = "pilih_sd"
        private const val KUNCI_SUDAH_TANYA = "sudah_tanya_tujuan"
        private const val LINK_DUKUNG = "https://saweria.co/RizkyAhmad9"
        private const val KUNCI_CENTANG = "dicentang"

        /** Extra dari layar Beranda: nomor halaman yang langsung dibuka (0 aplikasi, 1 kirim, 2 pengaturan). */
        const val EXTRA_HALAMAN = "halaman"

        /** Extra dari layar Beranda: aksi langsung. */
        const val EXTRA_AKSI = "aksi"
        const val AKSI_TERIMA = "terima"
    }
}
