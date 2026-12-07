[![forthebadge](https://forthebadge.com/badges/made-with-kotlin.svg)](https://forthebadge.com)
[![forthebadge](https://forthebadge.com/badges/60-percent-of-the-time-works-every-time.svg)](https://forthebadge.com)
[![forthebadge](https://forthebadge.com/badges/works-on-my-machine.svg)](https://forthebadge.com)
[![forthebadge](https://forthebadge.com/badges/built-with-love.svg)](https://forthebadge.com)

# SecretKeeper
A plugin for JetBrains IDEs that helps protect sensitive information from being exposed

## Features
- Blur mode hides sensitive files until you confirm; Mask mode shows them with every value hidden behind ••••••
- Configurable sensitive-file patterns and allowlist, plus a team-shared `.secretkeeper` file
- Detects secrets (cloud keys, tokens, private keys, random-looking strings) in any file, with an inspection and
  optional masking. Can load rules from `.gitleaks.toml`
- Checks commits made through the IDE's built-in Git tool for sensitive files and newly added secrets
- Warns about sensitive files that are not in `.gitignore` or are already tracked by Git
- Masks secrets in diffs and previews, asks before copying them, re-hides on focus loss, tab switch or idle, and
  forces Blur in Presentation Mode
  
## Screenshots
<table>
  <tr>
    <td><img src="screenshots/open.png" alt="Opening a file"/>
    <td><img src="screenshots/commit.png" alt="Committing a file"/>
  </tr>
</table>

## Installation
- Download from the JetBrains marketplace! <br>
[![JetBrains Plugin Version](https://img.shields.io/jetbrains/plugin/v/25768)](https://plugins.jetbrains.com/plugin/25768-secretkeeper)

or

- Download `SecretKeeper.zip` from [releases](https://github.com/milkyicedtea/SecretKeeper/releases)

or

- Build from source: <br>
  Clone this repository, and use gradle to build.
    ```shell
    ./gradlew buildPlugin
    ```
  The current recommended gradle version is 8.10

- Follow [this official guide](https://www.jetbrains.com/help/idea/managing-plugins.html#install_plugin_from_disk) to install
  plugins from disk

## Issues & Feedback
If you encounter any issues or have suggestions, please feel free to let me know by opening an [issue](https://github.com/milkyicedtea/SecretKeeper/issues)
