package com.bosmuda.backupapk

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

/**
 * Memasang file .apk langsung lewat pemasang bawaan Android, tanpa lewat file manager.
 * Hasilnya ditulis apa adanya, termasuk pesan alasan dari sistem kalau pemasangan gagal.
 */
class PasangApkActivity : DasarActivity() {

    private lateinit var tvLog: TextView
    private lateinit var scroll: ScrollView
    private lateinit var panelIzin: LinearLayout
    private val main = Handler(Looper.getMainLooper())

    private var antrean: List<Kiriman> = emptyList()
    private var posisi = 0
    private var sudahMulai = false

    @Volatile
    private var sesiAktif = -1

    private val penerima = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val sesi = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -2)
            if (sesi != sesiAktif) return
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            val pesan = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val konfirmasi = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    if (konfirmasi == null) {
                        catat("  GAGAL: sistem tidak menampilkan layar konfirmasi pemasangan.")
                        berikutnya()
                    } else {
                        try {
                            startActivity(konfirmasi)
                        } catch (e: Exception) {
                            catat("  GAGAL membuka layar konfirmasi: ${e.javaClass.simpleName}: ${e.message}")
                            berikutnya()
                        }
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    catat("  BERHASIL terpasang.")
                    berikutnya()
                }
                else -> {
                    catat("  GAGAL: ${jelaskanStatus(status)}")
                    if (pesan.isNotBlank()) catat("  Pesan dari sistem: $pesan")
                    petunjukDariPesan(pesan)?.let { catat("  Artinya: $it") }
                    berikutnya()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pasangTampilan(buatTampilan())
        antrean = susunAntrean(intent.getStringArrayListExtra(EXTRA_BERKAS).orEmpty().map { File(it) })

        val saring = IntentFilter(AKSI_HASIL)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(penerima, saring, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(penerima, saring)
        }
    }

    override fun onResume() {
        super.onResume()
        periksaIzin()
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(penerima)
        } catch (e: IllegalArgumentException) {
            // Sudah tidak terdaftar
        }
        super.onDestroy()
    }

    // ---------- Izin pasang aplikasi ----------

    private fun periksaIzin() {
        if (packageManager.canRequestPackageInstalls()) {
            panelIzin.visibility = View.GONE
            if (!sudahMulai) {
                sudahMulai = true
                catat("Memasang ${antrean.size} aplikasi lewat pemasang Android...")
                berikutnya()
            }
        } else {
            panelIzin.visibility = View.VISIBLE
        }
    }

    private fun bukaIzin() {
        try {
            startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
            )
        } catch (e: ActivityNotFoundException) {
            catat("Halaman izin pasang aplikasi tidak bisa dibuka di HP ini.")
        }
    }

    // ---------- Pemasangan ----------

    /** Satu kiriman di antrean: berkas .apk biasa, atau satu cadangan split yang bagiannya dipasang bersamaan. */
    private class Kiriman(val judul: String, val berkas: List<File>, val dariCadanganSplit: Boolean)

    /**
     * Berkas di folder yang punya info.txt adalah cadangan split. Semua .apk di folder itu dijadikan satu kiriman
     * supaya dipasang bersamaan. Berkas lain tetap satu kiriman untuk satu berkas.
     */
    private fun susunAntrean(awal: List<File>): List<Kiriman> {
        val hasil = mutableListOf<Kiriman>()
        val sudahAda = mutableSetOf<String>()
        for (berkas in awal) {
            if (berkas.absolutePath in sudahAda) continue
            val folder = berkas.parentFile
            val bagian = if (folder != null && CadanganSplit.adalahFolderCadangan(folder)) {
                CadanganSplit.bagianDalam(folder)
            } else {
                emptyList()
            }
            if (folder != null && bagian.isNotEmpty()) {
                sudahAda.addAll(bagian.map { it.absolutePath })
                hasil += Kiriman(folder.name, bagian, true)
            } else {
                sudahAda += berkas.absolutePath
                hasil += Kiriman(berkas.name, listOf(berkas), false)
            }
        }
        return hasil
    }

    private fun berikutnya() {
        if (posisi >= antrean.size) {
            catat("\nSelesai.")
            return
        }
        val kiriman = antrean[posisi]
        posisi++
        catat("\n$posisi/${antrean.size}  ${kiriman.judul}")
        pasang(kiriman)
    }

    private fun pasang(kiriman: Kiriman) {
        val apk = kiriman.berkas.filter { it.isFile && it.name.endsWith(".apk", ignoreCase = true) }
        if (apk.isEmpty()) {
            catat("  Dilewati: bukan file .apk")
            main.post { berikutnya() }
            return
        }
        Thread {
            try {
                val siapList: List<Pair<String, File>> = if (kiriman.dariCadanganSplit) {
                    // Cadangan split dipasang apa adanya, semua bagian dalam satu sesi, tanda tangan asli tidak diubah
                    catat("  Aplikasi terpisah: ${apk.size} bagian dipasang bersamaan, tanda tangan asli dipertahankan")
                    apk.map { it.name to it }
                } else {
                    // APK gabungan dari versi lama bisa punya tanda tangan rusak: diperbaiki dulu, di salinan sementara
                    val (siap, diperbaiki) = Penandatangan.siapkanUntukPasang(this, apk[0])
                    if (diperbaiki) catat("  Tanda tangan APK gabungan diperbaiki (ditandatangani ulang dengan kunci RFile)")
                    listOf("base.apk" to siap)
                }
                val pemasang = packageManager.packageInstaller
                val param = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                param.setSize(siapList.sumOf { it.second.length() })
                val id = pemasang.createSession(param)
                sesiAktif = id
                pemasang.openSession(id).use { sesi ->
                    for ((nama, berkas) in siapList) {
                        berkas.inputStream().use { masuk ->
                            sesi.openWrite(nama, 0, berkas.length()).use { keluar ->
                                masuk.copyTo(keluar)
                                sesi.fsync(keluar)
                            }
                        }
                    }
                    val hasil = Intent(AKSI_HASIL).setPackage(packageName)
                    var bendera = PendingIntent.FLAG_UPDATE_CURRENT
                    if (Build.VERSION.SDK_INT >= 31) bendera = bendera or PendingIntent.FLAG_MUTABLE
                    val tunda = PendingIntent.getBroadcast(this, id, hasil, bendera)
                    sesi.commit(tunda.intentSender)
                }
                catat("  Dikirim ke pemasang Android, menunggu hasil...")
            } catch (e: Exception) {
                catat("  GAGAL menyiapkan pemasangan: ${e.javaClass.simpleName}: ${e.message}")
                main.post { berikutnya() }
            }
        }.start()
    }

    /** Pesan sistem yang sering muncul, diterjemahkan jadi kalimat biasa. */
    private fun petunjukDariPesan(pesan: String): String? = when {
        pesan.contains("digest of contents did not verify", ignoreCase = true) ->
            "tanda tangan di file ini tidak cocok dengan isinya. Isi file berubah setelah ditandatangani " +
                "(misalnya hasil gabungan split), jadi Android menolaknya."
        pesan.contains("UPDATE_INCOMPATIBLE", ignoreCase = true) ->
            "aplikasinya sudah terpasang dengan tanda tangan berbeda. Hapus dulu yang lama, tapi data aplikasinya ikut hilang."
        pesan.contains("VERSION_DOWNGRADE", ignoreCase = true) ->
            "versi di file ini lebih lama dari yang sudah terpasang."
        pesan.contains("NO_MATCHING_ABIS", ignoreCase = true) ->
            "aplikasi ini tidak punya versi untuk jenis CPU HP ini."
        else -> null
    }

    private fun jelaskanStatus(kode: Int): String = when (kode) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> "dibatalkan"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "diblokir oleh HP (kebijakan atau pengaturan keamanan)"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "bertentangan dengan aplikasi yang sudah terpasang (biasanya tanda tangan berbeda)"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "tidak cocok dengan HP ini (versi Android atau jenis CPU)"
        PackageInstaller.STATUS_FAILURE_INVALID -> "file APK tidak valid"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "ruang penyimpanan tidak cukup"
        8 -> "waktu habis"
        else -> "gagal (kode $kode)"
    }

    private fun catat(teks: String) {
        runOnUiThread {
            tvLog.append(teks + "\n")
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    // ---------- Tampilan ----------

    private fun dp(n: Int): Int = (n * resources.displayMetrics.density).toInt()

    private fun buatTampilan(): View {
        val akar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Judul hanya di satu tempat: header RFile (bilah judul Android dimatikan lewat tema)
        val kepala = KepalaLayar(this) { finish() }
        kepala.judul.text = "Pasang APK"
        kepala.sub.text = "Pasang file .apk tanpa file manager"
        akar.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        panelIzin = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.panel(this@PasangApkActivity, cPanel, cEmas, 12)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            visibility = View.GONE
            addView(
                Ui.teks(this@PasangApkActivity, "Android meminta izin dulu supaya RFile boleh memasang aplikasi. Setelah diizinkan, kembali ke sini.", 13f, cTeks2)
                    .apply { setLineSpacing(0f, 1.15f) },
            )
            addView(
                Ui.tombol(this@PasangApkActivity, "Izinkan pasang dari RFile", GayaTombol.EMAS) { bukaIzin() },
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(12) },
            )
        }
        akar.addView(panelIzin, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { setMargins(dp(16), dp(12), dp(16), 0) })

        scroll = ScrollView(this).apply { background = Ui.panel(this@PasangApkActivity, cPanel, cGaris, 10) }
        tvLog = TextView(this).apply {
            textSize = 14f
            setTextColor(cTeks)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setTextIsSelectable(true)
        }
        scroll.addView(tvLog)
        akar.addView(scroll, LinearLayout.LayoutParams(Ui.ISI, 0, 1f).apply { setMargins(dp(16), dp(12), dp(16), dp(12)) })

        akar.addView(
            Ui.tombol(this, "Tutup", GayaTombol.GARIS) { finish() },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { setMargins(dp(16), 0, dp(16), dp(16)) },
        )
        return akar
    }

    companion object {
        const val EXTRA_BERKAS = "berkas"
        const val AKSI_HASIL = "com.bosmuda.backupapk.PASANG_HASIL"
    }
}
