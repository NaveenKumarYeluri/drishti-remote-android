# Contributing

## Commits

- Small, focused commits: one feature, fix, test group or doc change per commit.
- Conventional prefixes: `feat(core):`, `feat(app):`, `fix:`, `test:`, `docs:`, `ci:`, `build:`,
  `chore:`. Use the body to explain *why*, not *what*.
- Commit only when the change is coherent; CI must be green on `main`. If a pushed commit breaks
  CI, fix it in a follow-up commit (do not rewrite pushed history).
- Author identity: GitHub noreply address only
  (`NaveenKumarYeluri <246624554+NaveenKumarYeluri@users.noreply.github.com>`).
- Never commit generated files, build output, local configuration, keystores or secrets.

## Privacy and security

- No personal data in the repo: real names, personal emails, local user paths, device IDs,
  session history, settings files, or captured screenshots.
- Never log passwords, one-time codes, SRP material, clipboard text, screen content or file bytes.
- Do not weaken `.gitignore`. New secret-like file types must be added to it.
- Release keystores live only in the owner's offline backup and GitHub Actions secrets.
- The app sends nothing to third parties: only the chosen host/relay and, with consent, the public
  GitHub Releases API.

## Resource rules

- The owner's PC has no JDK/Android SDK installed. GitHub Actions is the authoritative build; do
  not install large toolchains locally.
- If you do build locally, keep it capped: `gradle.properties` already limits Gradle to a 2 GB heap
  and 2 workers, with parallel execution off. Prefer `./gradlew :core:test` while iterating.
- Clean up temporary files you create (temp downloads, scratch folders, test output).

## Code style

- Kotlin official style, 4-space indentation, trailing commas in multi-line argument lists.
- `:core` stays free of Android imports. Protocol code is pure Kotlin/JVM and covered by JUnit
  tests. Every wire-format change needs a test vector.
- App UI is Jetpack Compose + Material 3; screens are stateless and driven by ViewModels.
- Keep `AGENTS.md` current when the state, toolchain or next steps change.

## Protocol changes

- The Windows repository is the protocol source of truth. If Android needs a host/protocol change,
  make the smallest fix in the Windows repo as a separate commit, update `docs/PROTOCOL.md` in both
  repos, and add matching tests in `:core`.
- Backward compatibility: additive optional JSON fields only; never renumber packet kinds or
  change crypto parameters without bumping the protocol version.

## Pull requests

- CI must pass: `:core:test`, `:app:assembleDebug`, `:app:testDebugUnitTest`, `:app:lintDebug`.
- Describe the user-visible change and how it was verified (CI run, device test, or both).
