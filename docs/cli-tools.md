# Service CLI tools

Use the official installed `teamcity`, `youtrack`, and `space` commands.
Scala development does not require an IntelliJ monorepo checkout. This
guide covers their setup and maintenance; it does not manage plugin build
tools or Scala's existing release applications.

## Setup and supported versions

Record each CLI's required minimum separately from the versions tested
locally, and recommend the latest stable release. Base minimums on required
capabilities or upstream requirements; testing a newer version alone does
not justify raising a minimum. Review releases during maintenance; ordinary
CLI use does not authorize an upgrade. Installation, upgrades, and companion
skill installation need explicit user approval.

| Command | Required minimum | Locally tested | Stable release checked on 2026-12-02 | Official setup |
|---|---|---|---|---|
| `teamcity` | 1.7.0 | 1.9.1 | [1.9.1](https://github.com/JetBrains/teamcity-cli/releases/tag/v1.9.1) | [TeamCity CLI](https://github.com/JetBrains/teamcity-cli#install) |
| `youtrack` | 0.8.1 | 0.8.2 | [1.0.0](https://github.com/JetBrains/youtrack-cli/releases/tag/v1.0.0) | [YouTrack CLI](https://github.com/JetBrains/youtrack-cli#install) |
| `space` | 194306 | 194306 | [194306](https://assets.service.jetbrains.space/cli/stable) | Official [Unix installer](https://assets.service.jetbrains.space/cli/install.sh) or [Windows installer](https://assets.service.jetbrains.space/cli/install.ps1) |

The TeamCity and YouTrack minimums follow the published IntelliJ guidance
at the recorded baseline; those exact versions were not exercised locally.
The Space skill targets the validated build 194306. YouTrack 1.0.0 is
recommended but was only reviewed through release notes and documentation,
not runtime-tested. Use the installed version's bundled guide and help.

Support macOS, Linux, and Windows wherever the official CLI supports the
platform and architecture. Use upstream platform instructions rather than
copying installers here. Record which platforms were actually exercised.

TeamCity and YouTrack offer official package-manager and script installs.
Space's official standalone installer supports macOS/Linux through
`install.sh` and Windows through `install.ps1`. For an approved setup:

```shell
curl -fsSL https://assets.service.jetbrains.space/cli/install.sh | sh
```

```powershell
irm https://assets.service.jetbrains.space/cli/install.ps1 | iex
```

Space defaults to `~/.local/bin` on Unix and
`%LOCALAPPDATA%\Programs\space` on Windows. Follow the installer's PATH
instructions, then verify the installed command with `space --version`.
This is the native CLI with `mr` commands, not the older JVM CLI for Space
hosting. Scala has no `tools/space.cmd`.

Scala's existing [`tools/youtrack`](../../tools/youtrack) launches its own
`YoutrackIntegration` application through `tools/run`. It is not the
official `youtrack` CLI and is outside this version policy. Do not invoke
it as an installation or service-CLI validation step: it can start sbt.

## Read the guide before service use

Read the version-matched official skills before TeamCity or YouTrack
operations:

```shell
teamcity skill guide
youtrack skill guide
```

Use the printed topic names to load detailed references. Command help
supplements the skill. Installed official skill stubs normally delegate
to these bundled guides, so a CLI upgrade also updates the guidance.
Separate skill installation is optional when the bundled guide is
available. Do not copy full upstream manuals into this repository.

Before Space operations, read the repository's
[Space CLI skill](../../.agents/skills/space-cli/SKILL.md). The inspected
Space build has no bundled `skill guide`, so this adapted skill is retained.
It uses explicit `-p SCL -r scala-plugin`; `IJ/scala-plugin` is not this
repository. Push branches with Git when authorized; Space does not push.

Repository [YouTrack writing rules](../../.agents/skills/youtrack-write-tickets/SKILL.md)
and [release-search rules](../../.agents/skills/youtrack-search-scala-plugin-release-tickets/SKILL.md)
still govern Scala workflows. TeamCity build searches should name a
`--job` or `--project`: an unscoped `run list` only searches the newest
5,000 builds on the server.

Use each CLI's documented authentication flow. For headless agents,
authentication must already be configured through supported mechanisms;
report missing access rather than searching for other credentials.
The Space skill gives its browser-login and `SPACE_TOKEN` error handling.
Keep machine paths, personal server choices, and experimental instructions
in `AGENTS.local.md` or personal agent configuration.

## Normal use and maintenance

On first use of a CLI in a session, check its local version against the
required minimum. Reuse that result for the session; check again if the
executable changes or a command exposes a compatibility problem.

Continue quietly when the installed version meets the task's requirements.
Do not run online release checks or suggest optional upgrades during
ordinary work. Being older than the latest release or the locally tested
version is not, by itself, a reason to ask for an upgrade.

Report a missing tool, a version below the required minimum, or a required
feature/fix with a concrete reason. Do not repeat the same recommendation
in the session after the user defers it, unless new information changes
the requirement. Do not turn a CLI's optional update notice into an upgrade
request when the installed version meets the task's requirements.

Run online release checks during an explicit maintenance review or when
investigating a concrete compatibility problem. Recurring automation is
future work tracked in [SCL-26595](https://youtrack.jetbrains.com/issue/SCL-26595).
Its schedule and implementation remain open; this guidance schedules no
checks or notifications.

## Updates and integrity

Version reporting, update checks, and upgrades are separate operations.
Inspect the installed version's help before using an update command.
The following checks do not install updates in the validated versions:

```shell
teamcity --version
youtrack --version
space --version
teamcity update --check
youtrack update --json
space update --check
```

Do not replace `youtrack update --json` with bare `youtrack update` during
an audit: the bare command can upgrade immediately in a terminal. Do not
accept an automatic update prompt without approval. Use the original
installation channel for an approved upgrade, then repeat version and
guide checks. Package-manager releases can lag upstream stable releases.

Integrity verification belongs to the official distribution channel, with
its actual guarantees recorded rather than a Scala-specific downloader:

| Channel inspected | Verification and update behavior |
|---|---|
| TeamCity | Package managers use their package metadata. The retrieved Unix installer downloads and extracts an HTTPS archive without an explicit checksum step. The installed CLI's `update --help` describes checksum and version verification for unmanaged Unix updates. These paths do not have identical guarantees. |
| YouTrack | Official installers check release `checksums.txt`. With `gpg` available, they also verify its signature against the pinned JetBrains key. Script-based upgrades reuse the installer. See [upstream details](https://github.com/JetBrains/youtrack-cli/blob/master/docs/portal/topics/youtrack-cli-security.md#installers-verify-release-checksums-and-signatures). |
| Space | Official installers and `space update` verify SHA-256 from the CDN. The checksum shares the payload's origin; this is not an independent signature. |

Do not introduce a custom verifier just to make these channels look alike.
If a required guarantee is missing, report the gap and propose the smallest
upstream or repository change separately.

When refreshing an existing installed skill, inspect local additions first.
Preserve personal additions in personal configuration or `AGENTS.local.md`;
do not overwrite them with an upstream skill update. Prefer the upstream
stub that reads the bundled guide over maintaining a full copied skill.

## Repeatable upstream review

Run this review on an explicit maintenance request, when updating these
integrations, or when a concrete upstream change or compatibility problem
requires it. A future scheduled audit can reuse the process. The process
does not grant installation, publication, or CI permissions.

1. Read this guide, `AGENTS.md`, and any `AGENTS.local.md`. Inventory the
   three installed commands, versions, installation channels, guides, and
   repository references. Keep local support out of shared changes.
2. Resolve the latest **published** IntelliJ `master`, and the official CLI
   stable releases. Record exact revisions, release versions, and the date.
   A local monorepo is optional. For example, use
   `git ls-remote ssh://git@git.jetbrains.team/ij/intellij.git refs/heads/master`,
   then `git archive --remote=ssh://git@git.jetbrains.team/ij/intellij.git <sha> <paths>`
   for the relevant files. Use exact paths and verify that each was returned.
3. Compare the upstream paths listed below with the recorded baseline.
   Follow generated guidance to its source. Official CLI releases, help,
   and bundled guides govern distribution and syntax; IntelliJ supplies
   reusable workflows; retain applicable Scala repository rules. Record
   deliberate differences and their reasons. Report an unresolved conflict
   instead of silently importing incompatible instructions.
4. For an adapted copy, compare old upstream, new upstream, and Scala's
   version. Preserve the listed Scala adaptations. Remove a local copy or
   workaround when upstream now covers its purpose. Review authentication,
   required versions, update behavior, integrity, wrappers, and skill changes.
   Keep unrelated monorepo policies and project-specific rules out.
5. Apply relevant guidance changes. Use read-only version/update checks,
   local help, and bundled guides. Use a limited service read only when
   needed to verify repository selection or another documented behavior.
   A missing CLI or login is a reported prerequisite; it does not authorize
   installation or credential discovery. Do not submit builds, Safe Merge,
   Safe Push, or CI to validate guidance. Space `safe-merge dry-run` submits
   CI builds even though it does not integrate changes.
6. Validate links, paths, skill metadata, command flags, and consistency
   across entry points. Record actual platform/version coverage and pending
   prerequisites. Documentation-only changes need no plugin compilation.
7. Update the provenance and audit record when repository changes result.
   Include adopted and skipped changes with reasons. For a no-change audit,
   report the checked revisions and outcome without a date-only commit;
   retain that result in the automation's run report. Do not advance an
   adoption baseline past changes whose applicability is still unresolved.

The person or automation preparing a change owns this review and its
report. Follow normal repository review and integration rules. If upstream
breaks a supported workflow, keep the last working guidance/version as the
baseline and report the incompatibility before raising the minimum.

### Upstream origins and Scala adaptations

Initial IntelliJ baseline: `eb7d176dfba9c7c457fb5b5bfc2ac5ef96a21e6f`,
published `master` checked on **2026-12-02** in
`ssh://git@git.jetbrains.team/ij/intellij.git`.

| Scala artifact | Upstream paths at that baseline | Retained purpose and Scala adaptations |
|---|---|---|
| [Space skill](../../.agents/skills/space-cli/SKILL.md) | `.agents/skills/space-cli/SKILL.md`, `tools/space.cmd` | Adapted workflow for build 194306, which has no bundled skill. Use installed `space` and `SCL/scala-plugin`; remove monorepo launcher paths and allowlists. Preserve MR reuse, username resolution, Git pushes, sign-in rules, and the distinction between CI-submitting `dry-run` and integrating `start`. |
| [AGENTS.md tool section](../../AGENTS.md#recommended-tools-and-connectors) and this guide | `.agents/skills/teamcity/SKILL.md`, `.agents/skills/youtrack/SKILL.md` | Adapted routing to official bundled guides, scoped TeamCity searches, and explicit authorization. Retain Scala's YouTrack writing rules and configured MCP fallback. Do not import monorepo write allowlists, other teams' field/visibility rules, or the YouTrack TypeScript adapter without a demonstrated Scala need. |
| [README navigation](../../README.md#documentation-conventions) and this maintenance process | Original Scala guidance | Keep one authoritative guide, with short pointers in entry points. No copied upstream implementation. |

Review these additional IntelliJ paths for integration changes:

- `AGENTS.md`, `community/.ai/guide.md`, and `.ai/partials/knowledge-mcps.md`:
  generated root guidance and its authoritative sources.
- `.agents/skills/INDEX.md`, `community/.ai/README.md`, and
  `community/.ai/render-guides.mjs`: discovery and generation conventions.
  Scala hand-maintains its guidance and has no shared skill index/generator.
- `.agents/skills/youtrack/scripts/youtrack.ts`: an adapter that delegates
  to installed `youtrack raw`, not a CLI installer.
- `community/tools/tool-wrapper.design.md`, `tool-wrapper.sh`,
  `tool-wrapper.cmd`, `tool-wrapper.ps1`, `polyglot-wrapper.sh`, and
  `polyglot-wrapper.cmd`: shared launcher infrastructure in that directory.
  IntelliJ's Space launcher uses it; TeamCity and YouTrack use installed
  commands. Scala copies none of these wrappers because official standalone
  installation meets the current requirements.

If a future need justifies a copied helper, record its local path, canonical
upstream path and exact commit, license, CLI version, reason for retention,
Scala changes, transitive helpers, and update checks here. Reuse shared
upstream infrastructure; keep adaptations small. For a pinned wrapper,
update the version/checksums and run its documented platform verification
after approval for any downloads. Never self-update a pinned cache binary.

### Initial audit result — 2026-12-02

- **Official sources:** TeamCity
  [v1.9.1 README](https://github.com/JetBrains/teamcity-cli/blob/d47bbf8c7fa6415eb4ef73d5d793f05eb7bb94dd/README.md),
  source commit `d47bbf8c7fa6415eb4ef73d5d793f05eb7bb94dd`; YouTrack
  [v1.0.0 README](https://github.com/JetBrains/youtrack-cli/blob/71611b43300528a4eb51cd5707c8cfb7b06d182a/README.md),
  source commit `71611b43300528a4eb51cd5707c8cfb7b06d182a`; their release
  notes, installed bundled guides, and official installers. Space's CDN
  stable pointer reported build 194306; both installer sources were reviewed.
- **Adopted:** standalone Space setup; bundled TeamCity/YouTrack guidance;
  version/update policy; scoped TeamCity searches; provenance and this audit
  procedure. Existing Scala YouTrack workflow skills remain applicable.
- **Skipped:** monorepo launchers, generators, service write allowlists,
  unrelated project rules, and the YouTrack adapter. None is needed for
  the documented Scala workflows. The existing Scala release tool is unchanged.
- **Runtime checks:** macOS ARM64, TeamCity 1.9.1 and YouTrack 0.8.2:
  versions, bundled guides, and read-only update checks passed. TeamCity is
  current; YouTrack reports 1.0.0 available. Space 194306 was invoked directly
  from an existing binary cache, without a monorepo launcher: version/help,
  read-only update check, and an MR list for the task branch targeting
  `idea263.release` in `SCL/scala-plugin` passed. No MR exists for that pair.
- **Coverage and prerequisites:** Linux and Windows setup was reviewed
  against upstream instructions, not executed. Standalone `space` is absent
  from this machine's PATH; approved installation and a PATH smoke check
  remain. YouTrack's recommended upgrade was not performed. No tools or
  skills were installed, and no builds or integration runs were submitted.
- **Integrity finding:** retain the TeamCity Unix installer checksum gap
  above; no custom replacement was added. Package/channel verification must
  be checked again when setup guidance changes.
