package com.bosmuda.backupapk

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

private val BULAN = arrayOf("Jan", "Feb", "Mar", "Apr", "Mei", "Jun", "Jul", "Agu", "Sep", "Okt", "Nov", "Des")

/** Tanggal singkat berbahasa Indonesia, misalnya "17 Des 2026". */
fun formatTanggal(ms: Long): String {
    if (ms <= 0L) return "-"
    val c = java.util.Calendar.getInstance()
    c.timeInMillis = ms
    return "${c.get(java.util.Calendar.DAY_OF_MONTH)} ${BULAN[c.get(java.util.Calendar.MONTH)]} ${c.get(java.util.Calendar.YEAR)}"
}

/** Tanggal dan jam, misalnya "17 Des 2026 14.22". */
fun formatTanggalJam(ms: Long): String {
    if (ms <= 0L) return "-"
    val c = java.util.Calendar.getInstance()
    c.timeInMillis = ms
    return String.format(
        Locale.US, "%s %02d.%02d", formatTanggal(ms),
        c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE),
    )
}

/** Angka dengan pemisah ribuan titik, misalnya 1.248. */
fun formatAngka(n: Int): String = String.format(Locale.US, "%,d", n).replace(',', '.')
