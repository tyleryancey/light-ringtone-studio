# Ringtone Studio

A step-sequencer tone composer for LightOS — pick a scale, tap out a short
loop on a monochrome grid, and set it as your Light Phone's ringtone.

## What it does

- Tap cells on a 16-step, 8-row grid to build a melody. Bottom row is the
  lowest scale degree; rows wrap into higher octaves going up.
- Cycle bpm (70 / 90 / 110 / 130), scale (major/minor pentatonic, major,
  natural minor), and waveform (sine, triangle, square) with a tap — no
  pickers, no menus.
- PLAY previews the loop through the speaker before you commit to anything.
- EXPORT names the composition, renders it to a ~13–14 second WAV, and sets
  it as the phone's ringtone via the SDK's own `SetRingtone` call.
- Up to 12 saved compositions at a time. Tap one to reopen and edit it;
  delete (from its own screen) frees a slot for the next.

| Composer | Naming | Saved list |
|---|---|---|
| ![Composer grid with a pattern tapped out](screenshots/composer.png) | ![Naming a composition before export](screenshots/export-naming.png) | ![Home screen showing a saved composition](screenshots/home.png) |

## Why this is a clean tool to vet

Ringtone Studio is a finite creative tool: a composition is ~13–14
seconds, the saved list is capped, and the output is consumed by the OS
itself via the SDK's own `SetRingtone` method — the same call demonstrated
in Light's sample tool. No network permission, no accounts, no feed, no
content beyond what the user taps out. It is the rare tool that makes the
phone more personal rather than more demanding.

## License

MIT — see the root [LICENSE](../LICENSE). No separate per-tool license —
`tool/` lives in this same repo, so it inherits the root license like every
other tool here.
