# Contributing to LingXi Harness Agent

This repository is the execution framework the LingXi desktop application runs on. Bug reports, fixes and
features are welcome.

Open an issue before writing a large change so the design can be agreed first, and ask when the requirement is
unclear instead of guessing at it. A module that only exists because someone wished for it, with no authoritative
fact behind it, is rejected rather than maintained.

## Prerequisites

- JDK 21 — the parent POM compiles with `--release 21`.
- No local Maven installation: use the wrapper (`./mvnw`, or `mvnw.cmd` on Windows).

## Build and Test

```bash
./mvnw -B -ntp test
```

The parent POM declares seven modules; build one of them while iterating with `-pl <module> -am`. The release
pipeline signs artifacts with GPG at the `verify` phase, so a full `verify` needs the key skipped:

```bash
./mvnw -B -ntp verify -Dgpg.skip=true
```

CI runs the same build on JDK 21:

```bash
./mvnw -B -ntp test -Dsurefire.failIfNoSpecifiedTests=false -Dgpg.skip=true
```

## Code Conventions

- Comments and Javadoc are written in English.
- A comment states what the code does now. History stays in git: no "migrated in v1" markers in code.
- More than 5 parameters on a method: carry them in a record or an entity. More than 3 constructor parameters:
  use a builder. No more than 3 overloads of one method in a class.
- Leave no runtime logs, scratch scripts or unused files behind. The commit is the deliverable.

## Fix the Cause, Not the Symptom

- No patch-style fixes. Locate the root cause first; when the fix grows into a refactor, state that in the issue
  or pull request and justify the shape from architecture, maintainability and production stability.
- Every new collaborating class needs one clear responsibility. If it cannot be justified on reuse, decoupling
  and separation of concerns, it does not belong in the change.
- When something breaks, read the real output and fix what it shows instead of hiding it behind another retry.

## Defensive Code: Only What You Can Justify

- Add a guard when you can name the failure it prevents. Branches you cannot justify are deleted — the type, a
  single entry point or the existing call order already covers them.
- An error leaves by one of two exits: a recoverable case returns an actionable result, an unrecoverable one fails
  explicitly. Never swallow it silently, never retry without bound, never disable a feature "to be safe".
- Security boundaries — permissions, resource cleanup, external input — stay strict, and keep a way back: after a
  refusal the user must still be able to recover.
- A new flag, gate or handshake states who sets it, who clears it, and what happens when it is never cleared. If
  that cannot be written down, it is not added.

## Testing

- Match the verification effort to the blast radius. The affected module's tests plus a full compile are the
  evidence for a local change; a full test sweep is not the default.
- Test behaviour at the boundaries other modules can observe. Keep the count restrained — a suite that has to be
  rewritten whenever a line moves is a liability.
- Do not assert strictly on content that is expected to change.

## Commits and Pull Requests

- One commit per bug fix or feature, so it can be reverted on its own. End with a clean working tree.
- Messages follow Conventional Commits: `type(scope): summary`, where `type` is one of `feat`, `fix`, `refactor`,
  `chore`, `test`. The summary is imperative, lower case and has no trailing period; a breaking change carries a
  `!` before the colon (`feat(loop)!: ...`). The body states the motivation and the impact.
- Review the staged file list before committing: another person's work must not ride along in your commit.
- Open pull requests against `main`. CI builds and tests on JDK 21 for pushes and pull requests targeting `main`
  and `develop`.

## License

Apache License 2.0 — see [LICENSE](LICENSE). Contributions intentionally submitted for inclusion are provided
under the same terms.
