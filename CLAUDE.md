# CLAUDE.md — Ringtone Studio (Light Phone 3 tool)

A step-sequencer tone composer for LightOS: pick a scale, tap a short loop on a monochrome grid, render to WAV, set it as the phone's ringtone. The only community tool that changes the phone itself; playful without being a time-sink — a ringtone is inherently finite.

**Division of labor:** this document is the plan of record. Claude Code owns the compile–run–debug loop (AVD first, then the physical LP3). Do not improvise around the constraints below; when the SDK contradicts this doc, the SDK source wins — then update this doc.

## Verified SDK facts this tool is built on (from source, July 2026 snapshot)

The whole hook is already demonstrated by the SDK's own sample tool (`tool/src/main/kotlin/com/thelightphone/sample/HomeScreen.kt`):

```kotlin
val uri = fileShare.getUri("ringtones/$filename").toString()
val result = callRemoteServiceMethod(
    LightServiceMethod.SetRingtone,
    LightServiceMethod.SetRingtone.Request(type = 1, uri = uri),
)
result.error?.let { /* code in it.code */ }
```

- `LightServiceMethod.SetRingtone.Request(type: Int, uri: String)` → `LightResult<Unit>`. `type = 1` = `RingtoneManager.TYPE_RINGTONE` (server imports RingtoneManager). Types 2 (notification) / 4 (alarm) are plausible but **unverified server-side — do not expose in UI until tested on the LP3**.
- `fileShare` (`LightFileShare` via `lightContext.fileShare`): `list(dir)`, `getUri(path)`, `read`, `delete`, `exists`; LightOS reads these files through a content provider (`LightFileProvider`, raw `ParcelFileDescriptor` — no re-encoding on the read/serve side). Sample lists `"ringtones"`.
- **`LightFileShare.write(relativePath, block: (OutputStreamWriter) -> Unit)` is NOT binary-safe** — it's `file.writer()`, hardcoded to UTF-8. Any byte ≥ 0x80 written naively gets re-encoded into a multi-byte UTF-8 sequence, corrupting WAV bytes (header fields like `byteRate=44100` already contain a 0xAC byte). No overload, no other write RPC exists (checked `LightServiceMethod` — only GetToken/GetVersion/SetRingtone/GetKeyboardOptions/GetUserPreferences/GetPermission/RequestPermissionComponent) and no prior tool in repo history calls `fileShare.write` at all. **Use `RingtoneFiles.kt`'s workaround instead** (below) — do not route WAV bytes through `LightFileShare.write()`.
- **Binary write workaround (verified in source, not yet build-tested):** `SealedLightContext.filesDir: File` is a plain, unsandboxed `java.io.File` (`= androidContext.filesDir`) — the same root `LightFileProvider` resolves `"shared/"` under. So: `File(lightContext.filesDir, "shared/ringtones/$name.wav")`, `mkdirs()` the parent, then a raw `FileOutputStream` write of the WAV bytes. `"shared"` is a private SDK constant (`LightFileProvider.SHARED_DIR`, not visible cross-module) — hardcode the literal `"shared"` string; it's used identically by both `LightFileShare` and `LightFileProvider`, so if it ever changes, `fileShare.list()`/`getUri()` breaks too and we're not uniquely fragile. Still get the ringtone URI from `fileShare.getUri("ringtones/$name.wav")` (pure string formatting, unaffected by the above). `java.io.File`/`FileOutputStream` are confirmed clear of `LightSdkPlugin`'s `BLOCKED_IMPORTS`/`BLOCKED_CODE_PATTERNS` (checked the plugin source directly) — compiles fine in the sandbox.
- `android.media.*` is NOT blocked by the plugin scan and `AudioTrack` needs no Context — the Sudoku port already ships a PCM chime through it. Preview playback is legitimate.
- Sandbox: no `Context`, no `getSystemService`, no `contentResolver`, no reflection, deps allowlist only (Compose, coroutines, serialization, datastore, room, ktor… — full list in 00-ASSESSMENT.md §1.1). `kotlinx-datetime` not allowed; use `java.time`.
- PAT gradle properties: `gpr.user` / `gpr.key` in `local.properties` (fallback env vars `GH_PACKAGES_USER` / `GH_PACKAGES_TOKEN`, per `settings.gradle.kts`) — README's names are wrong, confirmed from source. `minSdk = 33` (not 34), `compileSdk`/`targetSdk = 36`, `jvmTarget = 17` (`build.gradle.kts` root `ext[...]`) — `java.time` needs no desugaring at API 33+.

## Phase 0 — resolve before any feature code (≤30 min)

**All resolved and AVD-proven.** Status:

1. ~~**fileShare write path.**~~ **Proven end-to-end on the AVD emulator server**, not just read from source: `dev.tyler.ringtonestudio`'s M0 spike (`tool/src/main/kotlin/dev/tyler/ringtonestudio/HomeScreen.kt`) generated a hardcoded 2s/440Hz sine WAV, wrote it via the `FileOutputStream`/`lightContext.filesDir/shared/...` workaround, called `SetRingtone(type=1)`, and got `SUCCESS`. Pulled the on-device file back and ran `file` on it: `RIFF (little-endian) data, WAVE audio, Microsoft PCM, 16 bit, mono 22050 Hz` — byte-exact, not corrupted. `settings get system ringtone` confirmed the emulator's system ringtone now points at our `content://dev.tyler.ringtonestudio.lightfiles/...` URI. Still LP3-unverified (see milestone M3) but the AVD half of Phase-0 step 2 is done.
2. **AVD gotcha found along the way — not a code bug, an emulator config trap:** a fresh `com.thelightphone.sdk.emulator` install defaults `Settings → Allowed Tools` to **"Community Tools"** (`ClientFilterLevel.AllowLightApprovedApks`). Any tool not on Light's approved list — i.e. everything you're actively developing — gets `SetRingtone`/any token-gated RPC rejected with `NoPermission`, even though `GetToken` silently "succeeds" from the client's perspective (`callRemoteServiceMethod` in `LightServiceConnection.kt` discards `ensureToken()`'s return value, so a rejected token doesn't surface as a distinct error — it just fails downstream on the real call). **Fix:** on the emulator, Settings → Allowed Tools → **"All Tools"**. One-time per AVD; not needed on a real LP3 (no such gate there — Tool Library vetting is the LP3-side equivalent).
3. ~~Confirm PAT gradle property names from the SDK's build scripts (README's are wrong) and `minSdk` from `tool/build.gradle.kts`.~~ **Resolved** — see PAT/minSdk bullet above.

## lighttool.toml

```toml
[tool]
id          = "dev.tyler.ringtonestudio"   # permanent once published
label       = "Ringtone Studio"
versionCode = 1
versionName = "0.1.0"
permissions = []                            # v1 needs nothing; RECORD_AUDIO only if the v2 mic idea lands
serverPackage = "com.thelightphone.sdk.emulator"  # flip to "com.lightos" for the LP3
```

## Architecture

```
tool/src/main/kotlin/dev/tyler/ringtonestudio/
  ToolEntryPoint.kt            @EntryPoint, empty hooks (offline tool)
  engine/
    Sequence.kt                pure data: grid, scale, tempo, waveform, root
    Scales.kt                  scale tables (below)
    Synth.kt                   PCM rendering (pure JVM, deterministic)
    WavCodec.kt                RIFF/PCM16 encoder (pure JVM)
  data/
    SequenceStore.kt           draft (single, anonymous) + saved sequences (capped list) as JSON in DataStore
    RingtoneFiles.kt           raw FileOutputStream write (see Phase 0) + fileShare exists/delete/getUri;
                                slugify/filenameFor are free functions here too (pure-JVM testable)
  audio/
    Preview.kt                 AudioTrack static-mode playback of rendered PCM; fail-soft try/catch
  ui/
    HomeScreen.kt              @InitialScreen — saved sequences list (scrollable), NEW
    ComposerScreen.kt          the grid + transport + TRASH (editing an existing entry) + EXPORT
    ExportScreen.kt            name → render → save → write WAV → SetRingtone, status states
tool/src/test/kotlin/.../engine/  EngineTest.kt, WavCodecTest.kt   ← pure-JVM gate
tool/src/test/kotlin/.../data/    SequenceStoreTest.kt, RingtoneFilesTest.kt  ← same gate, M3
```

Per-screen `LightViewModel<R>`s; no shared singleton. Engine and codec must not import anything Android.

## Engine spec (deterministic — same Sequence → identical bytes)

**Model.** `Sequence(rows = 8, steps = 16, cells: BooleanArray(128), scale: Scale, rootMidi: Int = 60 /*C4*/, bpm: Int ∈ {70, 90, 110, 130}, waveform: Waveform, loops: Int)`. Row r (bottom = 0) → scale degree r; degrees wrap into the next octave (`midi = rootMidi + octave*12 + scale.offsets[d % n]`).

**Scales** (semitone offsets): MajorPentatonic `[0,2,4,7,9]` (default — 8 rows span exactly two octaves, and everything sounds good), MinorPentatonic `[0,3,5,7,10]`, Major `[0,2,4,5,7,9,11]`, NaturalMinor `[0,2,3,5,7,8,10]`. Root fixed C4 in v1 (small phone speakers roll off below ~300 Hz; don't offer low roots).

**Timing.** One step = a 16th note = `60/bpm/4` s; 16 steps = one bar. `loops` chosen so total ≈ 12 s (`ceil(12 / barSeconds)`), plus a 250 ms silent tail.

**Synthesis.** Sample rate 22 050 Hz, mono, PCM16. Freq: `440 * 2^((midi-69)/12)`. Waveforms: Sine, Triangle, Square (square through a one-pole low-pass, `y += 0.35*(x−y)`, to tame aliasing on a tiny speaker). Per-note envelope: 5 ms linear attack, hold at 1.0, 40 ms linear release ending at the step boundary. Mix active rows per step by summation, master gain `0.8 / max(1, ceil(sqrt(maxSimultaneousNotes)))`, hard-clamp to [−1, 1], final 250 ms linear fade-out, convert `(x * 32767).toInt().coerceIn(-32768, 32767)`.

**WAV encoder** — 44-byte header, little-endian, then data:
`"RIFF"` · u32 `36+dataLen` · `"WAVE"` · `"fmt "` · u32 16 · u16 1 (PCM) · u16 1 (mono) · u32 22050 · u32 44100 (byteRate) · u16 2 (blockAlign) · u16 16 (bits) · `"data"` · u32 dataLen · samples.

## UI spec (monochrome is enforced here, not by the OS)

Follow `LightThemeController.colors` dual-palette exactly as the Sudoku port does — the LP3 panel is a color OLED; grayscale is our responsibility. `LightTheme` + `LightThemeTokens` only; no color literals outside a palette object.

- **Home:** `LightTopBar` "Ringtone Studio"; saved sequences as `LightText` rows (name · scale · bpm), `lightClickable` → Composer; "NEW" in `LightBottomBar`. Long list impossible (cap saved sequences at 12 — finite by rule; oldest must be deleted first, deletion is explicit).
- **Composer:** 16×8 `Canvas` grid, filled/hollow cells, ~44 dp touch cells, current-step column marker during playback. Transport row: PLAY/PAUSE (`LightIcons.PLAY/PAUSE`), bpm cycle, scale cycle, waveform cycle — all tap-to-cycle `LightText` chips, no pickers. Back auto-saves draft to DataStore.
- **Export:** name via `LightTextInputEditor` (weather example pattern) → states Rendering → Saved → "SET AS RINGTONE" → result. On SetRingtone error show `"Unable to set ringtone (code N)"` and keep the WAV (it's saved regardless; user can retry).
- Settings: none in v1 (nothing to default off — keep it that way).

## Milestones · definitions of done

- **M0 Phase-0 spike** — sine-wave WAV rings the physical LP3. *Gate for everything else.* AVD half done (see Phase 0 above) — and re-verified through the real M1 engine, not just the original throwaway generator: the spike screen called `WavCodec.encode(Synth.render(...))` directly, produced a 599068-byte file, and `afinfo` (independent of our own code) confirmed 13.583311s — exact match for `5 loops × 2.667s bar + 0.25s tail`. **LP3 half still open** — the one gate only a physical phone can close. The spike screen itself no longer exists — it was replaced outright by the real Home/Composer screens in M2, not left in place.
- **M1 Engine (pure JVM)** — **Done.** `:tool:test` green (5/5, debug+release): WAV header bytes field-exact for a known input; render determinism (two renders byte-identical); duration math (`bpm=90` → step 166.67 ms, bar 2.667 s, loops=5, ~13.3 s + tail); clamp never exceeded (synthetic all-cells-on case); every scale/waveform renders non-silent RMS > 0.05. Implemented in `engine/{Sequence,Scales,Synth,WavCodec}.kt` per the Engine spec above.
- **M2 Composer UI** — **Done.** Grid editing, transport (bpm/scale/waveform cycle + PLAY/PAUSE), and draft persistence all built and AVD-verified — see "M2 implementation notes" below for what changed from the original spec and how each piece was actually verified (not just asserted).
- **M3 Device** — export → SetRingtone on LP3; verify LightOS Settings shows the ringtone; kill/relaunch keeps saved sequences; preview through the real speaker (retune master gain/low-pass by ear if harsh). **AVD half done** — see "M3 implementation notes" below. **LP3 half still open** — the one gate only a physical phone can close (same split as M0).
- **M4 Polish + submission** — empty states, delete flows, README with screenshots, license matching the portfolio, defense paragraph (below) in the submission notes. **Done** — see "M4 implementation notes" below for what this actually meant once M2/M3 were already built.

## M2 implementation notes

**Screen inventory changed from the plan.** `HomeScreen.kt` is now a thin shell — `LightTopBar` + "Tap NEW to start composing." + a `LightBottomBar` NEW button — not the saved-sequences list the UI spec describes. Reason: named/saved sequences don't exist until Export assigns a name, and Export is M3. `data/SequenceStore.kt` persists exactly one thing today — the current draft, as a JSON blob under one `stringPreferencesKey` in `lightContext.dataStore` — not the id/name/updatedAt/12-cap/delete model the full spec implies. Building that model now would mean guessing its shape before Export exists to define it. Home grows into the real list once M3 lands.

**NEW opens the persisted draft, not a blank grid** — flagged during M2 review and explicitly deferred (user decision, 2026-07-21): today there's only one draft slot, so "NEW" is really "resume." Once M3 gives saved sequences an identity, NEW can safely reset to a blank `Sequence()` because prior work will live in the saved list instead of being one tap away from being overwritten. Don't fix the label or the behavior before then — it's a known, intentional gap, not an oversight.

**Grid is `BoxWithConstraints` + nested `Row`/`Column`/`Box` cells, not a raw `Canvas`.** The spec says "Canvas" and "~44dp touch cells" literally, but 16 columns at a literal 44dp needs ~704dp of width — checked against the AVD directly (`adb shell wm density` → 420, `wm size` → 1080×1240 → **~411dp usable width**), nowhere close. Cell size is computed (`maxWidth / STEPS`, coerced to a 44dp ceiling for larger hypothetical screens) instead, following the same adaptive-sizing pattern the sibling Sudoku port already uses for its own 9-column board on this exact screen class. Confirmed on-device: full 16×8 grid renders on-screen with no overflow, cells land right where tapped (bottom row = row 0, per spec).

**Current-step column marker (highlighting the playing step during preview) is not implemented.** Deferred as a refinement — it doesn't gate grid editing or playback working. Revisit in a later pass if it's wanted.

**Draft save timing: on every edit, not only on back.** `onBackPressed()` is synchronous and can't await a suspend `DataStore` write without racing `viewModelScope`'s cancellation during teardown (`goBack() → destroy() → viewModelStore.clear()` runs synchronously right after it returns) — a save started there could get cancelled mid-write. `ComposerViewModel.update()` saves after every grid/bpm/scale/waveform change instead, so there's never unsaved state by the time back is pressed. Verified for real, not just reasoned about: full `am force-stop` (hard process kill, not just backgrounding) followed by a cold relaunch reproduced the exact prior grid/bpm/scale/waveform state.

**A code-reviewer pass on this diff caught three real bugs, all fixed and independently re-verified via `dumpsys audio` / crash-log checks (not just re-reading the code):**
1. `togglePlay()`'s render coroutine (`Synth.render` on `Dispatchers.Default`) had no suspension point, so it couldn't be cancelled mid-flight — tapping PLAY then Back (or backgrounding) while a render was in progress let `preview.play()` fire late, on a screen/ViewModel that had already torn down, starting audio nothing could stop. Fixed with a `playToken` bumped on every stop/hide/pause/clear; the render checks it's still current before calling `preview.play()`. Verified: tapped PLAY then Back with minimal delay — `dumpsys audio`'s player log shows no new player created after that point (the fix suppressed the call entirely, not just stopped it late).
2. `ComposerViewModel` stopped preview on `onScreenHide`/`onCleared` but never on `onAppPause` — confirmed against `LightActivity.kt` that `Activity.onPause()` only reaches `onAppPause()`, not `onScreenHide()`. A preview kept playing over the LightOS home/lock screen after backgrounding. Fixed by adding the override. Verified: played, then sent `KEYCODE_HOME` after ~1s — `dumpsys audio` shows the player stopped at ~0.95s in, not the full ~13s.
3. `SequenceStore`'s try/catch only wrapped the JSON decode, not `dataStore.data.first()` itself — a corrupted preferences file (e.g. an interrupted write) throws before reaching the try, and the SDK's shared DataStore has no corruption handler tool code can install, so this would've been a permanent crash-on-launch loop, not a one-time failure. Fixed by wrapping the whole read (and, separately, wrapping `saveDraft`'s write, which had no handling at all). Not independently black-box-verified (would require actually corrupting the on-device preferences file) — correctness here rests on the code review, not a screenshot.

Also fixed: `Preview.play()`'s doc comment claimed `onFinished` fires on an explicit `stop()` (it never did — `stop()` has no callback hook); corrected the comment rather than change the behavior, since the one real caller already handles its own `isPlaying` state on stop.

**Preview threading:** `Preview` itself has no internal synchronization (`track` is a plain field) — safety comes from the caller only ever touching it from one thread. `ComposerViewModel.togglePlay()` enforces this: `Synth.render()` is the only part hopped to `Dispatchers.Default`; `preview.play()`/`preview.stop()` are always called after returning to `Main` (via `withContext`, or because they're already on `Main` — `stopPreview()`, `onScreenHide`, `onAppPause`, `onCleared` are all lifecycle callbacks). AudioTrack's own marker-callback then lands on that same thread too, since Android binds it to the constructing thread's Looper.

M2 was independently re-reviewed via `advisor` after the code-review fixes above landed: no blockers, all M2 DoD items confirmed met. One follow-up landed from that pass — `togglePlay()`'s render `try/catch (Exception)` now rethrows `CancellationException` before the catch-all, so a `viewModelScope` teardown mid-render propagates structured cancellation instead of being silently absorbed (previously inert in practice, since the `playToken` check already no-ops on that path, but worth being correct about on principle).

## M3 implementation notes

**Architecture additions.** `data/SequenceStore.kt` now persists two separate things, not one: the existing anonymous "draft" (current grid contents, single slot, no identity), plus a new `SavedSequence` list (`id`, `name`, `sequence`, `filename`, `updatedAt`; capped at `MAX_SAVED_SEQUENCES = 12`, JSON-encoded as a `stringPreferencesKey` list, same pattern as the draft). `saveSequence()` upserts by id and rejects (`false`, no write) a *new* id once the list is at cap — CLAUDE.md's "oldest must be deleted first, deletion is explicit" reading: the system never auto-evicts, the user must free a slot on Home first. `data/RingtoneFiles.kt` is new — the Phase-0 binary-write workaround wrapped in a small class (`write`/`uriFor`/`delete`/`exists`), plus two free functions, `slugify` and `filenameFor`, kept outside the class specifically so they're pure-JVM testable without a real `LightFileShare` (its constructor needs a `Context`, unavailable in `:tool:test`). `ui/HomeScreen.kt` is now the real saved-sequences list the original UI spec described (tap a row → Composer opens it by id; NEW → Composer opens blank). `ui/ComposerScreen.kt` gained an `entryId: String?` constructor param, a `LightIcons.TRASH` top-bar button (shown only when `entryId != null`), and an `EXPORT` bottom-bar button. `ui/ExportScreen.kt` is new: `LightTextInputEditor` naming step (weather-example pattern, prefilled with the existing name when editing a saved entry) → render → save-to-list → write-WAV → `SET AS RINGTONE`, with distinct UI states for every failure mode.

**Design decisions made this milestone** (none were in the original UI spec, since the spec predates the saved-list existing at all):
- **Delete lives on Composer's top bar, not inline on Home rows.** Surveyed the whole `light-tools`/`light-tools-ledger` family first — the only inline-delete precedent anywhere is Ledger's transaction *detail* screen putting `LightIcons.TRASH` in the top bar, not a row-level icon in the list itself. Since tapping a Home row already opens Composer (Composer *is* this tool's detail/edit screen), putting TRASH there matches that precedent exactly rather than inventing a new list-row pattern.
- **A rename never deletes the old WAV; an explicit delete always does.** Re-exporting under a new name writes a fresh file and leaves the old one orphaned (CLAUDE.md's Export spec already established "never delete a WAV as a side effect of something else" — a rename is exactly that kind of side effect). Tapping TRASH is different: it's the one place a delete is the *direct, explicit* action, so it cascades to the file too.
- **NEW always starts blank; the "resume the draft" idea from M2 is gone** — this is the resolution the M2 notes flagged as deferred ("Once M3 gives saved sequences an identity, NEW can safely reset to a blank Sequence()"). Opening Composer (NEW or a saved row) now always re-derives its starting content from either blank or the tapped entry, never from whatever the anonymous draft slot last held. The scope of what this costs got more precise mid-milestone (see the onScreenShow fix below): it only affects *leaving Composer and coming back* (Home → NEW again, or a hard kill+relaunch, which always re-enters via Home) — merely backgrounding the app while Composer stays open and resuming is safe again after that fix.
- **Cap-12 enforcement is checked before any rendering or file write happens**, not after, so a rejected save has zero side effects (confirmed on the AVD — see below).

**AVD verification performed** (fresh install unless noted): full compose → EXPORT → name → render → save → `SET AS RINGTONE` → independent `file`/pull-back check (byte-exact RIFF/WAVE PCM16 mono 22050Hz) → independent `settings get system ringtone` check (URI pointed at the right file) → Back to Home shows the new row → tap the row → grid reloads the exact same pattern, TRASH now visible → TRASH → back on Home, list empty, WAV actually gone from `files/shared/ringtones/` (confirmed via `run-as ... ls`) → NEW confirmed genuinely blank even with a stale draft blob still sitting in DataStore from the deleted session. Separately: scripted 11 more compose+export cycles to reach the 12-item cap, confirmed the 13th is rejected with the exact message and produces zero new files on disk; confirmed a full `am force-stop` + cold relaunch preserves the saved list (not just the draft, which M2 already covered). Screenshots taken at every step.

**A code-reviewer pass on this diff caught 8 findings (1 critical, 3 important, 4 minor), all fixed:**
1. **Critical — `onScreenShow` re-fires on every app resume, not just first entry, silently discarding in-progress work.** Verified from SDK source (`LightActivity.kt`: `onResume()` calls `notifyWillShow()` unconditionally, same path `goBack()`'s reveal-of-previous-screen uses) — this was true in M2 too, but M2's `onScreenShow` body was idempotent (always reloaded the same draft), so it went unnoticed; M3's bodies are destructive (reset to blank/saved-entry content). Concretely: compose in Composer, background the app (call, lock screen, app switch), come back — the resume re-ran the "start fresh" logic and wiped the grid back to its opening state; the same bug in `ExportViewModel` could reset `Saved`/`SettingRingtone`/`RingtoneSet` back to the naming screen mid-flow. Fixed with a one-shot `initialized` guard in both view models — the load-starting-content logic now runs exactly once per screen instance. **Independently re-verified on-device, not just re-reading the code:** composed a pattern, sent `KEYCODE_HOME`, relaunched (resume, not kill) — grid still showed the edits; separately, reached Export's `Saved` state, backgrounded, resumed — state was still `Saved`, not reset to naming. Kill+relaunch remains a known, separate, still-open gap (see decision above) since relaunch always re-enters via a fresh Home action, not a resumed screen.
2. **Important — a failed WAV write was silently swallowed and claimed success, and the only retry path (re-sending `SetRingtone`) could never fix a missing file.** Also flagged a downstream hazard: since `filenameFor` only checked disk existence, a broken entry (saved-list row exists, WAV doesn't) could have its filename silently handed to a later, unrelated entry — after which deleting either one would delete the other's file. Fixed three ways: (a) a new `WriteFailed` state distinct from `Saved`, whose RETRY re-runs the full `submitName` (cheap — render + write are both fast, and re-running is idempotent since the id/filename stay stable); (b) `filenameFor` moved to a free function taking an `exists: (String) -> Boolean` predicate, and `ExportViewModel` now folds the saved list into that check (`ringtoneFiles.exists(candidate) || savedList.any { it.id != id && it.filename == candidate }`) so a broken entry's claimed filename can't be reassigned; (c) the entry now keeps `existingEntry` current after a successful save, so a `WriteFailed` retry reuses the same filename rather than drifting.
3. **Important — same `onScreenShow` re-fire bug, in `ExportViewModel`.** Same root cause and same fix as #1.
4. **Important — every `SequenceStore` method's `catch (e: Exception)` also caught `CancellationException`**, the exact pattern class M2's review already fixed once in `togglePlay()`. A screen teardown mid-write (e.g. Back tapped during Export) could cancel a `dataStore.edit{}` mid-flight, and the swallow made it look like it had succeeded. Fixed by rethrowing `CancellationException` before the catch-all in all six methods, and changing `saveSequence`/`deleteSequence`/`persistSaved` to return `Boolean` so a real (non-cancellation) write failure is distinguishable from success instead of assumed-successful.
5. **Minor — `ringtoneFiles.write()` (a ~600 KB `FileOutputStream` write) ran on `Main`.** `submitName` hopped to `Dispatchers.Default` for rendering but returned to `Main` before writing — same sharp-edge CLAUDE.md already calls out for rendering. Wrapped the write in `withContext(Dispatchers.IO)`.
6. **Minor (doc) — a comment claimed the draft "survives process death within a session (kill/relaunch mid-edit is still safe)."** No longer true once NEW/row-open stopped reading the draft back (decision above) — corrected the comment to scope the safety claim to backgrounding-and-resuming a still-open session (true, per #1's fix), not a genuine process kill (still an open, accepted gap).
7. **Minor — `slugify`/`filenameFor` had no length cap**, so a long enough name could produce a filename past the filesystem's 255-byte limit and fail every file op on it with no clear signal why (and would have hit the newly-fixed #2 path). Capped slugs at 60 characters.
8. **Minor (test coverage) — `filenameFor`'s collision/reuse matrix (the exact logic #2 depends on) had zero test coverage**, only a manual trace, because `RingtoneFiles` needed a real (Context-requiring) `LightFileShare` to instantiate. Resolved by the same free-function extraction #2 needed anyway — added `RingtoneFilesTest` cases for all four matrix cells (reuse == unsuffixed candidate, reuse == already-suffixed candidate, an orphaned filename blocking the base slug, reverting away from a suffixed name to a free one) plus the new length-cap behavior.

All fixes re-verified: `:tool:test` green (21/21, debug+release — up from 14, the new `RingtoneFilesTest`/`SequenceStoreTest` cases plus the matrix additions), clean `compileDebugKotlin`, and the full AVD walkthrough above re-run end-to-end on the post-fix build (fresh install) confirming the byte-exact WAV write, correct system-ringtone URI, and both resume-safety fixes.

M3 was independently re-reviewed via `advisor` after the fixes above landed: sound overall, with one follow-up — the cap check in `ExportViewModel.submitName` ran *after* rendering (a doomed 13th save still spent a render before being rejected), which drifted from this doc's own stated intent. Moved the cap check ahead of `Rendering` (a cheap pre-check against the already-loaded saved list; `saveSequence()`'s internal check stays as the atomic, authoritative guard). Re-verified on the exact final build (not a pre-fix one): tapping an existing entry from Home still reloads its exact pattern with TRASH visible, and TRASH still removes both the list entry and its WAV file (`files/shared/ringtones/` empty afterward).

## M4 implementation notes

**"Empty states" and "delete flows" were already done, not new M4 work.** Both bullets predate M2/M3 existing: Home's empty state ("Tap NEW to start composing.") was built in M2 and re-verified in M3 (deleting the last saved entry returns to it, AVD-confirmed); delete itself was M3's TRASH-on-Composer's-top-bar flow, independently re-verified on the final post-review build. M4 added no new code for either — this section exists so a future reader doesn't go looking for a delete flow that isn't there, or re-implement one.

**Researched sibling-tool convention before writing anything**, rather than guessing at what a "finished, submission-ready" tool looks like: surveyed `light-tools` (Sudoku), `light-tools-ledger`, and `light-tools-tides` for precedent. Sudoku and Ledger never actually reached a project-milestone M4/M5/M6 — their `M4`/`M5`/`M6`-labeled commits turned out to be *code-review finding IDs*, not this plan's milestones, and neither produced any submission artifacts. **Tides is the one sibling that completed its own M4** (commit `0d918aa`, "add M4 submission polish — README, license note, defense") and is the pattern this milestone actually replicates:
- Root `README.md`/`LICENSE` stay the generic upstream SDK template, untouched — confirmed byte-identical across every sibling repo checked, including this one before this milestone. That's the established convention, not an oversight to fix.
- A tool-specific `tool/README.md` carries the real documentation: what it does, screenshots, a promoted defense paragraph, and a license note.
- The "defense paragraph in the submission notes" *is* `tool/README.md`'s own "Why this is a clean tool to vet" section — there's no separate submission-notes file in any sibling. Promoted verbatim from this doc's own "Vetting defense (seed)" section below.
- "License matching the portfolio" has no separate artifact anywhere — no sibling has ever authored a portfolio-wide license distinct from the root MIT. `tool/README.md`'s License section makes this explicit (inherits root `LICENSE`, matching Tides' own documented decision) rather than leaving it ambiguous.
- Screenshots have no precedent in any sibling (Tides' own README has none) — included anyway since this doc's own M4 line explicitly asked for them and three AVD screenshots (`tool/screenshots/`) were already on hand from M3's verification pass: the Composer grid mid-pattern, the Export naming step, and Home showing a saved entry. This establishes a new convention rather than following one, unlike everything else in this section.

**One real "empty state" gap found via `advisor`, not by re-reading the M4 checklist literally: a blank grid (nothing tapped) could be named and exported, producing a silent ~13-second WAV set as the ringtone with no warning.** Not caught earlier because it's a silent failure, not a crash — nothing about it looked wrong in any AVD screenshot. Fixed in `ExportViewModel.submitName()`: a sequence with zero active cells now short-circuits to `SaveFailed("Add at least one note to the grid before exporting.")` before rendering, saving, or writing anything — same zero-side-effects-on-reject shape as the cap-full case. AVD-verified: blank grid → EXPORT → name it → NEXT shows the message immediately, and no new file appears under `files/shared/ringtones/`.

## Vetting defense (seed)

Ringtone Studio is a finite creative tool: a composition runs ~13–14 seconds (13.17s at 130bpm to 13.96s at 70bpm, per `loopsFor`'s duration math — never "up to 13," always at least 13), the saved list is capped, and the output is consumed by the OS itself via the SDK's own SetRingtone method — the same call demonstrated in Light's sample tool. No network permission, no accounts, no feed, no content beyond what the user taps out. It is the rare tool that makes the phone more personal rather than more demanding.

## Sharp edges

- `getUri(...).toString()` — the sample passes the string, not the Uri. Match it.
- Don't render on the main thread (`Dispatchers.Default`); ~600 KB WAV takes noticeable ms on the LP3's SoC.
- AudioTrack: static mode, `release()` in `onScreenDestroy`/on stop; wrap all audio in try/catch fail-soft (never crash a composition over a preview).
- Filenames: slugify user names to `[a-z0-9-]`, append `.wav`, collision → `-2`.
- The pitch's sibling **wallpaper generator stays out** until `fileShare` wallpaper consumption is verified against LightOS — the docs mention wallpapers but nothing in the source exercises it.
- Never call `LightFileShare.write()` for the WAV — it's a UTF-8 `OutputStreamWriter` and will corrupt binary data. `RingtoneFiles.kt` must use `FileOutputStream` against `File(lightContext.filesDir, "shared/ringtones/$name.wav")` directly (see Phase 0 above). This is a real SDK gap worth an upstream issue/PR against `lightphone/light-sdk` at some point (a `writeBytes(path, ByteArray)` method on `LightFileShare` would remove the need for the workaround) — not blocking, just noted.
