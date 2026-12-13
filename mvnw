#!/usr/bin/env sh
set -eu

if command -v mvn >/dev/null 2>&1; then
  exec mvn "$@"
fi

echo "Apache Maven is required. Install Maven or replace this shim with the full Maven Wrapper distribution." >&2
exit 127
