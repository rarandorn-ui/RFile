package com.bosmuda.backupapk

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.documentfile.provider.DocumentFile
import java.io.File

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
