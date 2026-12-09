# Decisions

## First-launch terms and privacy gate (2026-12)

The terms, rules and privacy notice must be accepted before the app is usable.
It is a full-screen `Dialog` mounted last in `MainActivity` (`ServiceTermsGate`
in `ui/screens/ServiceTerms.kt`), so it sits above onboarding, the certificate
notice and the player: no back press, no outside tap.

- Document: `app/src/main/assets/legal/service_terms.md`, parsed by the shared
  `parseTermsDocument` (`#` title, `##` section, `###` clause, `**bold**`).
- Consent is stored as a pair, never a boolean:
  `AppSettings.acceptedServiceTermsVersion` (pref `service_terms_version`) and
  `AppSettings.acceptedServiceTermsBuild` (pref `service_terms_build`, the
  build's `BuildConfig.VERSION_CODE`). The gate shows while either is behind,
  so every new app version asks once more, and so does a rewritten document
  after `ServiceTerms.VERSION` is raised.
- The "accept" button unlocks only after the document is scrolled to its end.
- Layout: standfirst outside the cards, one card per `หมวดที่ ๑`–`๕` (numeral
  badge + heading + clauses), a chip index that jumps between them, read
  progress in the header (`ScrollState.maxValue`), and a footer with the
  percentage and the accept button.
- `ServiceTermsDocumentTest` parses the shipped asset (structure, no markup
  leaks, substantive clauses kept, no paste damage) and checks the หมวด split.

To change the document: edit the asset, keep the test counts in step, and raise
`ServiceTerms.VERSION` so every install is asked again. A new build asks
automatically.

## What an expired certificate costs, and where it is spent (2026-12)

An expired certificate slows the app for `MAX_PENALTY` (5) steps, reached
automatically: 3 on the day it lapses, 4 the next day, 5 from the second day,
then listening stops at `LISTENING_LOCK_DAYS`. The numbers live in
`data/CertificateStore.kt`; the work lives in `CertificateFrameTax`
(`ui/screens/CertificateNotice.kt`), mounted above the app root in
`MainActivity` so every screen pays it.

- Per step: 7 ms (`FRAME_TAX_PER_STEP_NANOS`) of real arithmetic before every
  frame is drawn, and a 45 ms stall (`HITCH_PER_STEP_NANOS`) every
  `220 - level * 38` frames (`HITCH_MIN_FRAMES` = 18 floor). Steady work alone
  reads as a slow app; the stall is what reads as jank.
- Both are paid from a `Choreographer.FrameCallback`, not a coroutine on
  `withFrameNanos`. A frame callback runs before the frame is laid out and
  drawn, so the stall lands on the frame and delays the touches posted for it.
  Compose's frame clock cannot promise that order — moving this into a
  coroutine makes it much weaker while looking identical in the code.
- No held start and no "preparing" spinner: an expiry that has already passed
  opens at the calendar's ceiling step on the first frame, and a certificate
  that lapses while the app is open climbs one step every
  `AUTO_STEP_MS` (60 s), the first step landing `FIRST_STEP_MS` (20 s) in.
- Battery: `CertificateTax.CoreDrain` works one thread of its own in slices
  (`CORE_DRAIN_PER_STEP_NANOS` busy, `DRAIN_REST_MS` rest) only between
  `ON_START` and `ON_STOP`. Its own thread, so it never delays the certificate
  timers that slow the app on their own. Each start owns a fresh flag, so a
  quick stop/start cannot leave two threads burning.
- Nothing is stored: redeeming a valid ID drops the level to zero and both
  effects are disposed. The certificate page has to stay reachable at level 5 —
  it is the only way out.
- Never put this on the drawing path of the liquid-glass components: their
  appearance is a fixed requirement, and the tax is applied globally instead.

## Device names come from the Bluetooth alias (2026-12)

The name under the transport is the one the person set in Android's Bluetooth
settings, so a renamed speaker reads as renamed.

- `AudioRouting.bluetoothAlias` (`AudioDeviceInfo` → `BluetoothAdapter
  .getRemoteDevice(address).alias`, falling back to `name` below API 30)
  answers "which device is this", and `AudioRouting.nameOf` asks it first for
  `Kind.BLUETOOTH`, ahead of `AudioDeviceInfo.productName`.
- `AudioOutputStatus` re-reads it on `ACTION_ACL_CONNECTED/DISCONNECTED`,
  `ACTION_NAME_CHANGED`, `ACTION_ALIAS_CHANGED` and `STATE_ON` of the adapter,
  so a rename while music plays updates the caption without a restart.
