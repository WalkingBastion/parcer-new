#!/usr/bin/env bash
set -e
cd "$(dirname "$0")/.."
mkdir -p logs
MODE="${1:-optimized}"
EXTRA=""
if [ "$MODE" = "naive" ]; then
  EXTRA="--app.perf.global-lock=true --app.perf.fetch-join=false"
fi
JVM_OPTS="-Xms512m -Xmx512m -XX:+UseG1GC \
 -Xlog:gc*:file=logs/gc.log:time,uptime,level,tags:filecount=5,filesize=20m \
 -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=logs/ \
 -XX:NativeMemoryTracking=summary \
 -Dcom.sun.management.jmxremote.port=9010 \
 -Dcom.sun.management.jmxremote.authenticate=false \
 -Dcom.sun.management.jmxremote.ssl=false \
 -Dcom.sun.management.jmxremote.local.only=true \
 -Djava.rmi.server.hostname=127.0.0.1"
exec java $JVM_OPTS -jar target/vacancy-parser-1.0.0.jar $EXTRA
