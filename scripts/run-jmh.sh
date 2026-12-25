#!/usr/bin/env bash
set -e
cd "$(dirname "$0")/.."
mvn -q -f benchmarks/pom.xml clean package
mkdir -p benchmarks/results
java -jar benchmarks/target/benchmarks.jar "${1:-.*}" -prof gc -rf json -rff benchmarks/results/jmh.json | tee benchmarks/results/jmh.txt
