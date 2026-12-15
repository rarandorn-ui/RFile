package com.bosmuda.backupapk

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Layanan latar depan supaya proses salin cadangan tidak dimatikan saat RFile ditinggal.
 * Layanan ini hanya menjaga proses dan menampilkan notifikasi; penyalinannya tetap dikerjakan di MainActivity.
 */
class SalinLayanan : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val teks = intent?.getStringExtra(EXTRA_TEKS) ?: "Menyalin cadangan..."
        buatSaluran(this)
        val notifikasi = buatNotifikasi(this, teks)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(ID_NOTIF, notifikasi, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(ID_NOTIF, notifikasi)
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val ID_NOTIF = 4321
        private const val SALURAN = "salin_cadangan"
        private const val EXTRA_TEKS = "teks"

        /** Menyalakan layanan. Harus dipanggil saat RFile masih di layar depan. */
        fun mulai(context: Context, teks: String) {
            val intent = Intent(context, SalinLayanan::class.java).putExtra(EXTRA_TEKS, teks)
            context.startForegroundService(intent)
        }

        /** Mengganti teks notifikasi, misalnya "Menyalin Home (2/7)...". */
        fun perbarui(context: Context, teks: String) {
            buatSaluran(context)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(ID_NOTIF, buatNotifikasi(context, teks))
        }

        /** Menghentikan layanan dan menghapus notifikasinya. */
        fun berhenti(context: Context) {
            context.stopService(Intent(context, SalinLayanan::class.java))
        }

        private fun buatSaluran(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(SALURAN) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(SALURAN, "Salin cadangan", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }

        private fun buatNotifikasi(context: Context, teks: String): Notification {
            return Notification.Builder(context, SALURAN)
                .setContentTitle("RFile")
                .setContentText(teks)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true)
                .build()
        }
    }
}
