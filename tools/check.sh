#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-or-later
# Run from any directory. All fixtures are synthetic and all HTTP is loopback.
set -eu
cd "$(dirname "$0")/.."
case "${1:-}" in
  ""|--full|--browser) ;;
  *) echo "Usage: sh tools/check.sh [--full|--browser]" >&2; exit 2 ;;
esac
scala-cli test scala tests/*.test.scala --server=false --jvm system
if [ "$#" -gt 0 ]; then
  ROOTS_SCALA_CP=$(scala-cli compile scala --server=false --jvm system --print-class-path)
  test -n "$ROOTS_SCALA_CP"
  export ROOTS_SCALA_CP
  python -m unittest discover -s tests -v
  if [ "$1" = --browser ]; then python tools/browser_smoke.py; fi
fi
