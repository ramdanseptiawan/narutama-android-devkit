# Narutama Android DevKit — Product Requirements Document (v2.0 Roadmap Edition)

> **Native ARM64 Android & AI Engineering Studio, Directly on Your Device.**

| Metadata | Value |
|---|---|
| Version | 2.0 (v1.0 Shipped Baseline + v1.1/v2.0 Upgrade Roadmap) |
| Date | 2026-12-15 |
| Status | v1.0 Standalone In-Process Implemented; v1.1–v2.0 Mapped for Execution |
| Product | Narutama (formerly internal label `Narutama Standalone` / `Narutama Android DevKit`) |
| Platform | Android 12+ (`minSdk = 31`, `targetSdk = 36`) ARM64 (`arm64-v8a`), No Root |
| Reference devices | Samsung Galaxy S23 Ultra (Phone + Samsung DeX), 6 GB RAM boundary ARM64 devices, Android 15/16 (16 KB page size) |
| Companion document | [architecture.md](architecture.md) |

---

## 1. Executive summary & v1.0 baseline reality

**Narutama** adalah mobile & DeX native IDE berbasis Kotlin + Jetpack Compose yang memungkinkan developer membuat, melakukan clone, mengedit, melakukan build Gradle offline-first, meninjau Git diff, dan menjalankan CLI AI coding sungguhan (`agy` Google Antigravity, `claude` Claude Code, `codex` OpenAI Codex, `opencode`, `api-agent` in-process, serta shell `bash`) langsung di perangkat Android ARM64 tanpa root.

### Apa yang sudah tercapai di v1.0 (Shipped Baseline)
Berbeda dari draf awal (2026-12-11) yang mengandalkan aplikasi Termux terpisah + bridge HTTP/TLS Python (`devkitd.py`), implementasi **v1.0 telah berhasil melampaui target R&D Standalone**:
- **Pure Kotlin In-Process Runtime (`StandaloneRuntimeBackend`):** Berjalan langsung di dalam proses aplikasi dengan JNI POSIX PTY 16 KB-aligned (`libnarutama_pty.so`), launcher HotSpot ARM64 (`jvm-launcher.c`), serta loader `glibc 2.44` (`agent-launcher.c`) dengan injeksi DNS aktif Android (`/proc/self/fd/198`).
- **Offline-First ARM64 Build Engine:** Bundled OpenJDK 17 (dengan dukungan multi-JDK), Gradle 9.1.0, AGP 9.0.1, Android SDK 36, ARM64 `aapt2`, patch `libsqlitejdbc.so` untuk Room/KSP, auto-warm Maven cache (`offline-maven.gradle`), klasifikasi 12 kategori error build, dan forward diagnostik teredaksi ke AI (maksimum 2 iterasi).
- **Obsidian Forge Adaptive UI:** Layout adaptif ponsel (`< 720.dp` dengan bottom workbench dock) dan tablet/foldable/Samsung DeX (`>= 720.dp` dengan rail kiri, file tree, multi-tab editor, dan split pane terminal/build/git), tiga tema kontras tinggi (*Obsidian Forge*, *AMOLED Midnight*, *Daylight Studio*), terminal VT100/ANSI clean-room dengan pemblokiran `OSC 52`, serta proteksi konflik tulis `HTTP 412`.

### Mengapa v1.1 – v2.0 dibutuhkan sekarang (Gap Summary)
Audit kode sumber v1.0 menemukan lima area kritis untuk dinaikkan kelasnya menjadi produk kelas dunia:
1. **Runtime Hygiene & Scale:** Payload APK masih mengemas `libnarutama_python.so` (CPython 3.14 + stdlib) dan skrip `devkitd.py` warisan yang sudah tidak dipakai; `jvm-launcher.c` belum mendukung flag `java -jar`; utilitas CLI yang dibutuhkan AI agent (`rg`/ripgrep, `fd`, `jq`, `patch`, `curl`, `openssh`) belum dibundel; belum ada deteksi *Android Phantom Process Killer* maupun *Wireless ADB loopback*.
2. **Fitur IDE & AI:** Code editor masih memakai `BasicTextField` satu buffer penuh + regex full-text yang berat di atas 2.000 baris (serta terdapat duplikasi dead-code pada `NarutamaCodeEditor.kt`); `api-agent` bawaan baru sebatas chat tanpa *tool-calling* atau *SSE streaming*; belum ada *hunk-by-hunk AI diff review*, *Git checkpoint otomatis*, *Kotlin/XML code intelligence*, maupun *Live Target Logcat* lintas UID.
3. **Macro UI/UX:** Layar `:feature:home` yatim (*orphaned*, tidak terhubung ke navigasi utama); ekstraksi awal `payload.zip` ratusan MB hanya menampilkan spinner tanpa progres/preflight ruang simpan; belum ada *Unified Command Palette* (`Ctrl+K`) atau mode *Split-Peek* vertikal di layar ponsel.
4. **Micro UI/UX:** Terminal merender baris sebagai `LazyColumn` teks sehingga border kotak TUI (`claude`, `codex`, `agy`) bercelah vertikal dan rentan *flicker* karena belum mendukung *DEC Mode 2026 Synchronized Output*; tombol `CTRL`/`ALT` belum memiliki state *Latch vs Lock* atau *swipe-to-scrub cursor*; belum ada *haptic feedback* terkalibrasi dan pipeline fase progres Gradle.
5. **Branding:** Nama launcher terpasang masih `"Narutama Standalone"`; ikon aplikasi (`ic_narutama_logo.xml`) masih berupa kotak datar dengan simbol generik `>_` tanpa Android 13+ `<adaptive-icon>` / `<monochrome>` dan tanpa *SplashScreen API*; font di kode masih memakai default sistem (`Roboto` + `Droid Sans Mono`), bukan font brand yang dikurasi.

---

## 2. Problem statement

- Developer Android membutuhkan studio lokal yang tetap responsif dan andal saat jauh dari laptop, baik untuk hotfix produksi, eksplorasi AI coding, maupun belajar tanpa PC.
- Ekosistem Android 15/16 memperketat kebijakan **W^X (Write XOR Execute)**, ukuran halaman memori **16 KB**, pembatasan **Foreground Service**, dan **Phantom Process Killer** (batas proses anak latar belakang), yang sering mematikan proses Gradle atau AI CLI secara tiba-tiba tanpa penjelasan di aplikasi terminal biasa.
- AI coding agent modern beroperasi secara otonom lintas banyak file dan memanggil kakas UNIX (`rg`, `git`, `gradlew`); developer di layar sentuh membutuhkan kontrol *human-in-the-loop* yang presisi (checkpoint otomatis, review diff per hunk, dan redaksi rahasia) agar perubahan AI tidak merusak repositori.
- Pengalaman mengetik kode dan berinteraksi dengan TUI di ponsel sering melelahkan akibat font sistem yang kurang tajam, ketiadaan gestur kursor, serta ketiadaan jembatan langsung ke *Wireless Debugging* untuk memasang APK dan membaca *crash logcat* aplikasi target tanpa kabel PC.

---

## 3. Vision, goals, non-goals

### Vision
Menjadikan **Narutama** sebagai standar emas *Mobile & DeX AI-Native Android Studio* asal Nusantara yang presisi, jujur secara teknis, cepat secara lokal di ARM64 tanpa root, dan dirancang setara kualitas *craftsmanship* kakas desktop modern (Zed, Linear, Ghostty, Blink Shell).

### Goals (v1.0 dipertahankan + ekspansi v2.0)
1. **Zero-Root Local ARM64 Engineering:** Eksekusi build Gradle, Git, dan AI CLI secara sah di atas target SDK modern (`targetSdk = 36`, 16 KB page alignment) tanpa root atau bypass keamanan OS.
2. **Dual-Targeted Experience (Human + AI Agent):** Antarmuka ergonomis berkecepatan tinggi untuk manusia *sekaligus* lingkungan kerja terstruktur (kakas POSIX lengkap, checkpoint Git, protokol MCP/ACP lokal) untuk agen AI.
3. **Closed-Loop On-Device Debugging:** Tulis kode -> Build APK -> Install 1-klik & baca Logcat aplikasi target via *Localhost Wireless Debugging* (tanpa PC, tanpa root) -> Klik stacktrace error langsung melompat ke baris kode atau kirim ke AI.
4. **High-Craft Mobile & DeX Ergonomics:** Editor kode 120fps berbasis virtualisasi Canvas + Tree-sitter, terminal anti-flicker dengan gestur sentuh kelas *Blink/Termux*, serta dukungan keyboard/mouse penuh di Samsung DeX.
5. **BYOA/BYOK & Privacy First:** Autentikasi milik pengguna langsung ke provider (`agy`, `claude`, `codex`, `opencode`, `api-agent` lokal/cloud); nol telemetri default.
6. **Distinctive Developer Brand:** Identitas visual dan tipografi *Obsidian Forge* yang berkarakter kuat, bebas dari estetika AI generik (*anti-slop*).

### Non-goals
- Menggantikan emulator Android x86/ARM penuh di dalam ponsel (pengujian dilakukan langsung pada perangkat host atau via Wireless ADB).
- Menjanjikan eksekusi binary unduhan bebas di direktori writable `filesDir` yang melanggar SELinux Android 10+ atau kebijakan Google Play.
- Menyediakan kuota token AI gratis atau melakukan proxy/scraping kredensial OAuth milik provider pihak ketiga.
- Mendukung penuh proyek C++/NDK raksasa multi-gigabyte pada perangkat RAM <= 6 GB tanpa batas sumber daya.

---

## 4. Ecosystem research & expert benchmarks

Pemetaan upgrade v1.1–v2.0 didasarkan pada riset arsitektur proyek open-source GitHub dan literatur *design engineering* para pakar:

| Domain | Referensi GitHub / Pakar | Pembelajaran Kunci untuk Narutama v2.0 |
|---|---|---|
| **On-Device Android IDE & LSP** | `itsaky/AndroidIDE`, `tyron12233/CodeAssist` | Penggunaan **Gradle Tooling API** untuk model proyek persisten, pemisahan proses **Kotlin/XML LSP** dengan batas heap ketat, serta pratinjau layout XML/Compose ringan tanpa emulator. |
| **120fps Android Code Editor** | `Rosemoe/sora-editor`, `android-tree-sitter` | Mengganti Compose `BasicTextField` pada file besar dengan Canvas editor tervirtualisasi + **incremental Tree-sitter AST** untuk highlight instan, *sticky scope header*, *code folding*, dan *inline diagnostic squiggles*. |
| **No-Root On-Device ADB & Logcat** | `MuntashirAkon/libadb-android`, `RikkaApps/Shizuku` | Android 11+ mengizinkan aplikasi terhubung ke `adbd` perangkat sendiri via **Wireless Debugging (`localhost`)** untuk membaca `shell:logcat` aplikasi target, klik stacktrace crash, dan `pm install -r` tanpa PC/root. |
| **AI Agent Protocol & Diff UX** | `zed-industries/zed`, **Agent Client Protocol (ACP)** (`agentclientprotocol.com`) | Memisahkan eksekusi agen dari mutasi blind-disk melalui *Agent Diff Review* multi-hunk (Accept/Reject/Edit per hunk), `@file`/`@symbol`/`@diagnostic` context mentions, dan checkpoint Git otomatis sebelum prompt dieksekusi. |
| **Flicker-Free TUI Terminal** | `ghostty-org/ghostty` (Mitchell Hashimoto) | TUI modern berbasis React Ink/Ratatui (`claude`, `codex`, `opencode`) mengalami *tearing/flicker* tanpa **DEC Private Mode 2026 (`CSI ? 2026 h/l` Synchronized Output)** dan membutuhkan grid sel Canvas piksel-presisi untuk karakter *box-drawing*. |
| **Mobile Terminal Ergonomics** | `blinksh/blink`, `termux/termux-app` | Pola *Smart Modifier Latching* (1 ketuk = *sticky* satu huruf, 2 ketuk = *locked*), *horizontal swipe scrubbing* untuk menggeser kursor cepat, *pinch-to-zoom* ukuran font, dan fallback tombol Volume sebagai `Ctrl`/`Fn`. |
| **Android 15/16 Runtime Constraints** | `termux-pacman/glibc-packages`, dokumentasi AOSP Android 15/16 | Mitigasi **Phantom Process Killer** (`Signal 9` saat subprocess > 32) lewat deteksi & panduan toggle Developer Options *"Disable child process restrictions"*, kepatuhan alignment ELF **16 KB**, dan **ADPF Thermal API**. |
| **Micro-UX & Motion Craft** | **Rauno Freiberg** (*Devouring Details*, Linear/Vercel), **Emil Kowalski** (*Sonner*, *Vaul*) | *"Motion earns its place"*: durasi transisi cepat **120–200 ms**, larangan `scale(0)` (gunakan `0.96 -> 1.0` + opasitas), *press scale* `0.98` dengan haptik halus, dan *spatial consistency* arah masuk/keluar panel. |
| **DevTool Design & Branding** | **Evil Martians** (*Martian Mono*, *DevTools UI & Branding*) | Tiga lapis konteks (Immediate, Intermediate, Broad), tokenisasi warna berbasis **OKLCH** yang konsisten dibaca manusia maupun agen AI, estetika tenang berotoritas tinggi (*quiet precision*), dan tipografi kode khusus. |

---

## 5. Target market dan persona

| Persona | Kebutuhan Utama | Upgrade v2.0 yang Paling Berdampak |
|---|---|---|
| **Android Engineer Profesional** | Hotfix produksi, review PR AI, cek crash log di perjalanan | Git SSH/Keystore PAT, Hunk Diff Review, Wireless ADB Target Logcat |
| **AI-Native Indie Builder** | Bangun aplikasi penuh dari prompt ke APK terinstal di HP | Bundled `rg`/`fd`/`jq` untuk agen, Auto-Checkpoint Git, Agentic `api-agent` v2 |
| **Pelajar & Mahasiswa Tanpa Laptop** | Belajar Kotlin/Compose secara offline/hemat kuota | Onboarding ekstraksi terpandu, Offline-First Maven, Code Completion & Preview |
| **Power User Samsung DeX / Tablet** | Pengganti laptop ringan dengan keyboard & mouse fisik | Command Palette `Ctrl+K`, Sora/Tree-sitter multi-pane, multi-window DeX |

---

## 6. Product principles

1. **Local-First & Offline-Capable:** Seluruh workspace, cache Maven/Gradle, dan history berada di perangkat; setelah dependensi ter-cache sekali, build berjalan penuh tanpa internet.
2. **Strict Platform Honesty (No Root, No Slop):** Tidak memakai root, tidak menurunkan `targetSdk`, tidak memalsukan klaim sandbox atau metrik performa. Setiap kapabilitas diberi label jujur (`Verified`, `Candidate`, `Experimental`, `Unavailable`).
3. **Human-in-the-Loop AI Safety:** Agen AI mudah dijalankan tetapi mudah pula diaudit dan dibatalkan melalui Git checkpoint otomatis, diff per hunk, dan redaksi secret.
4. **Intentional Craftsmanship:** Setiap animasi, warna, ikon, dan teks UI harus memiliki alasan fungsional satu baris yang jelas (bebas *AI slop*, bebas tombol mati, semua state Empty/Loading/Error tertangani).
5. **Privacy by Default:** Telemetri mati secara bawaan; kunci API, PAT Git, dan password keystore dilindungi Android Keystore dan dikecualikan dari ekspor ZIP/diagnostik.

---

## 7. Release stages & evolution roadmap

| Release | Tema Utama | Fokus Deliverable & Exit Gate |
|---|---|---|
| **v1.0** *(Shipped)* | Standalone ARM64 Foundation | In-process Kotlin runtime, JNI PTY 16 KB, OpenJDK 17 + Gradle 9.1 + AGP 9.0.1 + SDK 36, Offline-First Maven, `agy`/`claude`/`codex`/`api-agent`, Obsidian Forge UI dasar. |
| **v1.1** *(Next - Hygiene & Core Craft)* | Slim Runtime, Brand Identity & TUI/Editor Polish | Hapus bloat CPython warisan (-40+ MiB), tambah `java -jar` & kakas CLI (`rg`, `fd`, `jq`, `curl`), hapus dead-code editor, bundel font *Plus Jakarta Sans* + *JetBrains Mono*, Adaptive Icon + Splash, DEC Mode `2026` anti-flicker terminal, staged first-run extractor. |
| **v1.2** *(Closed-Loop Mobile Studio)* | Sora/Tree-sitter Editor, Wireless ADB & Agentic Diffs | Migrasi ke engine editor virtualisasi + Tree-sitter, *Localhost Wireless ADB* (Target Logcat + 1-tap silent install + stacktrace jump), `api-agent` v2 dengan streaming tool-calling, Git SSH/Keystore PAT, Hunk Diff Review + Auto-Checkpoint. |
| **v1.3** *( Ergonomics & Productivity)* | Command Palette, Split-Peek & Micro-UX Mastery | Command Palette `Ctrl+K`, mode *Split-Peek* ponsel (kode + mini terminal/build), *Blink/Termux* modifier latch/lock + swipe cursor scrub, Build Phase Progress Pipeline, deteksi Phantom Process Killer & ADPF thermal governor. |
| **v2.0** *(Intelligence & Modularity)* | Code Intelligence, Compose/XML Preview & Tooling Packs | Out-of-process lightweight Kotlin/XML/Gradle LSP + Version Catalog assistant, pratinjau statis XML/Compose, serta arsitektur *Companion Tooling Pack APK* agar AI CLI & JDK ekstra dapat diperbarui terpisah secara sah di bawah aturan W^X. |

---

## 8. Functional requirements (v1.0 Baseline + v2.0 Upgrade Backlog)

Status legenda: `SHIPPED` = sudah berjalan di v1.0; `UPGRADE` = penyempurnaan di atas fitur v1.0; `NEW` = kapabilitas baru untuk v1.1–v2.0.

### 8.1 Baseline v1.0 yang dipertahankan (Ringkasan Kepatuhan)
Seluruh kontrak inti v1.0 tetap berlaku dan wajib dijaga regresinya:
- **Environment & Doctor (`ENV-01..08` — `SHIPPED`):** Deteksi ABI ARM64/RAM/storage, probe eksekusi nyata (`java`, `gradle`, `aapt2`, `git`, cache offline), pembersih cache build aman (`Clear All Build Caches`).
- **Workspace & Conflict Protection (`PRJ-01..07` — `SHIPPED`):** Template Kotlin/Compose & Java/XML, clone HTTPS, impor SAF folder/ZIP anti-ZipSlip, *search in files*, conditional write `If-Match` (`HTTP 412`), ekspor ZIP tersanitasi.
- **Offline-First Build & Signing (`BLD-01..09` — `SHIPPED`):** Auto-warm Maven cache, Strict Offline fallback, 12-kategori klasifikasi error build, verifikasi SHA-256 & tanda tangan APK/AAB (`apksigner`/`jarsigner`), handoff `FileProvider`.
- **Multi-Agent PTY & Security (`AI-01..10`, `SEC-01..02`, `GIT-01..02`, `SYS-01..03` — `SHIPPED`):** Sesi PTY `agy`, `claude`, `codex`, `opencode`, `api-agent`, `bash`; banner URL login & kode *device auth*; pemblokiran `OSC 52`; trust gate per proyek; operasi Git dasar & adaptive DeX split-pane.

---

### 8.2 Pillar 1: Runtime & Build Engine Upgrades (`RT`)

| ID | Target | Status | Requirement & Acceptance Criteria |
|---|---|---|---|
| **RT-01** | v1.1 | `UPGRADE` | **Eliminasi Dead Python Payload:** Hapus `libnarutama_python.so`, stdlib Python 3.14, serta sinkronisasi `devkitd.py` dan `openai_agent.py` dari `package_dev_payload.py`, `bundle_agent_clis.py`, dan `app/build.gradle.kts`. Ukuran APK dan waktu ekstraksi cold-start turun signifikan tanpa memutus fungsi `StandaloneRuntimeBackend`. |
| **RT-02** | v1.1 | `UPGRADE` | **Dukungan Penuh `java -jar` & Launcher Flag di `jvm-launcher.c`:** `jvm-launcher.c` wajib membaca `Main-Class` dari `META-INF/MANIFEST.MF` ketika dipanggil dengan `-jar` (atau mendelegasikan ke `sun.launcher.LauncherHelper`) serta meneruskan kode keluar dan sinyal secara akurat untuk kakas seperti `bundletool`, `r8`, `ktlint`, dan plugin Gradle pihak ketiga. |
| **RT-03** | v1.1 | `NEW` | **Bundled ARM64 CLI Userland untuk AI Agents:** Kemas binary ARM64 16 KB-aligned yang esensial bagi agen coding (`rg` / ripgrep, `fd`, `jq`, `patch`, `diff`, `curl`, `ssh` / `ssh-keygen`) ke dalam `NARUTAMA_BUNDLED_TOOLS` dengan lisensi teraudit di `docs/licenses/third-party-notices.md`. |
| **RT-04** | v1.2 | `NEW` | **Phantom Process Killer & Android 15/16 OS Doctor:** Tambahkan probe pada `Doctor` untuk mendeteksi Android 12–16 *Phantom Process Killer* (`settings_enable_monitor_phantom_procs` / batas proses anak) dan *16 KB Page Size kernel*; tampilkan panduan 1-klik membuka *Developer Options -> Disable child process restrictions* bila sesi build + multi-agen berisiko terkena `SIGKILL` (exit 137). |
| **RT-05** | v1.2 | `UPGRADE` | **Adaptive Thermal & TrimMemory Governor (ADPF):** Integrasikan `PowerManager.OnThermalStatusChangedListener` dan `ComponentCallbacks2.onTrimMemory` untuk otomatis menurunkan jumlah `--max-workers`, mematikan daemon Gradle idle saat memori kritis, dan memberi peringatan sebelum OOM killer OS mematikan aplikasi. |
| **RT-06** | v1.2 | `UPGRADE` | **Hardened Foreground Build Service (`BuildService`):** Ganti `wakeLock.acquire()` tanpa batas dengan timeout terukur (mis. maks 30 menit per job + perpanjangan eksplisit), gunakan ikon vektor monokrom resmi Narutama pada notifikasi, tampilkan tahap task Gradle aktif (`:app:compileDebugKotlin`), dan sediakan tombol aksi notifikasi **`Cancel Build`** serta **`Install APK`** saat selesai. |
| **RT-07** | v1.3 | `NEW` | **Gradle Configuration Cache & Persistent Tooling Daemon Mode:** Sediakan opsi cerdas *Configuration Cache* untuk proyek yang kompatibel dan optimasi reuse daemon pada perangkat RAM >= 8 GB guna memangkas waktu warm incremental build hingga < 15 detik pada proyek kecil. |
| **RT-08** | v2.0 | `NEW` | **W^X-Compliant Companion Tooling Packs:** Rancang mekanisme distribusi APK pendamping bertanda tangan sama (*signed companion pack APKs* yang mengekspos `nativeLibraryDir` read-only terverifikasi) sehingga versi AI CLI (`agy`, `claude`, `codex`, `opencode`) atau JDK 21 tambahan dapat diperbarui tanpa mengunduh ulang seluruh payload SDK 36 utama dan tanpa melanggar kebijakan SELinux W^X. |

---

### 8.3 Pillar 2: IDE & AI Feature Upgrades (`IDE`)

| ID | Target | Status | Requirement & Acceptance Criteria |
|---|---|---|---|
| **IDE-01** | v1.1/v1.2 | `UPGRADE` | **Virtualized High-Performance Code Editor (`:core:editor` v2):** Bersihkan duplikasi kode pada `NarutamaCodeEditor.kt` (v1.1), lalu migrasikan engine editor ke arsitektur Canvas tervirtualisasi (`sora-editor` Apache-2.0/LGPL teraudit atau virtualized rope buffer) + **incremental `android-tree-sitter`** untuk Kotlin, Java, XML, Gradle KTS, TOML, JSON, Markdown, dan Bash. File 10.000+ baris tetap berjalan 60–120fps dengan *code folding*, *bracket matching*, *auto-indent*, dan *sticky scope header*. |
| **IDE-02** | v1.2 | `NEW` | **Localhost Wireless ADB Integration (No-Root Logcat & 1-Tap Deploy):** Integrasikan klien ADB lokal (`libadb-android` / TLS 1.3 pairing) dengan wizard layar belah (*split-screen / notification code entry*) untuk `adb pair localhost:<port>`. Ketika terhubung: (a) tombol **Run** melakukan `pm install -r` + auto-launch aktivitas utama tanpa dialog berulang, dan (b) tab **Logcat** menampilkan log real-time khusus PID aplikasi target beserta filter level/tag dan tautan klik *crash stacktrace* langsung ke baris file sumber. |
| **IDE-03** | v1.2 | `UPGRADE` | **Agentic `api-agent` v2 (SSE Streaming + Tool-Calling + Multi-Provider):** Tingkatkan `OpenAiTerminalSession` dari chat pasif menjadi agen koding penuh dengan *Server-Sent Events (SSE) token streaming*, profil provider bawaan (Gemini API, Anthropic, OpenAI, OpenRouter, Ollama/Llama.cpp lokal), dan *structured tool-calling* (`read_file`, `list_files`, `search_files`, `edit_file`, `git_diff`, `run_gradle`) dengan persetujuan pengguna. |
| **IDE-04** | v1.2 | `NEW` | **AI Safety Net — Auto-Checkpoint & Multi-Hunk Interactive Diff Review:** Sebelum agen AI memodifikasi workspace (atau lewat tombol 1-klik *Create Checkpoint*), buat snapshot Git ringan (`refs/narutama/checkpoints/<timestamp>`). Panel Git & Editor menyediakan **Hunk-by-Hunk Review** (*Accept Hunk*, *Discard Hunk*, *Edit Inline*) terinspirasi dari *Zed Multi-Buffer Diff*, dengan tombol **Recover to branch** untuk membuat cabang dari checkpoint tanpa mengubah cabang aktif atau draf. |
| **IDE-05** | v1.2 | `NEW` | **Structured Context `@Mentions` & Prompt Composer:** Di bar komposer AI terminal, ketik `@` untuk memunculkan picker cepat `@file`, `@folder`, `@git-diff`, `@build-error`, atau `@logcat-crash` yang otomatis menyisipkan referensi path/konteks teredaksi ke agen aktif (`agy`, `claude`, `codex`, `opencode`, `api-agent`). |
| **IDE-06** | v1.2 | `UPGRADE` | **Full Git Workflow (Ed25519 SSH, Keystore PAT & Unshallow History):** Hapus paksaan `--depth 1` tanpa opsi (sediakan toggle *Fast Shallow Clone* vs *Full History* serta tombol *Unshallow*), simpan kredensial HTTPS PAT terenkripsi di Android Keystore via `GIT_ASKPASS` lokal (tanpa pernah menulis token ke `.git/config`), dukung pembuatan/impor kunci SSH `Ed25519`, *Git Stash*, dan UI resolusi konflik merge (`<<<<<<<` / `=======` / `>>>>>>>`: *Accept Current / Incoming / Both*). |
| **IDE-07** | v1.3 | `NEW` | **Local MCP / ACP Workspace Server (Opt-In):** Sediakan endpoint lokal terautentikasi (stdio/loopback) berbasis *Model Context Protocol (MCP)* / *Agent Client Protocol (ACP)* sehingga CLI seperti `claude`, `codex`, dan `agy` dapat memanggil diagnostik build terstruktur, simbol outline, daftar varian AGP, dan tangkapan Logcat Narutama secara deterministik tanpa parsing teks mentah. |
| **IDE-08** | v2.0 | `NEW` | **Tiered Kotlin, XML & Gradle Version Catalog Intelligence:** Tahap 1: indeks simbol berbasis Tree-sitter lintas proyek (*Go to Symbol/Definition* cepat, pelengkapan `R.string`/`R.drawable`, validator `libs.versions.toml` dengan cek pembaruan opsional). Tahap 2: proses *lightweight LSP* opsional untuk perangkat RAM >= 8 GB dengan batas memori ketat dan auto-suspend saat build berjalan. |
| **IDE-09** | v2.0 | `NEW` | **Instant XML & Static Compose Layout Previewer:** Render pratinjau cepat untuk file `res/layout/*.xml`, `drawable/*.xml` (VectorDrawable preview langsung di tab editor!), serta pratinjau komponen `@Preview` terpilih setelah kompilasi inkremental. |

---

### 8.4 Pillar 3: Macro UI/UX Architecture (`UX`)

| ID | Target | Status | Requirement & Acceptance Criteria |
|---|---|---|---|
| **UX-01** | v1.1 | `UPGRADE` | **Staged First-Run Runtime Extraction & Readiness Screen:** Ganti layar tunggu generik `"Starting Android build runtime…"` dengan pengalaman inisialisasi transparan: cek sisa ruang disk sebelum ekstraksi, progres bar nyata (`Extracting OpenJDK 17 -> Android SDK 36 -> Offline Maven -> Verifying SHA-256`), kecepatan tulis/estimasi sisa detik, dan status siap instan (< 300 ms) pada peluncuran berikutnya. |
| **UX-02** | v1.1 | `UPGRADE` | **Konsolidasi Information Architecture (`Projects + Studio Hub`):** Rekonsiliasi modul `:feature:home` yang yatim dengan menggabungkan kartu ringkasan *Continue Last Workspace*, *Recent Verified APKs*, dan *Live Telemetry Ribbon* secara proporsional di bagian atas **Projects Hub** (atau mode 2-kolom di Tablet/DeX), serta hapus kode layar mati yang membingungkan pemeliharaan. |
| **UX-03** | v1.2 | `NEW` | **DEC Mode `2026` Synchronized Output & True Canvas Terminal Grid:** Upgrade `:core:terminal` dari `LazyColumn` teks per baris menjadi **Canvas Monospace Cell-Grid Renderer** dengan dukungan **DEC Private Mode 2026 (`?2026h`/`?2026l`)**, *Bracketed Paste (`?2004h`)*, atribut *dim/italic/strikethrough/inverse* (`SGR 2, 3, 7, 9`), dan pengukuran sel piksel-eksak sehingga kotak TUI `claude`/`codex`/`agy` tampil utuh tanpa garis putus atau kedipan layar. |
| **UX-04** | v1.3 | `NEW` | **Unified Command Palette (`Ctrl+K` / `Ctrl+P` / Omnibox Tap):** Satu palet komando cepat terinspirasi Linear/Zed/VS Code dengan prefix pintar: tanpa prefix untuk *fuzzy file open*, `:` untuk *Go to Line*, `@` untuk *Outline Symbol*, `>` untuk aksi IDE (*Run AssembleDebug*, *Toggle Strict Offline*, *Pair Wireless ADB*, *Switch Theme*, *Launch Claude/Antigravity*, *Create Git Checkpoint*). |
| **UX-05** | v1.3 | `NEW` | **Phone Portrait Split-Peek Drawer:** Pada layar ponsel (`< 720.dp`), pengguna dapat menarik (*drag/snap*) panel bawah setinggi 35% layar untuk memantau *live streaming* AI PTY, Build Output, atau Logcat sambil tetap membaca/mengedit kode di bagian atas tanpa harus bolak-balik berpindah tab penuh. |
| **UX-06** | v1.3 | `UPGRADE` | **Desktop-Grade Samsung DeX & Foldable Posture Polish:** Tambahkan *IDE Bottom Status Bar* di layar lebar (menampilkan posisi `Ln X, Col Y`, encoding, branch Git, status Wireless ADB, penggunaan heap Gradle, dan indikator LSP/AI), *context menu* klik kanan pada file tree & tab editor (*Close Others*, *Copy Relative Path*, *Open in Terminal*), serta dukungan *Foldable Tabletop/Book Posture* (`WindowLayoutInfo` hinge-aware split). |

---

### 8.5 Pillar 4: Micro UI/UX & Interaction Craftsmanship (`MUX`)

Mengadopsi disiplin *Design Engineering* (Rauno Freiberg, Emil Kowalski, Blink Shell, dan `antislop` Craftsmanship Standard):

| ID | Target | Status | Requirement & Acceptance Criteria |
|---|---|---|---|
| **MUX-01** | v1.1 | `NEW` | **Blink/Termux-Grade Smart Modifier Keys (Latch, Lock & Swipe):** Di bar aksesori terminal, ketuk 1x `CTRL` atau `ALT` mengaktifkan mode *Latched* (indikator titik cyan, otomatis lepas setelah 1 tombol berikutnya); ketuk 2x mengaktifkan *Locked* (latar penuh + garis bawah, bertahan sampai diketuk lagi). Geser horizontal (*swipe scrub*) di sepanjang bar aksesori menggerakkan kursor kiri/kanan secara proporsional. |
| **MUX-02** | v1.1 | `NEW` | **Calibrated Tactile Haptics & Micro-Press Physics:** Tambahkan umpan balik haptik sistem yang halus dan dapat dimatikan di Settings: `CLOCK_TICK` pada tombol simbol/modifier dan snap titik tengah split-pane (33% / 50% / 66%), `CONFIRM` saat build sukses / commit berhasil, dan `REJECT` saat konflik `412` atau build gagal. Tombol interaktif utama memiliki transisi tekan mikro (`scale 0.98`, durasi `120 ms` *fast-out-slow-in*, patuh pengaturan OS *Remove Animations*). |
| **MUX-03** | v1.1 | `NEW` | **Pinch-to-Zoom Typography di Editor & Terminal:** Dukung gestur cubit (*pinch-to-zoom*) dua jari langsung di area kode maupun kanvas terminal untuk mengubah ukuran font (`9.sp`–`24.sp`) secara mulus dengan pill indikator sementara (`14 sp`) dan pengiriman `TIOCSWINSZ` ter-debounce (150 ms) agar TUI tidak membanjiri redraw saat dicubit. |
| **MUX-04** | v1.2 | `NEW` | **Structured Build Phase Pipeline & Delta Timer:** Di atas raw log Build Console, tampilkan pipeline horizontal ringkas: `Configure -> Sync/KSP -> Kotlin -> Resources (AAPT2) -> DEX -> Package/Sign` lengkap dengan durasi berjalan real-time (`12.4s`), perbandingan selisih dengan build sebelumnya (`-3.1s faster`), dan lencana *Cache Hit / Offline*. |
| **MUX-05** | v1.2 | `NEW` | **Inline Gutter Indicators & Sticky Breadcrumb Scope:** Tampilkan bar warna vertikal tipis (2.dp) di tepi gutter nomor baris editor untuk baris yang baru ditambah (emerald), diubah (cyan), atau dihapus (coral) terhadap `HEAD`, serta *sticky class/function header* di puncak editor saat menggulir fungsi panjang. |
| **MUX-06** | v1.2 | `NEW` | **One-Tap Stacktrace, File Path & Command Chips di Terminal:** Selain mendeteksi URL HTTP dan kode OAuth (`XXXX-XXXX`), terminal secara cerdas mengenali pola `path/to/File.kt:42:18` pada output agen atau compiler dan menjadikannya tautan klik yang langsung membuka editor di baris tersebut. |
| **MUX-07** | v1.2 | `UPGRADE` | **Smart Symbol Bar Context-Aware:** Bar simbol mobile di bawah editor menyesuaikan urutan tombol secara kontekstual terhadap bahasa file aktif: `.kt` menonjolkan `val`, `fun`, `->`, `?.`, `?:`, `{`, `}`; `.xml` menonjolkan `<`, `/>`, `=""`, `android:`, `@+id/`; `.gradle.kts` menonjolkan `implementation("")`, `(`, `)`, `=`. |
| **MUX-08** | v1.1 | `UPGRADE` | **Complete Empty, Loading, Error & Offline Micro-States:** Audit setiap panel terhadap aturan `R-27` (`antislop`): tidak ada layar kosong bisu, tombol tanpa fungsi, atau pesan error stacktrace mentah tanpa saran tindakan 1-klik (mis. error jaringan saat clone langsung menawarkan tombol *Retry* atau *Check Token*, bukan sekadar snackbar yang hilang dalam 3 detik). |

---

### 8.6 Pillar 5: Branding, Typography & Visual Identity (`BRD`)

| ID | Target | Status | Requirement & Acceptance Criteria |
|---|---|---|---|
| **BRD-01** | v1.1 | `UPGRADE` | **Unified Product Naming & Nomenclature:** Pensiunkan nama launcher internal `"Narutama Standalone"`. Gunakan nama produk tunggal **`Narutama`** di ikon peluncur (`app_name`) dan **`Narutama Studio`** / **`Narutama Android DevKit`** pada header dokumentasi & metadata toko/rilis. Selaraskan istilah fitur: *Projects*, *Studio* (menggantikan label campuran IDE/Workspace), *Agents*, *Toolchain*, *Settings*. |
| **BRD-02** | v1.1 | `NEW` | **Bespoke "Narutama Monolith / Forge Anvil" Adaptive Icon & Splash:** Ganti `ic_narutama_logo.xml` (kotak `>_` generik) dengan logomark geometris orisinal berbentuk monogram **"N" presisi berpadu paron tempa (*Forge Anvil*) / sudut kurung kode**, diimplementasikan penuh sebagai Android `<adaptive-icon>` (`foreground`, `background` slate obsidian bertekstur halus, serta layer `<monochrome>` untuk *Material You Themed Icons* Android 13+) dan `androidx.core:core-splashscreen` bebas kedip putih saat cold-start. |
| **BRD-03** | v1.1 | `NEW` | **Bundled Brand Typefaces (`Plus Jakarta Sans` + `JetBrains Mono`):** Kemas font open-source berlisensi OFL langsung di `:core:designsystem/res/font`: **Plus Jakarta Sans** (identitas desain modern karya kreator Indonesia dengan keterbacaan UI tajam) untuk heading/label UI, dan **JetBrains Mono** (dengan opsi ligatur `->`, `!=`, `<=` di Settings dan metrik karakter *box-drawing* presisi) menggantikan `FontFamily.Monospace` bawaan sistem. |
| **BRD-04** | v1.1 | `UPGRADE` | **Obsidian Forge v3 OKLCH Semantic Design System (`DESIGN.md`):** Formalisasikan token desain di `docs/design/DESIGN.md` dan `NarutamaDesignSystem.kt` menggunakan skala kontras terukur (WCAG AA >= 4.5:1 di ketiga mode: *Obsidian Forge*, *AMOLED Midnight*, *Daylight Studio*). Batasi warna semantik hanya untuk sinyal status nyata (*Cyan = Active Focus*, *Emerald = Verified/Run/Diff+*, *Amber = Untrusted/Dirty/412*, *Coral = Error/Stop/Diff-*, *Violet = Git Ref*) — nol gradien ungu-biru dekoratif (*anti-slop* `R-01`, `R-29`). |
| **BRD-05** | v1.2 | `NEW` | **Developer Voice, Copywriting Discipline & Bilingual Support (EN + ID):** Terapkan standar copywriting teknis yang lugas, jujur, bebas *buzzword* AI (`R-02`, `R-15`, `R-16`: tanpa em-dash berlebih, tanpa kata klise *"Revolutionary / Seamless / Magic"*). Sediakan lokalisasi bahasa **Inggris (Default)** dan **Bahasa Indonesia** (`values-in/strings.xml`) dengan istilah teknis tetap akurat (*Build*, *Commit*, *Branch*, *Stash*). |
| **BRD-06** | v1.3 | `NEW` | **Open-Source Community & Release Presence:** Siapkan aset identitas rilis yang konsisten: kartu OpenGraph sosial berbasis UI nyata (bukan mockup wireframe palsu), badge provenance SHA-256 & 16 KB-page-ready di `README.md`, halaman rilis GitHub otomatis dengan SBOM CycloneDX, dan situs dokumentasi statis ringan. |

---

## 9. Compatibility policy (Updated for v1.0+ Standalone)

| Capability | Policy & Verification Tier |
|---|---|
| **Bundled Default Profile (`agp90-api36-arm64`)** | **Verified Baseline:** OpenJDK 17, Gradle 9.1.0, AGP 9.0.1, `compileSdk = 36`, Build Tools `36.0.0`, ARM64 `aapt2`, `libsqlitejdbc.so` patch. |
| **Multi-JDK & Legacy AGP 8.x Projects** | **Supported via Sync & Multi-JDK:** Proyek dengan wrapper Gradle 8.7–9.x dan JDK 17/21 didukung selama dependensi tersedia di cache lokal atau diunduh saat *auto-warm*. |
| **Room / KSP / Hilt / Kotlin Compose** | **Candidate -> Verified per Fixture:** Didukung di ARM64 melalui injeksi `android-sqlite.gradle` dan strategi kompilasi Kotlin terkontrol. |
| **AI Coding CLIs (`agy`, `claude`, `codex`, `opencode`, `api-agent`)** | **`api-agent` & `bash`:** Built-in Verified. **`agy`, `claude`, `codex`:** Bundled ARM64 via `bundle_agent_clis.py` (`glibc 2.44` loader / native Bionic); `agy` mewajibkan CPU ARMv8.1+ dengan instruksi atomik LSE (`HWCAP_ATOMICS`). **`opencode`:** Target adapter v1.2/v1.3. |
| **Host Device Requirements** | **Minimum:** Android 12+ (`API 31+`), `arm64-v8a`, RAM 6 GB (mode *Low-RAM 1 GiB / 1 worker*), ruang kosong >= 8 GB. **Recommended:** Android 14–16, RAM >= 8–12 GB, ruang kosong >= 15 GB, CPU dengan LSE atomics. |

---

## 10. Non-functional requirements and target SLOs

Seluruh angka di bawah adalah target rekayasa yang harus diverifikasi lewat benchmark perangkat nyata (bukan klaim pemasaran tanpa pengukuran):

| ID | Metric & Engineering Target |
|---|---|
| **NFR-01** | **Warm Launch Readiness:** Proyek terakhir siap diakses `< 800 ms` p95 setelah payload terekstrak; nol operasi I/O disk atau jaringan di main thread. |
| **NFR-02** | **Terminal Latency & Frame Integrity:** Input-to-render lokal `< 32 ms` p95 pada renderer Canvas v2; **0 frame tearing** pada TUI yang mengaktifkan DEC Mode `2026`. |
| **NFR-03** | **Editor Frame Time:** Pengguliran dan pengetikan pada file Kotlin 5.000 baris menjaga frame time `< 8.3 ms` (120Hz capable) setelah migrasi editor v2 (`IDE-01`). |
| **NFR-04** | **Build Speed & Offline Reliability:** Fixture Compose warm incremental build median `< 25s` (dengan daemon/configuration cache aktif pada RAM >= 8 GB), cold offline build `< 90s`, tingkat keberhasilan fixture tersertifikasi `>= 95%` dari 30 eksekusi beruntun. |
| **NFR-05** | **Memory & APK Footprint:** Memori UI APK `< 220 MB` PSS (di luar proses JVM Gradle / AI CLI / LSP); ukuran APK dasar berkurang `>= 35 MiB` setelah pembersihan payload CPython warisan (`RT-01`). |
| **NFR-06** | **Crash & Data Resilience:** Nol kehilangan draft kode atau korupsi Git saat proses dimatikan OS, rotasi layar, lipatan foldable berubah, disk penuh, atau konflik tulis `412` oleh agen AI. |
| **NFR-07** | **Zero Secret Leakage:** Nol plaintext API key, Git PAT, token OAuth, atau password keystore di SQLite, logcat, crash dump, maupun file ZIP/diagnostik hasil ekspor. |
| **NFR-08** | **Accessibility & Touch Ergonomics:** Seluruh kontrol sentuh mobile memenuhi target minimum `44.dp` (`48.dp` direkomendasikan M3), rasio kontras teks `>= 4.5:1` di semua tema, navigasi keyboard `Tab`/`Esc`/shortcut lengkap di DeX, serta menghormati skala font dan *Reduced Motion*. |

---

## 11. Security, privacy and distribution requirements

- **Untrusted Code Gate (`SEC-01`):** Repositori hasil clone/impor selalu dimulai dalam status `UNTRUSTED_READ_ONLY`. Eksekusi Gradle, peluncuran agen AI, dan *Gradle Sync* diblokir hingga pengguna memberikan persetujuan eksplisit, dan peringatan diulang apabila perubahan Git menyentuh `build.gradle*`, `settings.gradle*`, atau `gradle/wrapper/*`.
- **Same-UID Disclosure:** Proses shell, Gradle, dan CLI AI berbagi UID aplikasi Narutama (tidak diklaim sebagai sandbox kernel terpisah per proyek). Kredensial sensitif aplikasi Narutama sendiri disimpan di Android Keystore, sementara file di luar canonical root proyek ditolak oleh `SafePathValidator`.
- **Terminal & Clipboard Hardening:** Urutan escape `OSC 52` (baca/tulis clipboard diam-diam) tetap diblokir secara permanen dan dihitung pada penghitung keamanan; paste multiline menampilkan dialog pratinjau sebelum dikirim ke PTY; tautan URL mewajibkan ketukan eksplisit pengguna.
- **Wireless ADB Scope:** Pairing ADB lokal hanya terjadi atas inisiasi pengguna di menu *Wireless Debugging*; kunci RSA ADB disimpan privat di direktori aplikasi yang dikecualikan dari backup/ekspor, dan koneksi hanya mengikat ke `127.0.0.1` / `localhost`.
- **Licensing & Distribution Compliance:** Komponen clean-room Narutama berlisensi Apache-2.0. Binary pihak ketiga yang dibundel (OpenJDK GPLv2+CPE, Git GPLv2, Bash GPLv3, glibc LGPLv2.1, ripgrep MIT/Unlicense) wajib menyertakan pemberitahuan lisensi lengkap dan penawaran kode sumber yang sesuai di `docs/licenses/third-party-notices.md`. Binary CLI AI proprietari (`claude`, `agy`) hanya didistribusikan pada kanal yang diizinkan lisensi upstream atau diinstal melalui *user-directed pack* yang terverifikasi SHA-256.

---

## 12. Product metrics (Privacy-Preserving)

Metrik diukur **hanya secara lokal** (opsional tampil di layar *Settings -> Local Performance Metrics*, nol unggahan cloud secara default):
- **Time-to-First-APK:** Durasi dari peluncuran pertama -> ekstraksi runtime selesai -> buat proyek template -> APK debug berhasil dibangun & diinstal (target `< 4 menit` offline).
- **Offline Build Hit Rate:** Persentase build yang tuntas tanpa akses jaringan berkat *Offline-First Maven Cache*.
- **AI Assisted Loop Completion:** Rasio sesi AI diff yang berhasil lulus verifikasi build setelah di-review per hunk oleh pengguna.
- **Runtime Stability:** Persentase sesi build/PTY bebas interupsi *Phantom Process Killer* (`SIGKILL` / exit 137) atau OOM.

---

## 13. Engineering tasklist & phase checkpoints (v1.1 – v2.0)

Tasklist di bawah ini dipecah secara vertikal (*vertical slicing*) dengan ukuran terukur (`XS`: 1 file, `S`: 1–2 file, `M`: 3–5 file) dan diurutkan berdasarkan graf dependensi fondasi -> fitur -> polesan.

### Phase 1: Runtime Slimming, Hygiene & Brand Foundation (Target v1.1-alpha)

- [x] **Task 1.1 [M] — Strip Dead Python 3.14 & Legacy Bridge from Standalone Payload (`RT-01`)**
  - **Deskripsi:** Hapus pemaketan `libnarutama_python.so`, ekstraksi `python3.14` stdlib, dan injeksi `devkitd.py`/`openai_agent.py` dari pipeline build APK standalone karena runtime sudah 100% in-process Kotlin (`StandaloneRuntimeBackend`).
  - **File terkait:** `app/build.gradle.kts`, `runtime/standalone/package_dev_payload.py`, `runtime/standalone/bundle_agent_clis.py`.
  - **Acceptance criteria:** Gradle task `verifyEmbeddedRuntimePayload` lulus tanpa `libnarutama_python.so`; ukuran payload menyusut >= 35 MiB; unit test dan startup runtime tetap hijau.

- [x] **Task 1.2 [S] — Add `java -jar` Manifest Execution Support to `jvm-launcher.c` (`RT-02`)**
  - **Deskripsi:** Perluas parser argumen C pada `jvm-launcher.c` untuk mendeteksi flag `-jar <path.jar>`, mengonfigurasi `-Djava.class.path=<path.jar>`, dan membaca atribut `Main-Class` (atau menggunakan launcher helper standar JDK) agar semua kakas CLI berbasis JAR berjalan mulus di terminal maupun Gradle.
  - **File terkait:** `runtime/standalone/jvm-launcher.c`.
  - **Acceptance criteria:** Eksekusi `java -jar app.jar arg1` berhasil mengembalikan exit code `main` secara akurat dan lulus kompilasi clang NDK dengan alignment 16 KB (`-Wl,-z,max-page-size=16384`).

- [x] **Task 1.3 [M] — Bundle Essential ARM64 CLI Userland for AI Agents (`RT-03`)**
  - **Deskripsi:** Tambahkan binary ARM64 16 KB-aligned (`rg`, `fd`, `jq`, `patch`, `diff`, `curl`, `ssh`, `ssh-keygen`) ke skrip pemaket payload dan ekspos di `PATH` runtime, lengkap dengan atribusi lisensi.
  - **File terkait:** `runtime/standalone/package_dev_payload.py`, `app/src/main/kotlin/id/narutama/devkit/EmbeddedRuntime.kt`, `docs/licenses/third-party-notices.md`.
  - **Acceptance criteria:** `rg --version`, `jq --version`, `curl --version`, dan `ssh -V` terdeteksi sehat di PTY shell dan pemeriksaan Doctor.

- [x] **Task 1.4 [XS] — Clean Tripled Dead Code in `NarutamaCodeEditor.kt` (`IDE-01a`)**
  - **Deskripsi:** Hapus dua blok duplikat `requestedLineJump` + `LaunchedEffect` + `AlertDialog("Go to Line")` yang terselip di dalam banner konflik `412` dan `Row` gutter nomor baris.
  - **File terkait:** `core/editor/src/main/kotlin/id/narutama/devkit/core/editor/NarutamaCodeEditor.kt`.
  - **Acceptance criteria:** Hanya ada satu deklarasi dialog *Go to Line*; `:core:editor:compileDebugKotlin` dan `lintDebug` bersih tanpa warning variabel bayangan (*name shadowing*).

- [x] **Task 1.5 [M] — Bundle `Plus Jakarta Sans` + `JetBrains Mono` & Upgrade Typography Tokens (`BRD-03`, `BRD-04`)**
  - **Deskripsi:** Kemas file TTF/OTF *Plus Jakarta Sans* (Regular, Medium, SemiBold, Bold) dan *JetBrains Mono* (Regular, Medium, Bold) ke `:core:designsystem/res/font`, hubungkan ke `ForgeTypography` dan `NarutamaMonoFont`, serta dokumentasikan token semantik OKLCH di `docs/design/DESIGN.md`.
  - **File terkait:** `core/designsystem/src/main/res/font/*`, `core/designsystem/src/main/kotlin/id/narutama/devkit/core/designsystem/NarutamaDesignSystem.kt`, `docs/design/DESIGN.md`.
  - **Acceptance criteria:** Seluruh layar UI memakai *Plus Jakarta Sans* dan kode/terminal memakai *JetBrains Mono* dengan kontras WCAG AA >= 4.5:1 di ketiga tema.

- [x] **Task 1.6 [M] — Ship Bespoke Adaptive Icon (`<adaptive-icon>` + `<monochrome>`) & Branded SplashScreen (`BRD-01`, `BRD-02`)**
  - **Deskripsi:** Ubah nama launcher dari `"Narutama Standalone"` menjadi `"Narutama"`, buat aset vektor monogram *Narutama Forge Anvil* (`ic_launcher_background.xml`, `ic_launcher_foreground.xml`, `ic_launcher_monochrome.xml`), dan pasang `androidx.core:core-splashscreen`.
  - **File terkait:** `app/src/main/res/values/strings.xml`, `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`, `app/src/main/res/drawable/ic_narutama_*.xml`, `app/src/main/AndroidManifest.xml`, `app/src/main/kotlin/id/narutama/devkit/MainActivity.kt`, `gradle/libs.versions.toml`.
  - **Acceptance criteria:** Ikon tampil tajam di launcher Android 12–16 (termasuk mode *Themed Icons* monokrom) dan cold-start menampilkan splash obsidian tanpa flash putih.

- [x] **Task 1.7 [M] — Build Staged First-Run Runtime Extractor & Consolidate Projects/Home Hub (`UX-01`, `UX-02`)**
  - **Deskripsi:** Tambahkan callback progres aliran byte (`phase`, `bytesExtracted`, `totalBytes`) pada `EmbeddedRuntime.prepareRuntimeConfig()`, tampilkan UI onboarding ekstraksi dengan preflight ruang disk, dan integrasikan ringkasan *Continue Last Project & Recent Artifacts* ke `ProjectsScreen` sambil merapikan modul `:feature:home`.
  - **File terkait:** `app/src/main/kotlin/id/narutama/devkit/EmbeddedRuntime.kt`, `app/src/main/kotlin/id/narutama/devkit/DevKitMainViewModel.kt`, `app/src/main/kotlin/id/narutama/devkit/MainActivity.kt`, `feature/projects/src/main/kotlin/id/narutama/devkit/feature/projects/ProjectsScreen.kt`.
  - **Acceptance criteria:** Peluncuran pertama memperlihatkan progres tahap & persentase nyata; jika ruang disk kurang dari kebutuhan ekstraksi, pengguna mendapat peringatan jelas sebelum ekstraksi dimulai.

#### Checkpoint 1 (End of Phase 1 / v1.1-alpha)
- [x] `./gradlew :core:model:test :core:common:test testDebugUnitTest lintDebug` lulus 100%.
- [x] Payload APK bebas dari Python 3.14 warisan dan menyertakan kakas CLI agen + font & ikon brand baru.

---

### Phase 2: Flicker-Free Terminal, Mobile Micro-UX & High-Speed Editor (Target v1.1 GA – v1.2-alpha)

- [x] **Task 2.1 [M] — Implement DEC Mode `2026` Synchronized Output & Bracketed Paste in `VtAnsiTerminalBuffer` (`UX-03a`)**
  - **Deskripsi:** Tambahkan dukungan `CSI ? 2026 h` / `CSI ? 2026 l` (menahan emisi snapshot UI selama frame TUI sedang ditulis dengan timeout pengaman 100 ms), `CSI ? 2004 h/l` (*bracketed paste*), dan atribut `SGR 2, 3, 7, 9` (*dim, italic, inverse, strikethrough*) beserta unit test lengkap.
  - **File terkait:** `core/terminal/src/main/kotlin/id/narutama/devkit/core/terminal/VtAnsiTerminal.kt`, `core/terminal/src/test/kotlin/id/narutama/devkit/core/terminal/VtAnsiTerminalBufferTest.kt`.
  - **Acceptance criteria:** Unit test memverifikasi frame parsial di antara `?2026h` dan `?2026l` dirender atomik dalam satu kali pembaruan tanpa robekan baris.

- [x] **Task 2.2 [M] — Build Canvas Cell-Grid Terminal Renderer & Clickable File:Line Matcher (`UX-03b`, `MUX-06`)**
  - **Deskripsi:** Ganti perender baris berbasis `LazyColumn` teks dengan Canvas grid sel bermetrik tetap agar karakter *box-drawing* Unicode (`╭─╮│╰─╯`) tersambung rapat tanpa celah piksel, tambahkan *pinch-to-zoom* ter-debounce (`MUX-03`), dan dukung ketukan pada pola `File.kt:line:col` untuk melompat ke editor.
  - **File terkait:** `core/terminal/src/main/kotlin/id/narutama/devkit/core/terminal/VtAnsiTerminal.kt`, `feature/terminal/src/main/kotlin/id/narutama/devkit/feature/terminal/TerminalCenterPanel.kt`.
  - **Acceptance criteria:** TUI `claude`, `codex`, dan `agy` tampil bebas celah garis vertikal; ketukan pada error `MainActivity.kt:21:18` di terminal langsung membuka baris 21 di editor.

- [x] **Task 2.3 [S] — Add Blink/Termux Smart Modifier Latch/Lock, Swipe Cursor Scrub & Tactile Haptics (`MUX-01`, `MUX-02`)**
  - **Deskripsi:** Implementasikan state machine 3-status (`OFF -> LATCHED -> LOCKED`) pada tombol `CTRL` dan `ALT`, gestur geser horizontal pada bar aksesori untuk mengirim panah kiri/kanan berulang secara halus, serta utilitas haptik terpusat di `:core:designsystem` dengan toggle di Settings.
  - **File terkait:** `core/terminal/src/main/kotlin/id/narutama/devkit/core/terminal/VtAnsiTerminal.kt`, `core/designsystem/src/main/kotlin/id/narutama/devkit/core/designsystem/NarutamaDesignSystem.kt`, `core/preferences/src/main/kotlin/id/narutama/devkit/core/preferences/DevKitPreferencesRepository.kt`.
  - **Acceptance criteria:** Ketuk 1x `CTRL` lalu `c` mengirim `0x03` dan mereset `CTRL`; ketuk 2x mengunci `CTRL`; geser jari di bar menggerakkan kursor dengan haptik `CLOCK_TICK`.

- [x] **Task 2.4 [M] — Migrate `:core:editor` to Virtualized Canvas / `sora-editor` + Incremental Tree-sitter (`IDE-01b`, `MUX-05`, `MUX-07`)**
  - **Deskripsi:** Integrasikan engine editor tervirtualisasi berbasis Canvas dengan tata bahasa Tree-sitter (Kotlin, Java, XML, Gradle KTS, TOML, JSON, Markdown, Bash), tambahkan penanda diff Git di gutter (2.dp emerald/cyan/coral), *sticky scope header*, *pinch-to-zoom*, dan bar simbol kontekstual per ekstensi file.
  - **File terkait:** `gradle/libs.versions.toml`, `core/editor/build.gradle.kts`, `core/editor/src/main/kotlin/id/narutama/devkit/core/editor/NarutamaCodeEditor.kt`.
  - **Acceptance criteria:** Membuka dan mengedit file Kotlin 5.000+ baris berjalan mulus 60–120fps tanpa jeda pengetikan; proteksi konflik `412`, Undo/Redo, Find/Replace, dan *jump-to-line* tetap berfungsi penuh.

#### Checkpoint 2 (End of Phase 2)
- [x] Semua tes unit terminal & editor lulus; TUI agen dan pengeditan file besar terverifikasi bebas flicker dan lag.

---

### Phase 3: Closed-Loop Mobile Studio — Wireless ADB, Agentic Loop & AI Diff Safety (Target v1.2 GA)

- [x] **Task 3.1 [M] — Integrate Localhost Wireless ADB Pairing, Target Logcat & 1-Tap APK Run (`IDE-02`)**
  - **Deskripsi:** Tambahkan modul/paket ADB loopback (`libadb-android` / TLS 1.3 pairing) dengan notifikasi input kode pairing *Wireless Debugging* (agar pengguna tidak perlu keluar dari layar Developer Options saat memasukkan 6 digit kode). Hubungkan aliran `shell:logcat` terfilter PID paket proyek ke tab Logcat serta aksi `pm install -r` + `am start` ke tombol **Run**.
  - **File terkait:** `core/runtime-termux/build.gradle.kts`, `core/runtime-termux/src/main/kotlin/id/narutama/devkit/core/runtimetermux/adb/LocalWirelessAdbManager.kt`, `feature/build/src/main/kotlin/id/narutama/devkit/feature/build/BuildCenterPanel.kt`, `app/src/main/kotlin/id/narutama/devkit/DevKitMainViewModel.kt`.
  - **Acceptance criteria:** Pairing Wireless ADB selesai tanpa PC/root; tombol **Run** menginstal & membuka aplikasi hasil build dalam 1 klik; crash aplikasi target tampil real-time di Logcat dengan tautan klik ke baris kode sumber.

- [x] **Task 3.2 [M] — Upgrade `api-agent` to Streaming Tool-Calling Coding Agent (`IDE-03`)**
  - **Deskripsi:** Bangun ulang `OpenAiTerminalSession` dengan parser SSE streaming real-time, dukungan skema multi-provider (OpenAI/Gemini/Anthropic/Ollama lokal), dan eksekutor tool-calling aman (`read_file`, `list_files`, `search_files`, `edit_file`, `git_diff`, `run_gradle`) dengan prompt persetujuan di terminal/UI.
  - **File terkait:** `core/runtime-termux/src/main/kotlin/id/narutama/devkit/core/runtimetermux/standalone/OpenAiTerminalSession.kt`, `app/src/main/kotlin/id/narutama/devkit/OpenAiAgentSetup.kt`.
  - **Acceptance criteria:** `api-agent` dapat membaca file proyek, mengajukan patch edit, dan memicu verifikasi build secara streaming tanpa batas manual `/add` 4 file.

- [x] **Task 3.3 [M] — Add Pre-Agent Git Checkpoints, Hunk-by-Hunk Diff Review & `@Mentions` (`IDE-04`, `IDE-05`)**
  - **Deskripsi:** Buat snapshot referensi Git otomatis sebelum sesi edit AI dimulai, tambahkan tombol *Accept Hunk* / *Discard Hunk* (`git apply --cached` / `--reverse` per hunk) serta *Recover to branch* di `GitChangesPanel`, dan tambahkan popup `@file` / `@build-error` / `@logcat` di input bar terminal.
  - **File terkait:** `core/runtime-api/src/main/kotlin/id/narutama/devkit/core/runtimeapi/RuntimeBackend.kt`, `core/runtime-termux/src/main/kotlin/id/narutama/devkit/core/runtimetermux/standalone/StandaloneRuntimeBackend.kt`, `feature/git/src/main/kotlin/id/narutama/devkit/feature/git/GitChangesPanel.kt`, `feature/terminal/src/main/kotlin/id/narutama/devkit/feature/terminal/TerminalCenterPanel.kt`.
  - **Acceptance criteria:** Pengguna dapat menyetujui 1 hunk dan menolak hunk lain dalam file yang sama, atau memulihkan seluruh workspace ke checkpoint pra-AI dalam 1 klik tanpa merusak branch utama.

- [x] **Task 3.4 [M] — Upgrade Git Authentication (Keystore PAT `GIT_ASKPASS`, Ed25519 SSH, Stash & Conflict UI) (`IDE-06`)**
  - **Deskripsi:** Simpan PAT HTTPS di `KeystorePairingVault` dengan helper skrip `GIT_ASKPASS` lokal, tambahkan manajemen kunci SSH `Ed25519` untuk URL `git@github.com:...`, opsi clone penuh vs shallow + *Unshallow*, operasi *Stash/Pop*, dan pembantu konflik merge visual di editor.
  - **File terkait:** `core/security/src/main/kotlin/id/narutama/devkit/core/security/CoreSecurity.kt`, `core/runtime-termux/src/main/kotlin/id/narutama/devkit/core/runtimetermux/standalone/StandaloneRuntimeBackend.kt`, `feature/projects/src/main/kotlin/id/narutama/devkit/feature/projects/ProjectsScreen.kt`, `feature/git/src/main/kotlin/id/narutama/devkit/feature/git/GitChangesPanel.kt`.
  - **Acceptance criteria:** `git pull` dan `git push` berfungsi lintas sesi tanpa menyimpan token plaintext di `.git/config`; clone SSH berfungsi dengan kunci publik yang ditampilkan untuk disalin ke GitHub/GitLab.

- [x] **Task 3.5 [M] — Build Structured Gradle Phase Pipeline, Hardened `BuildService` & OS Thermal/Phantom Guards (`RT-04`, `RT-05`, `RT-06`, `MUX-04`)**
  - **Deskripsi:** Parse output task Gradle menjadi bar progres 6 fase dengan delta waktu, pasang timeout aman + tombol *Cancel Build* & *Install APK* pada notifikasi `BuildService`, tambahkan listener `OnThermalStatusChangedListener` / `onTrimMemory`, dan tambahkan deteksi *Phantom Process Killer* pada layar Environment Doctor.
  - **File terkait:** `app/src/main/kotlin/id/narutama/devkit/BuildService.kt`, `feature/build/src/main/kotlin/id/narutama/devkit/feature/build/BuildCenterPanel.kt`, `core/runtime-termux/src/main/kotlin/id/narutama/devkit/core/runtimetermux/DeviceTelemetryReader.kt`, `feature/environment/src/main/kotlin/id/narutama/devkit/feature/environment/EnvironmentScreen.kt`.
  - **Acceptance criteria:** Notifikasi build menampilkan task aktif dan dapat dibatalkan langsung dari shade notifikasi Android; Doctor mendeteksi pembatasan proses anak Android 14–16 secara akurat.

#### Checkpoint 3 (End of Phase 3 / v1.2 GA)
- [x] Alur tertutup *Prompt AI -> Review Hunk Diff -> Build Offline -> 1-Tap Wireless ADB Install -> Inspect Target Logcat* berjalan end-to-end tanpa PC dan tanpa root pada perangkat referensi.

---

### Phase 4: Ergonomic Mastery, Command Palette & Local MCP/ACP Broker (Target v1.3)

- [x] **Task 4.1 [M] — Unified Command Palette (`Ctrl+K`) & Phone Portrait Split-Peek Drawer (`UX-04`, `UX-05`)**
  - **Deskripsi:** Bangun `NarutamaCommandPalette` dengan pencarian fuzzy terpadu (file, simbol, task Gradle, aksi Git, peluncur agen, tema) dan tambahkan laci bawah *Split-Peek* yang dapat ditarik di layar ponsel agar editor kode dan live PTY/build log dapat terlihat bersamaan.
  - **File terkait:** `feature/workspace/src/main/kotlin/id/narutama/devkit/feature/workspace/AdaptiveIdeWorkspaceScreen.kt`, `core/designsystem/src/main/kotlin/id/narutama/devkit/core/designsystem/NarutamaDesignSystem.kt`.
  - **Acceptance criteria:** `Ctrl+K` / ketuk omnibox mengeksekusi aksi apa pun dalam < 3 ketukan; di ponsel portrait, pengguna dapat mengedit kode sambil memantau progres terminal di panel bawah 35%.

- [x] **Task 4.2 [M] — Samsung DeX Status Bar, Context Menus & Foldable Hinge Posture (`UX-06`)**
  - **Deskripsi:** Tambahkan status bar kaki IDE pada layar `>= 720.dp`, menu klik kanan mouse/trackpad pada file tree & tab, serta deteksi lipatan `androidx.window:window` untuk mode buku/tabletop pada ponsel lipat.
  - **File terkait:** `feature/workspace/src/main/kotlin/id/narutama/devkit/feature/workspace/AdaptiveIdeWorkspaceScreen.kt`, `app/build.gradle.kts`.
  - **Acceptance criteria:** Resize jendela bebas di DeX, klik kanan mouse, dan rotasi/lipatan perangkat mempertahankan fokus kursor dan dimensi PTY tanpa kehilangan state.

- [x] **Task 4.3 [M] — Opt-In Local MCP / ACP Workspace Server & `opencode` Native Adapter (`IDE-07`, `AI-11`)**
  - **Deskripsi:** Ekspos server MCP/ACP lokal ringan untuk sesi PTY yang disetujui sehingga agen CLI dapat membaca diagnostik build terstruktur, simbol proyek, dan status Git tanpa *screen-scraping*, serta selesaikan adapter ARM64 terverifikasi untuk `opencode`.
  - **File terkait:** `core/runtime-termux/src/main/kotlin/id/narutama/devkit/core/runtimetermux/mcp/LocalWorkspaceMcpServer.kt`, `runtime/standalone/bundle_agent_clis.py`, `feature/agents/src/main/kotlin/id/narutama/devkit/feature/agents/AgentsManagerScreen.kt`.
  - **Acceptance criteria:** Agen CLI yang mendukung MCP dapat memanggil tool `narutama.get_build_diagnostics` dan `narutama.get_logcat_errors` secara aman dengan redaksi secret aktif.

- [x] **Task 4.4 [S] — Bilingual Localization (EN + ID) & Anti-Slop UI Copy Audit (`BRD-05`, `MUX-08`)**
  - **Deskripsi:** Ekstrak seluruh string UI yang masih hardcoded ke resource string terstruktur, sediakan terjemahan Bahasa Indonesia (`values-in/strings.xml`) yang natural bagi developer, dan audit semua empty/error state terhadap aturan `antislop`.
  - **File terkait:** `app/src/main/res/values/strings.xml`, `app/src/main/res/values-in/strings.xml`, `feature/*/src/main/kotlin/**`.
  - **Acceptance criteria:** Pergantian bahasa per aplikasi di Android 13+ (*Per-App Language Preferences*) mengganti bahasa UI antara English dan Bahasa Indonesia tanpa memotong layout.

#### Checkpoint 4 (End of Phase 4 / v1.3)
- [ ] Uji aksesibilitas TalkBack, skala font 200%, mode DeX keyboard-only, dan audit copywriting lulus tanpa dead controls.

---

### Phase 5: Code Intelligence, Visual Previews & W^X Modular Tooling Packs (Target v2.0)

- [x] **Task 5.1 [M] — Project-Wide Symbol Index, `libs.versions.toml` Inspector & Out-of-Process Lightweight LSP (`IDE-08`)**
  - **Deskripsi:** Bangun indeks simbol lintas file berbasis Tree-sitter untuk *Go to Definition* instan dan autocomplete `R.*` / Version Catalog pada semua perangkat, ditambah proses pendamping LSP ringan (dibatasi heap <= 512 MiB, auto-pause saat Gradle build aktif) untuk perangkat RAM >= 8 GB.
  - **File terkait:** `core/editor/**`, `core/runtime-termux/src/main/kotlin/id/narutama/devkit/core/runtimetermux/lsp/**`.
  - **Acceptance criteria:** *Go to Definition* antar file Kotlin bekerja < 100 ms; proses LSP otomatis ditangguhkan saat build dimulai agar tidak memicu OOM.

- [x] **Task 5.2 [M] — VectorDrawable, XML Layout & Static `@Preview` Inspector (`IDE-09`)**
  - **Deskripsi:** Tambahkan tab split *Code | Preview* saat membuka file `res/drawable/*.xml` (render SVG/VectorDrawable langsung di Compose), pratinjau hierarki dasar `res/layout/*.xml`, dan penampil hasil render `@Preview` Compose.
  - **File terkait:** `core/editor/**`, `feature/workspace/**`.
  - **Acceptance criteria:** Mengedit path warna/koordinat pada `res/drawable/*.xml` langsung memperbarui pratinjau visual secara real-time di sebelah kode.

- [x] **Task 5.3 [M] — W^X-Compliant Signed Companion Tooling Pack Architecture (`RT-08`)**
  - **Deskripsi:** Implementasikan penemuan paket pendamping (`id.narutama.devkit.pack.agents`, `id.narutama.devkit.pack.jdk21`) dengan verifikasi sertifikat penandatangan SHA-256 yang identik, sehingga Narutama dapat mengeksekusi binary ELF 16 KB-aligned langsung dari `nativeLibraryDir` APK pack pendamping tanpa melanggar SELinux Android 15/16.
  - **File terkait:** `core/security/**`, `app/src/main/kotlin/id/narutama/devkit/EmbeddedRuntime.kt`, `feature/environment/**`, `feature/agents/**`.
  - **Acceptance criteria:** Pembaruan versi CLI agen cukup dengan menginstal APK *Agent Pack* berukuran kecil (~25–40 MiB) tanpa menyentuh atau mengekstrak ulang APK studio utama maupun workspace proyek.

#### Checkpoint 5 (v2.0 Release Gate)
- [ ] Seluruh matriks perangkat (S23 Ultra Phone + DeX, perangkat 6 GB RAM boundary, dan kernel Android 15/16 16 KB page size) lulus uji regresi penuh, SBOM, audit lisensi, dan SLO performa.

---

## 14. References

### Official Platform & Standards
- Android 10+ W^X Executable Restrictions: https://developer.android.com/about/versions/10/behavior-changes-10#execute-permission
- Android 15/16 16 KB Page Size Compatibility: https://developer.android.com/guide/practices/page-sizes
- Android 15+ Foreground Service Restrictions: https://developer.android.com/develop/background-work/services/fgs/timeout
- Android Per-App Language Preferences: https://developer.android.com/guide/topics/resources/app-languages
- Google Play Device and Network Abuse Policy: https://support.google.com/googleplay/android-developer/answer/16559646
- Agent Client Protocol (ACP) Specification: https://agentclientprotocol.com

### Open-Source GitHub References & Benchmarks
- AndroidIDE (On-device Gradle Tooling API & LSP): https://github.com/AndroidIDEOfficial/AndroidIDE
- Rosemoe `sora-editor` & Tree-sitter Android: https://github.com/Rosemoe/sora-editor
- `libadb-android` (On-device Wireless Debugging client): https://github.com/MuntashirAkon/libadb-android
- Shizuku (Localhost Wireless ADB architecture): https://github.com/RikkaApps/Shizuku
- Ghostty Terminal & Synchronized Output (DEC Mode 2026): https://github.com/ghostty-org/ghostty
- Zed Editor (Multi-buffer AI diff & ACP): https://github.com/zed-industries/zed
- Blink Shell (Mobile terminal modifier & gesture UX): https://github.com/blinksh/blink
- ARM64 AI CLI Android Packaging: https://github.com/wallentx/antigravity-cli-termux ; https://github.com/wallentx/codex-termux ; https://github.com/ferrumclaudepilgrim/claude-code-android

### Design Engineering & DevTool Branding Literature
- Evil Martians — *Developer Tools UI & Branding Principles* & *Martian Mono*: https://evilmartians.com/chronicles
- Emil Kowalski — *Animations & Micro-Interactions Craft*: https://emilkowal.ski
- Rauno Freiberg — *Interaction Design & Interface Details*: https://rauno.me
- Plus Jakarta Sans (OFL Open-Source Typeface): https://github.com/tokotype/PlusJakartaSans
- JetBrains Mono (OFL Open-Source Code Typeface): https://github.com/JetBrains/JetBrainsMono
