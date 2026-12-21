package com.bosmuda.backupapk

import android.content.SharedPreferences
import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.UUID

/**
 * Kirim Cepat: dua HP atau TV saling terhubung dengan beberapa cara.
 * 1. Jaringan sekitar (Nearby): HP lain terlihat di daftar. Dienkripsi oleh Google Play Services.
 * 2. Wi-Fi yang sama: pengirim tampil di daftar penerima lewat penemuan jaringan (NSD), tanpa Play Services.
 *    Penerima memasukkan kode pasangan yang tampil di pengirim. Bisa juga scan QR code.
 *    Berkas dienkripsi AES-256-GCM dengan kunci dari kode pasangan.
 */
class KirimCepatActivity : DasarActivity() {

    private val main = Handler(Looper.getMainLooper())
    private val kirimMode: Boolean by lazy { intent.getStringExtra(EXTRA_MODE) == MODE_KIRIM }

    private lateinit var tvJudul: TextView
    private lateinit var kepalaLayar: KepalaLayar
    private lateinit var tvPetunjuk: TextView
    private lateinit var tvStatus: TextView
    private lateinit var listPerangkat: ListView
    private lateinit var adapterPerangkat: ArrayAdapter<String>
    private lateinit var ivQr: ImageView
    private lateinit var tvAlamat: TextView
    private lateinit var daftarBerkas: LinearLayout
    // Baris daftar berkas yang sedang diterima, menurut nomor berkas. Hanya disentuh dari thread utama.
    private val barisBerkas = HashMap<Int, BarisBerkas>()
    private lateinit var btnScan: Button
    private lateinit var btnTutup: Button

    private var connections: ConnectionsClient? = null

    // Perangkat yang ditemukan lewat Nearby: ID endpoint dan nama yang tampil
    private val perangkat = mutableListOf<Pair<String, String>>()

    // Nama berkas dari pesan terpisah, dicocokkan dengan ID payload file
    private val namaBerkasMasuk = mutableMapOf<Long, String>()

    // Berkas yang dikirim, dalam bentuk alamat (file:// atau content://)
    private var jalurKirim: List<Uri> = emptyList()
    private var folderTujuan: Uri? = null
    private var berhasilTerima = 0

    // Salinan sementara untuk Nearby (hanya untuk berkas content://). Dihapus setelah transfer selesai.
    private val sementaraNearby = mutableMapOf<Long, File>()

    // Pasangan lewat kode (sesi pengirim). Kunci dan token diturunkan dari kode.
    private val kodeSesi: String by lazy { EnkripsiBerkas.kodeBaru() }
    private val saltSesi: ByteArray by lazy { EnkripsiBerkas.saltBaru() }
    private val kunciSesi: ByteArray by lazy { EnkripsiBerkas.kunciDariKode(kodeSesi, saltSesi) }
    private val tokenSesi: String by lazy { EnkripsiBerkas.tokenDariKode(kodeSesi) }

    // Server HTTP kecil di jaringan lokal (pengirim)
    private var serverHttp: ServerSocket? = null

    // Penemuan di Wi-Fi (NSD). Tidak perlu Google Play Services.
    private var nsdManager: NsdManager? = null
    private var pendaftaranNsd: NsdManager.RegistrationListener? = null
    // Port server HTTP, dipakai saat layanan NSD perlu didaftar ulang
    private var portHttp = -1
    // Iklan Nearby sedang aktif, supaya bisa dimulai ulang saat nama berubah
    private var iklanNearbyAktif = false

    // Nama dan pengaturan sambung langsung yang diubah di Pengaturan langsung dipakai di layar ini
    private val pantauPengaturan = SharedPreferences.OnSharedPreferenceChangeListener { _, kunci ->
        if (kunci == PengaturanKirim.KUNCI_NAMA || kunci == PengaturanKirim.KUNCI_LANGSUNG) {
            main.post { segarkanNamaLangsung() }
        }
    }
    private var pencarianNsd: NsdManager.DiscoveryListener? = null
    private val serverNsd = mutableListOf<NsdServiceInfo>()

    // Kunci agar Wi-Fi tidak hemat daya dan penemuan lewat multicast tetap diterima
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    // Aksi yang dijalankan setelah izin diberikan
    private var lanjutSetelahIzin: (() -> Unit)? = null

    private val mintaIzin = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { hasil ->
        val aksi = lanjutSetelahIzin
        lanjutSetelahIzin = null
        if (hasil.values.all { it }) {
            aksi?.invoke()
        } else {
            // Di Android 12 ke bawah, lokasi "Perkiraan" saja tidak cukup untuk Nearby
            val petunjukLokasi = if (Build.VERSION.SDK_INT < 33) " Untuk lokasi, pilih yang Tepat (bukan Perkiraan)." else ""
            tampilStatus("Izin belum lengkap.$petunjukLokasi Fitur ini tidak bisa jalan tanpa izin itu.")
        }
    }

    private val mintaKamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { diberikan ->
        if (diberikan) bukaScanner() else tampilStatus("Izin kamera ditolak. Scan QR tidak bisa dipakai.")
    }

    private val scanner = registerForActivityResult(ScanContract()) { hasil ->
        val isi = hasil.contents?.trim()
        if (isi.isNullOrEmpty()) {
            tampilStatus("Scan dibatalkan.")
        } else {
            ambilDariQr(isi)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Header RFile di atas (judul dan tombol kembali), isi layar tetap dari layout
        kepalaLayar = KepalaLayar(this) { finish() }
        kepalaLayar.sub.visibility = View.GONE
        val akarLayar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        akarLayar.addView(kepalaLayar, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))
        akarLayar.addView(
            layoutInflater.inflate(R.layout.activity_kirim_cepat, akarLayar, false),
            LinearLayout.LayoutParams(Ui.ISI, 0, 1f),
        )
        pasangTampilan(akarLayar)
        PengaturanKirim.pantau(this, pantauPengaturan)

        // Layar tetap menyala selama halaman ini terbuka, supaya transfer besar tidak terhenti
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        tvJudul = findViewById(R.id.tvJudulKirimCepat)
        tvJudul.visibility = View.GONE // judul sudah ada di header RFile
        tvPetunjuk = findViewById(R.id.tvPetunjukKirimCepat)
        tvStatus = findViewById(R.id.tvStatusKirimCepat)
        listPerangkat = findViewById(R.id.listPerangkat)
        ivQr = findViewById(R.id.ivQr)
        tvAlamat = findViewById(R.id.tvAlamat)
        daftarBerkas = findViewById(R.id.daftarBerkas)
        btnScan = findViewById(R.id.btnScan)
        btnTutup = findViewById(R.id.btnTutup)
        btnScan.gayaUtama()
        btnTutup.gayaGaris()

        nsdManager = getSystemService(Context.NSD_SERVICE) as? NsdManager
        connections = Nearby.getConnectionsClient(this)
        adapterPerangkat = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf<String>())
        listPerangkat.adapter = adapterPerangkat
        listPerangkat.setOnItemClickListener { _, _, posisi, _ ->
            if (kirimMode) {
                val (endpointId, nama) = perangkat.getOrNull(posisi) ?: return@setOnItemClickListener
                tampilStatus("Meminta sambungan ke $nama...")
                connections?.requestConnection(namaSaya(), endpointId, penerimaKoneksi)
                    ?.addOnFailureListener { e -> tampilStatus("Gagal meminta sambungan: ${e.message}") }
            } else {
                val info = serverNsd.getOrNull(posisi) ?: return@setOnItemClickListener
                resolveServer(info)
            }
        }

        btnScan.setOnClickListener { mintaKamera.launch(Manifest.permission.CAMERA) }
        btnTutup.setOnClickListener { finish() }

        folderTujuan = intent.getStringExtra(EXTRA_FOLDER)?.let { Uri.parse(it) }
        jalurKirim = intent.getStringArrayListExtra(EXTRA_JALUR).orEmpty().map { Uri.parse(it) }

        if (kirimMode) {
            kepalaLayar.judul.text = "Kirim Cepat"
            tvPetunjuk.text = "Penerima bisa memilih HP ini dari daftar di Wi-Fi yang sama, lalu memasukkan kode pasangan di bawah. Bisa juga scan QR code. Berkas dienkripsi."
            btnScan.visibility = View.GONE
            tvStatus.text = "${jalurKirim.size} berkas siap dikirim. Mencari HP penerima..."
            mintaIzinLalu {
                mulaiServerQr()
                mulaiDiscovery()
            }
        } else {
            kepalaLayar.judul.text = "Terima Cepat"
            tvPetunjuk.text = "Pilih pengirim dari daftar di Wi-Fi yang sama, lalu masukkan kode pasangan yang tampil di HP pengirim. Bisa juga scan QR code. Biarkan layar ini terbuka."
            ivQr.visibility = View.GONE
            tvAlamat.visibility = View.GONE
            tvStatus.text = "Mencari pengirim di Wi-Fi..."
            mintaIzinLalu {
                mulaiAdvertising()
                mulaiPencarianServer()
            }
        }
    }

    override fun onDestroy() {
        PengaturanKirim.lepasPantau(this, pantauPengaturan)
        connections?.stopAdvertising()
        connections?.stopDiscovery()
        connections?.stopAllEndpoints()
        try {
            serverHttp?.close()
        } catch (e: Exception) {
            // Sudah tertutup, tidak perlu ditangani
        }
        hentikanNsd()
        lepasKunciWifi()
        File(cacheDir, KIRIM_NEARBY_DIR).deleteRecursively()
        if (layananSalinAktif) {
            layananSalinAktif = false
            SalinLayanan.berhenti(this)
        }
        super.onDestroy()
    }

    private fun tampilStatus(teks: String) {
        tvStatus.text = teks
        if (layananSalinAktif) SalinLayanan.perbarui(this, teks)
    }

    // Layanan latar depan dinyalakan saat transfer mulai, supaya tidak mati saat RFile ditinggal
    private var layananSalinAktif = false

    private fun mulaiLayananSalin(teks: String) {
        layananSalinAktif = true
        SalinLayanan.mulai(this, teks)
    }

    /** Nama HP ini di mata HP lain. Bisa diganti di Pengaturan, kalau kosong dipakai tipe HP. */
    private fun namaSaya(): String = PengaturanKirim.namaHp(this)

    /** Nama layanan yang didaftarkan di Wi-Fi. Dipakai juga untuk mengenali diri sendiri saat mencari. */
    private fun namaServiceSaya(): String = "RFile ${namaSaya()}".take(40)

    // ---------- Izin ----------

    private fun mintaIzinLalu(aksi: () -> Unit) {
        val kurang = izinNearby().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (kurang.isEmpty()) {
            aksi()
        } else {
            lanjutSetelahIzin = aksi
            mintaIzin.launch(kurang.toTypedArray())
        }
    }

    private fun izinNearby(): List<String> {
        val izin = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            izin.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            izin.add(Manifest.permission.BLUETOOTH_CONNECT)
            izin.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            izin.add("android.permission.NEARBY_WIFI_DEVICES")
            // Android 13 ke atas: sebagian HP tetap menolak (kode 8034) kalau lokasi kasar belum diizinkan.
            // Hanya lokasi kasar yang diminta, jadi tidak ada pilihan Tepat/Perkiraan yang bisa membuat izin kurang.
            izin.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        } else {
            // Android 12 ke bawah: Nearby mengecek lokasi kasar dan lokasi tepat sekaligus.
            // Kalau lokasi kasar tidak ikut diminta, Play Services menolak dengan kode 8034.
            izin.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            izin.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return izin
    }

    // ---------- Kunci Wi-Fi ----------

    /** Wi-Fi dibuat tetap cepat selama transfer, supaya tidak masuk mode hemat daya. */
    private fun ambilKunciWifi() {
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        try {
            if (wifiLock == null) {
                wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "backupapk-transfer")
                    .apply { setReferenceCounted(false) }
            }
            if (wifiLock?.isHeld == false) wifiLock?.acquire()
        } catch (e: Exception) {
            // Tanpa kunci ini transfer tetap jalan, hanya bisa lebih lambat
        }
    }

    /** Multicast dipakai untuk penemuan Wi-Fi. Beberapa HP memblokirnya kalau kunci ini tidak dipegang. */
    private fun ambilKunciMulticast() {
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        try {
            if (multicastLock == null) {
                multicastLock = wifi.createMulticastLock("backupapk-nsd").apply { setReferenceCounted(false) }
            }
            if (multicastLock?.isHeld == false) multicastLock?.acquire()
        } catch (e: Exception) {
            // Penemuan bisa gagal di sebagian HP. QR code dan kode pasangan tetap bisa dipakai
        }
    }

    private fun lepasKunciWifi() {
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (e: Exception) {
            // Sudah dilepas
        }
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (e: Exception) {
            // Sudah dilepas
        }
    }

    // ---------- Penemuan di Wi-Fi (NSD) ----------

    /** Pengirim memberi tahu HP lain di Wi-Fi yang sama bahwa ia bisa diajak kirim berkas. */
    private fun daftarkanNsd(port: Int) {
        val klien = nsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = namaServiceSaya()
            serviceType = SERVICE_NSD
            setPort(port)
            // Sambung langsung: kode pasangan ikut disiarkan supaya penerima tidak perlu mengetik.
            // Orang lain di Wi-Fi yang sama juga bisa membacanya; matikan di Pengaturan untuk Wi-Fi umum.
            if (PengaturanKirim.sambungLangsung(this@KirimCepatActivity)) {
                setAttribute(ATRIBUT_KODE, kodeSesi)
            }
        }
        val pendaftar = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                main.post {
                    tampilStatus("Pengirim tidak bisa terlihat di Wi-Fi (kode $errorCode). Pakai kode pasangan atau QR code.")
                }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        pendaftaranNsd = pendaftar
        try {
            klien.registerService(info, NsdManager.PROTOCOL_DNS_SD, pendaftar)
        } catch (e: Exception) {
            tampilStatus("Pengirim tidak bisa terlihat di Wi-Fi: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Penerima mencari pengirim di Wi-Fi yang sama, lalu menampilkannya di daftar. */
    private fun mulaiPencarianServer() {
        val klien = nsdManager ?: return
        serverNsd.clear()
        segarkanDaftarPerangkat()
        ambilKunciMulticast()

        val pencari = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}

            override fun onDiscoveryStopped(serviceType: String) {}

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                main.post { tampilStatus("Gagal mencari pengirim di Wi-Fi (kode $errorCode). Pakai QR code.") }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceName == namaServiceSaya()) return
                main.post {
                    if (serverNsd.none { it.serviceName == serviceInfo.serviceName }) {
                        serverNsd.add(serviceInfo)
                        segarkanDaftarPerangkat()
                        tampilStatus("Pengirim terlihat di Wi-Fi. Pilih dari daftar.")
                    }
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                main.post {
                    serverNsd.removeAll { it.serviceName == serviceInfo.serviceName }
                    segarkanDaftarPerangkat()
                }
            }
        }
        pencarianNsd = pencari
        try {
            klien.discoverServices(SERVICE_NSD, NsdManager.PROTOCOL_DNS_SD, pencari)
        } catch (e: Exception) {
            tampilStatus("Gagal mencari pengirim di Wi-Fi: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Mencari alamat pengirim yang dipilih, lalu meminta kode pasangan. */
    private fun resolveServer(info: NsdServiceInfo) {
        val klien = nsdManager ?: return
        tampilStatus("Mencari alamat ${info.serviceName}...")
        klien.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                main.post { tampilStatus("Alamat ${serviceInfo.serviceName} tidak ketemu (kode $errorCode). Coba pilih lagi.") }
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                val host = serviceInfo.host?.hostAddress
                val port = serviceInfo.port
                val nama = serviceInfo.serviceName
                val kodeLangsung = try {
                    serviceInfo.attributes?.get(ATRIBUT_KODE)?.let { String(it, Charsets.UTF_8) }.orEmpty()
                } catch (e: Exception) {
                    ""
                }
                main.post {
                    if (host != null && kodeLangsung.isNotBlank()) {
                        tampilStatus("Menyambung ke $nama...")
                        ambilBerkas("http://$host:$port", kodeLangsung)
                    } else {
                        tanyaKodePasangan(host, port, nama)
                    }
                }
            }
        })
    }

    private fun tanyaKodePasangan(host: String?, port: Int, nama: String) {
        if (host == null) {
            tampilStatus("Alamat $nama tidak ketemu. Coba pilih lagi.")
            return
        }
        val isian = EditText(this).apply {
            hint = "Contoh: ABCD-EFGH"
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Kode pasangan dari $nama")
            .setMessage("Masukkan kode yang tampil di HP pengirim.")
            .setView(isian)
            .setPositiveButton("Sambung") { _, _ -> ambilBerkas("http://$host:$port", isian.text.toString()) }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Nama baru langsung terlihat: NSD dan iklan Nearby didaftar ulang dengan nama dan pengaturan terbaru. */
    private fun segarkanNamaLangsung() {
        val klien = nsdManager
        val lama = pendaftaranNsd
        if (klien != null && lama != null) {
            try {
                klien.unregisterService(lama)
            } catch (e: Exception) {
                // Sudah tidak terdaftar, lanjut daftar ulang
            }
            pendaftaranNsd = null
            if (portHttp > 0) daftarkanNsd(portHttp)
        }
        if (iklanNearbyAktif && connections != null) {
            connections?.stopAdvertising()
            mulaiAdvertising()
        }
    }

    private fun hentikanNsd() {
        val klien = nsdManager ?: return
        try {
            pendaftaranNsd?.let { klien.unregisterService(it) }
        } catch (e: Exception) {
            // Sudah tidak terdaftar
        }
        try {
            pencarianNsd?.let { klien.stopServiceDiscovery(it) }
        } catch (e: Exception) {
            // Pencarian sudah berhenti
        }
        pendaftaranNsd = null
        pencarianNsd = null
    }

    private fun segarkanDaftarPerangkat() {
        adapterPerangkat.clear()
        if (kirimMode) {
            adapterPerangkat.addAll(perangkat.map { it.second })
        } else {
            adapterPerangkat.addAll(serverNsd.map { it.serviceName })
        }
        adapterPerangkat.notifyDataSetChanged()
        // Daftar kosong disembunyikan supaya QR code dan tombol Tutup naik, tidak terdorong ke bawah
        listPerangkat.visibility = if (adapterPerangkat.count == 0) View.GONE else View.VISIBLE
    }

    // ---------- Jalur jaringan sekitar (Nearby) ----------

    // Diberi nama penerimaKoneksi, bukan lifecycle, karena lifecycle sudah dipakai ComponentActivity
    private val penerimaKoneksi = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            val judul = if (kirimMode) "Kirim ke ${info.endpointName}?" else "Terima berkas dari ${info.endpointName}?"
            AlertDialog.Builder(this@KirimCepatActivity)
                .setTitle(judul)
                .setMessage("Pastikan kode ini sama di kedua HP:\n\n${info.authenticationDigits}")
                .setPositiveButton("Setuju") { _, _ -> connections?.acceptConnection(endpointId, payloadCallback) }
                .setNegativeButton("Tolak") { _, _ -> connections?.rejectConnection(endpointId) }
                .setCancelable(false)
                .show()
        }

        override fun onConnectionResult(endpointId: String, hasil: ConnectionResolution) {
            if (hasil.status.isSuccess) {
                if (kirimMode) {
                    tampilStatus("Terhubung. Mengirim ${jalurKirim.size} berkas...")
                    kirimSemua(endpointId)
                } else {
                    tampilStatus("Terhubung. Menunggu berkas dari pengirim...")
                }
            } else {
                tampilStatus("Sambungan gagal (kode ${hasil.status.statusCode}). Coba lagi.")
            }
        }

        override fun onDisconnected(endpointId: String) {
            tampilStatus("Sambungan terputus.")
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            when (payload.type) {
                Payload.Type.BYTES -> {
                    // Pesan berisi nama berkas, dikirim sebelum berkasnya
                    val teks = payload.asBytes()?.let { String(it) } ?: return
                    val info = JSONObject(teks)
                    namaBerkasMasuk[info.getLong("id")] = info.getString("nama")
                }
                Payload.Type.FILE -> {
                    val file = payload.asFile()?.asJavaFile() ?: return
                    val nama = namaBerkasMasuk.remove(payload.id) ?: file.name
                    simpanKeFolder(file, nama)
                }
                else -> Unit
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (update.totalBytes > 0 && update.status == PayloadTransferUpdate.Status.IN_PROGRESS) {
                val persen = update.bytesTransferred * 100 / update.totalBytes
                tampilStatus(
                    "Berkas sedang dipindahkan: ${formatUkuran(update.bytesTransferred)} / " +
                        "${formatUkuran(update.totalBytes)} ($persen%)"
                )
            }
            if (update.status != PayloadTransferUpdate.Status.IN_PROGRESS) {
                // Salinan sementara di sisi pengirim dihapus setelah selesai atau gagal
                sementaraNearby.remove(update.payloadId)?.delete()
            }
        }
    }

    private fun mulaiDiscovery() {
        val klien = connections ?: return
        klien.startDiscovery(
            SERVICE_ID,
            object : EndpointDiscoveryCallback() {
                override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
                    if (perangkat.none { it.first == endpointId }) {
                        perangkat.add(endpointId to info.endpointName)
                        segarkanDaftarPerangkat()
                    }
                }

                override fun onEndpointLost(endpointId: String) {
                    perangkat.removeAll { it.first == endpointId }
                    segarkanDaftarPerangkat()
                }
            },
            DiscoveryOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build()
        ).addOnFailureListener { e ->
            tampilStatus("Gagal mencari HP di sekitar: ${jelaskanGalatNearby(e)}")
        }
    }

    /** Kode 8034 artinya izin lokasi belum diberikan. Dijelaskan dengan bahasa biasa, kode aslinya tetap ditampilkan. */
    private fun jelaskanGalatNearby(e: Exception): String {
        val pesan = e.message.orEmpty()
        return if (pesan.contains("MISSING_PERMISSION")) {
            "izin belum lengkap. Buka Pengaturan > Aplikasi > RFile > Izin, izinkan Lokasi, lalu buka lagi layar ini. Kalau masih gagal, QR code dan kode pasangan tetap bisa dipakai. ($pesan)"
        } else {
            pesan
        }
    }

    private fun mulaiAdvertising() {
        val klien = connections ?: return
        iklanNearbyAktif = true
        klien.startAdvertising(
            namaSaya(),
            SERVICE_ID,
            penerimaKoneksi,
            AdvertisingOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build()
        ).addOnFailureListener { e ->
            // Nearby tidak jalan di HP tanpa Google Play Services. Jalur Wi-Fi tetap bisa dipakai.
            tampilStatus("Penerimaan lewat jaringan sekitar tidak jalan: ${jelaskanGalatNearby(e)}")
        }
    }

    /**
     * Mengirim semua berkas ke HP yang terhubung. Berkas content:// disalin dulu ke folder sementara
     * (Nearby hanya menerima berkas dari penyimpanan aplikasi), lalu dihapus setelah selesai dikirim.
     */
    private fun kirimSemua(endpointId: String) {
        val klien = connections ?: return
        mulaiLayananSalin("Mengirim berkas...")
        Thread {
            for (uri in jalurKirim) {
                val nama = namaBerkasUri(uri)
                try {
                    val berkas = fileUntukNearby(uri)
                    val salinan = uri.scheme != "file"
                    val payloadFile = Payload.fromFile(berkas)
                    // Nama dikirim lebih dulu, memakai ID yang sama dengan payload berkasnya
                    val info = JSONObject().put("id", payloadFile.id).put("nama", nama).toString()
                    main.post {
                        if (salinan) sementaraNearby[payloadFile.id] = berkas
                        klien.sendPayload(endpointId, Payload.fromBytes(info.toByteArray()))
                            .addOnFailureListener { e -> tampilStatus("Gagal mengirim $nama: ${e.message}") }
                        klien.sendPayload(endpointId, payloadFile)
                            .addOnFailureListener { e -> tampilStatus("Gagal mengirim $nama: ${e.message}") }
                    }
                } catch (e: Exception) {
                    main.post { tampilStatus("Gagal menyiapkan $nama: ${e.message ?: e.javaClass.simpleName}") }
                }
            }
        }.start()
    }

    /** Mengembalikan berkas dalam bentuk File. Berkas content:// disalin ke folder sementara dulu. */
    private fun fileUntukNearby(uri: Uri): File {
        if (uri.scheme == "file") return File(uri.path.orEmpty())
        val dir = File(cacheDir, KIRIM_NEARBY_DIR).apply { mkdirs() }
        val nama = BerkasUtil.namaAman(namaBerkasUri(uri).ifBlank { "berkas" })
        val tujuan = File(dir, "${UUID.randomUUID().toString().take(8)}_$nama")
        bukaAliran(uri).use { masuk -> tujuan.outputStream().use { keluar -> masuk.copyTo(keluar) } }
        return tujuan
    }

    // ---------- Jalur Wi-Fi (server HTTP di jaringan lokal) ----------

    /** Pengirim membuka server kecil di jaringan lokal, lalu menampilkan kode pasangan dan QR code. */
    private fun mulaiServerQr() {
        val ip = alamatIp()
        if (ip == null) {
            tvAlamat.text = "Tidak terhubung ke Wi-Fi atau hotspot, jadi jalur Wi-Fi tidak bisa dipakai. Jalur jaringan sekitar tetap berjalan."
            return
        }
        try {
            val ss = ServerSocket(0)
            serverHttp = ss
            val port = ss.localPort
            portHttp = port
            Thread {
                while (!ss.isClosed) {
                    val klien = try {
                        ss.accept()
                    } catch (e: Exception) {
                        null
                    } ?: break
                    Thread { layani(klien) }.start()
                }
            }.start()

            ambilKunciWifi()
            ambilKunciMulticast()
            daftarkanNsd(port)

            val alamat = "http://$ip:$port/$tokenSesi"
            tvAlamat.text = "Kode pasangan: ${EnkripsiBerkas.tampilKode(kodeSesi)}\nAlamat: $alamat"
            ivQr.setImageBitmap(buatQr("$alamat?c=$kodeSesi", 640))
        } catch (e: Exception) {
            tvAlamat.text = "Jalur Wi-Fi gagal dibuka: ${e.message}"
        }
    }

    /**
     * Melayani satu permintaan:
     * - /<token>/info: salt untuk menurunkan kunci dari kode pasangan.
     * - /<token>/list: daftar berkas, berisi nomor, nama, dan ukuran asli per baris.
     * - /<token>/<nomor>: isi berkas terenkripsi. Mendukung Range supaya transfer bisa dilanjutkan.
     * Token yang salah langsung dijawab 404.
     */
    private fun layani(klien: Socket) {
        klien.use { s ->
            try {
                val baca = BufferedReader(InputStreamReader(s.getInputStream()))
                val baris = baca.readLine() ?: return@use
                var rentang: String? = null
                while (true) {
                    val kepala = baca.readLine()
                    if (kepala.isNullOrEmpty()) break
                    if (kepala.startsWith("range:", ignoreCase = true)) rentang = kepala.substringAfter(':').trim()
                }

                val path = baris.split(" ").getOrNull(1) ?: return@use
                val bagian = path.substringBefore('?').trim('/').split('/')
                val keluar = s.getOutputStream()

                if (bagian.size < 2 || bagian[0] != tokenSesi) {
                    kirimTeks(keluar, "404 Not Found", "Tidak ditemukan")
                    return@use
                }
                if (bagian[1] == "info") {
                    kirimTeks(keluar, "200 OK", EnkripsiBerkas.saltKeTeks(saltSesi))
                    return@use
                }
                if (bagian[1] == "list") {
                    val teks = jalurKirim.mapIndexed { i, uri ->
                        "$i\t${namaUntukDaftar(namaBerkasUri(uri))}\t${ukuranBerkas(uri)}"
                    }.joinToString("\n")
                    kirimTeks(keluar, "200 OK", teks)
                    return@use
                }

                val nomor = bagian[1].toIntOrNull()
                val uri = nomor?.let { jalurKirim.getOrNull(it) }
                if (nomor == null || uri == null) {
                    kirimTeks(keluar, "404 Not Found", "Tidak ditemukan")
                    return@use
                }

                val nama = namaBerkasUri(uri)
                val ukuranAsli = ukuranBerkas(uri)
                val totalTerenkripsi = if (ukuranAsli >= 0) EnkripsiBerkas.ukuranTerenkripsi(ukuranAsli) else -1L

                // Lanjutan: "bytes=N-", N harus kelipatan potongan terenkripsi. Kalau tidak cocok, kirim dari awal.
                val dari = rentang?.removePrefix("bytes=")?.removeSuffix("-")?.toLongOrNull() ?: 0L
                val mulaiPotongan = if (
                    dari > 0 &&
                    dari % EnkripsiBerkas.ENC_POTONGAN == 0L &&
                    (totalTerenkripsi < 0 || dari < totalTerenkripsi)
                ) {
                    dari / EnkripsiBerkas.ENC_POTONGAN
                } else {
                    0L
                }
                val awalEnkripsi = mulaiPotongan * EnkripsiBerkas.ENC_POTONGAN

                val kepala = StringBuilder()
                if (mulaiPotongan > 0) {
                    kepala.append("HTTP/1.1 206 Partial Content\r\n")
                    if (totalTerenkripsi >= 0) {
                        kepala.append("Content-Range: bytes $awalEnkripsi-${totalTerenkripsi - 1}/$totalTerenkripsi\r\n")
                    }
                } else {
                    kepala.append("HTTP/1.1 200 OK\r\n")
                }
                kepala.append("Content-Type: application/octet-stream\r\n")
                if (totalTerenkripsi >= 0) kepala.append("Content-Length: ${totalTerenkripsi - awalEnkripsi}\r\n")
                kepala.append("Connection: close\r\n\r\n")
                keluar.write(kepala.toString().toByteArray())

                main.post { tampilStatus("Mengirim $nama...") }
                var persenTerakhir = -1
                bukaAliran(uri).use { sumber ->
                    if (mulaiPotongan > 0) {
                        // Lewati dulu di sumber asli, sebelum pembaca latar belakang mulai membaca
                        EnkripsiBerkas.lewati(sumber, mulaiPotongan * EnkripsiBerkas.UKURAN_POTONGAN)
                    }
                    // Pembacaan dari penyimpanan berjalan di thread sendiri, jadi enkripsi dan pengiriman tidak menunggu
                    PembacaAsinkron(sumber, UKURAN_BLOK_TRANSFER, JUMLAH_BLOK_TRANSFER).use { masuk ->
                        EnkripsiBerkas.enkripsiAliran(masuk, keluar, kunciSesi, nomor, mulaiPotongan) { dibaca ->
                            if (ukuranAsli > 0) {
                                val persen = (dibaca * 100 / ukuranAsli).toInt()
                                if (persen != persenTerakhir) {
                                    persenTerakhir = persen
                                    val terkirim = formatUkuran(dibaca.toLong())
                                    val totalTeks = formatUkuran(ukuranAsli.toLong())
                                    main.post { tampilStatus("Mengirim $nama: $terkirim / $totalTeks ($persen%)") }
                                }
                            }
                        }
                    }
                }
                keluar.flush()
            } catch (e: Exception) {
                // Penerima terputus di tengah jalan. Penerima bisa melanjutkan dari potongan terakhir.
            }
        }
    }

    private fun kirimTeks(keluar: OutputStream, status: String, isi: String) {
        val bytes = isi.toByteArray()
        keluar.write(
            ("HTTP/1.1 $status\r\n" +
                "Content-Type: text/plain; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n").toByteArray()
        )
        keluar.write(bytes)
        keluar.flush()
    }

    /** Mencari alamat IPv4 lokal. Antarmuka Wi-Fi atau hotspot diutamakan dibanding data seluler. */
    private fun alamatIp(): String? {
        return try {
            val kandidat = mutableListOf<Pair<String, String>>()
            for (antarmuka in Collections.list(NetworkInterface.getNetworkInterfaces() ?: return null)) {
                if (!antarmuka.isUp || antarmuka.isLoopback) continue
                for (alamat in Collections.list(antarmuka.inetAddresses)) {
                    if (alamat is Inet4Address && !alamat.isLoopbackAddress && alamat.isSiteLocalAddress) {
                        kandidat.add(antarmuka.name to alamat.hostAddress.orEmpty())
                    }
                }
            }
            kandidat.firstOrNull { it.first.startsWith("wlan") || it.first.startsWith("ap") || it.first.startsWith("swlan") }?.second
                ?: kandidat.firstOrNull()?.second
        } catch (e: Exception) {
            null
        }
    }

    private fun buatQr(isi: String, ukuran: Int): Bitmap {
        val matriks = QRCodeWriter().encode(isi, BarcodeFormat.QR_CODE, ukuran, ukuran)
        val piksel = IntArray(ukuran * ukuran) { i ->
            if (matriks.get(i % ukuran, i / ukuran)) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(piksel, ukuran, ukuran, Bitmap.Config.ARGB_8888)
    }

    /** Penerima menekan tombol scan. Izin kamera diminta dulu. */
    private fun bukaScanner() {
        val opsi = ScanOptions()
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("Arahkan kamera ke QR code pengirim")
            .setBeepEnabled(false)
            .setOrientationLocked(false) // scanner ikut posisi HP; layar Kirim Cepat tetap tegak lewat manifest
        scanner.launch(opsi)
    }

    /** QR code berisi alamat dan kode pasangan. Kode itu langsung dipakai untuk menyambung. */
    private fun ambilDariQr(isi: String) {
        if (!isi.startsWith("http://")) {
            tampilStatus("QR code ini bukan dari RFile.")
            return
        }
        val kode = isi.substringAfter("?c=", "")
        if (kode.isBlank()) {
            tampilStatus("QR code ini tidak lengkap. Minta pengirim menampilkan QR code lagi.")
            return
        }
        val base = isi.substringBefore('?').trimEnd('/').substringBeforeLast('/')
        ambilBerkas(base, kode)
    }

    /**
     * Menyambung ke pengirim dengan kode pasangan: ambil salt, turunkan kunci, lalu unduh semua berkas.
     * Kode yang salah akan ditolak pengirim (404), dan tidak ada berkas yang bisa dibuka.
     */
    private fun ambilBerkas(base: String, kodeMentah: String) {
        val folder = folderTujuan
        if (folder == null) {
            tampilStatus("Folder tujuan belum dipilih. Kembali dan pilih folder dulu.")
            return
        }
        val kode = EnkripsiBerkas.kodeBersih(kodeMentah)
        if (kode.length != EnkripsiBerkas.PANJANG_KODE) {
            tampilStatus("Kode pasangan harus ${EnkripsiBerkas.PANJANG_KODE} karakter. Coba lagi.")
            return
        }

        val alamat = "$base/${EnkripsiBerkas.tokenDariKode(kode)}"
        ambilKunciWifi()
        tampilStatus("Menghubungkan ke pengirim...")
        mulaiLayananSalin("Menerima berkas...")
        Thread {
            try {
                val salt = EnkripsiBerkas.teksKeSalt(bacaTeksHttp("$alamat/info"))
                    ?: throw IllegalStateException("jawaban pengirim tidak dikenali")
                val kunci = EnkripsiBerkas.kunciDariKode(kode, salt)

                val baris = bacaTeksHttp("$alamat/list").lines().filter { it.isNotBlank() }
                if (baris.isEmpty()) throw IllegalStateException("pengirim tidak punya berkas")

                // Beberapa berkas diunduh bersamaan. Pengirim sudah melayani tiap sambungan di thread sendiri.
                val pool = Executors.newFixedThreadPool(JUMLAH_UNDUH_PARALEL)
                val sukses = AtomicInteger(0)
                val gagal = Collections.synchronizedList(mutableListOf<String>())
                // Semua berkas ditampilkan dulu sebagai daftar, supaya kelihatan mana yang menunggu, berjalan, dan selesai
                val daftar = baris.mapIndexedNotNull { i, b ->
                    val bagian = b.split("\t")
                    val nomor = bagian[0].toIntOrNull() ?: return@mapIndexedNotNull null
                    Triple(nomor, bagian.getOrElse(1) { "berkas_${i + 1}" }, bagian.getOrNull(2)?.toLongOrNull() ?: -1L)
                }
                main.post { siapkanDaftarBerkas(daftar) }
                val tugas = daftar.mapIndexed { i, (nomor, nama, ukuran) ->
                    pool.submit(Runnable {
                        try {
                            unduhKeFolder(alamat, nomor, nama, ukuran, folder, kunci, "${i + 1}/${daftar.size}")
                            sukses.incrementAndGet()
                            ubahBaris(nomor, STATUS_SELESAI, if (ukuran > 0) "Selesai (${formatUkuran(ukuran)})" else "Selesai", 100)
                        } catch (e: Exception) {
                            val alasan = e.message ?: e.javaClass.simpleName
                            gagal.add("$nama: $alasan")
                            ubahBaris(nomor, STATUS_GAGAL, "Gagal: $alasan")
                        }
                    })
                }
                tugas.forEach { it.get() }
                pool.shutdown()
                main.post {
                    val jumlahSukses = sukses.get()
                    berhasilTerima += jumlahSukses
                    val ringkasan = "Selesai. Berhasil: $jumlahSukses dari ${baris.size} berkas."
                    tampilStatus(if (gagal.isEmpty()) ringkasan else ringkasan + "\nGagal:\n" + gagal.joinToString("\n"))
                }
            } catch (e: Exception) {
                val pesan = if (e.message?.contains("404") == true) {
                    "Kode pasangan salah, atau pengirim tidak cocok. Coba lagi."
                } else {
                    "Gagal menyambung: ${e.message ?: e.javaClass.simpleName}"
                }
                main.post { tampilStatus(pesan) }
            }
        }.start()
    }

    private fun bacaTeksHttp(url: String): String {
        val koneksi = URL(url).openConnection() as HttpURLConnection
        koneksi.connectTimeout = 10_000
        koneksi.readTimeout = 15_000
        try {
            if (koneksi.responseCode != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("pengirim menjawab ${koneksi.responseCode}")
            }
            return koneksi.inputStream.bufferedReader().use { it.readText() }
        } finally {
            koneksi.disconnect()
        }
    }

    /**
     * Mengunduh satu berkas dan langsung menuliskannya ke folder tujuan dalam keadaan sudah didekripsi.
     * Kalau koneksi putus, unduhan dilanjutkan dari potongan terakhir yang sudah tersimpan.
     */
    private fun unduhKeFolder(
        alamat: String,
        nomor: Int,
        nama: String,
        ukuran: Long,
        folder: Uri,
        kunci: ByteArray,
        posisi: String,
    ) {
        val root = dokumenTujuan(this, folder)
            ?: throw IllegalStateException("folder tujuan tidak bisa dibuka")
        val bersih = BerkasUtil.namaAman(nama)
        val tujuan = BerkasUtil.buatBerkas(root, bersih)
            ?: throw IllegalStateException("tidak bisa membuat file")

        ubahBaris(nomor, STATUS_JALAN, "Mengunduh...", 0)
        var tersimpan = 0L          // byte asli yang sudah tertulis dengan benar
        var persenTerakhir = -1
        var percobaan = 0
        while (true) {
            percobaan++
            try {
                // Kalau ukuran file di folder tidak sama dengan yang tercatat, bagian terakhir tertulis setengah.
                // Dalam kasus itu, mulai dari awal.
                if (tujuan.length() != tersimpan) tersimpan = 0L

                val koneksi = URL("$alamat/$nomor").openConnection() as HttpURLConnection
                koneksi.connectTimeout = 10_000
                koneksi.readTimeout = 30_000
                try {
                    val potonganMulai = tersimpan / EnkripsiBerkas.UKURAN_POTONGAN
                    if (potonganMulai > 0) {
                        koneksi.setRequestProperty("Range", "bytes=${potonganMulai * EnkripsiBerkas.ENC_POTONGAN}-")
                    }
                    val kode = koneksi.responseCode
                    if (kode != HttpURLConnection.HTTP_OK && kode != HttpURLConnection.HTTP_PARTIAL) {
                        throw IllegalStateException("pengirim menjawab $kode")
                    }
                    // Kalau pengirim tidak melanjutkan (200), tulis ulang dari awal
                    val lanjut = kode == HttpURLConnection.HTTP_PARTIAL && potonganMulai > 0
                    if (!lanjut) tersimpan = 0L
                    val mulai = tersimpan / EnkripsiBerkas.UKURAN_POTONGAN

                    val keluarSistem = contentResolver.openOutputStream(tujuan.uri, if (lanjut) "wa" else "wt")
                        ?: throw IllegalStateException("tidak bisa menulis file")
                    // Penulisan ke penyimpanan (terutama kartu SD) berjalan di thread sendiri, jadi unduhan tidak menunggu
                    PenulisAsinkron(keluarSistem, UKURAN_BLOK_TRANSFER, JUMLAH_BLOK_TRANSFER).use { tulis ->
                        koneksi.inputStream.use { masuk ->
                            EnkripsiBerkas.dekripsiAliran(masuk, tulis, kunci, nomor, mulai) { total ->
                                tersimpan = total
                                if (ukuran > 0) {
                                    val persen = (total * 100 / ukuran).toInt()
                                    if (persen != persenTerakhir) {
                                        persenTerakhir = persen
                                        val terunduh = formatUkuran(total.toLong())
                                        val totalTeks = formatUkuran(ukuran.toLong())
                                        ubahBaris(nomor, STATUS_JALAN, "$persen% ($terunduh / $totalTeks)", persen)
                                    }
                                } else {
                                    ubahBaris(nomor, STATUS_JALAN, "Mengunduh... ${formatUkuran(total.toLong())}")
                                }
                            }
                        }
                    }
                    return
                } finally {
                    koneksi.disconnect()
                }
            } catch (e: Exception) {
                if (percobaan >= MAKS_PERCOBAAN) {
                    tujuan.delete()
                    throw IllegalStateException("${e.message ?: e.javaClass.simpleName} (sudah dicoba $percobaan kali)")
                }
                ubahBaris(nomor, STATUS_JALAN, "Koneksi putus. Mencoba lanjut ($percobaan dari $MAKS_PERCOBAAN)...")
                Thread.sleep(2_000)
            }
        }
    }

    // ---------- Daftar berkas yang sedang diterima ----------

    private class BarisBerkas(
        val ukuran: Long,
        val tvNama: TextView,
        val tvKet: TextView,
        val bar: ProgressBar,
        var status: Int,
    )

    /** Membuat satu baris untuk tiap berkas yang akan diterima. Hanya dipanggil dari thread utama. */
    private fun siapkanDaftarBerkas(daftar: List<Triple<Int, String, Long>>) {
        daftarBerkas.removeAllViews()
        barisBerkas.clear()
        val dp = resources.displayMetrics.density
        for ((nomor, nama, ukuran) in daftar) {
            val tvNama = TextView(this).apply {
                textSize = 15f
                text = nama
            }
            val tvKet = TextView(this).apply {
                textSize = 13f
                text = if (ukuran > 0) "Menunggu (${formatUkuran(ukuran)})" else "Menunggu"
            }
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = 0
            }
            val baris = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
                addView(tvNama)
                addView(tvKet)
                addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (8 * dp).toInt()))
            }
            daftarBerkas.addView(
                baris,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
            barisBerkas[nomor] = BarisBerkas(ukuran, tvNama, tvKet, bar, STATUS_MENUNGGU)
        }
        daftarBerkas.visibility = View.VISIBLE
        perbaruiRingkasanTerima()
    }

    /** Mengubah keterangan dan batang kemajuan satu berkas. Aman dipanggil dari thread mana pun. */
    private fun ubahBaris(nomor: Int, status: Int, keterangan: String, persen: Int = -1) {
        main.post {
            val b = barisBerkas[nomor] ?: return@post
            val berubah = b.status != status
            b.status = status
            b.tvKet.text = keterangan
            when (status) {
                STATUS_SELESAI -> {
                    b.bar.isIndeterminate = false
                    b.bar.progress = 100
                    b.tvNama.setTextColor(cHijau)
                }
                STATUS_GAGAL -> {
                    b.bar.isIndeterminate = false
                    b.tvNama.setTextColor(cMerah)
                }
                else -> if (persen >= 0) {
                    b.bar.isIndeterminate = false
                    b.bar.progress = persen
                } else if (b.ukuran <= 0) {
                    b.bar.isIndeterminate = true
                }
            }
            if (berubah) perbaruiRingkasanTerima()
        }
    }

    /** Satu baris status di atas daftar: berapa berkas yang selesai, berjalan, menunggu, dan gagal. */
    private fun perbaruiRingkasanTerima() {
        val semua = barisBerkas.values
        val selesai = semua.count { it.status == STATUS_SELESAI }
        val jalan = semua.count { it.status == STATUS_JALAN }
        val gagal = semua.count { it.status == STATUS_GAGAL }
        val tunggu = semua.size - selesai - jalan - gagal
        tampilStatus(
            "Menerima ${semua.size} berkas: $selesai selesai, $jalan berjalan, $tunggu menunggu" +
                if (gagal > 0) ", $gagal gagal" else ""
        )
    }

    // ---------- Membaca berkas dari alamat (file:// atau content://) ----------

    private fun bukaAliran(uri: Uri): InputStream =
        if (uri.scheme == "file") {
            File(uri.path.orEmpty()).inputStream()
        } else {
            contentResolver.openInputStream(uri) ?: throw IllegalStateException("berkas tidak bisa dibuka")
        }

    /** Ukuran berkas dalam byte. Mengembalikan -1 kalau tidak diketahui. */
    private fun ukuranBerkas(uri: Uri): Long {
        if (uri.scheme == "file") return File(uri.path.orEmpty()).length()
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
            } ?: -1L
        } catch (e: Exception) {
            -1L
        }
    }

    /** Nama berkas asli. Kalau tidak ada, dicoba dari alamatnya. */
    private fun namaBerkasUri(uri: Uri): String {
        if (uri.scheme == "file") return File(uri.path.orEmpty()).name
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0).orEmpty()
            }
        } catch (e: Exception) {
            // Lanjut ke cara cadangan di bawah
        }
        return uri.lastPathSegment?.substringAfterLast('/').orEmpty()
    }

    /** Tab dan baris baru dibuang dari nama, karena daftar dipisah dengan tab dan baris baru. */
    private fun namaUntukDaftar(nama: String): String = nama.replace(Regex("[\\t\\r\\n]"), " ")

    // ---------- Menyimpan berkas yang diterima lewat Nearby ----------

    /** Berkas dari jalur Nearby disimpan ke folder tujuan di latar belakang, lalu file sementaranya dihapus. */
    private fun simpanKeFolder(file: File, nama: String) {
        val folder = folderTujuan
        if (folder == null) {
            tampilStatus("Folder tujuan tidak ada. Berkas $nama tersimpan sementara di HP.")
            return
        }
        Thread {
            try {
                file.inputStream().use { masuk -> tulisKeFolder(folder, nama, masuk) }
                file.delete()
                main.post {
                    berhasilTerima++
                    tampilStatus("Diterima: $nama. Total: $berhasilTerima berkas.")
                }
            } catch (e: Exception) {
                main.post { tampilStatus("Gagal menyimpan $nama: ${e.message ?: e.javaClass.simpleName}") }
            }
        }.start()
    }

    private fun tulisKeFolder(folder: Uri, nama: String, masuk: InputStream) {
        val root = dokumenTujuan(this, folder)
            ?: throw IllegalStateException("folder tujuan tidak bisa dibuka")
        val bersih = BerkasUtil.namaAman(nama)
        val tujuan = BerkasUtil.buatBerkas(root, bersih)
            ?: throw IllegalStateException("tidak bisa membuat file")
        val keluar = contentResolver.openOutputStream(tujuan.uri)
            ?: throw IllegalStateException("tidak bisa menulis file")
        masuk.use { a -> keluar.use { b -> a.copyTo(b) } }
    }

    companion object {
        const val EXTRA_MODE = "mode"
        // Blok 1 MB dan 3 blok per arah cukup untuk menyimpan transfer tetap jalan saat penyimpanan lambat
        const val UKURAN_BLOK_TRANSFER = 1 shl 20
        const val JUMLAH_BLOK_TRANSFER = 3
        const val JUMLAH_UNDUH_PARALEL = 3
        const val EXTRA_JALUR = "jalur"
        const val EXTRA_FOLDER = "folder"
        const val MODE_KIRIM = "kirim"
        const val MODE_TERIMA = "terima"

        private const val SERVICE_ID = "com.bosmuda.backupapk.kirimcepat"
        private const val SERVICE_NSD = "_bakp._tcp."
        /** Nama atribut NSD yang membawa kode pasangan saat sambung langsung aktif. */
        private const val ATRIBUT_KODE = "k"

        private const val STATUS_MENUNGGU = 0
        private const val STATUS_JALAN = 1
        private const val STATUS_SELESAI = 2
        private const val STATUS_GAGAL = 3
        private const val KIRIM_NEARBY_DIR = "kirim-nearby"
        private const val MAKS_PERCOBAAN = 5
    }
}
