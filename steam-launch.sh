#!/bin/bash
# Opcoes de inicializacao do Necesse na Steam:  ~/Documents/NecesseAssistant/steam-launch.sh %command%
# Sobe o jogo normalmente e, em segundo plano, injeta o Solo Assist assim que o cliente termina de iniciar.
DIR="$(cd "$(dirname "$0")" && pwd)"
JDK=/opt/homebrew/opt/openjdk@17/bin
LOG="$HOME/Library/Application Support/Necesse/latest-log.txt"
[ -f "$DIR/build/SoloAssist.jar" ] || "$DIR/build.sh" >/dev/null 2>&1
(
  START=$(date +%s)
  for i in $(seq 1 240); do
    sleep 1
    pgrep -f Necesse.jar >/dev/null || continue
    # so vale o log desta sessao (o arquivo e recriado a cada abertura)
    [ -f "$LOG" ] && [ "$(stat -f %m "$LOG")" -ge "$START" ] && grep -q "Started client" "$LOG" && break
  done
  sleep 5
  "$JDK/java" -cp "$DIR/build/inject" Inject "$DIR/build/SoloAssist.jar" >>"$DIR/build/steam-launch.log" 2>&1
) >/dev/null 2>&1 &
exec "$@"
