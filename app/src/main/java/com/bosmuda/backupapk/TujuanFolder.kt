package com.bosmuda.backupapk

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.Locale

/** Mengubah jumlah byte jadi tulisan KB, MB, atau GB, misalnya "12,3 MB". */
fun formatUkuran(bytes: Long): String {
    if (bytes < 0) return "?"
    val kb = 1024.0
    val mb = kb * 1024
    val gb = mb * 1024
    val teks = when {
        bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
    return teks.replace('.', ',')
}

/**
 * Folder cadangan kalau pemilih folder sistem tidak ada di perangkat (sering terjadi di STB):
 * Download/RFile di memori internal. Folder ini diakses lewat file biasa (file://), bukan SAF.
 */
fun folderDownloadRFile(): Uri {
    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "RFile")
    dir.mkdirs()
    return Uri.fromFile(dir)
}

/**
 * Membuka folder tujuan. Untuk folder dari pemilih (content://) dipakai SAF,
 * untuk Download/RFile (file://) dipakai file biasa.
 */
fun dokumenTujuan(context: Context, folder: Uri): DocumentFile? {
    return if (folder.scheme == "file") {
        folder.path?.let { DocumentFile.fromFile(File(it)) }
    } else {
        DocumentFile.fromTreeUri(context, folder)
    }
}
