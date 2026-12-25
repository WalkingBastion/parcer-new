@echo off
cd /d "%~dp0\.."
call mvn -q -f benchmarks\pom.xml clean package
if not exist benchmarks\results mkdir benchmarks\results
set FILTER=%1
if "%FILTER%"=="" set FILTER=.*
java -jar benchmarks\target\benchmarks.jar "%FILTER%" -prof gc -rf json -rff benchmarks\results\jmh.json
