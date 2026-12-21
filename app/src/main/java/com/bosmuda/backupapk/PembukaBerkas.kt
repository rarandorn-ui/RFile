package com.bosmuda.backupapk

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/** Papan klip berkas untuk Salin dan Potong. Dipakai bersama oleh semua layar Jelajah. */
object Papan {
    @Volatile var berkas: List<File> = emptyList()
        private set
    @Volatile var potong: Boolean = false
        private set

    fun isi(daftar: List<File>, potong: Boolean) {
        berkas = daftar.toList()
        this.potong = potong
    }

    fun kosongkan() {
        berkas = emptyList()
        potong = false
    }

    val kosong: Boolean get() = berkas.isEmpty()
}

/** Membuka dan membagikan berkas: penampil bawaan kalau ada, kalau tidak lewat aplikasi lain. */
object PembukaBerkas {

    private val TEKS = setOf(
        "txt", "log", "md", "json", "xml", "csv", "html", "htm", "ini", "conf", "yml", "yaml", "java", "kt",
        "py", "js", "css", "sh", "properties", "gradle", "sql", "srt", "vtt",
    )

    fun adalahTeks(nama: String): Boolean = Kategori.ekstensiDari(nama) in TEKS

    fun adalahPdf(nama: String): Boolean = Kategori.ekstensiDari(nama) == "pdf"

    /** Berkas yang bisa dibuka penampil bawaan. */
    fun bisaDitampilkan(nama: String): Boolean {
        val j = Kategori.dari(nama)
        return (j == Kategori.GAMBAR && Kategori.ekstensiDari(nama) != "svg") ||
            j == Kategori.VIDEO || j == Kategori.MUSIK || adalahTeks(nama) || adalahPdf(nama)
    }

    fun uri(ctx: Context, f: File): Uri =
        FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)

    fun mime(f: File): String = BerkasUtil.mimeDari(f.name)

    /**
     * Membuka satu berkas. [saudara] adalah daftar berkas sejenis di layar yang sama, supaya penampil
     * bisa geser ke berkas berikutnya.
     */
    fun buka(act: Activity, f: File, saudara: List<File> = listOf(f)) {
        val nama = f.name
        when {
            Kategori.dari(nama) == Kategori.APK && Kategori.ekstensiDari(nama) == "apk" -> {
                act.startActivity(
                    Intent(act, PasangApkActivity::class.java)
                        .putStringArrayListExtra(PasangApkActivity.EXTRA_BERKAS, arrayListOf(f.path)),
                )
            }
            ArsipEngine.bisaDibuka(nama) -> {
                act.startActivity(Intent(act, ArsipActivity::class.java).putExtra(ArsipActivity.EXTRA_JALUR, f.path))
            }
            bisaDitampilkan(nama) -> {
                val semuaSejenis = saudara.filter { bisaDitampilkan(it.name) && jenisTampil(it.name) == jenisTampil(nama) }
                    .ifEmpty { listOf(f) }
                val asli = semuaSejenis.indexOfFirst { it.path == f.path }.coerceAtLeast(0)
                // Daftar dibatasi sekitar berkas yang dibuka: Intent punya batas ukuran (sekitar 1 MB)
                val awal = (asli - 150).coerceAtLeast(0)
                val daftar = semuaSejenis.subList(awal, minOf(semuaSejenis.size, awal + 300))
                val posisi = asli - awal
                act.startActivity(
                    Intent(act, PenampilActivity::class.java)
                        .putStringArrayListExtra(PenampilActivity.EXTRA_DAFTAR, ArrayList(daftar.map { it.path }))
                        .putExtra(PenampilActivity.EXTRA_POSISI, posisi),
                )
            }
            else -> bukaLuar(act, f)
        }
    }

    /** Jenis penampil: gambar, video, musik, teks, atau pdf. Berkas sejenis dipasang bersama. */
    fun jenisTampil(nama: String): Int = when {
        Kategori.dari(nama) == Kategori.GAMBAR -> 0
        Kategori.dari(nama) == Kategori.VIDEO -> 1
        Kategori.dari(nama) == Kategori.MUSIK -> 2
        adalahPdf(nama) -> 4
        else -> 3
    }

    /** Membuka lewat aplikasi lain di HP. */
    fun bukaLuar(act: Context, f: File) {
        try {
            val i = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri(act, f), mime(f))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            act.startActivity(i)
        } catch (e: ActivityNotFoundException) {
            Ui.toast(act, "Tidak ada aplikasi yang bisa membuka berkas ini")
        } catch (e: IllegalArgumentException) {
            Ui.toast(act, "Berkas ini tidak bisa dibagikan ke aplikasi lain")
        }
    }

    /** Membagikan berkas (bukan folder) lewat menu Bagikan Android. */
    fun bagikan(act: Context, berkas: List<File>) {
        val file = berkas.filter { it.isFile }
        if (file.isEmpty()) {
            Ui.toast(act, "Folder tidak bisa dibagikan. Arsipkan dulu")
            return
        }
        try {
            val uris = ArrayList(file.map { uri(act, it) })
            val i = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]).setType(mime(file[0]))
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris).setType("*/*")
            }
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            act.startActivity(Intent.createChooser(i, "Bagikan lewat"))
        } catch (e: Exception) {
            Ui.toast(act, "Tidak bisa membagikan: ${e.message ?: "gagal"}")
        }
    }
}
