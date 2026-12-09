# Decisions

## First-launch terms and privacy gate (2026-12)

The terms, rules and privacy notice must be accepted before the app is usable.
It is a full-screen `Dialog` mounted last in `MainActivity` (`ServiceTermsGate`
in `ui/screens/ServiceTerms.kt`), so it sits above onboarding, the certificate
notice and the player: no back press, no outside tap.

- Document: `app/src/main/assets/legal/service_terms.md`, parsed by the shared
  `parseTermsDocument` (`#` title, `##` section, `###` clause, `**bold**`,
  `> ` status facts, `! ` closing line).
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

## An expired certificate closes the app (2026-12)

Access is what a lapsed certificate costs, not speed. `CertificateStore`
`.accessLocked` is true from the day the certificate is expired, and also when
the saved ID is one the API no longer knows — a user with no usable
certificate has no usable app.

- `CertificateAccessGate` (`ui/screens/CertificateNotice.kt`) is mounted above
  the app root in `MainActivity`: a full-screen `Dialog` with no back press and
  no outside tap, one action — enter a certificate. Nothing under it is
  reachable.
- `PlaybackService` refuses `play()` on the same flag, so a notification
  button, a headset key or a car remote is not a way round it, and it pauses a
  running track the moment the flag flips.
- Nothing new is stored. `redeem()` writes the certificate, applies it, and
  `clearLapse` drops the flag, so a valid ID reopens the app on the spot. The
  test ID installs an expired certificate on purpose, which is how the lock is
  exercised on a device.
- The expiry notice ("confirm and continue") no longer appears while locked:
  continuing is not possible, so offering it would be a lie. The five-day
  ladder (`lockReached`, `LISTENING_LOCK_DAYS`) stays as the second gate and as
  the lapse tests pin it, but it no longer decides anything.

## What the frame tax is, now that the app is gated (2026-12)

`CertificateFrameTax` and the ladder behind it are unchanged: 7 ms
(`FRAME_TAX_PER_STEP_NANOS`) of real arithmetic before every frame, a 45 ms
stall (`HITCH_PER_STEP_NANOS`) every `220 - level * 38` frames, paid from a
`Choreographer.FrameCallback` so it lands before layout and delays touches,
plus `CertificateTax.CoreDrain` on its own thread between `ON_START` and
`ON_STOP`.

- It is skipped while `accessLocked`: the certificate page is the only way out
  of the app and is not made to stutter as well.
- The liquid-glass components' appearance is a fixed requirement, so the tax
  never goes on their drawing path; it is applied globally instead.

## The sleeve's clip holds still whenever the sleeve moves (2026-12)

A video cover decodes straight through the player's movements unless it is
held, and that cost lands on exactly the frames the eye is on. One list decides
it — `sleeveMoving()` in `ui/player/NowPlayingScreen.kt` — for the still that
stands in and for `pausedForTransition` at every clip call site.

- The sheet's own travel counts, not `docking()` alone: that one answers "not
  moving" until the bar's cover has been measured, and always when the bar has
  none, so a run's first open used to decode all the way through. `dockMoving`
  is `docking()` or the sheet laid out and not fully open.
- The queue's settle counts: released, `queueSlide` animates on after
  `queueDragging` goes false, and the clip used to restart inside that settle.
- Resuming waits `CANVAS_RESUME_SETTLE_MS` (120 ms) past the movement for every
  provider, not just a full-screen Spotify Canvas, so the decoder's start-up
  does not land on the last moving frames. The still stands in until the clip
  paints, so nothing blinks.
- The liquid-glass drawing path is not touched: the clip is paused and the
  still is drawn in its place, as it already was for the collapse into the
  lyrics or the queue.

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
