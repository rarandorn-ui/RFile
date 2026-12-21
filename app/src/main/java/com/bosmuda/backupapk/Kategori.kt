package com.bosmuda.backupapk

/** Jenis berkas untuk penyaringan, pencarian, dan analisis penyimpanan. Tidak bergantung pada Android. */
enum class Kategori(val label: String, val ekstensi: Set<String>) {
    GAMBAR("Gambar", setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg", "dng")),
    VIDEO("Video", setOf("mp4", "mkv", "avi", "mov", "3gp", "webm", "m4v", "flv", "wmv", "mpg", "mpeg")),
    MUSIK("Musik", setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "wma", "amr", "mid", "midi")),
    DOKUMEN(
        "Dokumen",
        setOf(
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "rtf", "odt", "ods", "odp",
            "csv", "epub", "md", "json", "xml", "html", "htm", "log",
        ),
    ),
    ARSIP("Arsip", setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "tbz2", "txz")),
    APK("APK", setOf("apk", "apks", "xapk", "apkm")),
    LAIN("Lainnya", emptySet());

    companion object {
        private val peta: Map<String, Kategori> = buildMap {
            for (k in values()) for (e in k.ekstensi) put(e, k)
        }

        /** Ekstensi huruf kecil dari nama berkas, atau "" kalau tidak ada. */
        fun ekstensiDari(nama: String): String {
            val titik = nama.lastIndexOf('.')
            return if (titik <= 0 || titik == nama.length - 1) "" else nama.substring(titik + 1).lowercase()
        }

        fun dari(nama: String): Kategori = peta[ekstensiDari(nama)] ?: LAIN
    }
}
