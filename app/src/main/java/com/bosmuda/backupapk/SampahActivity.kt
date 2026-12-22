package com.bosmuda.backupapk

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.File
import java.util.concurrent.Executors

/** Layar Sampah: berkas yang dihapus dari Jelajah. Bisa dipulihkan selama [Sampah.HARI_SIMPAN] hari. */
class SampahActivity : DasarActivity() {

    private val utama = Handler(Looper.getMainLooper())
    private val pekerja = Executors.newSingleThreadExecutor()
    private lateinit var kepala: KepalaLayar
    private lateinit var isi: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val akar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        kepala = KepalaLayar(this) { finish() }
        kepala.judul.text = "Sampah"
        akar.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        isi = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }
        val gulung = ScrollView(this).apply { addView(isi) }
        akar.addView(gulung, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))
        pasangTampilan(akar)
        muat()
    }

    private fun muat() {
        pekerja.execute {
            Sampah.bersihkanKadaluarsa(this)
            val daftar = Sampah.semua(this)
            val (byte, _) = OperasiBerkas.hitung(daftar.map { it.berkas })
            utama.post { if (!isFinishing) tampilkan(daftar, byte) }
        }
    }

    private fun tampilkan(daftar: List<Sampah.Butir>, byte: Long) {
        isi.removeAllViews()
        kepala.sub.text = if (daftar.isEmpty()) "Kosong" else "${daftar.size} berkas · ${formatUkuran(byte)}"
        if (daftar.isEmpty()) {
            isi.addView(
                Ui.teks(this, "Sampah kosong. Berkas yang dihapus dari Jelajah muncul di sini.", 14f, cTeks2).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(24), dp(48), dp(24), 0)
                },
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS),
            )
            return
        }

        isi.addView(
            Ui.teks(this, "Usulan: ${Sampah.HARI_SIMPAN} hari. Berkas yang sudah lewat masa ini dihapus permanen otomatis.", 12f, cTeks2).apply {
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = Ui.panel(this@SampahActivity, cPanel, cEmas, 10)
            },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { bottomMargin = dp(10) },
        )

        val sekarang = System.currentTimeMillis()
        for (b in daftar) {
            val hari = ((sekarang - b.waktu) / Sampah.MS_SEHARI).toInt()
            val kapan = when (hari) {
                0 -> "hari ini"
                1 -> "kemarin"
                else -> "$hari hari lalu"
            }
            val sisa = (Sampah.HARI_SIMPAN - hari).coerceAtLeast(0)
            val baris = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = Ui.panel(this@SampahActivity, cPanel, cGaris, 9)
                setPadding(dp(12), dp(10), dp(10), dp(10))
            }
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            info.addView(Ui.teks(this, File(b.jalurAsli).name, 13.5f, cTeks, tebal = true, satuBaris = true))
            info.addView(Ui.teks(this, "Dihapus $kapan · sisa $sisa hari", 11.5f, cTeks2, satuBaris = true))
            baris.addView(info, LinearLayout.LayoutParams(0, Ui.BUNGKUS, 1f).apply { marginEnd = dp(8) })
            baris.addView(Ui.tombol(this, "Pulihkan", GayaTombol.GARIS) { pulihkan(b) })
            isi.addView(baris, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { bottomMargin = dp(8) })
        }

        isi.addView(
            Ui.tombol(this, "Kosongkan sampah", GayaTombol.MERAH) { konfirmasiKosongkan() },
            LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(8) },
        )
    }

    private fun pulihkan(b: Sampah.Butir) {
        pekerja.execute {
            val galat = Sampah.pulihkan(b)
            utama.post {
                if (galat != null) Ui.toastPanjang(this, galat) else Ui.toast(this, "Berkas dipulihkan")
                muat()
            }
        }
    }

    private fun konfirmasiKosongkan() {
        Ui.tanyaYa(this, "Kosongkan sampah?", "Semua berkas di sampah dihapus permanen dan tidak bisa dikembalikan.", "Kosongkan") {
            pekerja.execute {
                val jumlah = Sampah.kosongkan(this)
                utama.post {
                    Ui.toast(this, "$jumlah berkas dihapus permanen")
                    muat()
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        pekerja.shutdownNow()
    }
}
