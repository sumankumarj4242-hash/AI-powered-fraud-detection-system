@echo off
cd /d "%~dp0"
if not exist out mkdir out
javac -encoding UTF-8 -d out src\com\kavach\*.java || (pause & exit /b 1)
java -cp out com.kavach.Main %*
pause
