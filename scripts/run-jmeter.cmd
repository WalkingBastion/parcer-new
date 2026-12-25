@echo off
cd /d "%~dp0\.."
set LABEL=%1
if "%LABEL%"=="" set LABEL=run
set THREADS=%2
if "%THREADS%"=="" set THREADS=50
set DURATION=%3
if "%DURATION%"=="" set DURATION=120
if exist jmeter\results\%LABEL% rmdir /s /q jmeter\results\%LABEL%
mkdir jmeter\results\%LABEL%
jmeter -n -t jmeter\vacancy-load.jmx -l jmeter\results\%LABEL%\results.jtl -e -o jmeter\results\%LABEL%\report -Jthreads=%THREADS% -Jramp=20 -Jduration=%DURATION% -Jport=8080 -JdelayMs=50
