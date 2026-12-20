#!/bin/bash
# Compila o agente (build/SoloAssist.jar), o core (build/SoloAssistCore.jar) e o injetor (build/inject).
# Compila numa pasta temporaria e so troca os jars no fim: um erro de compilacao nao apaga a versao que funcionava,
# e o jogo aberto nunca le um jar pela metade.
set -euo pipefail
cd "$(dirname "$0")"
source ./env.sh
solo_need_jdk
[ -f "$GAME" ] || { echo "Necesse.jar nao encontrado em $GAME (defina NECESSE_JAR)." >&2; exit 1; }
[ -x "$JDK/javac" ] || { echo "javac nao encontrado em $JDK." >&2; exit 1; }
mkdir -p build
STAGE=build/.stage
rm -rf "$STAGE" && mkdir -p "$STAGE/classes" "$STAGE/inject"
trap 'rm -rf "$STAGE"' EXIT
"$JDK/javac" --release 8 -Xlint:-options -cp "$GAME" -d "$STAGE/classes" $(find src -name '*.java')
printf 'Agent-Class: soloassist.Agent\nCan-Retransform-Classes: true\nCan-Redefine-Classes: true\n' > "$STAGE/manifest.txt"
# loader jar (system class path, never replaced): Agent, Bridge (and its nested classes), patches.
# Core jar: everything else, hot-swappable.
(cd "$STAGE/classes" && find . -name '*.class' | sed 's|^\./||' > ../all-files.txt)
grep -E '^soloassist/(patches/|Agent(\$.*)?\.class$|Bridge(\$.*)?\.class$)' "$STAGE/all-files.txt" > "$STAGE/loader-files.txt"
grep -vxFf "$STAGE/loader-files.txt" "$STAGE/all-files.txt" > "$STAGE/core-files.txt"
(cd "$STAGE/classes" && "$JDK/jar" cfm ../SoloAssist.jar ../manifest.txt $(cat ../loader-files.txt))
(cd "$STAGE/classes" && "$JDK/jar" cf ../SoloAssistCore.jar $(cat ../core-files.txt))
"$JDK/javac" -d "$STAGE/inject" injector/Inject.java
rm -rf build/inject build/classes
mv "$STAGE/inject" build/inject
mv "$STAGE/classes" build/classes
mv -f "$STAGE/SoloAssist.jar" build/SoloAssist.jar
mv -f "$STAGE/SoloAssistCore.jar" build/SoloAssistCore.jar
cp "$STAGE/core-files.txt" build/core-files.txt
echo "ok: build/SoloAssist.jar + build/SoloAssistCore.jar"
