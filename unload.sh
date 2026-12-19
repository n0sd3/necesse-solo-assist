#!/bin/bash
# Descarrega o Solo Assist do jogo aberto (sem fechar o jogo). Para carregar de novo: ./reload.sh ou Ctrl+Shift+Delete.
cd "$(dirname "$0")"
/opt/homebrew/opt/openjdk@17/bin/java -cp build/inject Inject build/SoloAssist.jar unload
