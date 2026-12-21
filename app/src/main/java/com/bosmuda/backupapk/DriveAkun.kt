package com.bosmuda.backupapk

import android.content.Context
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.Scope

/**
 * Akun Google Drive yang tersambung. Login dan izin ditangani layanan Google di HP.
 * RFile hanya menyimpan alamat email akun untuk ditampilkan. Kata sandi tidak pernah disimpan.
 */
object DriveAkun {
    const val SCOPE_DRIVE = "https://www.googleapis.com/auth/drive"
    private const val PREF = "drive_akun"
    private const val KUNCI_EMAIL = "email"

    fun klien(ctx: Context): GoogleSignInClient {
        val opsi = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(SCOPE_DRIVE))
            .build()
        return GoogleSignIn.getClient(ctx, opsi)
    }

    fun emailTersambung(ctx: Context): String? = try {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KUNCI_EMAIL, null)
    } catch (e: Exception) {
        null
    }

    fun simpan(ctx: Context, email: String?) {
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KUNCI_EMAIL, email).apply()
        } catch (e: Exception) {
            // Gagal menyimpan hanya berarti status tidak diingat di layar ini.
        }
    }

    /**
     * Mencabut izin di sisi Google, lalu menghapus status lokal. [selesai] selalu dipanggil,
     * dengan nilai true kalau pencabutan di sisi Google berhasil.
     */
    fun putus(ctx: Context, selesai: (Boolean) -> Unit) {
        val pengelola = klien(ctx)
        pengelola.revokeAccess().addOnCompleteListener { cabut ->
            pengelola.signOut().addOnCompleteListener {
                simpan(ctx, null)
                selesai(cabut.isSuccessful)
            }
        }
    }
}
