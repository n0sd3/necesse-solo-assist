#!/bin/bash
# Descarrega o Solo Assist do jogo aberto (sem fechar o jogo). Para carregar de novo: ./reload.sh ou Ctrl+Shift+Delete.
cd "$(dirname "$0")"
source ./env.sh
solo_need_jdk
"$JDK/java" -cp build/inject Inject build/SoloAssist.jar unload
