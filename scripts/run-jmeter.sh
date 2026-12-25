#!/usr/bin/env bash
set -e
cd "$(dirname "$0")/.."
LABEL="${1:-run}"
THREADS="${2:-50}"
DURATION="${3:-120}"
OUT="jmeter/results/${LABEL}"
rm -rf "$OUT"
mkdir -p "$OUT"
jmeter -n -t jmeter/vacancy-load.jmx -l "$OUT/results.jtl" -e -o "$OUT/report" \
  -Jthreads="$THREADS" -Jramp=20 -Jduration="$DURATION" -Jport=8080 -JdelayMs=50
