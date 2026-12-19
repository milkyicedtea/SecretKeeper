# Changelog

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## 0.2.1

### Fixed

- Unintentional use of an internal IDE API when restoring masked folds

## 0.2.0

### Added

- Protection modes, selectable in Settings | Tools | SecretKeeper: Blur hides the whole file until you confirm, Mask shows it
  with every value hidden behind ••••••
- Configurable sensitive-file patterns and allowlist, plus a team-shared `.secretkeeper` file in the project root
- Secret detection in all files (cloud keys, tokens, private keys, random-looking strings) as an inspection, with optional
  masking and support for rules from `.gitleaks.toml`
- Commit check for sensitive files and newly added secrets, with a review dialog that shows the committed content
  masked, an explicit "Commit Anyway" / "Cancel Commit" choice, and "Add to .gitignore". Stopping the commit leaves
  new files unstaged, as they were before
- Warning on project open about sensitive files that are not ignored or are already tracked by Git
- Secrets are masked in diffs and previews
- Confirmation before copying a secret to the clipboard
- Re-hide on focus loss, tab switch or idle, and a Hide All Secrets action (Ctrl+Alt+Shift+B)
- Status bar widget showing the current mode
- Blur is forced while in Presentation Mode

### Changed

- Protected files open in the regular text editor, with highlighting and inspections, once revealed
- "Don't ask again for this file" option in the reveal dialog

### Fixed

- Opening several sensitive files in quick succession left some blurred without a prompt
- Switching tabs before answering the prompt left the file blurred
- A background thread was started for every opened sensitive file

## 0.1.7

### Added

- Support 2026.3.* (just a bit late)

## 0.1.6

### Removed

- Github actions plugin verification

## 0.1.5

### Added

- Support 2026.2.*

## 0.1.4

### Added

- Support 2025.3.*

## 0.1.3

### Added

- Support 2025.2.*

## 0.1.2

### Added

- Support 2025.1.*

## 0.1.1

### Added

- Support 2024.3.*

## 0.1.0

### Added

- Added warning and content blur for files containing sensitive data when opened
- Added confirmation prompt before committing sensitive files via the IDE's Git tool

### Fixed

- Resolved issue preventing files from saving after closing
