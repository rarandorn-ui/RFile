package com.bosmuda.backupapk

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Tambah atau ubah server jaringan: pilih jenis, isi alamat dan akun, tes sambungan, lalu simpan.
 * Kata sandi disimpan terenkripsi di [ServerStore]. Kunci server yang belum dikenal ditanyakan dulu.
 */
class ServerFormActivity : DasarActivity() {

    companion object {
        /** ID server yang mau diubah. Tidak diisi berarti tambah server baru. */
        const val EXTRA_ID = "id"
    }

    private val utama = Handler(Looper.getMainLooper())
    private val pekerja = Executors.newSingleThreadExecutor()
    private lateinit var store: ServerStore
    private var id = ""
    private var baru = true
    private var disimpan = false
    private var sedangTes = false
    private var jenis = JenisServer.SFTP
    private var aman = true

    private lateinit var barisJenis: LinearLayout
    private lateinit var etNama: EditText
    private lateinit var etHost: EditText
    private lateinit var etPort: EditText
    private lateinit var etPengguna: EditText
    private lateinit var etSandi: EditText
    private lateinit var etFolder: EditText
    private lateinit var barisAman: LinearLayout
    private lateinit var wadahChipAman: LinearLayout
    private lateinit var catatan: TextView
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ServerStore(this)
        val lama = intent.getStringExtra(EXTRA_ID)?.let { store.ambilServer(it) }
        id = lama?.id ?: UUID.randomUUID().toString()
        baru = lama == null
        if (lama != null) {
            jenis = lama.jenis
            aman = lama.aman
        }

        val akar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val kepala = KepalaLayar(this) { finish() }
        kepala.judul.text = if (baru) "Tambah server" else "Ubah server"
        akar.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        val kolom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }

        kolom.addView(label("Jenis"))
        barisJenis = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        kolom.addView(
            HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(barisJenis)
            },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS),
        )

        barisAman = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        barisAman.addView(
            Ui.teks(this, "Pakai HTTPS (aman)", 14f, cTeks2),
            LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f),
        )
        wadahChipAman = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        barisAman.addView(wadahChipAman)
        kolom.addView(barisAman, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(12) })

        kolom.addView(label("Nama tampilan"))
        etNama = Ui.isian(this, "Misalnya NAS Rumah", lama?.nama.orEmpty())
        kolom.addView(etNama, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        kolom.addView(label("Alamat server"))
        val barisHost = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        etHost = Ui.isian(this, "192.168.1.20 atau nama.server.com", lama?.host.orEmpty())
        barisHost.addView(etHost, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f))
        etPort = Ui.isian(this, "", if (lama != null && lama.port > 0) lama.port.toString() else "", angka = true)
        barisHost.addView(etPort, LinearLayout.LayoutParams(dp(104), Ui.BUNGKUS).apply { marginStart = dp(10) })
        kolom.addView(barisHost, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        kolom.addView(label("Pengguna"))
        etPengguna = Ui.isian(this, "Kosongkan untuk tamu (anonim)", lama?.pengguna.orEmpty())
        kolom.addView(etPengguna, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        kolom.addView(label("Kata sandi"))
        etSandi = Ui.isian(this, if (baru) "Kata sandi akun" else "Kosongkan kalau tidak diganti", "", sandi = true)
        kolom.addView(etSandi, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        kolom.addView(label("Folder awal (opsional)"))
        etFolder = Ui.isian(this, "Misalnya /data atau /home/bosmuda", lama?.folderAwal.orEmpty())
        kolom.addView(etFolder, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        catatan = Ui.teks(this, "", 12.5f, cTeks2).apply { setLineSpacing(0f, 1.15f) }
        kolom.addView(catatan, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(14) })

        status = Ui.teks(this, "", 13.5f, cTeks2).apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Ui.panel(this@ServerFormActivity, cPanel, cGaris, 8)
            visibility = View.GONE
        }
        kolom.addView(status, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(14) })

        val barisTombol = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        barisTombol.addView(
            Ui.tombol(this, "Tes sambungan", GayaTombol.GARIS) { tes() },
            LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginEnd = dp(8) },
        )
        barisTombol.addView(
            Ui.tombol(this, "Simpan", GayaTombol.UTAMA) { simpan() },
            LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginStart = dp(8) },
        )
        kolom.addView(barisTombol, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(20) })

        val gulung = ScrollView(this).apply { addView(kolom) }
        akar.addView(gulung, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))
        pasangTampilan(akar)

        segarkanJenis()
    }

    override fun onDestroy() {
        super.onDestroy()
        utama.removeCallbacksAndMessages(null)
        pekerja.shutdownNow()
        // Kunci yang dipercaya dari tes server yang tidak jadi disimpan ikut dibersihkan
        if (!disimpan && baru) store.hapusKunci(id)
    }

    private fun hidup(): Boolean = !isFinishing && !isDestroyed

    private fun label(teks: String): TextView =
        Ui.teks(this, teks, 13f, cTeks2).apply { setPadding(0, dp(14), 0, dp(6)) }

    private fun portAwal(): Int = if (jenis == JenisServer.WEBDAV) (if (aman) 443 else 80) else jenis.portAwal

    private fun pilihJenis(j: JenisServer) {
        jenis = j
        segarkanJenis()
    }

    /** Menggambar ulang pilihan jenis, chip HTTPS, petunjuk port, dan catatan keamanan. */
    private fun segarkanJenis() {
        barisJenis.removeAllViews()
        for (j in JenisServer.values()) {
            barisJenis.addView(
                Ui.chip(this, j.label, j == jenis) { pilihJenis(j) },
                LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { marginEnd = dp(8) },
            )
        }
        barisAman.visibility = if (jenis == JenisServer.WEBDAV) View.VISIBLE else View.GONE
        wadahChipAman.removeAllViews()
        if (jenis == JenisServer.WEBDAV) {
            wadahChipAman.addView(
                Ui.chip(this, "Ya", aman) { aman = true; segarkanJenis() },
                LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS).apply { marginEnd = dp(8) },
            )
            wadahChipAman.addView(
                Ui.chip(this, "Tidak", !aman) { aman = false; segarkanJenis() },
                LinearLayout.LayoutParams(Ui.BUNGKUS, Ui.BUNGKUS),
            )
        }
        etPort.hint = "Otomatis (${portAwal()})"
        catatan.text = catatanJenis()
    }

    private fun catatanJenis(): String = when (jenis) {
        JenisServer.SFTP -> "SFTP terenkripsi. Kunci server dicek saat pertama tersambung, lalu harus selalu cocok."
        JenisServer.FTP -> "FTP tidak terenkripsi: nama pengguna dan kata sandi terkirim apa adanya. Pakai FTPS atau SFTP kalau server mendukung."
        JenisServer.FTPS -> "FTPS terenkripsi dengan TLS. Sertifikat yang tidak dikenal HP harus dipercaya dulu sebelum tersambung."
        JenisServer.WEBDAV -> if (aman) {
            "WebDAV lewat HTTPS. Sertifikat yang tidak dikenal HP harus dipercaya dulu. Hanya autentikasi Basic yang didukung."
        } else {
            "WebDAV lewat HTTP biasa: kata sandi terkirim tanpa enkripsi. Pakai hanya di jaringan yang dipercaya."
        }
        JenisServer.SMB -> "SMB2 dan SMB3. Kata sandi dikirim dengan NTLM, jadi pakai hanya di jaringan rumah atau kantor yang dipercaya."
    }

    private fun aturStatus(teks: String, warna: Int) {
        status.text = teks
        status.setTextColor(warna)
        status.visibility = View.VISIBLE
    }

    /** Membaca isian. Mengembalikan null dan memberi tahu pengguna kalau ada yang salah. */
    private fun bangunServer(): Server? {
        val host = etHost.text.toString().trim()
        if (host.contains("://")) {
            Ui.toast(this, "Tulis alamatnya saja, tanpa awalan ftp:// atau https://")
            return null
        }
        if (host.isEmpty()) {
            Ui.toast(this, "Alamat server belum diisi")
            return null
        }
        val teksPort = etPort.text.toString().trim()
        val port = if (teksPort.isEmpty()) {
            portAwal()
        } else {
            teksPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: run {
                Ui.toast(this, "Port harus angka 1 sampai 65535")
                return null
            }
        }
        val nama = etNama.text.toString().trim().ifEmpty { host }
        return Server(
            id = id,
            jenis = jenis,
            nama = nama,
            host = host,
            port = port,
            pengguna = etPengguna.text.toString().trim(),
            folderAwal = etFolder.text.toString().trim(),
            aman = aman,
        )
    }

    /** Kata sandi yang dipakai tes: isian baru, atau yang tersimpan kalau isian dikosongkan saat ubah. */
    private fun sandiUntukTes(): String =
        if (etSandi.text.isNullOrEmpty() && !baru) store.sandi(id) else etSandi.text.toString()

    private fun tes() {
        if (sedangTes) return
        val s = bangunServer() ?: return
        val sandi = sandiUntukTes()
        sedangTes = true
        aturStatus("Menyambung ke ${s.alamat()}…", cTeks2)
        pekerja.execute {
            var galat: Exception? = null
            val klien = FabrikKlien.buat(s, sandi, store)
            try {
                klien.sambung()
            } catch (e: Exception) {
                galat = e
            } finally {
                try {
                    klien.close()
                } catch (e: Exception) {
                    // Sudah putus
                }
            }
            utama.post {
                if (!hidup()) return@post
                sedangTes = false
                val g = galat
                when {
                    g == null -> aturStatus("Tersambung ke server", cAksen)
                    g is KunciBaru || g is KunciBerubah -> {
                        aturStatus("Menunggu persetujuan kunci server", cEmas)
                        tanyaKunci(this, store, s.id, g) { tes() }
                    }
                    else -> aturStatus(pesanJaringan(g), cMerah)
                }
            }
        }
    }

    private fun simpan() {
        val s = bangunServer() ?: return
        val isianSandi = etSandi.text.toString()
        // Saat ubah, sandi kosong berarti sandi lama tetap dipakai
        store.simpanServer(s, if (isianSandi.isEmpty() && !baru) null else isianSandi)
        disimpan = true
        setResult(RESULT_OK)
        Ui.toast(this, "Server disimpan")
        finish()
    }
}
