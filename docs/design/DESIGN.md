# Narutama — Obsidian Forge v3 Design System (`DESIGN.md`)

> **Quiet Precision for Mobile & DeX Android Engineering.**

## 1. Brand Identity & Design Dials
- **Product Name:** `Narutama` (Launcher label: `Narutama`; Studio title: `Narutama Android DevKit`).
- **Character:** Nusantara-rooted precision engineering. High information density without clutter, calm authority, zero generic AI-slop decoration.
- **Liveliness Dials (`antislop` calibrated):**
  - `ENERGY 1` (Calm, Linear/Zed-grade studio focus — the code and terminal output are the hero, never chrome)
  - `RHYTHM 2` (Consistent studio surfaces with clear visual hierarchy between workspace canvas, panels, and primary actions)
  - `MOTION 1` (Fast 120–180 ms state transitions, subtle `0.98` tactile press feedback, calibrated Android haptics, strict `prefers-reduced-motion` / animator-scale compliance)

## 2. Typography Pairing (Bundled OFL-1.1)
| Role | Font Family | Weights Bundled | Purpose |
|---|---|---|---|
| **UI / Display / Labels** | **Plus Jakarta Sans** (`NarutamaSansFont`) | Regular (400), Medium (500), SemiBold (600), Bold (700) | Indonesian-origin geometric grotesque with crisp legibility on dense 360dp phone and 1280dp DeX surfaces. |
| **Code / Terminal / Hashes / Telemetry** | **JetBrains Mono** (`NarutamaMonoFont`) | Regular (400), Medium (500), Bold (700) | High x-height for small mobile screens, exact box-drawing metrics for AI CLI TUIs (`agy`, `claude`, `codex`), and clear zero/O/1/l distinction. |

## 3. Disciplined Semantic Color System (WCAG AA >= 4.5:1)
Chromatic hues are strictly reserved for **operational signals**, never decorative gradients or glows:

| Token | Obsidian Forge (Dark) | AMOLED Midnight | Daylight Studio (Light) | Semantic Purpose |
|---|---|---|---|---|
| `canvasBg` | `#0A0D12` | `#000000` | `#F5F7FB` | Primary studio canvas behind editor and terminal |
| `panelBg` | `#11161F` | `#080B10` | `#FFFFFF` | Navigation rails, toolbars, side docks |
| `elevatedCardBg` | `#161C27` | `#0E131C` | `#FFFFFF` | Cards, dialogs, interactive chips |
| `hairlineBorder` | `#222C3D` | `#1B2330` | `#D7E0EC` | 1.dp structural dividers (replaces blurry shadows) |
| `cyanFocus` | `#38BDF8` | `#38BDF8` | `#0284C7` | Active focus, primary cursor, current search match, active modifier latch |
| `emeraldVerified` | `#10B981` | `#10B981` | `#059669` | Trusted workspace, `Run`, verified APK signature, Git `+` additions |
| `amberWarning` | `#F59E0B` | `#F59E0B` | `#D97706` | Untrusted read-only state, dirty dot `●`, HTTP `412` conflict, low RAM/thermal |
| `coralError` | `#F43F5E` | `#F43F5E` | `#E11D48` | Failed Gradle build, `Cancel/Stop`, destructive delete, Git `-` deletions |
| `violetGit` | `#A78BFA` | `#A78BFA` | `#7C3AED` | Git branch pills, commit hashes, checkpoint refs, diff `@@` headers |

## 4. Micro-Interaction & Haptic Standards
- **Touch Targets:** Minimum `44.dp` interactive hit area on mobile touch screens (`32–36.dp` compact chrome on Samsung DeX with pointer).
- **Press Feedback:** Subtle `0.98f` scale over `90 ms` on tactile primary controls; zero bounce or `scale(0)`.
- **Haptics (`NarutamaHaptics`, togglable in Settings):**
  - `TICK`: Modifier key latch/lock, terminal cursor scrub step, split-pane 50% snap detent.
  - `CONFIRM`: Build succeeded, Git commit succeeded, APK staged.
  - `REJECT`: Build failed, HTTP 412 conflict, untrusted execution blocked.
- **Honest UI States:** Every data surface must handle **Loading**, **Empty**, and **Error** states with actionable recovery buttons.
