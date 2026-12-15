# Checklist produk Narutama Android DevKit

[Peta jalan dan temuan](plan.md) · [Matriks perangkat](plan.md#matriks-verifikasi-rilis) · [Target ukur](plan.md#metrik-penerimaan) · [PRD](../prd.md)

Hasil uji awal dan verifikasi perbaikan offline serta checkpoint tercatat di [pelaksanaan P0, 15 Desember 2026](p0-execution.md).

**Mulai dari P0-01, P0-02 dan P0-06.** Tetapkan isi APK, buktikan build pertama, lalu lindungi pekerjaan pengguna saat membatalkan perubahan AI. Nomor menunjukkan kelompok kerja. Kolom *Prasyarat* menentukan urutan eksekusi.

Semua kotak terbuka karena ini daftar penerimaan untuk kandidat berikutnya. Beberapa fungsi sudah memiliki implementasi. Verifikasi perilakunya lebih dulu, perbaiki hanya selisihnya, lalu tautkan bukti sebelum mencentang. S berarti sekitar 1–2 berkas utama, M sekitar 3–5 per potongan kerja. Lokasi di bawah adalah titik awal penelusuran. Pemilik yang disebut adalah peran yang disarankan.

## P0 · Pengerasan sebelum rilis

### P0-01 · Satu profil yang dapat dibuktikan

Runtime dan QA · Prasyarat tidak ada · RT-01–03, NFR-05

- [ ] **S · Inventaris APK.** Catat SHA-256 APK dan payload, ukuran unduhan, ruang saat ekstraksi dan sesudahnya, ABI, JDK, Gradle, SDK, AAPT2 serta CLI yang benar-benar dapat dijalankan. Ukur penghematan ≥35 MiB terhadap APK dengan varian dan isi CLI setara, atau catat bila pembanding belum tersedia.
- [ ] **M · Profil template.** Cocokkan kedua proyek hasil generator dengan manifest, registry, Doctor dan layar pembuatan proyek. Pisahkan profil legacy dari bawaan. Buka proyek ber-ID lama dan pastikan profilnya tidak berubah diam-diam.
- [ ] **S · Bukti.** Lampirkan keluaran versi pada perangkat dan file Gradle hasil generator. Perbarui matriks dukungan dan model ancaman agar membedakan runtime standalone satu UID dari bridge lama.

Rujukan kerja — `templates/templates-manifest.json`, `registry/registry-v1.json`, `StandaloneRuntimeBackend.kt`, `docs/compatibility/support-matrix.md`, `docs/security/threat-model-and-trust.md`.

### P0-02 · APK pertama tanpa internet

Android dan produk · Prasyarat P0-01 · UX-01/02, NFR-04

- [ ] **M · Jalur pertama.** Setelah instalasi bersih, aktifkan mode pesawat sebelum membuka Narutama. Pilih contoh, ubah satu teks, build dan instal lewat Android tanpa akun, terminal atau ADB. Ulangi terpisah untuk Compose dan Java/XML. Target <4 menit sampai terinstal. Buka aplikasi untuk memastikan teks berubah.
- [ ] **M · Cache kurang.** Uji wrapper dan dependensi yang hilang secara terpisah. Mode ketat tidak memulai unduhan otomatis. Tampilkan versi Gradle efektif bila memakai bawaan. Pada mode otomatis, jelaskan kapan koneksi dipakai, unduh sekali, lalu ulangi dalam mode pesawat. Keberadaan direktori cache saja belum membuktikan kesiapan proyek.
- [ ] **S · Ekstraksi terputus.** Simulasikan ruang kurang dan proses terhenti. Tampilkan kebutuhan ruang, izinkan percobaan ulang, dan pastikan runtime parsial tidak dianggap siap. Bandingkan waktu aktual setiap tahap dari buka aplikasi sampai instalasi.

Rujukan kerja — `EmbeddedRuntime.kt`, `ProjectsScreen.kt`, `StandaloneBuildEngine.kt`, `BuildCenterPanel.kt`.

### P0-03 · Build yang bisa dihentikan dan dipulihkan

Runtime dan QA perangkat · Prasyarat P0-01 · RT-04–06, NFR-06

- [ ] **M · Tekanan sumber daya.** Pada RAM 6 GB, uji heap 1 GiB, satu worker dan daemon nonaktif bersama terminal aktif. Saat sinyal panas muncul sebelum build, periksa argumen proses aktual dan alasan pembatasan di UI. Saat sinyal tidak tersedia, tampilkan status tidak diketahui. Uji pemulihan profil saat kondisi membaik.
- [ ] **M · Siklus job.** Coba ketuk Build dua kali, pindah ke latar, batalkan dari notifikasi, lalu hentikan proses pada uji terpisah. Sesudah dibuka kembali, hanya satu status akhir per job, tanpa kunci tertinggal atau build ganda. Percobaan ulang membuat job baru. Periksa juga saat izin notifikasi ditolak.
- [ ] **S · Diagnosis.** Bedakan pembatalan pengguna, JVM kehabisan heap, proses mendapat sinyal dan sebab tak diketahui. Simpan waktu, tahap terakhir dan exit code. Korelasikan riwayat proses aplikasi hanya jika cocok. Exit 137 saja tidak membuktikan penyebabnya. Tawarkan **Coba dengan satu worker** tanpa meminta pengguna menonaktifkan proteksi OS.

Rujukan kerja — `DeviceTelemetryReader.kt`, `BuildCoordinator.kt`, `BuildService.kt`, `StandaloneBuildEngine.kt`. Acuan [Thermal API](https://developer.android.com/games/optimize/adpf/thermal) dan [ApplicationExitInfo](https://developer.android.com/reference/android/app/ApplicationExitInfo).

**Pemeriksaan A**

- [ ] Simpan bukti kedua contoh, satu kegagalan cache dan satu penghentian proses. Pastikan job berikutnya tetap bisa berjalan secara offline.

### P0-04 · Draf aman saat aplikasi terputus

Editor dan penyimpanan · Prasyarat tidak ada · NFR-06

- [ ] **M · Simpan dan pulihkan.** Uji dua tab dengan perubahan berbeda, rotasi, perubahan ukuran, penghentian proses sesudah autosave dan pembukaan ulang. Cocokkan isi draf per proyek serta posisi kursor. Ukur jeda sebelum autosave dan jangan memberi tanda tersimpan sebelum operasi berhasil.
- [ ] **M · Konflik.** Ubah berkas yang sama dari luar editor. Tampilkan perbandingan versi dan pilihan simpan salinan. Simulasikan disk penuh. Pastikan versi asli utuh, teks yang belum tersimpan tetap bisa disalin selama sesi aktif, dan sesudah ruang tersedia pengguna dapat menyimpan ulang.

Rujukan kerja — `NarutamaDatabase.kt`, `DevKitMainViewModel.kt`, `StandaloneRuntimeBackend.kt`, `AdaptiveIdeWorkspaceScreen.kt`.

### P0-05 · Dari APK ke baris penyebab error

Android dan UX · Prasyarat P0-02 · IDE-02, MUX-06

- [ ] **M · Pilih aksi berdasarkan kemampuan.** Bedakan build berhasil, APK siap, penginstal terbuka, terinstal dan diluncurkan. Uji tanpa executable ADB, kode kedaluwarsa, pairing dibatalkan serta koneksi putus. **Instal APK** tetap tersedia untuk APK yang valid. Tolak artefak yang berubah setelah verifikasi dan jangan menawarkan instalasi langsung untuk AAB.
- [ ] **M · Jalankan di perangkat ini.** Setelah pairing lokal atas inisiatif pengguna, instal dan buka paket dari varian terpilih. Picu exception contoh, tampilkan log paket yang benar, ketuk stack trace, perbaiki dan jalankan lagi. Ulangi setelah PID berubah. Jika akses log terbatas, sebutkan sumber yang tersedia.
- [ ] **S · Bukti.** Rekam dua jalur, dengan dan tanpa ADB. Pisahkan log Gradle, aplikasi dan IDE. Pastikan log aplikasi lain serta kode pairing tidak muncul dalam hasil yang dibagikan.

Rujukan kerja — `LocalWirelessAdbManager.kt`, `NarutamaApplication.kt`, `BuildCenterPanel.kt`, `DevKitMainViewModel.kt`, `BuildLogLocation.kt`.

### P0-06 · Tinjau dan batalkan perubahan AI tanpa kehilangan edit

Git, agen dan keamanan · Prasyarat tidak ada untuk uji Git, P0-04 untuk konflik draf · IDE-03–05, SEC-01, NFR-07

- [ ] **M · Kepercayaan.** Clone atau impor proyek uji. Build, sync dan agen harus menunggu izin. Ubah wrapper atau skrip build dan uji validasi ulang. Pastikan akses MCP tetap opt-in dan izin proyek yang dicabut berlaku juga untuk sesi aktif.
- [ ] **M · Pemulihan selektif.** Siapkan edit manual staged, unstaged dan file baru. Buat checkpoint, minta dua perubahan agen, kemudian tambahkan edit manual lain. Terima satu bagian dan tolak sisanya. Bandingkan isi, indeks Git dan file baru sebelum serta sesudah. Saat baris bertumpang tindih, minta resolusi. Uji juga repo tanpa checkpoint.
- [ ] **M · Privasi.** Tinjau daftar file dan potongan log sebelum pengiriman. Batalkan lalu periksa tidak ada permintaan keluar. Gunakan token palsu unik dan cari nilainya di SQLite, log, laporan crash serta ZIP diagnostik. Hasil yang diterima nol kecocokan untuk rahasia yang dikelola aplikasi.

Periksa [pemulihan checkpoint](../core/runtime-termux/src/main/kotlin/id/narutama/devkit/core/runtimetermux/standalone/StandaloneRuntimeBackend.kt#L906) yang saat ini memakai `checkout` untuk seluruh pohon. Bedakan pemulihan penuh dari pembatalan satu bagian. Titik lain — `GitChangesPanel.kt`, `OpenAiTerminalSession.kt`, `LocalWorkspaceMcpServer.kt`, `CoreSecurity.kt`.

**Pemeriksaan B**

- [ ] Ulangi edit → build → instal → error → perbaiki pada proyek uji. Lampirkan perbandingan isi draf dan status Git. Tahan jalur yang menimpa pekerjaan pengguna atau membocorkan data.

### P0-07 · Kontrol yang nyaman untuk sentuhan, pembaca layar dan DeX

Desain dan Android · Prasyarat P0-05 untuk alur lengkap · UX-03–06, MUX-01–07, NFR-08

- [ ] **M · Sentuhan.** Pada lebar 360 dp dengan IME terbuka, ukur area tekan efektif, terutama Stop, tutup tab, tombol modifier dan pegangan panel. Usulan ≥48 × 48 dp untuk sentuhan, termasuk saat mouse terhubung. Uji agar target bersebelahan tidak tumpang tindih. Catat selisih terhadap minimum internal 44 dp.
- [ ] **M · Fokus.** Selesaikan buat proyek → build → buka error → kembali lewat TalkBack, lalu lewat keyboard saja di DeX. Periksa Tab, Shift+Tab, Esc, Ctrl+K, urutan fokus dan pemulihan fokus setelah dialog. Lipat atau ubah ukuran jendela saat mengetik. Kursor dan seleksi harus bertahan.
- [ ] **S · Umpan balik.** Uji font 200%, pengurangan gerak, haptik mati dan tiga tema. Target kontras teks ≥4,5:1. Status modifier sekali pakai dan terkunci dapat dibedakan tanpa warna. Umumkan perubahan tahap dan hasil satu kali, hindari pembacaan setiap baris log.

Rujukan kerja — `NarutamaDesignSystem.kt`, `AdaptiveIdeWorkspaceScreen.kt`, `NarutamaCommandPalette.kt`, `TerminalCenterPanel.kt`, `BuildCenterPanel.kt`. Acuan [target sentuh Compose](https://developer.android.com/develop/ui/compose/accessibility/api-defaults).

### P0-08 · Identitas Narutama dan bahasa tindakan

Produk, desain dan lokalisasi · Prasyarat P0-05 · BRD-01–05, MUX-08

- [ ] **S · Identitas.** Periksa label launcher **Narutama**, judul **Narutama Android DevKit**, ikon adaptif dan monokrom, splash, notifikasi dan dialog instalasi. Uji ikon pada latar terang dan gelap. Pastikan UI dan kode memakai font bundel masing-masing dalam mode pesawat.
- [ ] **M · Bahasa.** Pakai [contoh teks](plan.md#bahasa-dan-identitas-produk) untuk membuat pasangan ID/EN. Bedakan menjalankan tugas Gradle dari menjalankan aplikasi. Pindah bahasa saat proyek terbuka. Periksa layar awal, progres, kosong, gagal, konflik, sukses dan batal. Tidak ada label terpotong, aksi buntu atau klaim offline untuk layanan AI jarak jauh.

Rujukan kerja — `docs/design/DESIGN.md`, `app/src/main/res/`, `core/designsystem/src/main/res/`, `ProjectsScreen.kt`, `BuildCenterPanel.kt`.

### P0-09 · Keputusan rilis per kemampuan

QA dan pengelola rilis · Prasyarat P0-01–08 · Checkpoint 4 dan 5 PRD

- [ ] **S · Regresi.** Jalankan pemeriksaan CI di bawah pada revisi yang dicatat. Bangun kandidat dengan payload terkunci. Verifikasi tanda tangan, inventaris komponen (SBOM), pemberitahuan lisensi serta hak distribusi setiap CLI sesuai kanal. Keluarkan komponen yang belum lolos dan perbarui label ketersediaannya.
- [ ] **M · Perangkat dan native.** Isi [matriks](plan.md#matriks-verifikasi-rilis). Periksa alignment segmen ELF dan pengemasan APK. Catat hasil `adb shell getconf PAGE_SIZE` pada perangkat QA. Jalankan JNI PTY, JDK `-jar`, Gradle, AAPT2 dan setiap CLI yang disertakan pada 4 KB dan 16 KB. Ikuti [panduan Android](https://developer.android.com/guide/practices/page-sizes).
- [ ] **M · Kinerja.** Laporkan tiap fixture referensi dari 30 percobaan berurutan tanpa menghapus kegagalan, minimal 29 sukses. Pisahkan cold offline, warm incremental dan waktu instalasi. Lampirkan p95 pembukaan, latensi terminal, frame editor 5.000 baris, uji DEC 2026 dan PSS UI sesuai [target](plan.md#metrik-penerimaan). Gunakan [Macrobenchmark](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview) untuk startup dan interaksi UI pada varian yang sesuai.

Rujukan kerja — [konfigurasi APK](../app/build.gradle.kts), [pemeriksaan CI](../.github/workflows/checks.yml), [pemberitahuan komponen pihak ketiga](../docs/licenses/third-party-notices.md), [matriks dukungan](../docs/compatibility/support-matrix.md).

**Keputusan P0**

- [ ] Cantumkan versi, hash, profil dan hasil per perangkat. Tahan rilis bila alur inti gagal, pekerjaan hilang, data rahasia bocor atau distribusi belum jelas. Untuk fitur opsional yang gagal, nonaktifkan atau batasi cakupannya secara eksplisit, lalu uji ulang APK yang akan dibagikan. Catat selisih target performa dan keputusan pemilik rilis.

## P1 · Kandidat v2.0

Gunakan hasil P0 sebagai pembanding. Pilih fitur berdasarkan hambatan pengguna. Setiap fitur dapat dinilai terpisah.

### P1-01 · Build ulang lebih cepat

Runtime · Prasyarat P0-03 dan pengukuran P0-09 · NFR-04

- [ ] **M · Profil cepat.** Pada RAM ≥8 GB, bandingkan daemon dan configuration cache dalam keadaan aktif dan nonaktif. Ubah satu string Compose yang sama per percobaan. Catat median, kegagalan, PSS proses dan kondisi termal. Target median <25 detik untuk warm incremental dan <90 detik untuk cold offline.
- [ ] **S · Kembali ke profil hemat.** Uji plugin yang tidak kompatibel, tekanan RAM dan perangkat panas. Pastikan pengguna bisa menonaktifkan optimasi per proyek dan melihat penyebabnya. Buktikan hasil perubahan tetap masuk APK.

Titik awal — `StandaloneBuildEngine.kt`, `BuildCoordinator.kt`, `SettingsScreen.kt`.

### P1-02 · Temukan definisi di luar tab aktif

Editor · Prasyarat P0-04 · IDE-01, IDE-08

- [ ] **M · Indeks lokal.** Indeks sumber proyek di latar, kecualikan hasil build, utamakan isi draf terbuka. Dari satu tab, temukan kelas di berkas tertutup, resource dan alias katalog versi. Uji dua simbol senama di modul berbeda, rename, hapus dan ganti proyek.
- [ ] **M · Navigasi.** Buka definisi lewat sentuhan dan palet perintah, lalu kembali ke kursor asal. Ukur pencarian setelah indeks siap dengan target <100 ms dari PRD. Catat waktu indeks awal terpisah. Uji pada perangkat 6 GB tanpa LSP. Bandingkan parser saat ini dan Tree-sitter lewat fixture komentar, string dan deklarasi bertingkat sebelum memilih migrasi.

Titik awal — `ProjectSymbolIndex.kt`, `NarutamaSoraLanguage.kt`, `DevKitMainViewModel.kt`, `NarutamaCommandPalette.kt`.

### P1-03 · Bantuan semantik Kotlin sesuai kapasitas perangkat

Editor dan runtime · Prasyarat P1-02 dan P0-03 · IDE-08

- [ ] **M · Integrasi nyata.** Pada perangkat ≥8 GB dan proyek tepercaya, jalankan server bahasa yang versinya tercatat dengan heap ≤512 MiB. Rekam permintaan dan hasil navigasi definisi yang memerlukan resolusi impor. Tunjukkan bila hasil berasal dari indeks lokal.
- [ ] **M · Siklus hidup.** Uji build sukses, batal, gagal, memori kritis dan server berhenti mendadak. Periksa proses benar-benar melepas memori saat dihentikan. Pulihkan layanan hanya untuk proyek aktif yang memenuhi syarat. Editor dan pencarian dasar tetap dapat dipakai.

Titik awal — `LightweightLspManager.kt`, `BuildCoordinator.kt`, `DevKitMainViewModel.kt`, `NarutamaCodeEditor.kt`.

**Pemeriksaan C**

- [ ] Bandingkan kinerja sebelum dan sesudah perubahan dengan proyek serta perangkat yang sama. Pastikan profil 6 GB tetap dapat mengedit, mencari dan membangun tanpa server bahasa.

### P1-04 · Pratinjau yang menjelaskan batasnya

Editor dan desain · Prasyarat P0-07 · IDE-09

- [ ] **M · Cakupan.** Uji perubahan warna dan path pada vektor, hierarki XML dan daftar fungsi `@Preview`. Beri label **Pratinjau vektor**, **Struktur XML** dan **Daftar Preview**. Tampilkan alasan untuk atribut tak didukung, XML rusak atau hasil kedaluwarsa.
- [ ] **M · Eksperimen render.** Untuk satu fixture Compose tepercaya, bandingkan gambar hasil render dengan tangkapan aplikasi pada ukuran, tema dan skala font yang sama. Coba sumber tidak tepercaya dan pastikan tidak ada kode proyek yang dijalankan. Pertahankan mode metadata bila render gagal atau belum tersedia.

Titik awal — `VisualPreviewInspector.kt`, `VisualPreviewInspectorTest.kt`, `AdaptiveIdeWorkspaceScreen.kt`.

### P1-05 · JDK 21 opsional yang bisa dilepas

Runtime dan distribusi · Prasyarat P0-01 dan P0-09 · RT-08

- [ ] **M · Satu pack.** Verifikasi identitas paket, sertifikat, ABI, versi dan lokasi executable sebelum dipilih. Tolak pack yang tidak cocok. Catat `java -version` dan JVM yang benar-benar menjalankan Gradle pada proyek yang membutuhkan JDK 21. Uji pada 4 KB serta 16 KB.
- [ ] **M · Pembaruan dan penghapusan.** Perbarui lalu lepas pack. Proyek JDK 17 tetap bisa dibangun tanpa ekstraksi ulang workspace. Proyek yang membutuhkan 21 mendapat panduan pemulihan. Terapkan pola ke CLI tambahan setelah jalur ini dan hak distribusi terbukti.

Titik awal — `CompanionToolingPackVerifier.kt`, `EmbeddedRuntime.kt`, `StandaloneBuildEngine.kt`, `EnvironmentScreen.kt`.

**Keputusan P1**

- [ ] Ulangi P0-09 pada APK final dengan fitur terpilih. Publikasikan cakupan yang lulus per profil, keterbatasan preview, kebutuhan RAM, versi pack dan cara kembali ke fungsi dasar.

## P2 · Setelah v2.0

Eksperimen berikut bersifat usulan. Gunakan tugas yang sama sebelum dan sesudah prototipe, ukur waktu serta jumlah bantuan yang dibutuhkan. Lanjutkan bila hambatan berkurang tanpa kemunduran privasi atau kehilangan data.

### P2-01 · Simpan konfigurasi build per proyek

Build dan produk · Prasyarat P0-02, P0-05

- [ ] **M · Prototipe.** Simpan kombinasi modul, varian, tugas, JDK dan mode jaringan dengan nama pilihan pengguna. Buka ulang dua proyek dengan konfigurasi berbeda. Pastikan tidak ada token tersimpan, konfigurasi tidak tertukar dan varian yang hilang perlu dipilih ulang sebelum dijalankan. Ukur pengurangan langkah dari preset tugas saat ini.

Titik awal — `BuildCenterPanel.kt`, `DevKitPreferencesRepository.kt`, `DevKitMainViewModel.kt`.

### P2-02 · Bandingkan dua build lokal

Data dan UX · Prasyarat P0-03, P0-06

- [ ] **M · Prototipe.** Pilih satu build sukses dan satu gagal dari proyek sama. Tampilkan perbedaan versi, durasi per tahap, kondisi cache dan error awal. Sisipkan perubahan JDK yang diketahui dan ukur waktu menemukan perbedaannya. Uji hapus riwayat serta pastikan perbandingan tidak memerlukan unggahan log.

Titik awal — `NarutamaDatabase.kt`, `GradlePhaseTracker.kt`, `BuildCenterPanel.kt`.

### P2-03 · Riset kebutuhan perangkat kedua

Produk dan keamanan · Prasyarat P0-05

- [ ] **S · Studi kebutuhan saja.** Amati kapan pengguna benar-benar membutuhkan perangkat kedua dan kapan ekspor APK sudah cukup. Dokumentasikan alternatif dan risiko. Pertahankan ADB localhost sesuai PRD §11. Implementasi lintas perangkat memerlukan keputusan produk baru dan revisi model ancaman.

Titik awal — `prd.md`, `docs/security/threat-model-and-trust.md`.

### P2-04 · Panduan perbaikan offline dari pesan error

Produk dan editor · Prasyarat P0-02, P0-05, P0-08

- [ ] **M · Prototipe.** Untuk dependensi belum tersedia, JDK tidak sesuai dan penyimpanan penuh, tampilkan penjelasan singkat ID/EN, satu langkah aman dan tombol verifikasi. Uji dalam mode pesawat tanpa AI. Catat apakah pengguna dapat menemukan penyebab sendiri dan membedakan langkah lokal dari yang memerlukan koneksi.

Titik awal — `CoreCommon.kt`, `BuildCenterPanel.kt`, `EnvironmentScreen.kt`.

**Keputusan P2**

- [ ] Catat hasil setiap eksperimen sebagai lanjut, revisi atau hentikan. Pilih satu fitur berdasarkan hambatan paling sering dan hasil uji. Riset P2-03 tidak mengubah izin jaringan.

## Cara mencatat bukti

Gunakan perintah yang sudah ada di [CI](../.github/workflows/checks.yml) untuk regresi kode. Hasilnya melengkapi pengujian APK pada perangkat.

```sh
./gradlew :core:model:test :core:common:test testDebugUnitTest lintDebug --continue
python3 -B -m unittest discover -s runtime/bridge -v
```

Salin satu baris per kombinasi uji. Sertakan revisi sumber beserta perubahan lokal, kondisi cache, mode jaringan dan jenis perangkat nyata atau emulator. Gunakan data sintetis dan hapus rahasia dari bukti.

| ID | APK dan payload SHA-256 | Perangkat, API, RAM, page size | Proyek dan profil aktual | Hasil dan jumlah percobaan | Bukti, pemilik dan tanggal |
| --- | --- | --- | --- | --- | --- |
| P0-02 | — | — | Compose, instalasi bersih, mode pesawat | Belum diuji | — |
| P0-02 | — | — | Java/XML, instalasi bersih, mode pesawat | Belum diuji | — |

Gunakan status **Belum diuji**, **Lulus**, **Gagal** atau **Terhalang** untuk skenario. Untuk dukungan produk gunakan [kategori matriks kompatibilitas](../docs/compatibility/support-matrix.md). Sertakan penyebab bila pengujian terhalang.
