# Security assessment (pre-publication)

Scope: the whole repository as it would be published (Python reference tool, Kotlin core and Android app, TypeScript web app and documentation, CI and Pages workflows). Date of assessment: 2026-12-20. Every automated scan was run against exactly the files git would publish, plus the full commit history where noted.

## Method and results

| Check | Tool / method | Result |
|---|---|---|
| Secrets in the full history (28 commits) | gitleaks | none |
| Secrets in the publishable tree (173 files) | gitleaks, validated with a planted canary that it detected | none |
| Personal data in every historical revision | search of all revisions for a private term list, plus a separate search for host names, paths, device brands, handles and sibling project names | none |
| Commit authorship | all 28 commits use a GitHub no-reply address; no attribution trailers | clean |
| npm dependencies | `npm audit` | 0 vulnerabilities (production and development) after the upgrades below |
| Python dependencies | pip-audit | none |
| Android dependencies | OSV database queries for direct dependencies | 1 advisory, build tooling only (see accepted risks) |
| Static analysis | semgrep with the default, TypeScript, Kotlin, Python, GitHub Actions, secrets, XSS and OWASP rule sets | 5 findings: 4 fixed, 1 false positive |
| Workflow analysis | zizmor, strictest persona | 0 findings left |
| Android manifest and code review | manual | see below |
| Parser review | manual, plus tests | see below |
| Web content-security policy | manual review of the shipped policy | see below |

## Findings fixed during the assessment

1. **Vulnerable build tooling (3 critical, 8 moderate).** Development-only packages (the Vite dev server, the Vitest UI, a CSS parser pulled in by an optional plugin). None shipped to users and production dependencies had none. Upgraded Vite and Vitest to current releases and **removed the Preact Vite plugin** (JSX compiles through the TypeScript settings), which also removed about ten transitive packages.
2. **CSV formula injection.** The web exporter already neutralised spreadsheet formulas; the Python and Kotlin exporters did not. All three now prefix such cells with a quote on export and remove it on import, with round-trip tests in each suite.
3. **Dependabot without a cooldown** (four findings): a 7-day cooldown now applies to every ecosystem, so brand-new package releases are not proposed immediately.
4. **Unpinned Gradle distribution and wrapper.** The Gradle distribution checksum is pinned and CI validates the wrapper jar against Gradle's official checksums.
5. **Test tool installed outside the lockfile in CI.** `playwright-core` is now an exact-pinned dev dependency in the lockfile.
6. **Workflow hygiene.** Permissions are documented, jobs are named, every third-party action is pinned to a commit SHA, checkouts do not persist credentials.

## Accepted risks and false positives

- **Exported Android activity** (semgrep). The launcher entry and the USB-attached filter require it. The activity does not read any data from incoming intents.
- **Mutable PendingIntent** for the USB permission request. Android needs it to attach the result. The intent is explicit and aimed at the app's own package, and the receiver is not exported.
- **Kotlin Gradle plugin 2.0.21, advisory GHSA-r937-wjx7-w2jp** (unsafe deserialisation in the Kotlin build cache metadata, fixed in 2.4.20). It affects the build machine only and needs a poisoned shared build cache; CI does not share a cache with untrusted input. Upgrading across several Kotlin versions without a local Android build is risky, so Dependabot will propose it.
- **`style-src-attr 'unsafe-inline'`** in the web content-security policy, needed for a few inline style attributes (progress bars). Scripts have no `unsafe-inline` and no `eval`.
- **No clickjacking header on GitHub Pages.** `frame-ancestors` cannot be set from a meta tag and Pages cannot send custom headers. Impact is low: browsers do not grant serial or camera access to cross-origin frames without an explicit permissions policy.
- **`usb-serial-for-android`** is distributed through JitPack and the vulnerability database has no data for it. It is a widely used library; its version is pinned.
- **Parse warning on the generated `gradlew` script** from semgrep: harmless.

## Review notes

**Web app.** No `localStorage`, `sessionStorage`, cookies, IndexedDB, `eval`, `new Function` or `innerHTML`. The only `fetch` loads the site's own demo file. The one place HTML is inserted is the documentation, which is rendered at build time with raw HTML escaped, links limited to `https`, in-page and `mailto`, and images dropped. Names from radios, QR codes and files are displayed through Preact's text rendering. The content-security policy allows scripts, styles, images and connections only from the site itself.

**Untrusted input.** QR shares: size limits before and during decompression (64 KiB output cap, streaming), unknown keys and prototype-pollution keys rejected, counts capped. Backups (`.dm32bak`): entry-name allow-list (no paths), declared-size caps checked before extraction, SHA-256 verified. CSV: row-level rejection, formula defusing. Pictures: decoded by the browser or by Pillow, then resampled to a fixed size. All imports pass through the same validation as manual edits before reaching a block that can be written.

**Writes to hardware.** Allow-listed blocks only, calibration never written, read-back verification, refusal when the radio no longer matches the base read, dry run by default on the command line, review screen before any write in both apps.

**Android.** No internet permission, `allowBackup="false"`, no WebView, no FileProvider, no logging calls, no shell execution, files only through the system file picker. The error dialog shows the last bytes exchanged with the radio; a user who shares a screenshot of it shares that data.

**Workflows.** Triggers are `push` to the default branch, `pull_request` and manual runs. There is no `pull_request_target` and nothing runs untrusted code with secrets: secrets are not available to workflows triggered from forks. The release job alone has write access. The signing key exists only as repository secrets. Pages deployment is inert until a repository variable is set, so merging the workflow alone publishes nothing.

## Not covered

- A penetration test of the live site (it does not exist yet), Android lint, dynamic testing of the Android app on a device, and any review of the third-party libraries' own code beyond vulnerability databases.
- Transitive Android dependencies (only direct ones were looked up).
- Hardware-level safety of writes on firmware versions other than the one the project was developed against.

## Before the repository is made public

Decisions and settings that belong to the owner:

1. **Licence.** A `LICENSE` file (MIT, holder "DM32 Tools contributors") is drafted. Without a licence, others have no right to use the code. Confirm or replace it.
2. **Launcher icon artwork.** The Android icon is an illustration supplied by the owner and shows a radio with the manufacturer's name on its label. Confirm that the artwork can be published under the project's licence and that the label is acceptable, or replace it with the generic icon used by the web app.
3. **Owner identity.** The repository lives under a personal account, and commits carry its no-reply address. The numeric ID in that address is public through the account. If anonymity matters, publish from a separate account or organisation.
4. **Existing releases.** Twenty-two pre-release APKs exist. They become public with the repository. Older ones were signed with throwaway keys; consider deleting releases before `v0.1.6`.
5. **Repository settings** to enable at the same time: secret scanning and push protection, Dependabot alerts and security updates, private vulnerability reporting, a branch ruleset on the default branch requiring the CI checks, Actions limited to pinned actions with approval required for workflows from outside collaborators and read-only default workflow permissions.
6. **Pages and the domain.** Point the domain's DNS at GitHub Pages, **verify the domain** in the account's Pages settings first (this prevents someone else claiming it), enable "Enforce HTTPS", then set the `PAGES_ENABLED` repository variable to publish.
