#!/bin/bash
# Caminhos compartilhados pelos scripts (source "$DIR/env.sh"). Pode sobrescrever com variaveis de ambiente:
#   SOLO_JDK=/caminho/do/jdk/bin  NECESSE_JAR=/caminho/Necesse.jar
if [ -z "${SOLO_JDK:-}" ]; then
  if [ -x /opt/homebrew/opt/openjdk@17/bin/javac ]; then SOLO_JDK=/opt/homebrew/opt/openjdk@17/bin
  elif JH=$(/usr/libexec/java_home -v 17 2>/dev/null); then SOLO_JDK="$JH/bin"
  else SOLO_JDK=/opt/homebrew/opt/openjdk@17/bin; fi
fi
JDK="$SOLO_JDK"
GAME="${NECESSE_JAR:-$HOME/Library/Application Support/Steam/steamapps/common/Necesse/Necesse.app/Contents/Resources/Necesse.jar}"
NECESSE_LOG="$HOME/Library/Application Support/Necesse/latest-log.txt"
solo_need_jdk() { [ -x "$JDK/java" ] || { echo "JDK 17 nao encontrado em $JDK (defina SOLO_JDK)." >&2; exit 1; }; }
