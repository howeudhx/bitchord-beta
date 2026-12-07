# Decisions

## First-launch terms and privacy gate (2026-12)

The terms, rules and privacy notice must be accepted before the app is usable.
It is a full-screen `Dialog` mounted last in `MainActivity` (`ServiceTermsGate`
in `ui/screens/ServiceTerms.kt`), so it sits above onboarding, the certificate
notice and the player: no back press, no outside tap.

- Document: `app/src/main/assets/legal/service_terms.md`, parsed by the shared
  `parseTermsDocument` (`#` title, `##` section, `###` clause, `**bold**`).
- Consent is stored as a version, not a boolean:
  `AppSettings.acceptedServiceTermsVersion` (pref `service_terms_version`).
  The gate shows while `accepted < ServiceTerms.VERSION`.
- The "accept" button unlocks only after the document is scrolled to its end.
- `ServiceTermsDocumentTest` parses the shipped asset (structure, no markup
  leaks, substantive clauses kept, no paste damage).

To change the document: edit the asset, keep the test counts in step, and raise
`ServiceTerms.VERSION` so every install is asked again.
