@echo off
cd /d "%~dp0\.."
if not exist logs mkdir logs
set EXTRA=
if "%1"=="naive" set EXTRA=--app.perf.global-lock=true --app.perf.fetch-join=false
java -Xms512m -Xmx512m -XX:+UseG1GC -Xlog:gc*:file=logs/gc.log:time,uptime,level,tags:filecount=5,filesize=20m -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=logs/ -XX:NativeMemoryTracking=summary -Dcom.sun.management.jmxremote.port=9010 -Dcom.sun.management.jmxremote.authenticate=false -Dcom.sun.management.jmxremote.ssl=false -Dcom.sun.management.jmxremote.local.only=true -Djava.rmi.server.hostname=127.0.0.1 -jar target\vacancy-parser-1.0.0.jar %EXTRA%
