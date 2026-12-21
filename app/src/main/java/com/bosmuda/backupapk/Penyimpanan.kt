package com.bosmuda.backupapk

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.Settings
import java.io.File

/** Satu penyimpanan yang terpasang: memori internal, kartu SD, atau USB OTG. */
class Volume(
    val label: String,
    val akar: File,
    val jenis: Jenis,
) {
    enum class Jenis { INTERNAL, SD, USB }

    val total: Long get() = akar.totalSpace
    val bebas: Long get() = akar.usableSpace
    val terpakai: Long get() = (total - bebas).coerceAtLeast(0L)
}

/** Daftar penyimpanan dan izin akses semua berkas. */
object Penyimpanan {

    fun punyaAkses(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    /** Membuka layar izin "Akses ke semua file" (Android 11 ke atas). Di bawah itu, izin biasa diminta oleh pemanggil. */
    fun bukaPengaturanAkses(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")),
                )
            } catch (e: ActivityNotFoundException) {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else if (ctx is Activity) {
            ctx.requestPermissions(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
                7,
            )
        }
    }

    @Suppress("DiscouragedPrivateApi")
    private fun jalurVolume(v: android.os.storage.StorageVolume): File? {
        if (Build.VERSION.SDK_INT >= 30) return v.directory
        return try {
            val m = v.javaClass.getMethod("getPath")
            File(m.invoke(v) as String)
        } catch (e: Exception) {
            null
        }
    }

    /** Semua penyimpanan yang sedang terpasang. Memori internal selalu pertama. */
    fun daftar(ctx: Context): List<Volume> {
        val hasil = ArrayList<Volume>()
        val utama = Environment.getExternalStorageDirectory()
        hasil.add(Volume("Memori internal", utama, Volume.Jenis.INTERNAL))
        val sudah = HashSet<String>()
        sudah.add(canon(utama))
        try {
            val sm = ctx.getSystemService(Context.STORAGE_SERVICE) as StorageManager
            for (v in sm.storageVolumes) {
                if (v.isPrimary) continue
                if (v.state != Environment.MEDIA_MOUNTED && v.state != Environment.MEDIA_MOUNTED_READ_ONLY) continue
                val dir = jalurVolume(v) ?: continue
                if (!dir.isDirectory || !sudah.add(canon(dir))) continue
                val nama = v.getDescription(ctx) ?: ""
                val usb = nama.contains("usb", ignoreCase = true) || nama.contains("otg", ignoreCase = true)
                hasil.add(
                    if (usb) Volume(nama.ifBlank { "USB OTG" }, dir, Volume.Jenis.USB)
                    else Volume(nama.ifBlank { "Kartu SD" }, dir, Volume.Jenis.SD),
                )
            }
        } catch (e: Exception) {
            // Tidak bisa membaca daftar volume: cadangannya lewat folder aplikasi di kartu luar
        }
        if (hasil.size == 1) {
            try {
                for (d in ctx.getExternalFilesDirs(null).filterNotNull()) {
                    val akar = File(d.absolutePath.substringBefore("/Android/"))
                    if (akar.isDirectory && sudah.add(canon(akar))) hasil.add(Volume("Kartu SD", akar, Volume.Jenis.SD))
                }
            } catch (e: Exception) {
                // Dibiarkan
            }
        }
        return hasil
    }

    private fun canon(f: File): String = try {
        f.canonicalPath
    } catch (e: Exception) {
        f.absolutePath
    }

    /** Akar penyimpanan yang memuat [f], atau null. */
    fun akarDari(ctx: Context, f: File): Volume? {
        val p = canon(f)
        return daftar(ctx).filter { p == canon(it.akar) || p.startsWith(canon(it.akar) + "/") }
            .maxByOrNull { canon(it.akar).length }
    }
}
