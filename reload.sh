#!/bin/bash
# Recompila e recarrega o codigo novo no jogo aberto, sem fechar o jogo (so o "core"; mudancas nos patches/Bridge pedem reiniciar).
set -euo pipefail
cd "$(dirname "$0")"
source ./env.sh
solo_need_jdk
./build.sh
"$JDK/java" -cp build/inject Inject build/SoloAssist.jar reload
