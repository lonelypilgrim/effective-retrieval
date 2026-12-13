#!/usr/bin/env bash
# Feature 160 — regenerate the real-JDK Javadoc HTML fixtures (the behavior under test; NOT
# hand-authored — the 149 lesson). PINNED JDK MAJOR: 25.
#
# Usage:
#   JAVA_HOME=/home/maks/Software/jvm/jdk-25.0.1 ./REGENERATE.sh
#
# The generated HTML under apidocs/** is committed as fixture DATA (excluded from the LOC budget).
# JavadocFixtureProvenanceTest asserts the JDK-25 <meta name="generator"> marker is present so a
# stale hand-edit is caught.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAVADOC="${JAVA_HOME:?set JAVA_HOME to a JDK 25 install}/bin/javadoc"

rm -rf "$HERE/apidocs"
mkdir -p "$HERE/apidocs"

# Both source roots are fed to javadoc: src/main/java (indexed by the java-source test) AND gensrc-dep/
# (the dep-only OnlyDoc type, deliberately NOT under src/main/java so it stays documents_unresolved).
"$JAVADOC" -quiet \
    -d "$HERE/apidocs" \
    -sourcepath "$HERE/src/main/java:$HERE/gensrc-dep" \
    org.example.matrix org.example.matrix.dep

echo "Regenerated apidocs with $("$JAVADOC" --version)"
