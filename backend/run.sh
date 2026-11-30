#!/bin/sh
set -e
cd "$(dirname "$0")"
mkdir -p out
javac -encoding UTF-8 -d out src/com/kavach/*.java
exec java -cp out com.kavach.Main "$@"
