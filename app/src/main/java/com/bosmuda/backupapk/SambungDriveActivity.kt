package com.bosmuda.backupapk

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope

/**
 * Sambungkan akun Google Drive: penjelasan izin, login di layar resmi Google, lalu status akun.
 * Penjelajahan isi Drive belum dibuat di tahap ini.
 */
class SambungDriveActivity : DasarActivity() {

    private lateinit var badan: LinearLayout

    private val masukGoogle = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { hasil ->
        tanganiHasil(hasil.data)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val akar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val kepala = KepalaLayar(this) { finish() }
        kepala.judul.text = "Google Drive"
        kepala.sub.text = "Sambungkan akun"
        akar.addView(kepala, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS))

        badan = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }
        val gulung = ScrollView(this).apply { addView(badan) }
        akar.addView(gulung, LinearLayout.LayoutParams(Ui.ISI, 0, 1f))
        pasangTampilan(akar)

        val email = DriveAkun.emailTersambung(this)
        if (email != null) tampilBerhasil(email) else tampilAwal()
    }

    private fun tambah(v: View, atas: Int = 10) {
        badan.addView(v, LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(atas) })
    }

    private fun kotakPesan(judul: String, baris: List<String>, warnaJudul: Int, warnaGaris: Int): LinearLayout {
        val kotak = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = Ui.panel(this@SambungDriveActivity, cPanel, warnaGaris, 10)
        }
        kotak.addView(Ui.teks(this, judul, 14.5f, warnaJudul, tebal = true))
        for (b in baris) {
            kotak.addView(
                Ui.teks(this, "•  $b", 13f, cTeks2).apply { setLineSpacing(0f, 1.15f) },
                LinearLayout.LayoutParams(Ui.ISI, Ui.BUNGKUS).apply { topMargin = dp(6) },
            )
        }
        return kotak
    }

    private fun tampilAwal() {
        badan.removeAllViews()
        tambah(
            kotakPesan(
                "RFile akan meminta izin ke Google Drive Bos Muda.",
                listOf(
                    "Login dilakukan di layar resmi Google. RFile tidak melihat kata sandi.",
                    "Izin login disimpan di HP ini, bukan di server RFile.",
                    "Akses yang diminta: seluruh Google Drive.",
                ),
                cTeks,
                cGaris,
            ),
            0,
        )
        tambah(Ui.tombol(this, "Lanjut ke Google", GayaTombol.UTAMA) {
            masukGoogle.launch(DriveAkun.klien(this).signInIntent)
        }, 14)
        tambah(Ui.tombol(this, "Batal", GayaTombol.GARIS) { finish() }, 8)
        tambah(
            Ui.teks(this, "Layar pilih akun dan izin berasal dari Google, bukan dari RFile.", 11.5f, cTeks3),
            12,
        )
    }

    private fun tampilBerhasil(email: String) {
        badan.removeAllViews()
        tambah(
            kotakPesan(
                "Google Drive tersambung",
                listOf(
                    "Akun: $email",
                    "RFile hanya menyimpan alamat email akun ini, bukan kata sandi.",
                ),
                cHijau,
                cHijau,
            ),
            0,
        )
        tambah(Ui.tombol(this, "Buka Google Drive", GayaTombol.UTAMA) {
            Ui.toast(this, "Penjelajahan Drive belum tersedia. Menyusul di tahap berikutnya.")
        }, 14)
        tambah(Ui.tombol(this, "Putuskan akun", GayaTombol.MERAH) { putus() }, 8)
    }

    private fun tampilGagal(pesan: String) {
        badan.removeAllViews()
        tambah(kotakPesan("Google Drive belum bisa tersambung", listOf(pesan), cMerah, cMerah), 0)
        tambah(Ui.tombol(this, "Coba lagi", GayaTombol.UTAMA) { tampilAwal() }, 14)
        tambah(Ui.tombol(this, "Tutup", GayaTombol.GARIS) { finish() }, 8)
    }

    private fun tanganiHasil(data: Intent?) {
        try {
            val akun = GoogleSignIn.getSignedInAccountFromIntent(data).getResult(ApiException::class.java)
            if (akun == null || !GoogleSignIn.hasPermissions(akun, Scope(DriveAkun.SCOPE_DRIVE))) {
                tampilGagal("Izin Drive belum diberikan. Coba lagi dan setujui akses ke Google Drive.")
                return
            }
            val email = akun.email ?: "akun Google"
            DriveAkun.simpan(this, email)
            tampilBerhasil(email)
        } catch (e: ApiException) {
            tampilGagal(pesanLogin(e.statusCode))
        }
    }

    private fun pesanLogin(kode: Int): String = when (kode) {
        12501 -> "Login dibatalkan. Tidak ada perubahan pada akun."       // SIGN_IN_CANCELLED
        10 -> "Akun ini mungkin belum terdaftar sebagai penguji, atau konfigurasi OAuth belum lengkap. Minta pemilik aplikasi memeriksanya."  // DEVELOPER_ERROR
        7 -> "Tidak ada koneksi internet. Coba lagi saat sudah terhubung." // NETWORK_ERROR
        else -> "Gagal tersambung (kode $kode). Coba lagi."
    }

    private fun putus() {
        DriveAkun.putus(this) { cabut ->
            Ui.toast(
                this,
                if (cabut) "Akun Google Drive diputuskan"
                else "Status dihapus di HP, tapi izin di Google belum tercabut. Coba lagi saat ada koneksi.",
            )
            tampilAwal()
        }
    }
}
