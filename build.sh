#!/bin/sh
set -eu
cd "$(dirname "$0")"
mkdir -p build
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
pkg=src/main/java/com/clementcombier/ipathway
javac --release 17 -d "$work/core" ipathway-core/"$pkg"/*.java
jar --create --file build/ipathway-core.jar -C "$work/core" .
javac --release 17 -cp build/ipathway-core.jar -d "$work/cli" ipathway-cli/"$pkg"/*.java
jar --create --file build/ipathway.jar --main-class com.clementcombier.ipathway.Main -C "$work/core" . -C "$work/cli" .
