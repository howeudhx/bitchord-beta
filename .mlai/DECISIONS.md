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
