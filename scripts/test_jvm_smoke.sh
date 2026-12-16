#!/usr/bin/env bash
# Focused standalone smoke tests, not a replacement for the Gradle suites.
set -euo pipefail
: "${JAVA_HOME:?Set JAVA_HOME to a JDK 17 installation}"
: "${KOTLIN_HOME:?Set KOTLIN_HOME to a Kotlin 2.0.21 distribution}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
k="$KOTLIN_HOME/bin/kotlinc"
coroutines="$KOTLIN_HOME/lib/kotlinx-coroutines-core-jvm.jar"
"$k" PhoneAgent/core/agent/src/main/kotlin/dev/phoneagent/observation/UiChangeSignal.kt \
  benchmarks/performance_lab/UiChangeSignalHarness.kt -cp "$coroutines" -include-runtime -d "$tmp/signal.jar"
"$JAVA_HOME/bin/java" -cp "$tmp/signal.jar:$coroutines" UiChangeSignalHarnessKt
"$k" PhoneAgent/core/geometry/src/main/kotlin/dev/phoneagent/observation/Rect2.kt \
  PhoneAgent/core/agent/src/main/kotlin/dev/phoneagent/actions/Action.kt \
  PhoneAgent/core/agent/src/main/kotlin/dev/phoneagent/agent/AgentModels.kt \
  PhoneAgent/core/agent/src/main/kotlin/dev/phoneagent/policy/PolicyModels.kt \
  PhoneAgent/core/agent/src/main/kotlin/dev/phoneagent/policy/ApprovalLedger.kt \
  PhoneAgent/core/agent/src/main/kotlin/dev/phoneagent/service/GuardedActionRunner.kt \
  benchmarks/performance_lab/GuardedRunnerHarness.kt -cp "$coroutines" -include-runtime -d "$tmp/guard.jar"
"$JAVA_HOME/bin/java" -cp "$tmp/guard.jar:$coroutines" GuardedRunnerHarnessKt
