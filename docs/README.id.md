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

## APK pratinjau lokal

Di macOS atau Linux, siapkan JDK 17, Android SDK 36, NDK, CMake, Python 3 dan paket runtime ARM64 dasar tanpa CLI AI. Siapkan dependensi Gradle di cache lokal dan arahkan `ANDROID_HOME` ke SDK. Dari direktori utama repositori jalankan

```sh
runtime/standalone/local-preview.sh /lokasi/paket-runtime-dasar
```

Skrip memakai Gradle offline, menandatangani APK dengan kunci debug Android standar, memeriksa alignment 16 KB serta menyimpan APK, SHA-256 dan inventaris SPDX di `build/previews/local.*/`. Skrip tidak memasang aplikasi ke perangkat. Inventaris membantu peninjauan lisensi. Distribusi publik masih menunggu [verifikasi komponen](licenses/payload-review.md).

Saat pemasangan runtime pertama, aplikasi menghitung kebutuhan ruang dari ukuran berkas tanpa kompresi ditambah cadangan 256 MiB. Jika ekstraksi terputus, percobaan berikutnya membersihkan direktori runtime yang belum selesai. Siapkan ruang tambahan untuk cache dan proyek.

Saat RAM total hingga 6 GiB, RAM tersedia hingga 2 GiB, atau status termal mencapai tingkat sedang, build menggunakan satu worker, heap maksimal 1 GiB dan tanpa daemon persisten. Narutama mengevaluasi kondisi sebelum setiap build dan mempertahankan pilihan JDK serta mode offline.

## Percobaan pertama

1. Buat proyek Java/XML dan buka `MainActivity.java`.
2. Ubah teks yang diberikan ke `message.setText`, lalu simpan.
3. Jalankan build debug, pasang APK hasil build, dan periksa apakah teks baru muncul.
4. Jika build gagal, catat versi Android, versi runtime, mode jaringan dan pesan galat. Hapus token dan data pribadi sebelum mengirim laporan.

**Perhatikan izin eksekusi.** Gradle, Git, terminal dan alat AI berjalan dengan identitas Android yang sama. Kode yang dijalankan dapat mengakses berkas proyek lain. Pertahankan mode baca saja untuk proyek yang belum Anda percaya. Ikuti [panduan keamanan](../SECURITY.md) bila menemukan masalah sensitif.

## Pratinjau APK dengan EmuDroid Lite

Build debug opsional ini menjalankan APK tepercaya di WebView lokal melalui WebAssembly. Siapkan paket runtime dasar dan bundle web EmuDroid Lite yang hanya berisi system pack dan extra pack. Impor hasil build web dari proyek EmuDroid Lite secara lokal.

```sh
runtime/emudroidlite/prepare.sh /lokasi/emudroidlite/web/www
ORG_GRADLE_PROJECT_narutamaEmuDroidLite=true runtime/standalone/local-preview.sh /lokasi/paket-runtime-dasar
```

Untuk menyertakan EmuDroid Lite saat membuat build debug dari Android Studio, tambahkan `narutamaEmuDroidLite=true` ke `local.properties` setelah mengimpor bundle. Impor ulang setelah memperbarui EmuDroid Lite atau menghapus direktori build. Build biasa menyertakan mesin hanya jika opsi ini aktif. Build rilis tidak menyertakannya.

Buka proyek dan jalankan **Build → assembleDebug → Run**. Pilih APK terverifikasi dengan minSdk maksimal 30, lalu tekan **Preview in Emulator**. Tombol yang sama tersedia di **Projects → Latest Verified Artifact**. Gunakan WebView Android terbaru. Tombol **Back** mengirim navigasi ke aplikasi tamu dan gestur kembali sistem menutup pratinjau. **Restart** memulai sesi baru. Versi WebAssembly saat ini berjalan offline dan tidak mendukung Google Play.

### Pratinjau native ARM64 dengan internet

Siapkan Rust dengan target `aarch64-linux-android`, Android NDK 28 dan source EmuDroid Lite yang sesuai dengan kedua pack di atas. Arahkan `ANDROID_NDK_HOME` ke direktori NDK, lalu jalankan perintah berikut dari root Narutama.

```sh
rustup target add aarch64-linux-android
runtime/emudroidlite/native/compile.sh /lokasi/emudroidlite
ORG_GRADLE_PROJECT_narutamaEmuDroidLite=true ORG_GRADLE_PROJECT_narutamaEmuDroidNative=true runtime/standalone/local-preview.sh /lokasi/paket-runtime-dasar
```

Untuk build debug dari Android Studio, tambahkan `narutamaEmuDroidNative=true` bersama `narutamaEmuDroidLite=true` di `local.properties`. Setelah mengubah source Rust atau menghapus direktori build, jalankan ulang skrip kompilasi. Skrip memakai core Rust, implementasi socket Unix dan pembaca pack dari proyek lokal. Patch di direktori native menyesuaikan pembaca pack untuk file Android dan penyimpanan sesi dalam RAM.

Pilih **Preview in Emulator → Native · Online** untuk menjalankan APK dengan akses jaringan HP. Gunakan APK tepercaya karena proses mesin memakai UID dan izin jaringan Narutama. Data tamu sementara dihapus saat sesi berakhir. Tombol **Web** mengakhiri proses native dan membuka APK yang sama di WebView lokal dalam sesi baru. Pilih **Web · Offline** di awal untuk langsung memakai versi WebAssembly.

Uji jaringan dengan APK `tests/conncheck` dari EmuDroid Lite. Pastikan teks **INTERNET OK**, kode HTTP 200 dan jumlah byte positif muncul untuk `https://example.com/`. Ulangi dengan data seluler dan Wi-Fi pada perangkat fisik.

Bundle EmuDroid Lite menyertakan lisensi PolyForm Noncommercial 1.0.0 serta pemberitahuan lisensi TinyDroid dan image Android. Tinjau juga kewajiban penyediaan kode sumber OpenJDK sebelum mendistribusikan bundle tersebut.
