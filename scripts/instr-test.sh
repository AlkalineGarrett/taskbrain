#!/usr/bin/env bash
# Run Android instrumentation tests against the emulator and print a readable
# pass/fail summary — no more one-off log-grepping.
#
#   scripts/instr-test.sh                              # whole suite
#   scripts/instr-test.sh ConsecutiveSavesNoOrphansFlowTest
#   scripts/instr-test.sh a.b.c.FooTest a.b.c.BarTest#someMethod
#   scripts/instr-test.sh --repeat 5 ConsecutiveSavesNoOrphansFlowTest
#
# --repeat N runs the target N times and prints a flakiness tally (a test that
# passes some runs and fails others is flaky, not a hard regression). Exit is
# non-zero if ANY run had a failing test.
#
# A bare class name is expanded to the org.alkaline.taskbrain package.
# Requires the env to be up first (scripts/test-env-up.sh --with-avd).
#
# What it does that the raw gradle task doesn't:
#   - waits for the AVD to be *stably* online (it blips offline at install time)
#   - retries the run on transient "device offline" / "No test results" aborts
#   - clears logcat before, dumps it after, and on failure prints the JUnit
#     failure message plus the app-process logcat lines that matter
#   - exits non-zero iff a test actually failed
#
# Env overrides: JAVA_HOME (default temurin-21), ANDROID_SDK, MAX_ATTEMPTS,
#   PKG (app process package, default org.alkaline.taskbrain.debug).

set -uo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

JAVA_HOME="${JAVA_HOME:-/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home}"
ANDROID_SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
ADB="$ANDROID_SDK/platform-tools/adb"
MAX_ATTEMPTS="${MAX_ATTEMPTS:-3}"
PKG="${PKG:-org.alkaline.taskbrain.debug}"
export JAVA_HOME

# These tests are EMULATOR-ONLY: they wire Firestore at 10.0.2.2 (reachable only
# from the AVD) and EmulatorTestSupport hard-refuses to run on a physical device
# (which would otherwise hit prod). If more than one device is attached (e.g. a
# phone plugged in alongside the AVD), pin adb + gradle to the emulator via
# ANDROID_SERIAL so we never run on the phone and get-state stays unambiguous.
if [ -z "${ANDROID_SERIAL:-}" ]; then
  ANDROID_SERIAL="$("$ADB" devices | awk '$2=="device" && $1 ~ /^emulator-/ {print $1; exit}')"
fi
if [ -z "$ANDROID_SERIAL" ]; then
  echo "No running emulator (AVD) found — instrumentation tests are emulator-only." >&2
  echo "Start one with scripts/test-env-up.sh --with-avd. Devices seen:" >&2
  "$ADB" devices -l >&2
  exit 1
fi
export ANDROID_SERIAL
echo "==> Target device: $ANDROID_SERIAL (emulator)"

LOG_DIR="$(mktemp -d "${TMPDIR:-/tmp}/instr-test.XXXXXX")"
GRADLE_LOG="$LOG_DIR/gradle.log"
LOGCAT="$LOG_DIR/logcat.txt"
RESULTS_DIR="app/build/outputs/androidTest-results/connected/debug"

# ── Parse flags ───────────────────────────────────────────────────────────────
REPEAT=1
while [ "$#" -gt 0 ]; do
  case "$1" in
    --repeat) REPEAT="$2"; shift 2 ;;
    --repeat=*) REPEAT="${1#*=}"; shift ;;
    *) break ;;
  esac
done

# ── Build the gradle test filter from args ────────────────────────────────────
FILTER_ARGS=()
if [ "$#" -gt 0 ]; then
  spec=""
  for a in "$@"; do
    # Anything not already fully-qualified (org.…) is under the app package.
    # Keys on the `org.` prefix, not on containing a dot, so subpackage names
    # like `saverefactor.FooTest` expand correctly.
    [[ "$a" == org.* ]] || a="org.alkaline.taskbrain.$a"
    spec="${spec:+$spec,}$a"
  done
  FILTER_ARGS=("-Pandroid.testInstrumentationRunnerArguments.class=$spec")
  echo "==> Target: $spec"
else
  echo "==> Target: entire connected test suite"
fi

# ── Device diagnostics (printed when the AVD won't settle) ────────────────────
device_status() {
  echo "    adb get-state: $("$ADB" get-state 2>&1 | tr -d '\r')"
  "$ADB" devices -l 2>&1 | sed 's/^/    /'
  echo "    sys.boot_completed: $("$ADB" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')"
}

# ── Wait for the AVD to be stably online ──────────────────────────────────────
wait_stable() {
  "$ADB" wait-for-device >/dev/null 2>&1 || return 1
  local stable=0
  for _ in $(seq 1 60); do
    if [ "$("$ADB" get-state 2>/dev/null | tr -d '\r')" = "device" ]; then
      stable=$((stable + 1)); [ "$stable" -ge 3 ] && return 0
    else
      stable=0
    fi
    sleep 1
  done
  return 1
}

# ── One attempt: clear logcat, run, dump logcat. Echo a sentinel for transients.
run_once() {
  # Drop any prior run's XML so parse_results can never report stale results as
  # if they were this run's.
  rm -rf "$RESULTS_DIR" 2>/dev/null || true
  "$ADB" logcat -c >/dev/null 2>&1 || true
  ./gradlew :app:connectedDebugAndroidTest -PuseFirebaseEmulator=true \
    ${FILTER_ARGS[@]+"${FILTER_ARGS[@]}"} >"$GRADLE_LOG" 2>&1
  local rc=$?
  "$ADB" logcat -d -v time >"$LOGCAT" 2>&1 || true
  # A run that never produced results (emulator dropped offline) is transient.
  if grep -qE "device offline|No test results|Could not load test results" "$GRADLE_LOG"; then
    return 99
  fi
  return $rc
}

# ── One completed run (settle + transient-offline retry), then parse ──────────
# Returns: 0 all-green, 1 a test failed, 2 could not complete. On !=2 the XML
# summary is already printed by the python parser.
run_completed() {
  local attempt=1
  while [ "$attempt" -le "$MAX_ATTEMPTS" ]; do
    echo "==> Attempt $attempt/$MAX_ATTEMPTS: settling device…"
    if ! wait_stable; then
      echo "    device not stably online; retrying"
      device_status
      attempt=$((attempt + 1)); sleep 3; continue
    fi
    echo "    running (gradle log: $GRADLE_LOG)"
    run_once
    local rc=$?
    if [ "$rc" -eq 99 ]; then
      echo "    ⚠ transient device-offline abort — retrying"
      attempt=$((attempt + 1)); sleep 3; continue
    fi
    # Only reached after a run that actually produced results — parse those.
    parse_results
    return $?
  done
  # Exhausted attempts without a single completed run — never parse stale XML.
  echo "==> FAILED: device never stably online / no completed run after $MAX_ATTEMPTS attempts." >&2
  device_status >&2
  return 2
}

# ── Parse the JUnit XML result(s) into a summary ──────────────────────────────
parse_results() {
python3 - "$RESULTS_DIR" "$LOGCAT" "$PKG" <<'PY'
import glob, os, re, sys, html
results_dir, logcat_path, pkg = sys.argv[1], sys.argv[2], sys.argv[3]

xmls = glob.glob(os.path.join(results_dir, "*.xml"))
if not xmls:
    print("\n==> No result XML found — the run did not complete.")
    sys.exit(2)

total = passed = failed = 0
failures = []  # (classname, name, message, stack)
for x in xmls:
    t = open(x, encoding="utf-8", errors="replace").read()
    for m in re.finditer(r'<testcase\b([^>]*?)(/>|>(.*?)</testcase>)', t, re.S):
        attrs, _, body = m.group(1), m.group(2), m.group(3) or ""
        name = (re.search(r'name="([^"]*)"', attrs) or [None, "?"])[1]
        cls  = (re.search(r'classname="([^"]*)"', attrs) or [None, "?"])[1]
        total += 1
        fm = re.search(r'<(failure|error)\b[^>]*?(?:message="([^"]*)")?[^>]*>(.*?)</(?:failure|error)>', body, re.S)
        if fm:
            failed += 1
            failures.append((cls, name, html.unescape(fm.group(2) or ""), html.unescape(fm.group(3) or "").strip()))
        else:
            passed += 1

print(f"\n==> Result: {passed}/{total} passed, {failed} failed")

if not failures:
    print("✅ all green")
    sys.exit(0)

# App-process logcat: keep our tags + exceptions, drop known system noise.
loglines = []
try:
    loglines = open(logcat_path, encoding="utf-8", errors="replace").read().splitlines()
except OSError:
    pass
# Match on the log *tag* (the `L/TAG( pid):` field) for our own components, so
# system services that merely mention the package name don't leak in. Plus
# crash markers and the planSave invariant, wherever they appear.
OUR_TAG = re.compile(r"[VDIWEF]/(TaskBrain\w*|NoteRepository|NoteStore|"
                     r"CurrentNoteViewModel|NoteReconstruction|Reconstruct\w*|"
                     r"DeltaPull\w*|ContentGuard\w*|EditorState|EditorController|"
                     r"InlineEdit\w*|FirebaseAuth)\s*\(")
CRASH = re.compile(r"FATAL EXCEPTION|E/AndroidRuntime|planSave invariant|"
                   r"invariant violation", re.I)
app_log = [l for l in loglines if OUR_TAG.search(l) or CRASH.search(l)]

for cls, name, msg, stack in failures:
    print(f"\n──────── FAILED: {cls}#{name}")
    if msg:   print(f"  {msg}")
    if stack:
        # first ~8 stack frames referencing our package or the assertion
        head = [ln for ln in stack.splitlines()][:12]
        for ln in head:
            print(f"    {ln}")

if app_log:
    print("\n──────── app-process logcat (filtered, last 40 lines):")
    for l in app_log[-40:]:
        print(f"  {l}")

print(f"\n(full gradle log + logcat under: {os.path.dirname(logcat_path)})")
sys.exit(1)
PY
}

# ── Dispatch: single run, or --repeat N with a flakiness tally ─────────────────
if [ "$REPEAT" -le 1 ]; then
  run_completed
  exit $?
fi

echo "==> Repeating $REPEAT times to gauge flakiness"
pass=0; fail=0; incomplete=0
declare -a VERDICTS
for i in $(seq 1 "$REPEAT"); do
  echo ""
  echo "########## run $i/$REPEAT ##########"
  run_completed
  case $? in
    0) pass=$((pass + 1));       VERDICTS+=("run $i: PASS") ;;
    1) fail=$((fail + 1));       VERDICTS+=("run $i: FAIL") ;;
    *) incomplete=$((incomplete + 1)); VERDICTS+=("run $i: INCOMPLETE (device)") ;;
  esac
done

echo ""
echo "==================== flakiness summary ===================="
for v in "${VERDICTS[@]}"; do echo "  $v"; done
echo "  -------------------------------------------------"
echo "  $pass passed, $fail failed, $incomplete incomplete (of $REPEAT)"
if [ "$fail" -gt 0 ] && [ "$pass" -gt 0 ]; then
  echo "  ⇒ FLAKY: passes some runs, fails others (not a hard regression)"
elif [ "$fail" -gt 0 ]; then
  echo "  ⇒ consistently FAILING across completed runs"
elif [ "$pass" -eq "$REPEAT" ]; then
  echo "  ⇒ consistently GREEN"
fi
[ "$fail" -eq 0 ] && exit 0 || exit 1
