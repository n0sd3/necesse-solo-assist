#!/bin/bash
# Testes da logica pura (sem o jogo): compila src/soloassist/util e test/ e roda cada *Test.
set -euo pipefail
cd "$(dirname "$0")"
source ./env.sh
solo_need_jdk
OUT=build/test
rm -rf "$OUT" && mkdir -p "$OUT"
"$JDK/javac" --release 8 -Xlint:-options -d "$OUT" $(find src/soloassist/util test -name '*.java')
status=0
for t in $(cd test && find . -name '*Test.java' | sed 's|^\./||; s|\.java$||; s|/|.|g'); do
  echo "== $t"
  "$JDK/java" -cp "$OUT" "$t" || status=1
done
exit $status
