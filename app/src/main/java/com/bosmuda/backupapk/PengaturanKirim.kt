package com.bosmuda.backupapk

import android.content.Context
import android.content.SharedPreferences
import android.os.Build

/**
 * Pengaturan Kirim Cepat yang bisa diubah pengguna: nama HP dan sambung langsung tanpa ketik kode.
 * Disimpan di berkas pengaturan yang sama dengan folder tujuan.
 */
object PengaturanKirim {

    private const val PREF = "pengaturan"
    const val KUNCI_NAMA = "nama_hp"
    const val KUNCI_LANGSUNG = "sambung_langsung"
    private const val NAMA_MAKS = 30

    /** Mengabari layar yang terbuka saat nama atau pengaturan sambung langsung berubah. */
    fun pantau(ctx: Context, pendengar: SharedPreferences.OnSharedPreferenceChangeListener) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(pendengar)
    }

    fun lepasPantau(ctx: Context, pendengar: SharedPreferences.OnSharedPreferenceChangeListener) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(pendengar)
    }

    /** Nama yang tampil di HP lain. Kalau belum diisi, dipakai tipe HP. */
    fun namaHp(ctx: Context): String {
        val tersimpan = namaTersimpan(ctx)
        return tersimpan.ifBlank { Build.MODEL.orEmpty().ifBlank { "HP Android" } }
    }

    /** Isi kotak nama di Pengaturan. Kosong berarti memakai tipe HP. */
    fun namaTersimpan(ctx: Context): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KUNCI_NAMA, "").orEmpty().trim()

    fun simpanNama(ctx: Context, nama: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KUNCI_NAMA, nama.trim().take(NAMA_MAKS))
            .apply()
    }

    /**
     * Sambung langsung: pengirim ikut menyiarkan kode pasangan di Wi-Fi, jadi penerima cukup memilih nama HP.
     * Aktif secara bawaan. Orang lain di Wi-Fi yang sama juga bisa membaca kodenya, jadi bisa dimatikan.
     */
    fun sambungLangsung(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KUNCI_LANGSUNG, true)

    fun aturSambungLangsung(ctx: Context, aktif: Boolean) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean(KUNCI_LANGSUNG, aktif)
            .apply()
    }

    /** Nama panjang dibatasi saat dipakai di jaringan; nama yang dikirim ke HP lain tidak boleh berisi baris baru. */
    fun maksimalNama(): Int = NAMA_MAKS
}
