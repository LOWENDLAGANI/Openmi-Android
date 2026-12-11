# Openmi Android (`com.minetallest.openmi`)

Native Android AI coding assistant with **Material 3 Expressive UI**, **embedded Termux Linux** (always-auto-run AI command execution), and live **Supabase** integration connected directly to the **Openmi Cloud** backend.

Licensed under **GNU GPL-3.0**.

---

## Features

- **Material 3 Expressive UI**:
  - 14 tuned Openmi palettes + OKLCH **Palette Maker** + Material You dynamic color
  - **Light, Dusk, Dark, and pure OLED** modes
  - Expressive spring motion (`MotionScheme.expressive()`), press-squash cards, segmented groups (`20dp` outer / `4dp` inner / `2dp` gap), floating pill dock, wavy progress indicators, and Material Symbols
- **Autonomous AI Coding Assistant (Always Auto-Run)**:
  - Streaming SSE chat connected to Openmi's `/functions/v1/chat` Edge Function
  - Automatically runs shell commands (`run_command`, background jobs `read_task_output`), file operations (`read_file`, `write_file`, `edit_file`, `delete_file`, `move_file`, `list_dir`, `grep`, `glob`), checklists (`todo_write`), memory (`memory_write`), and `web_fetch` right inside embedded Termux
  - Multi-provider & custom OpenAI-compatible endpoints (OpenRouter, OpenAI, Google Gemini, Anthropic, DeepSeek, Groq, Custom) manageable both by Admin and user BYOK
- **Embedded Termux Linux (`com.minetallest.openmi`)**:
  - Vendored open-source `:terminal-emulator` (`libtermux.so` JNI PTY) and `:terminal-view` modules
  - Foreground `OpenmiTerminalService` with multi-session tabs, touch extra-keys bar, font zoom, and CPU WakeLock
  - Custom `com.minetallest.openmi` bootstrap built via GitHub Actions (`build-bootstrap.yml`)
- **Tokens, Bundles & SociaBuzz**:
  - New accounts receive a **one-time 1,000,000 free starter token grant** (never expires)
  - 15-day (25M) and 30-day (50M / 200M Ultra) token bundles stack and are consumed **FIFO** (expiring bundles first, free 1M preserved last)
  - Built-in **SociaBuzz** `OM-XXXXXX` checkout flow + Coin redemption + manual admin grants
- **In-App Admin Panel (inside the About screen)**:
  - Dashboard (users, active subscriptions, total tokens consumed, MYR revenue, pending SociaBuzz/manual payment approval)
  - User management (search, ban/unban, manual token grants/deductions, 30-day bundle pass grants/revokes)
  - Plans & limits editor (1M starter amount, 25M/50M/200M bundle quotas, prices, SociaBuzz URL, max tool steps)
  - AI Providers & Models editor (global + per-model custom base URLs, server-side API keys, default model, system prompt override)
  - Live in-app Announcements / Notices

---

## Read-only sub-agents (explore)

When the model calls `spawn_agent`, Openmi runs a headless `explore` sub-agent with a fresh history and a read-only tool allowlist (`read_file`, `list_dir`, `grep`, `glob`, `web_fetch`). Up to 5 sub-agents run in parallel per turn, each with capped tool output and history, and a tool-free final summary if it runs out of budget. The model may pass an optional `context` string. Only the final summary returns to the main agent. Sub-agents can be turned off in Settings (each child request is billed). `worker` sub-agents and nested spawns are refused on Android.

## Building Locally

Requires **JDK 21** and Android SDK (API 37 + NDK `28.2.13676358`).

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

Optional overrides in `local.properties`:
```properties
OPENMI_SUPABASE_URL=https://umjlmqeghfrfpduhkits.supabase.co
OPENMI_SUPABASE_KEY=sb_publishable_...
OPENMI_BOOTSTRAP_REPO=LOWENDLAGANI/Openmi-Android
OPENMI_BOOTSTRAP_TAG=bootstrap-latest
```

---

## Setup Checklist

### 1. Supabase Auth Redirect URL (Google & GitHub OAuth with PKCE)
Openmi-Android uses OAuth 2.0 **PKCE (S256)** with `state` verification. In **Supabase Dashboard → Authentication → URL Configuration → Redirect URLs**, add:
```text
openmi://auth-callback
```

### 2. Shared Openmi Cloud Backend (`LOWENDLAGANI/Openmi-cli`)
All Supabase database migrations and shared Edge Functions (`payments`, `sociabuzz-webhook`, `mobile-admin`, `chat`, `credits`, `models`, etc.) are owned by **[LOWENDLAGANI/Openmi-cli](https://github.com/LOWENDLAGANI/Openmi-cli)** (`supabase/`). Do **not** run `supabase db push` from this Android repo; deploy migrations and Edge Functions from `Openmi-cli`:
```bash
# Run from LOWENDLAGANI/Openmi-cli:
supabase db push
supabase functions deploy payments mobile-admin
supabase secrets set OPENMI_ADMIN_EMAILS="you@example.com"
```
(`ADMIN_PASSPHRASE` in Supabase Secrets is the single source of truth shared by both the in-app **About → Admin Portal** and the Web Admin Panel.)

### 3. Build Your Custom Termux Bootstrap (`com.minetallest.openmi`)
1. Go to **GitHub Actions → Build Custom Termux Bootstrap (`com.minetallest.openmi`) → Run workflow**.
2. Once finished, `bootstrap-aarch64.zip` is published to the `bootstrap-latest` release.
3. Openmi-Android automatically downloads and unpacks it on first launch in the **Terminal** tab (or run **Build Openmi Android APK** with `bundle_bootstrap = true` to ship it inside the APK).

---

## Credits & License

- **GPL-3.0** — See [LICENSE](LICENSE).
- Embedded terminal emulator (`:terminal-emulator`) and terminal view (`:terminal-view`) from [termux/termux-app](https://github.com/termux/termux-app) (GPL-3.0).