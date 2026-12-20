# Solo Assist

Assistente para mundos **solo** do Necesse (ESP discreto, radar, painéis, aim assist suave, automações e modos
autônomos), carregado como Java agent no processo do jogo. Não altera vida, dano nem itens.

- Compilar: `./build.sh` · Abrir o jogo e injetar: `./start.sh` · Recarregar a lógica sem reiniciar: `./reload.sh`
- Sem terminal: dê dois cliques em `Solo Assist.app` (faz o papel do `start.sh`; o registro fica em `~/Library/Logs/SoloAssist-launcher.log`).
- Testes da lógica pura (sem o jogo): `./test.sh`
- Caminhos do JDK e do `Necesse.jar` ficam em `env.sh` (sobrescreva com `SOLO_JDK` / `NECESSE_JAR`).
- Só funciona em mundo **singleplayer**: em servidor multijogador tudo fica inativo (`Ctx.current()`).
- Mudanças em `Agent`, `Bridge` ou `patches/` exigem reiniciar o jogo; o resto recarrega com `./reload.sh`.
- Categoria **Combate** (aimbot, silent aim, triggerbot, kill aura, auto combate, esquiva, kite, fuga, chefes, ESP de combate): [docs/COMBATE.md](docs/COMBATE.md)
- Plano das etapas: [docs/PLANO.md](docs/PLANO.md) · Auditoria técnica: [docs/AUDITORIA.md](docs/AUDITORIA.md)

Projeto não afiliado ao Necesse nem aos seus autores. Use por sua conta e risco, só em mundos seus.

## Licença

[PolyForm Noncommercial 1.0.0](LICENSE): você pode usar, estudar, modificar e compartilhar o código para qualquer fim
**não comercial**; vender ou usar comercialmente não é permitido. É uma licença de código-fonte aberto à leitura, não
uma licença "open source" no sentido da OSI.
