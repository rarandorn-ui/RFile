package com.bosmuda.backupapk

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Mengubah kegagalan jaringan menjadi kalimat Indonesia yang bisa ditindaklanjuti pengguna. */
fun pesanJaringan(e: Throwable): String {
    var t: Throwable? = e
    var langkah = 0
    while (t != null && langkah < 8) {
        when (t) {
            is GagalJaringan -> return t.message ?: "Gagal tersambung"
            is UnknownHostException -> return "Alamat server tidak ditemukan. Cek penulisan alamat dan sambungan Wi-Fi atau internet."
            is ConnectException -> return "Server menolak sambungan. Cek alamat dan port, dan pastikan servernya menyala."
            is NoRouteToHostException -> return "HP tidak bisa menjangkau server itu. Cek apakah HP dan server ada di jaringan yang sama."
            is SocketTimeoutException -> return "Server tidak menjawab (habis waktu). Cek alamat, port, dan sambungan."
            is SSLException -> return "Sambungan aman (TLS) gagal: ${t.message ?: "tidak diketahui"}"
        }
        t = t.cause
        langkah++
    }
    val m = e.message.orEmpty()
    return when {
        m.contains("Auth fail", true) || m.contains("Auth cancel", true) || m.contains("authentication failures", true) ->
            "Pengguna atau kata sandi salah."
        m.contains("Algorithm negotiation fail", true) -> "Server memakai metode enkripsi lama yang tidak didukung RFile."
        m.contains("timeout", true) || m.contains("timed out", true) -> "Server tidak menjawab (habis waktu). Cek alamat, port, dan sambungan."
        m.isBlank() -> "Gagal tersambung ke server"
        else -> m
    }
}
