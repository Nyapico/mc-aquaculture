#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
OUT="${BUILD_DIR:-$ROOT/build}"
DIST="${DIST_DIR:-$ROOT/dist}"
API="${PAPER_API:-/home/user/.gradle/caches/modules-2/files-2.1/io.papermc.paper/paper-api/1.21.4-R0.1-SNAPSHOT/2d5144ae0f5ff6f3881bc3199b83e954ab9c5d92/paper-api-1.21.4-R0.1-SNAPSHOT.jar}"
FISH="${FISH_JAR:-$ROOT/../fish/dist/FishingSystem-1.4.0.jar}"
CP="$API:$FISH"
for library in "$ROOT/../NationSystem/libs/"*.jar; do
  [ -f "$library" ] && CP="$CP:$library"
done
mkdir -p "$OUT/classes" "$DIST"
find "$ROOT/domaquaculture/src/main/java" -name '*.java' > "$OUT/sources.txt"
"$JAVA_HOME/bin/javac" --release 21 -encoding UTF-8 -cp "$CP" -d "$OUT/classes" @"$OUT/sources.txt"
cp -r "$ROOT/domaquaculture/src/main/resources/." "$OUT/classes/"
"$JAVA_HOME/bin/jar" --create --file "$DIST/DomAquaculture-0.1.0.jar" -C "$OUT/classes" .
echo "Built $DIST/DomAquaculture-0.1.0.jar"
