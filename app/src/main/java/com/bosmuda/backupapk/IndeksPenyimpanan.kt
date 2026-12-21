package com.bosmuda.backupapk

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Indeks seluruh berkas di semua penyimpanan, disimpan di memori. Dipakai untuk hitungan kategori di Beranda,
 * daftar per kategori, pencarian cepat, dan analisis penyimpanan. Dipindai di thread latar belakang.
 */
object IndeksPenyimpanan {

    fun interface Pantau {
        /** Dipanggil di thread utama. [sedang] true selama pemindaian berjalan. */
        fun indeksBerubah(sedang: Boolean, jumlahTerbaca: Int)
    }

    @Volatile var hasil: HasilPindai? = null
        private set

    @Volatile var sedang: Boolean = false
        private set

    @Volatile private var terbaca: Int = 0

    private val pekerja = Executors.newSingleThreadExecutor()
    private val utama = Handler(Looper.getMainLooper())
    private val pemantau = CopyOnWriteArrayList<Pantau>()
    private val generasi = AtomicInteger(0)

    fun pasang(p: Pantau) {
        pemantau.addIfAbsent(p)
    }

    fun lepas(p: Pantau) {
        pemantau.remove(p)
    }

    private fun kabari() {
        val s = sedang
        val n = terbaca
        utama.post { for (p in pemantau) p.indeksBerubah(s, n) }
    }

    /** Memulai pemindaian kalau belum ada hasil, atau kalau [paksa]. Tidak jalan tanpa izin akses berkas. */
    fun mulai(ctx: Context, paksa: Boolean = false) {
        val app = ctx.applicationContext
        if (!Penyimpanan.punyaAkses(app)) return
        if (!paksa && (hasil != null || sedang)) return
        val saya = generasi.incrementAndGet()
        sedang = true
        terbaca = 0
        kabari()
        pekerja.execute {
            val akar = Penyimpanan.daftar(app).map { it.akar }
            val baru = try {
                PemindaiPenyimpanan.pindai(
                    akar,
                    batal = { generasi.get() != saya },
                    kabar = { n ->
                        terbaca = n
                        if (n % 5000 == 0) kabari()
                    },
                )
            } catch (e: Throwable) {
                null
            }
            // Pemindaian yang sudah digantikan yang lebih baru tidak boleh menimpa hasilnya
            if (generasi.get() == saya) {
                if (baru != null) hasil = baru
                sedang = false
                kabari()
            }
        }
    }

    /** Menandai indeks usang (setelah salin, pindah, hapus) dan memindai ulang di latar belakang. */
    fun segarkan(ctx: Context) = mulai(ctx, paksa = true)
}
