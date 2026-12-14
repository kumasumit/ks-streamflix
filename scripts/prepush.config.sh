# This app's settings for scripts/prepush.sh (the template is ks-utility's scripts/prepush.sh): what the DEV build's
# Version job (ks-suite-check) and ci.yml run, for what a round touches. Commands run from the repository root.
# Tests are never served from the Gradle build cache here (--no-build-cache): a cached pass hid two stale tests from a push (2026-12-06).
# The ledger (specs/issues.md) is checked too: an SF-0xx row marked fixed needs a test marked "// issue: SF-0xx" (SF-033 once failed a DEV build for this).
KOTLIN_PATHS='(\.kts?$|\.ps1$|^gradle/|^(shared|mobile|desktop|tv|scripts)/|^specs/|^\.github/|^ks-utility$)'
KOTLIN_CMDS=(
  "node ks-utility/typescript/tools/suite-check.mjs . --rehearsal"
  "ANDROID_HOME=\${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools} ./gradlew --console=plain --no-build-cache -Pstreamflix.trains=A,B check"
  # SF-034: no automatic-pairing code in the production artifacts (built by the check above), then the DEV-only tests with it compiled in.
  "bash scripts/check-no-dev-pairing.sh"
  "ANDROID_HOME=\${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools} ./gradlew --console=plain --no-build-cache -PksVariant=dev -Pstreamflix.trains=A,B :shared:client:desktopTest --tests '*DevAutoPair*' --tests '*ProductionHasNoAutoPair*' :shared:desktop-client:test --tests '*DevPairArgument*'"
)
