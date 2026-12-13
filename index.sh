#!/usr/bin/env bash
#
# index.sh — convenience wrapper around the Effective Retrieval CLI for indexing
# and querying a project.
#
# Usage:
#   ./index.sh <project-path> <command> [args...]
#
# Commands:
#   index                         Build/refresh the index for <project-path>.
#   status                        Show freshness + generation ids for the index.
#   search <query> [opts]         Search artifacts (e.g. --kind, --format plain).
#   get <artifact-id> [opts]      Fetch a single artifact.
#   trace <from-id> <to-id>       Shortest path between two artifacts.
#   traverse <from-id> [to-id]    Graph traversal from an artifact.
#   impact <artifact-id>          Reverse-dependency impact set.
#   explain <artifact-id>         Bounded flow explanation.
#   describe-structure <id>       Compact structure packet for an artifact.
#   list-clusters | describe-cluster <id> | cluster-for-artifact <id>
#   ... any other CLI command is passed through verbatim.
#
# Examples:
#   ./index.sh /project/path index
#   ./index.sh /project/path status
#   ./index.sh /project/path search "OrderService" --format plain
#   ./index.sh /project/path search "ORDERS" --kind db.table
#
# Notes:
#   * `index` persists the workspace under <project-path>/.effective-retrieval/.
#   * Read commands run in a fresh JVM; this script points them at the project
#     via EFFECTIVE_RETRIEVAL_ROOT so they reload the persisted index.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VERSION="0.1.0-SNAPSHOT"
# Feature 402: ER_JAR, when set, names the binary every ER loader runs (the benchmark harness and the
# moat-eval runner read the same variable), so a measurement cannot mix two builds.
JAR="${ER_JAR:-${SCRIPT_DIR}/retrieval-distribution/target/retrieval-distribution-${VERSION}.jar}"
# L6 — a caller-supplied JAVA_OPTS is ADDED TO, never replaced. This line used to
# *replace* the default whenever JAVA_OPTS was set, silently dropping the one flag
# whose absence produces the Lucene startup warnings the operator guide exists to
# avoid.
JAVA_OPTS="${JAVA_OPTS:-}"
NATIVE_ACCESS="--enable-native-access=ALL-UNNAMED"
case " ${JAVA_OPTS} " in
    *" ${NATIVE_ACCESS} "*) ;;
    *) JAVA_OPTS="${JAVA_OPTS:+${JAVA_OPTS} }${NATIVE_ACCESS}" ;;
esac

usage() {
    sed -n '2,40p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
    exit "${1:-2}"
}

[ $# -ge 2 ] || { echo "error: expected <project-path> <command> [args...]" >&2; usage 2; }

PROJECT_PATH="$1"; shift
COMMAND="$1"; shift

case "${PROJECT_PATH}" in
    -h|--help|help) usage 0 ;;
esac

[ -d "${PROJECT_PATH}" ] || { echo "error: project path is not a directory: ${PROJECT_PATH}" >&2; exit 2; }
PROJECT_PATH="$(cd "${PROJECT_PATH}" && pwd)"

# Build the shaded CLI jar on first use (or after a clean).
if [ ! -f "${JAR}" ]; then
    echo "==> building CLI jar (first run)…" >&2
    (cd "${SCRIPT_DIR}" && ./mvnw -q -pl retrieval-distribution -am package -DskipTests)
fi

# --- JVM memory policy (contract L) -------------------------------------------
# `set -euo pipefail` is on (:32) and macOS ships bash 3.2, so EVERY launch below
# sits in a condition position and the option accumulator is a plain string, never
# an array. A bare probe aborts the script on exactly the older JDK the probe
# exists to protect, and `bash -n` catches none of it — this block is verified by
# EXECUTION (IndexShLauncherTest), never by linting.

# L2 — resolve `java` ONCE, and probe the binary that will actually be exec'd. A
# bare assignment would abort under `set -e` with no message at all, which is
# strictly worse than today's `java: command not found` / 127.
if ! JAVA="$(command -v java)"; then
    echo "error: no 'java' on PATH" >&2
    exit 127
fi

# L3 — one listing launch decides existence AND default value, per flag.
# -XX:+PrintFlagsFinal writes the flags to stdout while -version writes to stderr,
# so stdout is the payload and stderr is discarded. Guarded: a JVM that cannot
# list its flags yields an empty listing, which treats every candidate as absent —
# the fail-safe direction (R-6). No JDK version string is parsed anywhere.
if ! LISTING="$("${JAVA}" -XX:+PrintFlagsFinal -version 2>/dev/null)"; then
    LISTING=""
fi

# Reads one candidate out of the listing: absent | already-default | candidate.
er_flag_state() {
    er_wanted="$1"
    er_state="absent"
    while read -r er_kind er_name er_eq er_value er_rest; do
        if [ "${er_name}" = "${er_wanted}" ]; then
            if [ "${er_value}" = "true" ]; then
                er_state="already-default"
            else
                er_state="candidate"
            fi
        fi
    done <<ER_LISTING_EOF
${LISTING}
ER_LISTING_EOF
    printf '%s' "${er_state}"
}

# L7 — the accumulator is a plain STRING. "${arr[@]}" on an empty array aborts
# under `set -u` in bash 3.2, and an empty accumulator is a normal outcome.
ER_OPTS=""
ER_FLAG_LABEL=""

# L4 — acceptance is proven before a flag is passed, per flag and never per JVM.
# An unrecognised -XX: aborts JVM startup before main, so the omit branch below is
# a REQUIRED outcome and the script must survive reaching it.
er_select_flag() {
    case "$2" in
        absent) ER_FLAG_LABEL="omitted:absent"; return 0 ;;
        already-default) ER_FLAG_LABEL="omitted:already-default"; return 0 ;;
    esac
    if "${JAVA}" "$1" -version >/dev/null 2>&1; then
        ER_OPTS="${ER_OPTS:+${ER_OPTS} }$1"
        ER_FLAG_LABEL="added"
    else
        ER_FLAG_LABEL="omitted:rejected"
    fi
}

er_select_flag "-XX:+UseCompactObjectHeaders" "$(er_flag_state UseCompactObjectHeaders)"
ER_COMPACT_LABEL="${ER_FLAG_LABEL}"
er_select_flag "-XX:+UseStringDeduplication" "$(er_flag_state UseStringDeduplication)"
ER_DEDUP_LABEL="${ER_FLAG_LABEL}"

# L5 — the heap term, and the operator always wins. Whitespace-split token PREFIX
# match over BOTH variables: a launcher reading JAVA_OPTS alone would append its
# percentage on top of an operator's escape-hatch -Xmx, where the command line
# typically beats JAVA_TOOL_OPTIONS — a silent, total override.
er_has_heap_term() {
    for er_token in $1; do
        case "${er_token}" in
            -Xmx*|-Xms*|-XX:MaxRAM*) return 0 ;;
        esac
    done
    return 1
}

# "${JAVA_TOOL_OPTIONS:-}" is never bare: unset is the COMMON case and a bare
# reference aborts under `set -u` for almost every operator.
#
# The population is these TWO variables, which is what FR-011 pre-registers. It is
# deliberately not widened to _JAVA_OPTIONS or JDK_JAVA_OPTIONS, and the omission
# costs the operator NOTHING in effect: an explicit -Xmx arriving through either of
# them still beats the MaxRAMPercentage this script appends, so the operator's heap
# wins on such a launch exactly as it does on the two branches below. What is lost
# is only the L8 LABEL — that launch reports `added:MaxRAMPercentage=50`, which is
# true of what ER contributed but does not name the term that actually decided the
# heap. Widening the population would add two values to L8's pinned closed
# vocabulary after the gates read it, so it is recorded here rather than taken.
if er_has_heap_term "${JAVA_OPTS}"; then
    ER_HEAP_LABEL="omitted:operator-set:JAVA_OPTS"
elif er_has_heap_term "${JAVA_TOOL_OPTIONS:-}"; then
    ER_HEAP_LABEL="omitted:operator-set:JAVA_TOOL_OPTIONS"
else
    # R-7: a percentage delegates to UseContainerSupport, which applies it to the
    # container memory limit. ER emits no absolute heap size of its own, and reads
    # no host or container memory file to compute one — an absolute number is the
    # thing that gets SIGKILLed under a limit ER cannot see.
    ER_OPTS="${ER_OPTS:+${ER_OPTS} }-XX:MaxRAMPercentage=50"
    ER_HEAP_LABEL="added:MaxRAMPercentage=50"
fi

# L8 — one line, on stderr, in a pinned closed vocabulary, printed exactly once.
printf 'er.jvm.launcher: opts=[%s] compact-object-headers=%s string-deduplication=%s heap=%s\n' \
    "${ER_OPTS}" "${ER_COMPACT_LABEL}" "${ER_DEDUP_LABEL}" "${ER_HEAP_LABEL}" >&2

# L1 — one policy, BOTH exec branches, all ER options before -jar (L7/FR-022).
if [ "${COMMAND}" = "index" ]; then
    # `index` takes the project root as a positional argument.
    exec "${JAVA}" ${JAVA_OPTS} ${ER_OPTS} -jar "${JAR}" index "${PROJECT_PATH}" "$@"
else
    # Read commands resolve the persisted index from EFFECTIVE_RETRIEVAL_ROOT.
    exec env EFFECTIVE_RETRIEVAL_ROOT="${PROJECT_PATH}" \
        "${JAVA}" ${JAVA_OPTS} ${ER_OPTS} -jar "${JAR}" "${COMMAND}" "$@"
fi
