package com.bosmuda.backupapk;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Menulis ke [tujuan] lewat thread terpisah, dalam blok besar.
 *
 * Dipakai penerima: thread yang mengambil data dari jaringan dan mendekripsinya tidak perlu menunggu
 * penyimpanan (kartu SD lewat SAF sering lambat). Penulisan ke penyimpanan berjalan bersamaan dengan
 * pengambilan potongan berikutnya, dan setiap penulisan berukuran besar supaya lebih sedikit panggilan sistem.
 *
 * Aturan pakai:
 * - Hanya satu thread yang boleh memanggil write dan close.
 * - flush tidak melakukan apa-apa. Sisa data dikirim ke penyimpanan saat close.
 * - close menunggu semua data tertulis, menutup [tujuan], lalu melempar error penulisan kalau ada.
 *   Jadi sesudah close berhasil, semua byte yang pernah di-write benar-benar sudah ada di [tujuan].
 */
public final class PenulisAsinkron extends OutputStream {

    private static final class Blok {
        final byte[] data;
        int panjang;

        Blok(int ukuran) {
            data = new byte[ukuran];
        }
    }

    private static final Blok AKHIR = new Blok(0);

    private final OutputStream tujuan;
    // Blok penuh yang menunggu ditulis. Kapasitasnya cukup untuk semua blok ditambah tanda akhir.
    private final BlockingQueue<Blok> antrean;
    // Blok kosong yang siap diisi lagi
    private final BlockingQueue<Blok> kosong;
    private final Thread penulis;
    private volatile IOException galat;
    private Blok sekarang;
    private boolean tertutup;

    public PenulisAsinkron(OutputStream tujuan, int ukuranBlok, int jumlahBlok) {
        if (jumlahBlok < 2) throw new IllegalArgumentException("jumlahBlok minimal 2");
        this.tujuan = tujuan;
        this.antrean = new ArrayBlockingQueue<>(jumlahBlok + 1);
        this.kosong = new ArrayBlockingQueue<>(jumlahBlok);
        for (int i = 0; i < jumlahBlok; i++) kosong.add(new Blok(ukuranBlok));
        this.sekarang = kosong.poll();
        this.penulis = new Thread(this::jalankan, "rfile-tulis");
        this.penulis.setDaemon(true);
        this.penulis.start();
    }

    private void jalankan() {
        boolean gagal = false;
        try {
            while (true) {
                Blok b = antrean.take();
                if (b == AKHIR) break;
                if (!gagal) {
                    try {
                        tujuan.write(b.data, 0, b.panjang);
                    } catch (IOException e) {
                        galat = e;
                        gagal = true;
                    } catch (RuntimeException e) {
                        galat = new IOException(e);
                        gagal = true;
                    }
                }
                b.panjang = 0;
                // Jumlah blok tetap, jadi antrean kosong tidak pernah penuh
                kosong.add(b);
            }
        } catch (InterruptedException e) {
            if (galat == null) galat = new InterruptedIOException("penulisan dihentikan");
        }
    }

    private void periksaGalat() throws IOException {
        IOException e = galat;
        if (e != null) throw new IOException(e.getMessage(), e);
    }

    private Blok ambilKosong() throws IOException {
        try {
            while (true) {
                Blok b = kosong.poll(200, TimeUnit.MILLISECONDS);
                if (b != null) return b;
                periksaGalat();
                if (!penulis.isAlive()) throw new IOException("penulis berhenti");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("menunggu blok kosong dihentikan");
        }
    }

    private void serahkan() throws IOException {
        Blok b = sekarang;
        sekarang = null;
        antrean.add(b);
        sekarang = ambilKosong();
    }

    @Override
    public void write(int b) throws IOException {
        write(new byte[] {(byte) b}, 0, 1);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
        if (tertutup) throw new IOException("sudah ditutup");
        periksaGalat();
        if (sekarang == null) throw new IOException("penulis tidak siap");
        while (len > 0) {
            int n = Math.min(len, sekarang.data.length - sekarang.panjang);
            System.arraycopy(b, off, sekarang.data, sekarang.panjang, n);
            sekarang.panjang += n;
            off += n;
            len -= n;
            if (sekarang.panjang == sekarang.data.length) serahkan();
        }
    }

    @Override
    public void close() throws IOException {
        if (tertutup) return;
        tertutup = true;
        boolean diinterupsi = false;
        try {
            if (sekarang != null && sekarang.panjang > 0) antrean.add(sekarang);
            sekarang = null;
            antrean.add(AKHIR);
            while (true) {
                try {
                    penulis.join();
                    break;
                } catch (InterruptedException e) {
                    // Tetap tunggu sampai data selesai tertulis, status interupsi dikembalikan di akhir
                    diinterupsi = true;
                }
            }
        } finally {
            try {
                tujuan.close();
            } catch (IOException e) {
                if (galat == null) galat = e;
            }
            if (diinterupsi) Thread.currentThread().interrupt();
        }
        periksaGalat();
    }
}
