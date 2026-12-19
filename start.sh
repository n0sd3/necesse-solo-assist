#!/bin/bash
# Abre o Necesse (se ainda nao estiver aberto) e injeta o Solo Assist no processo do jogo.
set -euo pipefail
cd "$(dirname "$0")"
JDK=/opt/homebrew/opt/openjdk@17/bin
LOG="$HOME/Library/Application Support/Necesse/latest-log.txt"
[ -f build/SoloAssist.jar ] || ./build.sh
if ! pgrep -f Necesse.jar >/dev/null; then
  echo "Abrindo o Necesse pela Steam..."
  open "steam://rungameid/1169040"
  for i in $(seq 1 120); do pgrep -f Necesse.jar >/dev/null && break; sleep 1; done
  pgrep -f Necesse.jar >/dev/null || { echo "O Necesse nao abriu."; exit 1; }
  # espera o cliente terminar de iniciar antes de injetar
  for i in $(seq 1 60); do grep -q "Started client" "$LOG" 2>/dev/null && break; sleep 1; done
  sleep 5
fi
"$JDK/java" -cp build/inject Inject build/SoloAssist.jar
