#!/bin/bash
# Recompila e recarrega o codigo novo no jogo aberto, sem fechar o jogo (so o "core"; mudancas nos patches/Bridge pedem reiniciar).
set -euo pipefail
cd "$(dirname "$0")"
./build.sh
/opt/homebrew/opt/openjdk@17/bin/java -cp build/inject Inject build/SoloAssist.jar reload
