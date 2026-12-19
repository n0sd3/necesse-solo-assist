#!/bin/bash
# Compila o agente (build/SoloAssist.jar) e o injetor (build/inject)
set -euo pipefail
cd "$(dirname "$0")"
JDK=/opt/homebrew/opt/openjdk@17/bin
GAME="$HOME/Library/Application Support/Steam/steamapps/common/Necesse/Necesse.app/Contents/Resources/Necesse.jar"
rm -rf build && mkdir -p build/classes build/inject
"$JDK/javac" --release 8 -Xlint:-options -cp "$GAME" -d build/classes $(find src -name '*.java')
printf 'Agent-Class: soloassist.Agent\nCan-Retransform-Classes: true\nCan-Redefine-Classes: true\n' > build/manifest.txt
# loader jar (system class path, never replaced): Agent, Bridge, patches. Core jar: everything else, hot-swappable.
"$JDK/jar" cfm build/SoloAssist.jar build/manifest.txt -C build/classes soloassist/Agent.class -C build/classes soloassist/Bridge.class -C build/classes soloassist/patches
(cd build/classes && find . -name '*.class' ! -path './soloassist/patches/*' ! -name 'Agent.class' ! -name 'Bridge.class' | sed 's|^\./||' > ../core-files.txt)
"$JDK/jar" cf build/SoloAssistCore.jar -C build/classes @build/core-files.txt 2>/dev/null || (cd build/classes && "$JDK/jar" cf ../SoloAssistCore.jar $(cat ../core-files.txt))
"$JDK/javac" -d build/inject injector/Inject.java
echo "ok: build/SoloAssist.jar + build/SoloAssistCore.jar"
