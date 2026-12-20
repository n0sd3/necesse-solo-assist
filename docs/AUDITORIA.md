# Auditoria técnica — estabilidade e desempenho (dez/2026)

Seis auditores revisaram o projeto, um por subsistema. Uma segunda passada tentou refutar cada achado. Só os
achados confirmados aparecem aqui. Todas as mudanças compilam com `./build.sh` contra o `Necesse.jar` real. As
APIs novas usadas (`Client.isSingleplayer`, `HumanMob`) foram conferidas com `javap`.

## Implementado

| Área | Problema | Correção |
|---|---|---|
| Escopo | ESP, mira e automações rodavam também em servidor multijogador; só a Colônia checava | `Ctx.current()` retorna `null` fora de singleplayer (portão único de tudo) |
| Bridge | Os `Method` dos delegates eram estáticos comuns, lidos pelas threads de render, tick e Server Thread sem publicação segura | Um objeto imutável `Delegates`, publicado num único campo `volatile`; `unload()` zera antes de fechar o loader |
| Bridge | `call()` engolia qualquer erro sem log | Desembrulha `InvocationTargetException` e registra no máximo uma vez a cada 10 s |
| Agent | Um hook cujo método-alvo mudou numa atualização do jogo contava como "ok" | Confere `getDeclaredMethod` antes; avisa `hook X inactive` e não conta |
| Ciclo de vida | Saída do mundo, pânico e descarregar tinham listas de limpeza diferentes (pânico não soltava a tecla de mira travada) | `Hooks.leaveWorld()` único, cada passo isolado; também solta o input falso e reseta a mira |
| Hooks | Código de recuperação nos `catch` podia lançar e pular o resto | `Hooks.safe(...)` em volta de cada recuperação |
| Config | `save()` truncava o arquivo antes de escrever (crash = config perdida) | Escreve `.tmp`, faz `fsync` e move atomicamente |
| Config | Arquivo ilegível era sobrescrito com os padrões | Guarda uma cópia `soloassist.properties.corrupt-<ts>` |
| Build | `rm -rf build` antes de compilar: erro de compilação apagava os jars; caminhos repetidos em 5 scripts | Compila em `build/.stage` e troca os jars só no sucesso; `env.sh` com checagem de JDK e jogo; classes aninhadas de `Bridge`/`Agent` vão para o jar do loader |
| ESP | Exceção no laço de mobs derrubava itens e projéteis no mesmo quadro | Cada passada tem o próprio `try/catch` |
| ESP | Nome em cache por tipo de mob mostrava o mesmo nome para todos os humanos (colonos, mercadores) | `HumanMob` não usa o cache |
| Painel | `worldNow - Long.MIN_VALUE` estourava e marcava "em luta" sem luta | `Num.within` trata o sentinela |
| Esquiva | `threatSince` sobrevivia a pausas e à troca de mundo, e a esquiva disparava na hora ao voltar | Zerado no retorno antecipado e em `Evade.onLeftWorld()` |
| Autônomo | A* (2000 iterações) rodava a cada tick quando não havia rota | Cache negativo por alvo durante o intervalo de replanejamento |
| Autônomo | Tile de colônia rejeitado voltava sempre como alvo (laço) | Vai para `badTiles` |
| Menu | Arrastar o menu não marcava a config para salvar | `markDirty()` |
| Testes | Nenhum teste | `soloassist.util.Num` (lógica pura) + `./test.sh` sem framework (19 testes) |

## Adiado (confirmado, mas muda comportamento ou exige mais validação no jogo)

- **Delegates sem reflexão** (interface no jar do loader, assinaturas primitivas). Hoje `Control.isDown` passa por
  `Method.invoke` com boxing a cada chamada. É o maior ganho de desempenho restante, mas mexe no contrato
  loader/core e exige reiniciar o jogo para testar.
- **Ataque automático depende do passe de desenho** (`AimAssist.drawWorld` publica o alvo usado por `Combat`; com
  `hideUI` o ataque para). Mover para o tick muda o comportamento.
- **Sonda da Colônia** só é instalada no início do `ServerTickThread.run()`. Depois de descarregar e recarregar no
  mesmo mundo, ela não volta até reabrir o mundo.
- `AimAssist.isWeapon` e `Combat.isWeapon` são quase iguais, mas não idênticos (`Combat` exclui `ToolDamageItem`). Não
  unifiquei para não mudar a mira.
- Índice de objetos compartilhado entre ESP e Radar (varredura duplicada). `getSelectBox()` é chamado duas vezes por
  mob. Mapeamento de painéis repetido em 6 `switch`. Em `Crafting`, o mesmo ingrediente em dois slots é contado duas
  vezes.

## Checklist no jogo (não verificável fora dele)

1. Reinicie o jogo (Bridge/Agent mudaram), `./start.sh`. No log: `injected, 12/12 hooks` e nenhum `hook ... inactive`.
2. Mundo solo: menu, ESP, radar, painéis, mira e uma automação funcionam como antes.
3. `./reload.sh` três vezes seguidas, depois Ctrl+Shift+Delete (descarrega) e de novo (carrega). Não deve aparecer
   `delegate ... failed` no log.
4. Pânico liga/desliga: menu e painéis somem; ao desligar, os resultados do localizador continuam.
5. Entre num servidor multijogador: nada do Solo Assist aparece nem age.
6. Arraste o menu, feche o jogo e confira que a posição foi salva.
