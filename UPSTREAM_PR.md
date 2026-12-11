# PR to the upstream repo (D4vidDf/HyperBridge)

I could not create this myself: the GitHub connection in this session is scoped to
`Ferhatduran55/HyperBridge` only, so it can read the upstream but has no permission to open a
pull request there. Open the PR from this link, which is pre-filled:

https://github.com/D4vidDf/HyperBridge/compare/master...Ferhatduran55:arena/3db5e0c9-hyperbridge?expand=1

Read "Before you open it" first — as it stands the branch does not merge cleanly.

---

## Before you open it

- **Base:** the fork descends from `c318383` (v0.5.6). Upstream `master` is now 12 commits ahead.
- **Shape:** 16 commits, 434 files. The two oldest commits are earlier fork PRs (#2, #4) that
  upstream does not have; the rest (14) are the charging work.
- **Conflict:** 37 files collide, including `ChargingIslandController`, `ChargingState`,
  `ChargingDesign`, `ChargingTranslator`, `AppDatabase`, and most `strings.xml` files. GitHub will
  report "not mergeable".

So there are two honest options:

1. **Rebase onto upstream `master` first** (my recommendation). `git rebase` onto
   `D4vidDf/HyperBridge@master` and resolve those 37 files, then open the PR — the result is a
   clean, reviewable diff. It is real work (an hour or two): the charging files were refactored
   upstream while this branch changed the same functions, and the locale files need the new
   strings re-applied on top of upstream's newer versions of them.
2. **Open it as a draft** for review and discussion, knowing it does not merge.

Ask me for option 1 and I will do the rebase on a branch in this repo.

---

## Title

Charging island: measured charging curve, calmer tenths, and readable text

## Body

Charging island rework, developed against this fork over six rounds of device feedback. Everything
shown is read from the phone; nothing is fabricated, and voltage is never the basis of a
calculation.

### The maths follows what happens during a charge

The feature only exists while the phone is on the charger, so the models reason from that: the
charger input minus what the pack actually receives is what the phone keeps for itself, learned per
charger and level rather than assumed. Capacity is taken as the pack total the phone reports
(presets up to 15 000 mAh), and the series/parallel choice is a plain description of the pack that
never rescales the number.

### The percentage no longer sticks on .9

Reported on device: `23.6` climbed smoothly to `23.9`, sat there, then jumped to `24.9`, skipping
`24.0` — and did the same on every step after. When the system's whole percent moved, the estimate
kept the fraction it had reached inside the old percent and added the difference, so a value near
the top landed on `x.9`, where the window has no room left to climb. It now re-anchors into the new
whole percent, so the tenths climb again instead of skipping the `.0`. Three tests reproduce the
report: they fail on the old code with `entered 24 at 24.9` and pass on the new.

### Text that showed placeholder tokens

- The battery-setup health hint was declared as a format string with a `%d` no caller could supply
  — the figure it describes is already shown on the line above it — so it rendered literally as
  `about %1$d%% of the original capacity`. It is now a plain sentence, in all 22 locales.
- Import-failure toasts used `String.format`, so an exception message containing a stray `%`
  produced a conversion error instead of a reason. Substituted literally now.
- 66 strings of this feature were still English in up to 19 locales, including the whole
  calibration card and the setup sheet. All translated, with the placeholder contract preserved
  per locale.
- Brazilian Portuguese was dropping the number from four plurals and the widget label (`Outro`,
  `Um` instead of `%d widgets`).
- Turkish calibration summaries carried an escaped `%%`, so the screen read `%4` instead of `4%`.

Every locale is checked mechanically: argument count and type agree with the base, no stray `%` or
malformed escapes, no duplicate names, and no new string missing from any shipped locale.

### Device readings are visible

A diagnostics card shows what the phone actually reports — kernel current unit, system capacity,
live pack voltage, the learned empty/full range, measured charging draw and the `PowerProfile`
constants — so a wrong number can be traced instead of guessed at. The voltage row used to sit on
"measuring" until the pack had been seen both near empty and near full; it now shows the live
reading.

### The debug APK installs

The workflow signed every build with a throwaway key because a fresh CI runner has no `~/.android`,
so a new build could not install over the previous one — which Android reports as a bare "problem
with the file". A committed debug keystore fixed it, CI verifies the certificate digest against it,
and the workflow publishes a plain `.apk` release asset rather than only an artifact zip that a
phone cannot open.

116 unit tests pass. No reference app is named anywhere in code, comments or strings.

**Testing:** built and installed on a Xiaomi 2412DPC0AG (Android 17 / API 37), charging with a
wired 90 W charger, verified against the raw `BatteryManager` readings shown in the diagnostics
card.
