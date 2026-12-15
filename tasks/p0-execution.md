# Pelaksanaan awal P0 · 15 Desember 2026

Pengujian memakai revisi `7f8ba43` dengan perubahan lokal. Checklist penerimaan tetap mengikuti bukti per skenario. [Checklist P0](todo.md#p0--pengerasan-sebelum-rilis)

## P0-01 · Profil dan inventaris APK

- Manifest template dan registry kini menunjukkan default JDK 17, Gradle 9.1.0, AGP 9.0.1, dan SDK 36. Pemeriksaan konsistensi lulus untuk kedua ID template yang tetap sama. Java/XML kini memakai `res/layout/activity_main.xml` di proyek hasil generator.
- APK debug berhasil dibangun dengan `./gradlew :app:assembleDebug`. Ukuran APK 1.121.953.779 byte, SHA-256 `633f93ff09e6776d85d7cb5dfbb4e5a5f0857750b320af5d3312484a11023124`. Tanda tangan APK v2 terverifikasi.
- Payload ZIP 524.510.960 byte dan 805.818.583 byte sebelum kompresi. SHA-256 `43c664f2d506d205a23c7a1e2345ab4598a8a4be2afae4a78709ef46d58e7eef`. Arsip berisi JDK 17.0.21.1, Gradle 9.1.0 dan SDK 36. Seluruh 229 library ARM64 lulus pemeriksaan alignment segmen ELF 16 KB. Native entries memakai pengemasan terkompresi untuk ekstraksi oleh Android.
- Tidak ditemukan executable atau pemetaan `adb` di payload ini. Pemilihan ADB kini memakai lokasi toolchain aktif jika executable tersedia. Skenario pairing dan Logcat tetap terbuka. Perbandingan penghematan ukuran menunggu pasangan APK dengan varian dan isi CLI setara.
- APK terinstal dan runtime mencapai **Runtime Ready** pada emulator Pixel 8a ARM64, Android 15/API 35, page size 16.384 byte, dengan konfigurasi RAM 6 GiB dan mode pesawat aktif sebelum peluncuran. JDK `17.0.21.1` dan AAPT2 `2.20-android-17.0.0_r1-arm64` berhasil dijalankan. Toolchain yang sudah diekstrak menggunakan 985.296 KiB menurut `du -sk`. Ukuran puncak belum diukur.
- Kedua proyek hasil generator menyimpan `profileId=agp90-api36-arm64` dengan ID template lama. Berkas Gradle yang dihasilkan memuat AGP 9.0.1, `compileSdk=36`, `targetSdk=36` dan `minSdk=26`. Template Kotlin juga memuat plugin Compose 2.3.20.

## P0-02 · Dari instalasi bersih ke APK pertama

| Skenario | Hasil |
| --- | --- |
| Java/XML dalam mode pesawat dan Strict Offline | Proyek baru menghasilkan layout XML. Teks diubah dan disimpan melalui editor. `assembleDebug` berhenti dalam 41 detik saat konfigurasi dependensi. Izin notifikasi ditolak dan build tetap berjalan hingga status gagal. |
| Compose dalam mode pesawat dan Strict Offline | Proyek dibuat di pemasangan Narutama yang sama, setelah percobaan Java/XML dan sebelum pemanasan cache. `assembleDebug` berhenti dalam 11 detik dengan error dependensi. |

Arsip Maven bawaan memang tidak memuat beberapa modul yang dilaporkan Gradle, termasuk `kotlin-stdlib:2.2.0`, `kotlin-reflect:2.2.0`, `org.jetbrains:annotations:13.0`, dan `kotlin-gradle-plugin:2.2.10`. Kedua percobaan dari cache awal gagal menghasilkan APK aplikasi contoh, sehingga target Time-to-First-APK masih terbuka.

### Pemulihan setelah cache terisi

- Narutama berhasil mengunduh dependensi Compose dan membangun APK dalam 2 menit 36 detik pada percobaan Gradle online. Setelah mode pesawat diaktifkan kembali, build ulang `assembleDebug` dalam Strict Offline berhasil dalam 52 detik. Ini satu percobaan ulang tanpa perubahan sumber, sehingga belum mengukur target median incremental PRD.
- APK Compose sekitar 8,3 MiB terpasang lewat tombol **Install APK** dan penginstal Android. Setelah dibuka dalam mode pesawat, tombol contoh merespons dan penghitung berubah dari **Build #1** ke **Build #2**. Izin instalasi dari Narutama diberikan hanya di emulator uji.
- Java/XML masih gagal setelah hanya cache Compose diisi. Gradle membutuhkan modul tambahan seperti `kotlin-gradle-plugin-idea:2.2.10`, `kotlin-gradle-plugin-idea-proto:2.2.10`, dan `kotlin-klib-commonizer-api:2.2.10`. Seed kandidat berikutnya perlu divalidasi untuk kedua template secara terpisah.
- Setelah pemanasan tersendiri, percobaan Gradle online Java/XML berhasil dalam 59 detik. Build ulang dalam Strict Offline dan mode pesawat berhasil dalam 13 detik. APK dipasang lewat penginstal Android. Saat dibuka, aplikasi menampilkan **Offline Java Verified**, teks yang sebelumnya diubah dan disimpan di editor Narutama.

**Status P0-02:** instalasi bersih gagal membangun kedua contoh dari cache bawaan. Pemanasan lalu build dan instalasi offline berhasil untuk kedua template. Matriks perangkat nyata, pengukuran performa berulang dan pairing Wireless ADB masih terbuka.

## P0-06 · Pemulihan perubahan Git

**Gagal pada skenario pemulihan penuh.** Di repositori sementara, `git checkout <checkpoint> -- .` mengganti isi file tracked yang memiliki edit staged dan unstaged dengan versi di checkpoint. Ini mereproduksi operasi yang dipakai backend saat ini. Skenario pembatalan satu bagian dengan edit manual yang bertumpang tindih dan uji privasi masih terbuka.

## Regresi host

- Bridge Python **lulus 18 tes**.
- Perintah CI Gradle untuk unit test dan lint dijalankan ulang dengan `--offline` setelah perbaikan. **Lulus**, dengan 58 tes, tanpa kegagalan atau tes dilewati.
- Pemeriksaan konfigurasi template dan `git diff --check` lulus.

## Perbaikan setelah uji awal

- Cache Maven untuk kandidat lokal diisi dari build Compose dan Java/XML dalam Gradle user home khusus fixture. Alat seed mempertahankan artefak bawaan, mengikuti nama pada URL publikasi metadata Gradle, dan memperbarui identitas runtime. Build host Java/XML dan Compose lulus dalam mode offline menggunakan cache Gradle baru dan repositori Maven dari seed.
- **Recover to branch** mengganti pemulihan langsung pada pohon kerja. Tes regresi dengan Git memverifikasi bahwa cabang baru menunjuk ke commit checkpoint, sementara HEAD, indeks, edit pada file tracked, dan file untracked tetap utuh. Percobaan ulang aman dan cabang pemulihan yang sudah dipindah tidak ditimpa.
- Regresi setelah perbaikan lulus untuk 60 tes Gradle, lint Android, 18 tes bridge, dan 2 tes seed Maven.
- APK debug hasil perbaikan berukuran 1.254.074.099 byte, sekitar 126 MiB lebih besar dari APK uji awal. SHA-256 APK `54c8a518b7a74066cd2a569904b2d35d221325f5d3783a5670367b4a258cba63`, SHA-256 payload `6352184a72bda4057f330ee9a96199f88f50f30256b990474cd33aff2ea93470`. Tanda tangan v2 dan alignment ELF 229 library ARM64 terverifikasi. Build workspace lokal memakai seed baru melalui `local.properties`.
- Dalam pengujian ulang pada emulator Android 15/ARM64 16 KB, data Narutama dikosongkan dan mode pesawat aktif sebelum pembukaan pertama. Java/XML berhasil pada percobaan pertama dalam Strict Offline. Gradle melaporkan 2 menit 28 detik. APK terpasang lewat **Install APK** dan bisa dibuka tanpa jaringan. Waktu manual dan otomasi dari pembukaan Narutama hingga APK terpasang melampaui target empat menit pada percobaan ini.
- Compose berhasil pada percobaan pertama dalam Strict Offline setelah Java/XML dalam instalasi yang sama. Mode pesawat tetap aktif selama kedua percobaan, sehingga cache yang dibentuk Java/XML hanya berasal dari payload lokal. Gradle melaporkan 3 menit 49 detik untuk build Compose. Konfirmasi instalasi diulang lewat **Install APK** setelah otomasi melewatkan dialog pertama. Aplikasi terpasang dan dapat diluncurkan dalam mode pesawat.
- Pengujian tombol **Recover to branch** juga lulus pada emulator. Uji membuat checkpoint, menambahkan edit staged, edit unstaged, dan file untracked, lalu menekan tombol pemulihan. Cabang pemulihan menunjuk ke commit checkpoint. Cabang aktif dan ketiga perubahan uji tetap utuh.
