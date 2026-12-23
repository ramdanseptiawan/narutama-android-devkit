# Narutama Android DevKit

[English](../README.md) · [Panduan kontribusi](../CONTRIBUTING.md) · [Laporkan masalah](https://github.com/ramdanseptiawan/narutama-android-devkit/issues/new/choose)

Narutama adalah IDE open source untuk membuat aplikasi Android langsung dari ponsel atau tablet ARM64 tanpa root. Anda bisa memilih Kotlin dengan Jetpack Compose atau Java dengan XML, mengedit kode, membuat APK, lalu menjalankannya di perangkat yang sama.

![Demo pembuatan aplikasi di Android](assets/narutama-live-demo.gif)

## Status proyek

Versi `0.1.0-preview.1` tersedia dalam bentuk kode sumber. Berkas `runtime-payload-v1` di GitHub adalah arsip alat pengembangan. APK publik masih menunggu [peninjauan komponen pihak ketiga](licenses/payload-review.md).

Narutama memerlukan Android 12 atau lebih baru. Untuk pengujian, kami menyarankan RAM 8 GB dan ruang internal kosong minimal 6 GB. Build offline memerlukan SDK, JDK, Gradle dan dependensi proyek yang sudah disiapkan. Lihat [hasil uji perangkat](compatibility/device-validation.md) sebelum memilih perangkat uji.

## Mulai berkontribusi

Untuk menjalankan tes dasar di komputer, siapkan JDK 17 dan Android SDK 36 beserta Build Tools 36.0.0. Atur `ANDROID_HOME` atau gunakan konfigurasi SDK Android Studio.

```sh
git clone https://github.com/ramdanseptiawan/narutama-android-devkit.git
cd narutama-android-devkit
./gradlew :core:model:test :core:common:test
```

Di Windows gunakan `gradlew.bat`. Tes ini bisa dijalankan tanpa paket runtime. Untuk mencoba IDE di ponsel, ikuti [panduan pembuatan APK lokal](../README.md#building-the-standalone-apk).

## Percobaan pertama

1. Buat proyek Java/XML dan buka `MainActivity.java`.
2. Ubah teks yang diberikan ke `message.setText`, lalu simpan.
3. Jalankan build debug, pasang APK hasil build, dan periksa apakah teks baru muncul.
4. Jika build gagal, catat versi Android, versi runtime, mode jaringan dan pesan galat. Hapus token dan data pribadi sebelum mengirim laporan.

**Perhatikan izin eksekusi.** Gradle, Git, terminal dan alat AI berjalan dengan identitas Android yang sama. Kode yang dijalankan dapat mengakses berkas proyek lain. Pertahankan mode baca saja untuk proyek yang belum Anda percaya. Ikuti [panduan keamanan](../SECURITY.md) bila menemukan masalah sensitif.
