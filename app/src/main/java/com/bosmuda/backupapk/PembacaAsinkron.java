package com.bosmuda.backupapk;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Membaca [sumber] lebih dulu di thread terpisah, dalam blok besar.
 *
 * Dipakai pengirim: pembacaan berkas (apalagi dari kartu SD) berjalan bersamaan dengan enkripsi dan
 * pengiriman, jadi jaringan tidak menunggu penyimpanan. Pembacaan besar juga mengurangi panggilan sistem.
 *
 * Aturan pakai:
 * - Hanya satu thread yang boleh memanggil read dan close.
 * - Lewati dulu byte awal di [sumber] kalau perlu (misalnya untuk melanjutkan transfer), baru bungkus.
 * - close menghentikan thread pembaca tetapi TIDAK menutup [sumber]. Penutupnya tetap pemilik [sumber].
 */
public final class PembacaAsinkron extends InputStream {

    private static final class Blok {
        final byte[] data;
        int panjang;
        int posisi;

        Blok(int ukuran) {
            data = new byte[ukuran];
        }
    }

    private static final Blok HABIS = new Blok(0);

    private final InputStream sumber;
    // Blok berisi data yang siap diambil. Kapasitasnya cukup untuk semua blok ditambah tanda habis.
    private final BlockingQueue<Blok> siap;
    private final BlockingQueue<Blok> kosong;
    private final Thread pembaca;
    private volatile IOException galat;
    private volatile boolean tutup;
    private Blok sekarang;
    private boolean habis;

    public PembacaAsinkron(InputStream sumber, int ukuranBlok, int jumlahBlok) {
        if (jumlahBlok < 2) throw new IllegalArgumentException("jumlahBlok minimal 2");
        this.sumber = sumber;
        this.siap = new ArrayBlockingQueue<>(jumlahBlok + 1);
        this.kosong = new ArrayBlockingQueue<>(jumlahBlok);
        for (int i = 0; i < jumlahBlok; i++) kosong.add(new Blok(ukuranBlok));
        this.pembaca = new Thread(this::jalankan, "rfile-baca");
        this.pembaca.setDaemon(true);
        this.pembaca.start();
    }

    private void jalankan() {
        try {
            while (!tutup) {
                Blok b = kosong.poll(200, TimeUnit.MILLISECONDS);
                if (b == null) continue;
                int total = 0;
                IOException kesalahan = null;
                try {
                    while (total < b.data.length) {
                        int n = sumber.read(b.data, total, b.data.length - total);
                        if (n < 0) break;
                        total += n;
                    }
                } catch (IOException e) {
                    kesalahan = e;
                }
                // Data yang sempat terbaca sebelum error tetap diserahkan, supaya pemakai menerima awalan yang utuh
                b.panjang = total;
                b.posisi = 0;
                if (total > 0) siap.add(b);
                if (kesalahan != null) {
                    galat = kesalahan;
                    break;
                }
                // Blok yang tidak penuh berarti berkas sudah habis
                if (total < b.data.length) break;
            }
        } catch (RuntimeException e) {
            galat = new IOException(e);
        } catch (InterruptedException e) {
            // Ditutup oleh pemakai
        } finally {
            siap.add(HABIS);
        }
    }

    @Override
    public int read() throws IOException {
        byte[] satu = new byte[1];
        int n = read(satu, 0, 1);
        return n < 0 ? -1 : (satu[0] & 0xff);
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) return 0;
        while (true) {
            if (sekarang != null && sekarang.posisi < sekarang.panjang) {
                int n = Math.min(len, sekarang.panjang - sekarang.posisi);
                System.arraycopy(sekarang.data, sekarang.posisi, b, off, n);
                sekarang.posisi += n;
                if (sekarang.posisi >= sekarang.panjang) {
                    kosong.add(sekarang);
                    sekarang = null;
                }
                return n;
            }
            if (sekarang != null) {
                kosong.add(sekarang);
                sekarang = null;
            }
            if (habis) {
                IOException e = galat;
                if (e != null) throw new IOException(e.getMessage(), e);
                return -1;
            }
            try {
                Blok berikut = siap.take();
                if (berikut == HABIS) {
                    habis = true;
                } else {
                    sekarang = berikut;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("menunggu data dihentikan");
            }
        }
    }

    @Override
    public void close() {
        tutup = true;
        pembaca.interrupt();
        try {
            pembaca.join(3000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
