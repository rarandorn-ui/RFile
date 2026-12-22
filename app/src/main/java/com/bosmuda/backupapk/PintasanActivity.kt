package com.bosmuda.backupapk

import android.app.Activity
import android.os.Bundle
import java.io.File

/**
 * Dibuka dari pintasan di layar utama: membuka folder di Jelajah, atau berkas lewat pembukanya.
 * Tidak punya layar sendiri (tema NoDisplay) dan langsung menutup diri.
 */
class PintasanActivity : Activity() {

    companion object {
        const val EXTRA_JALUR = "jalur"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val f = intent.getStringExtra(EXTRA_JALUR)?.let { File(it) }
        if (f == null || !f.exists()) {
            Ui.toastPanjang(this, "Berkas atau folder ini sudah tidak ada. Buat pintasan baru.")
        } else if (f.isDirectory) {
            startActivity(JelajahActivity.folder(this, f.path))
        } else {
            PembukaBerkas.buka(this, f, listOf(f))
        }
        finish()
    }
}
