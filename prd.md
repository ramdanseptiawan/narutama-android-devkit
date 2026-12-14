# Narutama Android DevKit — Product Requirements Document

> **AI-Powered Android Development, on Android.**

> Implementation update. The app opens Projects and uses the bundled Standalone runtime for builds. The Termux Companion and Sandbox requirements below describe the original proposal.

| Metadata | Value |
|---|---|
| Version | 1.0 draft |
| Date | 2026-12-11 |
| Status | Proposed; not implemented or device-tested |
| Product | Narutama Android DevKit |
| Platform | Android ARM64, no root |
| Initial device | Samsung Galaxy S23 Ultra |
| Companion document | [architecture.md](architecture.md) |

## 1. Executive summary

Narutama Android DevKit adalah mobile IDE yang memungkinkan developer membuat, membuka, mengedit, melakukan build, dan menguji aplikasi Android pada perangkat Android itu sendiri. Pengguna dapat membuka terminal interaktif biasa atau memilih Codex CLI, Claude Code, Google Antigravity CLI (`agy`), dan kemudian OpenCode. Agent bekerja terhadap source code lokal, menjalankan build Gradle, dan membantu memperbaiki error sesuai persetujuan pengguna.

Produk utama berupa APK Kotlin/Jetpack Compose. Pada MVP, Termux adalah runtime terpisah yang diinstal dan diotorisasi pengguna. Embedded AI terminal menjadi target MVP setelah bridge PTY tervalidasi; fallback yang jujur adalah membuka sesi di Termux. Standalone APK dengan runtime internal adalah target R&D, bukan janji MVP. Tidak diperlukan root pada jalur yang didukung. Build APK lokal tidak membutuhkan server Narutama; AI cloud, unduhan paket, dan operasi remote Git memerlukan jaringan.

## 2. Problem statement

- Developer mobile sulit melakukan perubahan cepat ketika jauh dari laptop.
- Build tools resmi Android tidak seluruhnya tersedia untuk host Android ARM64; aapt2 dan executable native lain dapat gagal walaupun Gradle berjalan.
- Setup manual Termux, JDK, SDK, Gradle dan AI CLI memerlukan pengetahuan teknis dan mudah rusak ketika versi berubah.
- AI coding terminal, editor, Git, build log dan instalasi hasil build biasanya tersebar di beberapa aplikasi.
- IDE desktop yang diakses via SSH atau cloud memerlukan komputer/server tambahan dan koneksi stabil.

## 3. Vision, goals, non-goals

### Goals

1. Pengalaman development lokal yang praktis pada perangkat ARM64 tanpa root.
2. Onboarding berbasis diagnosis, guided setup, dan repair dengan versi toolchain yang terkontrol.
3. Satu workspace yang digunakan editor, Git, Gradle dan AI agent.
4. AI CLI multi-provider yang autentikasinya tetap milik pengguna (BYOA/BYOK), bukan layanan proxy Narutama.
5. Build APK debug yang dapat diverifikasi dan diinstal dengan persetujuan Android; AAB/release signing pada tahap berikutnya.
6. Transparansi: kemampuan setiap runtime/agent, proses berjalan, biaya eksternal, log, error, izin, serta perubahan file terlihat pengguna.
7. Bisa dipakai dengan Samsung DeX, keyboard fisik dan layar tablet melalui adaptive layout.

### Non-goals MVP

- Menggantikan seluruh fitur Android Studio: emulator, visual layout designer, profiler lengkap, debugger JDWP penuh, indexing Kotlin semantic penuh.
- Menjamin semua project, AGP/Gradle/SDK, NDK/C++, Flutter, React Native, KMP atau semua perangkat kompatibel.
- Menjalankan model Codex/Claude/Antigravity secara offline atau memberikan akses AI gratis/tanpa limit.
- Root, perubahan SELinux, bypass sandbox OS, instalasi APK diam-diam, atau pengambilan kredensial provider.
- Cloud IDE, remote collaboration, marketplace plugin, hosting project, dan backend wajib.
- Standalone modern-target APK yang mengeksekusi binary hasil unduhan dari app-private writable directory tanpa solusi OS yang sah.

## 4. Target market dan persona

| Persona | Kebutuhan | Job to be done |
|---|---|---|
| Android developer profesional | Hotfix saat bepergian | Clone, edit, build, install, commit dari ponsel |
| Developer independen | Prototyping produk cepat | Prompt AI, review diff, build APK |
| Pelajar/mahasiswa | Belajar tanpa laptop | Membuat project template dan melihat hasil |
| Pengguna DeX/tablet | Desktop-like workflow | Editor dan terminal berdampingan |
| Power user Termux | Mengurangi setup manual | Kelola SDK, agent dan environment yang reproducible |

Beachhead: developer Kotlin/Java yang sudah memahami Git dan Gradle serta memiliki perangkat ARM64 dengan RAM minimal kandidat 6 GB. S23 Ultra menjadi reference device; perlu merekam varian RAM, OS/One UI, versi Termux dan patch keamanan aktual pada pengujian.

## 5. Product principles

- Local-first: project, history dan artefak berada di perangkat; tidak ada upload source oleh Narutama secara default.
- No root: seluruh flow yang diklaim supported harus berhasil tanpa privileged command.
- User control: build, login, pengiriman context ke provider, operasi destructive, push dan signing dikendalikan pengguna; jangan klaim kontrol yang tidak dapat ditegakkan pada CLI pihak ketiga.
- Honest compatibility: label `Verified`, `Experimental`, `Unavailable`, `Broken` berdasarkan hasil tes versi/perangkat, bukan asumsi.
- Repairable: pin versi, health check, rollback bila memungkinkan, export dan diagnosis.
- Privacy by default: telemetri off; tidak menyimpan token/keystroke secara otomatis; jelaskan bahwa provider AI dapat menerima source dan prompt sesuai konfigurasi agent.

## 6. Product scope dan release stages

| Stage | Scope | Exit gate |
|---|---|---|
| V0.0 Feasibility | CLI installer, fixture Java/XML dan Kotlin/Compose; tes `codex`, `claude`, `agy` satu per satu | Build + install tanpa root dan agent smoke test terdokumentasi |
| V0.1 Internal alpha | APK companion, diagnosis, workspace, Git clone, build job, export APK, buka terminal Termux | End-to-end dari clean install; recovery setelah app restart |
| V0.2 MVP beta | Embedded PTY melalui bridge tervalidasi, editor ringan, AI agent manager, prompt/session, diff, build console, cancel | Gate PTY dan auth lulus; minimal satu AI provider verified untuk beta; ketiga provider target kelulusan GA |
| V0.3 GA | Ketiga CLI utama verified pada reference matrix, onboarding repair, update registry, signing/AAB opsional, DeX dasar | Security review, lisensi, benchmark, distribusi yang sesuai kebijakan |
| V0.4 Productivity | OpenCode, multi-session, diagnosis build, safe auto-fix terbatas, SDK tambahan, DeX lengkap | Reliability dan usability targets tercapai |
| V1.0 R&D | Standalone runtime atau companion runtime terkelola | Eksekusi sah pada target SDK modern, lisensi dan distribusi lulus; jika gagal tetap companion |

Jika satu agent gagal, jangan menyembunyikan keterbatasan: tampilkan status eksperimental atau unavailable. Jangan mengklaim full GA tiga agent sampai lolos matriks.

## 7. User experience

### 7.1 Information architecture

- Home: environment status, project terakhir, storage, shortcut New/Clone/Open/Build.
- Projects: list, create template, import ZIP/folder, clone HTTPS, rename display name, export/remove.
- Workspace: file tree, editor tabs, Git changes, Build, Terminal, AI Agent selector.
- Environment: SDK/JDK/Gradle profiles, installed agents, health check, install/update/repair.
- Build center: task, progress, raw log, parsed diagnostics, cancel, retry, artifacts.
- Settings: tema, font, terminal keyboard, resource budget, privacy, diagnostics export, runtime connection, licenses.

### 7.2 Layout

Phone portrait: editor/terminal/build sebagai tab, keyboard-aware resize, tombol akses Esc/Ctrl/Tab/arrows. Tablet/DeX: navigation rail, file tree kiri, editor tengah, terminal/build panel bawah atau kanan, adjustable split. Shortcut Ctrl+S, Ctrl+P, Ctrl+Shift+B (build), Ctrl+` (terminal), dengan pengecualian ketika terminal membutuhkan input tersebut. Tidak mengandalkan gesture tunggal untuk fungsi kritis.

### 7.3 Primary journeys

**First run:** Check ABI/OS/RAM/storage → jelaskan Termux dan command access → install/open Termux dari sumber tepercaya → jalankan bootstrap yang direview → pairing → install profile → doctor → sample build → buka Home.

**Existing project:** Clone/import → tampilkan repository trust warning → scan wrapper/AGP/SDK tanpa mengeksekusi project → pilih compatibility profile → open editor → Build Debug → tampilkan output → export/install dengan system UI.

**AI workflow:** Pilih agent → cek kompatibilitas → install dengan consent → login melalui flow resmi provider → buka PTY pada project → prompt → lihat tool approval provider dan perubahan Git → build → review hasil → commit secara eksplisit.

**Recovery:** Build/agent mati atau bridge putus → status `Interrupted` atau reconnect → tampilkan log terakhir → doctor/retry → jangan mengulang perintah side-effect otomatis.

## 8. Functional requirements

Priority: P0 = MVP beta; P1 = GA/productivity; P2 = future. P0 embedded terminal tetap bergantung pada feasibility gate; fallback Termux dipublikasikan sebagai alpha, bukan dipasarkan sebagai embedded terminal penuh.

### 8.1 Runtime dan onboarding

| ID | Priority | Requirement / acceptance criteria |
|---|---|---|
| ENV-01 | P0 | Detect ARM64, Android version, available storage/memory; unsupported ABI diberi alasan, tidak memulai instalasi. |
| ENV-02 | P0 | Guided Termux installation and permissions; izin RUN_COMMAND dan allow-external-apps diperiksa; denial tidak crash. |
| ENV-03 | P0 | Installer memperlihatkan paket, versi, sumber, estimasi ruang, checksum/provenance; user approve sebelum eksekusi. |
| ENV-04 | P0 | Install/doctor JDK, Gradle support, SDK platform/build-tools, ARM64 AAPT2, Git; setiap step berstatus jelas dan idempotent. |
| ENV-05 | P0 | Doctor menguji executable benar-benar berjalan, bukan hanya keberadaan file; hasil diagnosa dapat diexport dengan redaction. |
| ENV-06 | P0 | Resume setelah network disconnect atau app restart; staged download tidak dinyatakan installed sebelum health check. |
| ENV-07 | P1 | Kelola beberapa profile SDK/JDK/AGP; kompatibilitas dinyatakan per profile dan bisa rollback jika artefak tersedia. |
| ENV-08 | P1 | Update/repair tool tanpa menghapus project atau credential; reset environment memiliki konfirmasi dan pilihan backup. |

### 8.2 Project dan editor

| ID | Priority | Requirement / acceptance criteria |
|---|---|---|
| PRJ-01 | P0 | Buat template Java/XML dan Kotlin/Compose dengan package name tervalidasi; fixture build sukses pada reference profile. |
| PRJ-02 | P0 | Git clone HTTPS, import ZIP via SAF, import folder melalui SAF/copy; cegah zip slip, symlink escape dan archive bomb. |
| PRJ-03 | P0 | Workspace canonical di runtime; app, AI dan build melihat file yang sama; tidak ada sync dua arah tersembunyi. |
| PRJ-04 | P0 | File tree, create/rename/delete, search by name, open text, edit, save, undo/redo, syntax highlight Kotlin/Java/XML/Gradle/JSON/Markdown. |
| PRJ-05 | P0 | Konflik perubahan eksternal terdeteksi dengan revision/hash; user pilih reload, save as atau overwrite eksplisit. |
| PRJ-06 | P0 | Export project ZIP/individual file lewat SAF tanpa cache, secret dan signing key secara default; opsi include ditandai. |
| PRJ-07 | P1 | Search in files, replace preview, multi-tab recovery, configurable editor font and indentation; file besar dibatasi. |
| PRJ-08 | P2 | LSP, semantic completion, refactoring, symbol index, Kotlin analysis. |

### 8.3 Build dan artifact

| ID | Priority | Requirement / acceptance criteria |
|---|---|---|
| BLD-01 | P0 | Scan project configuration; wrapper/AGP/JDK/SDK mismatch menghasilkan actionable warning. |
| BLD-02 | P0 | Run Gradle wrapper atau approved profile: `assembleDebug`, `clean`, `test` sesuai project; task dipilih dari daftar atau explicit terminal. |
| BLD-03 | P0 | Set AAPT2 ARM64 override tanpa merusak tracked project config; capture exit code, timestamp dan log streaming. |
| BLD-04 | P0 | Satu managed build aktif per workspace, global concurrency default 1; cancel/timeout, bounded logs dan status dapat dipulihkan. |
| BLD-05 | P0 | Parse error umum: AAPT2 architecture, JDK mismatch, OOM, SDK missing, dependency network, disk full; raw log tetap tersedia. |
| BLD-06 | P0 | Artifact dari build yang berhasil: path, size, SHA-256, variant; verifikasi file bukan output lama yang tidak terkait. |
| BLD-07 | P0 | Export APK atau handoff ke package installer system dengan persetujuan; AAB bukan file installable langsung. |
| BLD-08 | P1 | `bundleRelease`, flavor/variant picker, release signing yang aman, APK signature verification, keystore import/export manual. |
| BLD-09 | P1 | Offline mode setelah semua dependencies tersedia; tampilkan cache miss, tidak berjanji semua project bisa offline. |
| BLD-10 | P1 | Logcat melalui supported ADB pairing atau user export; akses log aplikasi lain bukan izin default. |

### 8.4 AI agent dan terminal

| ID | Priority | Requirement / acceptance criteria |
|---|---|---|
| AI-01 | P0 | Agent cards: Codex, Claude Code, Antigravity (`agy`) dengan version, runtime, status, install source, account requirements. |
| AI-02 | P0 | Install/update/uninstall per agent setelah approval; pinned manifest, source verification, rollback jika tersedia; jangan auto-install port tidak tepercaya. |
| AI-03 | P0 | Login via official supported flow masing-masing provider; user memasukkan key di CLI atau UI aman; Narutama tidak mengekstrak session credential. |
| AI-04 | P0 | Start agent di canonical project cwd; ordinary shell juga tersedia; terminal fallback ke Termux saat bridge belum compatible. |
| AI-05 | P0 | Embedded terminal yang lulus PTY test: input dua arah, ANSI, full-screen TUI, Unicode, resize, Ctrl+C, Esc, paste, soft keyboard, reconnect. |
| AI-06 | P0 | Stop agent, tampilkan status exit/disconnected; jangan menyamakan disconnect dengan terminated. |
| AI-07 | P0 | Tampilkan bahwa agent memiliki akses sesuai runtime/UID dan dapat mengirim source ke provider; user review Git diff setelah perubahan. |
| AI-08 | P0 | Jika sandbox/approval agent tidak didukung, tandai unsupported/experimental; tidak otomatis menjalankan mode unrestricted. |
| AI-09 | P1 | Multi-session (default max 2), session restore bila proses hidup, provider-specific session resume jika didukung. |
| AI-10 | P1 | Send build diagnostic ke agent setelah preview/redaction dan persetujuan; cap jumlah iterasi auto-fix default 2 dan stop jika error berulang. |
| AI-11 | P1 | OpenCode adapter dan provider chooser, tanpa proxy credential Narutama. |
| AI-12 | P2 | Structured agent events/API jika tersedia resmi; MCP opt-in per server dengan review capability, bukan mandatory. |

AI terminal bukan chatbot generik. Agent adalah proses CLI sungguhan dengan akses workspace, output terminal, dan approval sesuai kemampuan agent. UI tidak boleh mengklaim bisa mengintersep semua command yang agent jalankan. Managed build lock/approval tidak membatasi command yang dijalankan langsung dari shell dengan UID yang sama.

### 8.5 Git, diagnostics, settings

| ID | Priority | Requirement / acceptance criteria |
|---|---|---|
| GIT-01 | P0 | Git status, diff, branch display, clone; output path/filename aman. |
| GIT-02 | P1 | Stage, commit, branch, pull/push dengan user action dan conflict handling; tidak auto-push. |
| SEC-01 | P0 | Per-project trust prompt sebelum Gradle execution atau agent; untrusted source dapat dibuka read-only. |
| SEC-02 | P0 | No credential telemetry, logs/export sanitized, explicit revoke/disconnect, no root requirement. |
| SYS-01 | P0 | Storage/thermal warning, resource budget, cancellation, lifecycle recovery, visible progress. |
| SYS-02 | P0 | Accessibility label, dark/light theme, font scaling, keyboard navigation. |
| SYS-03 | P1 | DeX multi-window layout, shortcut, mouse and external keyboard; smoke test rotate/resize. |
| SYS-04 | P1 | Local backup/export metadata without credential; diagnostics opt-in. |

## 9. Compatibility policy

Reference project profile kandidat: JDK 17, AGP 8.7.3, Gradle wrapper 8.9, compileSdk 35, build-tools 35.0.0, AAPT2 ARM64 tervalidasi. JDK 21 dan Gradle 8.10.2 adalah secondary candidates setelah uji wrapper/AGP. Ini bukan versi terbaru atau target SDK distribusi aplikasi DevKit. AGP 8.7 official compatibility: Gradle 8.9, JDK 17, API maksimum 35. APK DevKit sendiri menggunakan target SDK sesuai channel distribusi dan aturan saat rilis.

| Capability | Initial policy |
|---|---|
| Java/XML, Kotlin/XML, Kotlin/Compose | Target verified pada fixtures kecil |
| Retrofit, Room, Hilt/KSP | Candidate, smoke test per dependency version |
| Existing multi-module, Realm | Experimental; native processors/plugin perlu uji |
| AGP 9.x, SDK 36+, NDK/CMake | Not supported until separately verified |
| Codex CLI | Candidate via audited community port/official binary compatibility |
| Claude Code | Candidate via compatible native loader atau separate proot fallback |
| Antigravity CLI | Candidate via community compatibility layer; no root paths only |
| OpenCode | P1 candidate |
| Android 12+ ARM64, RAM ≥6 GB | Proposed minimum; S23 Ultra first certification |
| RAM ≥8 GB, free space ≥15 GB | Recommended initial target; actual requirements measured |

Do not mark any row verified before real-device test. User may manually use an unsupported profile via terminal after warning, but support commitment is limited.

## 10. Non-functional requirements and SLO candidates

All numbers below are engineering targets, not measurements.

| ID | Target |
|---|---|
| NFR-01 | UI home usable <2s warm launch p95 on reference device; no disk/network on main thread. |
| NFR-02 | Terminal input-to-render p95 <100 ms for local shell under normal load; test large output separately. |
| NFR-03 | Sample Compose warm build median <60s, cold build after dependency provisioning <5 min; record actual results, revise targets if necessary. |
| NFR-04 | At least 9/10 successful clean-fixture build runs per certified profile; GA aim ≥95% across 30 runs. |
| NFR-05 | APK UI memory target <250 MB PSS excluding Termux/Gradle/agent; Gradle initial heap 2 GB, workers 2. |
| NFR-06 | No silent corruption on process kill, disconnect, insufficient disk, rotation, concurrent external edit. |
| NFR-07 | No plaintext secret in Room, analytics, exported diagnostics or default logs; provider-owned credential files excluded from support bundles. |
| NFR-08 | No internet-facing listener in default configuration; authenticated local IPC only; no root. |
| NFR-09 | Build logs capped default 20 MiB/job, total 200 MiB; terminal scrollback 10k lines configurable. |
| NFR-10 | Accessibility: TalkBack labels, touch targets, font scale 200%, contrast, keyboard focus. |

## 11. Security, privacy and distribution requirements

- Treat cloned repositories, Gradle plugins, wrapper JAR, AI prompts, agent output and downloaded binaries as untrusted inputs. Require trust review before execution; Gradle build runs arbitrary project code.
- Use verified upstream release/checksum where available; hash alone from same untrusted source is not authenticity. Independently review community patches, publish provenance, pin versions; reject mismatches.
- Local runtime shares Termux UID; no hard per-project isolation. PRoot is a compatibility layer, not a security sandbox. Do not market agent permissions as enforcement by Narutama unless actually implemented and tested.
- Provider OAuth/API credentials remain provider-owned; no token scraping or automated reuse outside provider terms. Keystore and signing keys separately protected; release signing explicit.
- No telemetry by default. Local-only analytics optional; support bundles show preview and remove secrets. AI inference transfers data directly to the configured provider under its terms.
- APK initially distributed via signed GitHub releases/direct installation, not a promise of Play Store listing. Review Google Play executable download, install-package, foreground service and target API rules before submitting. Do not evade platform restrictions.
- Termux GPLv3 and dependency-specific licenses require legal review before bundling/forking. Keep companion approach and independently implemented bridge until review. Agent binary redistribution only with clear rights; prefer user-directed upstream acquisition and audited patches.

## 12. Business model and product metrics

Hypothesis: core build/terminal and basic IDE free; paid Pro could offer additional templates, advanced UI/workspace management, diagnostics and convenience features. No monetization requirement for MVP, no lock-in of project export, no subscription promise. AI usage is billed by user provider; Narutama does not include token allowance by default. Optional remote runner separate future product.

North star: weekly users completing at least one local successful build (measure only via opt-in or consented beta tests). Funnel: setup started → environment healthy → project opened → first build success → artifact installed/exported → first AI task with reviewed diff. Additional metrics: setup conversion, median time to first build (target ≤20 min excluding slow network and manual provider login), build success by certified profile, AI startup success, crash-free beta sessions ≥99%, repair success, cancellation latency, support tickets by tool/version. Avoid collecting prompt, source, repository URL or secrets. No invented market size or revenue forecasts.

## 13. Backlog and milestone gates

| Epic | Deliverable | Dependencies |
|---|---|---|
| E0 Feasibility | Device inventory, native build, agent startup/auth/tool-use, external Termux handoff | S23 Ultra and clean Termux |
| E1 Runtime | Bootstrap, signed registry, doctor, pairing and cancellation | E0 |
| E2 Project | Canonical filesystem bridge, import/export, editor conflicts | E1 |
| E3 Build | Job state, wrapper profile, logs, artifacts and install UI | E1/E2 |
| E4 AI Terminal | PTY bridge, renderer, login and adapters | E0/E1, security review |
| E5 UX/Quality | Recovery, accessibility, DeX, performance and docs | E2/E3/E4 |
| E6 Distribution | Signed release, SBOM, policy and license review | E5 |
| E7 Standalone research | Modern OS execution design, license, packaging POC | E0 and independent gate |

No calendar estimate is assumed. Release based on gates, not dates.

## 14. Acceptance test / Definition of Done

1. On clean unrooted S23 Ultra, guided setup installs a verified toolchain; deny permission, retry, reinstall and corrupt download cases handled.
2. Create Java/XML and Kotlin/Compose template, build debug APK, validate signature/hash and install with user interaction; launch installed app.
3. Clone an approved existing project, edit, save, build, export; Git diff matches actual canonical files.
4. For each CLI claimed verified: version, login with test account, PTY rendering/resize/input, read and edit fixture, run build, cancel, restart, explicit logout. Record upstream version, port commit, ABI/OS, result, limitations. Never log secrets.
5. Interrupt network, kill UI, kill runtime, fill disk, revoke permissions, rotate, lock screen, test Android background behavior and recover without silently rerunning work.
6. Verify malicious archive paths, symlink traversal, unauthenticated bridge, replay, command injection, token redaction, stale artifact, concurrent edit, untrusted Gradle and blocked/experimental agent safety.
7. Complete dependency inventory, SBOM, checksums, release signing, license notices, known issues and support matrix.
8. Complete reference test matrix and meet published performance/reliability targets or explicitly narrow support and revise SLOs.

## 15. Open decisions and blockers

- Select exact Termux channel, toolchain builds and version pins based on real-device testing; availability is not guaranteed.
- Confirm native port/loader for each agent, provider authentication and required approvals; no root or security bypass as workaround.
- Choose embedded terminal renderer license and confirm local bridge security and Android lifecycle compatibility.
- Decide whether release signing ships in GA or later; determine supported release policy and target SDK then.
- Validate Play Store eligibility and business licensing before bundling/distributing executable content.
- Standalone runtime may prove infeasible under modern Android restrictions; fallback companion model is valid product.

## 16. References

- Termux RUN_COMMAND: https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent
- Android executable restrictions: https://developer.android.com/about/versions/10/behavior-changes-10#execute-permission
- AGP 8.7 compatibility: https://developer.android.com/build/releases/agp-8-7-0-release-notes
- Termux license: https://github.com/termux/termux-app/blob/master/LICENSE.md
- Google Play Device and Network Abuse: https://support.google.com/googleplay/android-developer/answer/16559646
- Community candidates (not endorsements): https://github.com/SunIsAlex/codex-termux ; https://github.com/Aarstad/codex-termux ; https://github.com/Aarstad/claude-code-termux-musl ; https://github.com/Aarstad/agy-termux-musl
