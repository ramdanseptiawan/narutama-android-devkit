# Peta jalan fitur Narutama Android DevKit

Pemetaan per 15 Desember 2026 berdasarkan checkout lokal, termasuk perubahan aktif. [Checklist implementasi dan rilis](todo.md)

## Prioritas produk

**Prioritas rilis berikutnya adalah membuat alur edit → build → instal → diagnosis → perbaiki bisa diulang dan dipulihkan di perangkat Android ARM64 tanpa root.** Mulai dari fixture Compose dan Java/XML. Setelah jalur itu terbukti, perluas kemampuan editor dan distribusi toolchain secara bertahap. Persona utama yang diusulkan adalah engineer Android dan indie builder yang perlu melakukan perbaikan tanpa PC. Pelajar dan pengguna DeX tetap masuk kriteria kelulusan melalui onboarding offline dan pengujian aksesibilitas.

Urutan ini memakai fase dan ID di PRD. Nama tahap di bawah adalah usulan urutan kerja. Versi APK, kanal distribusi, tanggal, dan penanggung jawab rilis masih perlu ditetapkan. [PRD](../prd.md#7-release-stages--evolution-roadmap)

## Posisi saat ini

| Area | Bukti di checkout | Implikasi |
| --- | --- | --- |
| Android dan alur build | Kotlin runtime, foreground service, build offline-first, varian build, Wireless ADB dan instalasi lewat Package Installer sudah memiliki jalur kode. `versionName` masih `1.0.0`. PRD mencatat demo alur tertutup, sedangkan regresi perangkat lengkap masih terbuka. | Kunci artefak kandidat dan ukur ulang alur yang sudah ada. [Konfigurasi APK](../app/build.gradle.kts#L166) · [Build Center](../feature/build/src/main/kotlin/id/narutama/devkit/feature/build/BuildCenterPanel.kt) · [PRD](../prd.md#13-engineering-tasklist--phase-checkpoints-v11--v20) |
| Runtime dan kernel | Doctor punya probe risiko proses anak. Dokumen kompatibilitas masih menyebut bridge loopback dan JDK 21 sebagai profil utama, sementara README menyebut runtime Kotlin in-process dengan JDK 17. | Nyatakan dukungan berdasarkan executable, pin, dan hasil probe pada artefak kandidat. [Support matrix](../docs/compatibility/support-matrix.md) · [README](../README.md) · [Build runtime](../core/runtime-termux/src/main/kotlin/id/narutama/devkit/core/runtimetermux/standalone/StandaloneBuildEngine.kt) |
| Editor dan preview | Editor memakai Sora dengan analisis teks berbasis regex. Indeks simbol lokal sudah ada. `LightweightLspManager` ada dan punya tes unit, dengan pemanggil produksi belum ditemukan pada audit statis. Inspector merender VectorDrawable dengan keterbatasan, menampilkan blueprint XML dan membaca metadata `@Preview`. | Ukur editor saat ini. Hubungkan LSP dan uji render Compose masing-masing sebagai fitur tersendiri. [Analisis Sora](../core/editor/src/main/kotlin/id/narutama/devkit/core/editor/NarutamaSoraLanguage.kt#L116) · [LSP](../core/runtime-termux/src/main/kotlin/id/narutama/devkit/core/runtimetermux/lsp/LightweightLspManager.kt) · [Preview](../core/editor/src/main/kotlin/id/narutama/devkit/core/editor/VisualPreviewInspector.kt) |
| Tooling packs | Verifikasi sertifikat dan discovery sudah ada di ViewModel. Belum ada bukti di audit ini bahwa JDK atau CLI dari pack terpasang dipilih dan berhasil dijalankan oleh runtime pada perangkat. | Uji satu pack JDK 21 sampai berhasil dipakai build sebelum menambah CLI pack. [Discovery](../app/src/main/kotlin/id/narutama/devkit/DevKitMainViewModel.kt#L228) · [Verifier](../core/security/src/main/kotlin/id/narutama/devkit/core/security/CompanionToolingPackVerifier.kt) |
| UI, mikrointeraksi, dan brand | Obsidian Forge, tiga tema, font bundel dan ikon adaptif sudah menjadi fondasi. Gate PRD untuk TalkBack, font 200%, dan DeX keyboard-only masih terbuka. Build Center memuat sejumlah label bahasa Inggris hardcoded. | Selesaikan alur kritis di dua bahasa, lalu uji fokus, state pemulihan, dan kontras pada kontrol yang benar-benar dipakai. [Desain](../docs/design/DESIGN.md) · [Build Center](../feature/build/src/main/kotlin/id/narutama/devkit/feature/build/BuildCenterPanel.kt) |

### Tiga temuan yang mengubah urutan kerja

1. **Versi proyek baru belum konsisten.** [Manifest template](../templates/templates-manifest.json) menyebut AGP 8.7.3, Gradle 8.9, SDK 35. [Generator standalone](../core/runtime-termux/src/main/kotlin/id/narutama/devkit/core/runtimetermux/standalone/StandaloneRuntimeBackend.kt#L262) memakai AGP 9.0.1, dan [ViewModel](../app/src/main/kotlin/id/narutama/devkit/DevKitMainViewModel.kt#L1062) meminta profil API 36. [Registry](../registry/registry-v1.json) mengutamakan JDK 21. P0-01 perlu memastikan versi yang benar-benar dipakai oleh setiap template dan menjaga ID lama untuk proyek tersimpan.
2. **Instalasi biasa harus tetap mudah ditemukan.** [Jalur pairing](../core/runtime-termux/src/main/kotlin/id/narutama/devkit/core/runtimetermux/adb/LocalWirelessAdbManager.kt#L308) memerlukan executable ADB. Tanpa itu, pemeriksaan TLS hanya menguji keterjangkauan port. [Penyedia ADB](../app/src/main/kotlin/id/narutama/devkit/NarutamaApplication.kt#L39) mencari berkas pada toolchain dan pengelola juga memeriksa lokasi sistem. P0-05 menguji kemampuan aktual sebelum menawarkan **Jalankan**.
3. **Pencarian perlu menjangkau file yang belum dibuka.** [refreshOpenTabSymbols](../app/src/main/kotlin/id/narutama/devkit/DevKitMainViewModel.kt#L1816) mengindeks isi tab terbuka. P1-02 menutup celah ini lebih dulu agar ponsel 6 GB tetap bisa mencari definisi tanpa server bahasa.

**Sampel lokal, 14 Desember 2026.** Inspeksi arsip `app/build/outputs/apk/debug/app-debug.apk` (1.066,2 MiB, SHA-256 `b60bdfef43418a28e863170ef576d1270078ec8cd8927c20bcb7e9e0af0e369d`) menemukan JDK 17.0.21.1, Gradle launcher 9.1.0 dan platform SDK 36 di `payload.zip`. Tidak ditemukan executable bernama `adb` di APK atau payload tersebut. Sampel debug mendahului perubahan aktif. Ulangi inspeksi pada kandidat rilis dan ukur ruang puncak selama ekstraksi. Belum ada pengujian perangkat dalam pemetaan ini.

## Urutan fitur dan syarat lanjut

| Tahap | Fitur dan hasil bagi pengguna | Syarat lanjut |
| --- | --- | --- |
| **P0 · Pengerasan sebelum rilis** | First APK offline, pemulihan build dan draft, Run/Logcat dengan jalur instalasi cadangan, rollback AI yang menjaga perubahan manual, serta navigasi dan feedback yang aksesibel. | APK kandidat yang sama lulus matriks perangkat, aksesibilitas, privasi, dan distribusi. [P0-01 sampai P0-09](todo.md#p0--pengerasan-sebelum-rilis) |
| **P1 · Kandidat v2.0** | Build berulang lebih cepat pada profil yang kompatibel, navigasi simbol yang bisa dipakai dari editor, preview dengan cakupan jelas, serta JDK 21 opsional yang bisa diuji dan dilepas. | Setiap perluasan memiliki fixture aktual, batas sumber daya, dan jalur kembali ke fungsi inti. Kemampuan dengan bukti parsial diberi label `Candidate` atau `Experimental`. [P1-01 sampai P1-05](todo.md#p1--kandidat-v20) |
| **P2 · Setelah v2.0** | Simpan konfigurasi per proyek, bandingkan dua build, dan sediakan panduan perbaikan offline. Riset perangkat kedua tetap dibatasi pada studi kebutuhan karena PRD membatasi ADB ke localhost. | Pilih eksperimen dari hambatan yang teramati saat P0 dan P1. [P2-01 sampai P2-04](todo.md#p2--setelah-v20) |

Prioritas ini memajukan verifikasi alur harian. Jika hambatan utama setelah P0 adalah waktu build, dahulukan P1-01. Jika pengguna lebih sering tersendat saat mencari definisi, dahulukan P1-02 dan P1-03. Tooling pack baru masuk kandidat setelah identitas tanda tangan dan jalur distribusi APK ditetapkan.

## Perjalanan pengguna dan acuan desain

| Saat pengguna… | Keputusan untuk Narutama | Acuan |
| --- | --- | --- |
| Membuka aplikasi tanpa internet | Tawarkan **Buat proyek contoh** sebelum pengaturan AI atau ADB. Perlihatkan kebutuhan ruang dan kesiapan template per profil. Sertakan latihan mengubah satu teks lalu menginstal hasilnya. P0-02 | [Code on the Go](https://github.com/appdevforall/CodeOnTheGo) menempatkan pembuatan aplikasi di ponsel secara offline sebagai tujuan inti dan menyertakan materi referensi. |
| Mendapat error pertama | Tampilkan penyebab pertama yang bisa ditindaklanjuti. Pisahkan keluaran Gradle, log aplikasi target, dan diagnosis IDE. Ketuk lokasi untuk memperbaiki kode, lalu kembali ke pesan semula. P0-05 dan P2-04 | [Panel keluaran Code on the Go](https://www.appdevforall.org/codeonthego/help/output-panels.html) memisahkan sumber log dan menyediakan pencarian serta filter. |
| Mencari kode di layar kecil | Bedakan **Struktur file** dan **Cari di proyek**. Tampilkan nama berkas, modul dan baris untuk simbol kembar. Pertahankan tombol kembali ke lokasi asal. P1-02 | [Outline Code on the Go](https://appdevforall.org/codeonthego/help/document-structure.html) memperlihatkan struktur file dan navigasi ke simbol. Cakupan lintas proyek di sini adalah usulan Narutama. |
| Beralih dari sentuhan ke keyboard | Saat sempit, tampilkan editor dan satu panel yang bisa ditutup. Saat lebar, izinkan panel berdampingan. Simpan tab, seleksi, rasio panel dan fokus selama perubahan ukuran. P0-07 | [Android window size classes](https://developer.android.com/develop/adaptive-apps/guides/use-window-size-classes) mendasarkan tata letak pada ruang jendela yang tersedia. |
| Ingin meninjau bantuan AI | Perlihatkan berkas yang akan dikirim, perubahan per bagian, dan status build setelah peninjauan. Sediakan pemulihan perubahan manual. P0-06 | [Kebijakan privasi dan kepercayaan Narutama](../prd.md#11-security-privacy-and-distribution-requirements). |

**Uji prioritas yang diusulkan.** Amati lima pengguna awal, dua pelajar, dua pengembang yang bekerja dari ponsel dan satu pengguna DeX. Minta mereka membuat APK tanpa koneksi, memperbaiki satu error yang disisipkan, lalu melanjutkan pekerjaan setelah interupsi. Catat langkah yang memerlukan bantuan, waktu aktif, waktu menunggu, dan apakah edit terjaga. Jika dua peserta tersendat di titik yang sama, perbaiki titik itu dan uji ulang. Ini uji kegunaan awal, bukan estimasi keberhasilan populasi.

## Matriks verifikasi rilis

| Target | Skenario minimum | Bukti kelulusan |
| --- | --- | --- |
| Galaxy S23 Ultra, ponsel dan DeX | Instalasi bersih, build fixture, Run/Logcat, rollback hunk, PTY TUI, keyboard dan pointer, pindah dari ponsel ke DeX saat dokumen terbuka. | Versi OS dan APK, hash artefak, hasil per mode, rekaman alur utama, hasil keyboard-only. |
| Android 12 ARM64 dan kelas batas RAM 6 GB | Uji versi Android minimum pada perangkat ARM64. Pada perangkat 6 GB, jalankan mode Low-RAM `1 GiB / 1 worker`, build + terminal, background/foreground, tekanan memori, dan pemulihan. Satu perangkat boleh mencakup keduanya. | Catatan RAM dan ABI, profil runtime, exit reason yang tersedia, status job, pemulihan draft tanpa kehilangan edit terakhir yang sudah tersimpan. |
| Android 15 dan 16 dengan page size 16 KB | Catat page size aktual. Instal dan jalankan APK kandidat, ekstraksi runtime, JNI PTY, launcher JDK `-jar`, Gradle, dan CLI yang ikut didistribusikan. Ulangi smoke test pada perangkat 4 KB. | Page size `16384` untuk konfigurasi 16 KB, pemeriksaan segmen ELF, alignment APK dan tanda tangan, serta bukti eksekusi. [Panduan Android 16 KB](https://developer.android.com/guide/practices/page-sizes) |
| Foldable atau tablet sentuh | Uji pindah ukuran panel, hinge jika ada, IME, TalkBack, font 200% pada OS yang mendukung, dan Reduced Motion. Uji target sentuh pada perangkat yang juga mendukung pointer. | Fokus dan posisi editor pulih. Aksi progres, error, dan pemulihan tetap terjangkau. Bukti emulator diberi label sesuai lingkungan. [Skala font Android](https://developer.android.com/about/versions/14/features#non-linear-font-scaling) · [Aksesibilitas Compose](https://developer.android.com/codelabs/jetpack-compose-accessibility) |

Rekam hasil per kombinasi versi APK, perangkat, versi OS, profil toolchain dan fixture. Gunakan `Verified` untuk kombinasi yang telah lulus, `Candidate` untuk yang memiliki jalur yang dapat diuji, dan `Experimental` untuk fitur yang cakupannya masih berubah. Simpan log atau trace yang sudah disunting dari data sensitif.

## Metrik penerimaan

| Pertanyaan | Ukuran dan target dari PRD | Kondisi ukur |
| --- | --- | --- |
| Seberapa cepat pengguna mendapat APK pertama? | Time-to-First-APK `< 4 menit`. Kesiapan warm launch `< 800 ms` p95. | Ukur dari pembukaan pertama setelah instalasi bersih hingga APK contoh terinstal, termasuk waktu konfirmasi pengguna. Untuk warm launch, ukur sampai proyek terakhir bisa digunakan setelah ekstraksi selesai. |
| Seberapa andal build offline? | Fixture tersertifikasi `≥ 95%` dari 30 percobaan, minimal 29 berhasil. Cold offline `< 90 s`. Median warm incremental Compose `< 25 s` pada profil RAM ≥ 8 GB yang memenuhi syarat. | Usulan 30 percobaan per fixture di perangkat referensi. Pisahkan build pertama tanpa keluaran sebelumnya, dengan dependensi bawaan tersedia dan daemon berhenti, dari build ulang sesudah satu perubahan yang sama. Catat kondisi cache dan kegagalan setiap percobaan. |
| Apakah editor dan terminal responsif? | Terminal input-to-render `< 32 ms` p95, tanpa tearing pada skenario DEC 2026. Editor 5.000 baris `< 8,3 ms` pada target perangkat 120 Hz menurut PRD. PSS proses UI `< 220 MB`. | Rekam frame-time distribution dan jejak interaksi nyata. Laporkan 60 Hz dan 120 Hz per perangkat. Ukur PSS UI terpisah dari JVM, CLI, dan LSP. |
| Bisakah pekerjaan dipulihkan? | Nol kehilangan draft atau korupsi Git pada skenario yang ditentukan. Nol kebocoran kredensial pada artefak uji. | Uji penghentian proses, disk penuh, rotasi, konflik tulis, batal, retry, dan rollback dengan perubahan manual. Gunakan kredensial fixture untuk memeriksa log/ZIP teredaksi. |

Pakai angka PRD sebagai target penerimaan, dengan atribusi kegagalan dan pengukuran parsial dicatat per konfigurasi. Satu angka untuk satu langkah menghindari pencampuran kesiapan runtime dengan waktu membuka proyek atau build. Metrik tetap lokal sesuai PRD. [Target performa](../prd.md#10-non-functional-requirements-and-target-slos) · [Metrik produk](../prd.md#12-product-metrics-privacy-preserving)

## Bahasa dan identitas produk

- **Posisi yang diusulkan** · “IDE Android lokal untuk mengedit, membangun, dan men-debug proyek langsung di perangkat.” Keterangan kompatibilitas mengikuti profil yang teruji. Frasa *offline-first* mencakup build saat dependensi tersedia di cache. Login dan respons provider AI mengikuti kebutuhan konektivitas masing-masing.
- **Obsidian Forge** · Plus Jakarta Sans untuk UI, JetBrains Mono untuk kode dan terminal. Pakai warna status bersama teks dan ikon, termasuk pada diff, build gagal, dan artefak terverifikasi. Terapkan gaya yang sama pada layar pertama, launcher, notifikasi, dan release notes.
- **Makna aksi** · Gunakan **Build** untuk membuat artefak, **Jalankan** untuk instalasi dan peluncuran bila ADB siap, **Instal APK** untuk membuka penginstal sistem, dan **Coba lagi** dengan deskripsi langkah yang diulang. Pertahankan istilah teknis seperti Gradle, Logcat, dan DeX dalam ID/EN. [Desain Obsidian Forge](../docs/design/DESIGN.md)

| Keadaan | Contoh teks antarmuka | Aksi utama |
| --- | --- | --- |
| Dependensi belum tersedia | “Gradle belum menemukan {dependensi} di cache. Unduh sekali agar build berikutnya bisa berjalan offline.” | **Unduh dependensi** jika diizinkan pengguna |
| Suhu tinggi sebelum build | “Perangkat sedang panas. Build ini memakai satu worker.” | **Lanjutkan** |
| ADB tidak tersedia | “APK siap. Instal lewat Android untuk mencobanya.” | **Instal APK** |
| Versi file berubah | “File berubah sejak dibuka. Draf Anda masih tersimpan.” | **Bandingkan perubahan** bila draf sudah tersimpan |

Tampilkan pesan hanya bila kondisinya sudah diketahui. Jika penyimpanan draf gagal, tampilkan “Draf belum tersimpan” dan pertahankan isi editor agar bisa disalin. Warna, animasi, atau getaran selalu disertai informasi yang bisa dibaca.
