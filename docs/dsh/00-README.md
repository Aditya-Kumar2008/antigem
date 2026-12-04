# DeepSeek Harness (dsh) as an AntiGem agent

Goal: add DeepSeek Harness (`dsh`, npm `@deepseek-ai/dsh`) as a 6th chat agent next to AGY, Claude Code, OpenCode,
Codex and Local, written fresh on `standalone`. The old attempt (branch `deepseek`, commit `f5e59dea`, 16 Nov 2026) is
used as research only, not merged.

Read in this order:

| File | What |
|---|---|
| [01-study.md](01-study.md) | What was measured on the phone on 2026-12-02: runtime, events, tools, numbers |
| [02-runtime.md](02-runtime.md) | Installing and running dsh on Android (Termux Node + fixes), versions, disk, chroot, x86_64 |
| [03-bridge.md](03-bridge.md) | Go `pkg/dsh` in the bridge: process, JSON-RPC, events, chats on disk, companion plugin, config |
| [04-chat.md](04-chat.md) | How dsh events become today's chat: messages, tool cards, images, questions, plan, subagents, Stop |
| [05-app-wiring.md](05-app-wiring.md) | Every app place a new agent must be added, settings pages, shared features |
| [06-phases.md](06-phases.md) | Build order, phone test after each phase, risks |
| [07-app-handoff.md](07-app-handoff.md) | **Start here for the app phases:** the bridge API as built, event formats, decisions, phone setup |

## Decisions (agreed 2026-12-02)

1. **Pinned dsh version.** The bridge installs one version we tested. A new dsh version is adopted only after it was
   tested on the phone (the Android fixes touch dsh internals).
2. **Permissions on Android: full access only** at first, like the old branch. Android has no sandbox backend for dsh
   (no bubblewrap, the phone kernel has no Landlock), so dsh almost never asks for approval. An app-side "Ask before
   running" mode is a later, optional phase (04-chat.md § Approvals).
3. **Providers:** a built-in list (DeepSeek, OpenRouter, OpenAI, Anthropic, Google, …) plus **custom OpenAI-compatible
   providers** (base URL + key + models), so keys like Sail work.
4. **First release: normal arm64 and the Ubuntu chroot build.** x86_64 later (needs its own test).
5. **Disk:** dsh's packages are not stripped (fragile); the npm cache is deleted after install and only one dsh version
   is kept on the phone (~1.1 GB instead of ~2.5 GB).

## Status

- 2026-12-02: study done on the phone (01-study.md); plan written. No code yet.
- 2026-12-04: phase 1 code written: bridge `pkg/dsh` (`install.go`, `runtime.go`, `config.go` layout, `manager.go`,
  `handlers.go` with `/status` and `/cli/{job,install,update,remove}`, `dsh_test.go`) and `--dsh-bin` / `--no-dsh` in
  `main.go`. Pinned dsh 0.2.2-rc.5 with sharp-wasm32 0.35.5 (the sharp dsh-attachment-local pins). `go vet` +
  `go test` pass. **Phone-tested on `ai.antidev`:** install through `POST /api/dsh/cli/install` (6 min, 673 packages,
  1.1 GB, npm cache removed), all six device checks pass, `~/.local/bin/dsh --version` → 0.2.2-rc.5 in 0.4 s; a
  changed `flock.js` export list is refused and the file left as it was. Remove is unit-tested only. dsh stays
  installed on the phone for phase 2.
- 2026-12-04: phase 2 code written and phone-tested (bridge `manager.go`, `handlers.go`, `config.go`, `runtime.go`
  plugin v2 + patch, `sessions.go` resume helpers). On `ai.antidev` with Sail as a custom provider: warm start 7–16 s;
  multi-tool prompt (bash/read/grep/write/edit, exit codes via `job/settled`, model title); live `tool` items ~0.7 s
  before `tool/call`; question → `/requests/r1/reply` → answer; Stop on `sleep 40` kills the job (no later notice);
  `/models` 0.5 s, 413 models with context + efforts; `/model` effort switch survives `/restart` (bridge re-selects the
  chat's model after `session/resume`, which resets it to the default); idle stop. Not tested: approvals (rare on
  Android), `/kill-job` alone, MCP. Seen for phase 4: `user/message` kind `working-directory` (hidden), events
  `model/selection`, `agent/inbox/spliced`, `working-directory/change`. Gap: `deepseek-official` models are only
  listed when it is the default provider (dsh loads that adapter from `initialize` only).
- 2026-12-04: phase 3 code written and phone-tested (`sessions.go`: list, paged transcript, attachment, rename /
  archive / delete; routes in `handlers.go`). **Change from the plan:** logs are read in Go with
  `github.com/klauspost/compress/zstd` (new go.mod dependency) instead of a Node reader script: no Node start per
  request, and the list works even when Node is broken. Phone: list with dsh stopped 30 ms; whole 4-turn chat 29 KB
  (112 KB on disk) in 0.12 s; `tail` / `before_seq` pages chain to `has_more: false`; `after_seq` correct; live events
  carry the log's `seq` (history + live merge by seq); sent image → `GET /attachment` gives the same webp (sha256
  matches); bad paths 404; delete also removes subagent chats. Not tried on a 100+ turn chat (paging logic is
  unit-tested). Hidden in transcripts: `runtime-context`, `skill-catalog`, `time-context` user messages.
- 2026-12-04: custom providers brought up to Codex/OpenCode level (`providers.go`, `config.go`): 4 API types
  (OpenAI chat completions, OpenAI Responses, Anthropic Messages, Gemini), extra headers, compat switches per API,
  defaults for unlisted models, timeouts, cache retention, own effort values, keyless local servers (placeholder key);
  `POST /providers/fetch-models` (each API's list + login, Ollama's /api/show and models.dev through OpenCode, as
  Codex) and `POST /providers/test` (one short message); 24 built-in providers. Phone: Sail fetch (9 models with
  context/images/efforts), test ok / 401; real Anthropic and Gemini endpoints accept the request shape (fail on the fake
  key only); dsh starts with every new route field; MCP: the app's `network_mcp` (HTTP + header) → model called
  `mcp__network__net_status`. DeepSeek's models appear as soon as a DeepSeek key is set (no gap). Not tested: keyless
  local server, real Anthropic/Gemini chats, the Gemini base URL form pi-ai expects.
- 2026-12-04: Anthropic tested with a real key (Sonnet 5.5; key deleted afterwards, phone searched: no copy left).
  Fetch (13 Claude models, filled from models.dev), test "ok" 1.4 s; dsh chats with tools on the custom Anthropic
  provider and on the built-in `anthropic` one (prompt cache works, switching between them mid-chat works). Fixed: the
  Anthropic SDK adds `/v1/messages` itself, so an Anthropic base URL typed with `/v1` is stripped (both forms work;
  Gemini keeps `/v1beta`, as pi-ai's catalog has it). Newer Claude models on a custom Anthropic provider need
  `compat.forceAdaptiveThinking: true` (else 400 "thinking.type.enabled is not supported"); the built-in provider
  knows this per model. For the app: offer that switch for Anthropic-type providers, and recommend the built-in
  provider for Anthropic's own API.
- 2026-12-04: **plugins and browser access (bridge done, phone-tested; GUI in the Kotlin phases).**
  - dsh runs on the bridge's own profile `$DSH_HOME/profiles/antigem` (`profile.go`): bundles dsh-base, dsh-web-app
    (only with browser access), dsh-sdk-app, then the user's plugins; chats are shared (outside profiles).
  - Plugins through dsh's own plugin manager (companion plugin `plugins.*`, routes in `plugins.go`): list (24 bundles,
    117 rows on the phone), switch a shipped bundle (session search: active after restart), install from npm with live
    progress (`@deepseek-ai/dsh-subagent-codex`: 15 s, pnpm copies instead of hard links), remove (a loaded bundle:
    off → restart → remove, in one call). No hot reload in the SDK app: changes apply on dsh's next idle start (profile
    in the start fingerprint). dsh's other app bundles (acp, headless, sdk-minimal) are refused. Needs `pnpm` on PATH.
  - Browser access (`web` setting, off by default; fixed port picked once): one process serves the SDK and the web UI
    (no second writer of a chat); patch sets host/port, no browser opening, no URL on stdout. `GET /api/dsh/web?session=`
    returns dsh's own login link (token per start → signed HttpOnly cookie for 30 days; without it: 401) plus
    `#antigem-session=<id>`; the bridge-written `antigem-dsh-web` browser module opens that chat (works with the UI's
    saved-selection restore). Tested in desktop Chrome (mobile view) through adb forward (phone was locked): link opens
    the chat, the UI shows AntiGem's chats complete, a message sent in the browser reaches the app's event stream live.
    Not done: bridge on a PC/server (the browser would need the bridge to proxy the UI), a real phone browser test.
- 2026-12-04: attention feed (notifications, banner, floating pet) for dsh chats in the bridge (`attention.go`):
  steps, waiting approvals / questions (with options) / plan reviews, done / error / stopped with the last answer,
  answers from outside the chat. Phone-tested (question answered through `/api/attention/answer`). App side in
  07-app-handoff.md.
- Later: install speed (6 min is too long). Ideas to measure on the phone: a pinned lockfile + `npm ci` (skips
  resolving ~670 packages), pnpm with `node-linker=hoisted`, or the bridge downloading the pinned tarballs in
  parallel and unpacking them itself.
- Study copy on the phone: `ai.antidev` `~/dsh-study` (dsh 0.2.2-rc.5, ~1.4 GB, test keys). Delete when not needed.

## Next

Bridge phases 1–3 plus providers, MCP, plugins and browser access are done. Next: phase 4 (app backend) and phase 5
(screens), starting from [07-app-handoff.md](07-app-handoff.md).
