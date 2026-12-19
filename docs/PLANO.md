# Solo Assist — plano das próximas etapas

Escrito em 2026-12-19. Cada etapa é independente o bastante para ser entregue e testada sozinha, nesta ordem.
Marcações de viabilidade: **confirmado** = a API existe no jar do jogo (checado com `javap`); **a investigar** = só dá
para saber lendo o código do jogo com mais calma; **só em jogo** = depende de teste jogando.

Regras que valem para todas as etapas:

- Tudo novo nasce com liga/desliga próprio no menu (tecla O) e respeita a chave geral de automação (U) quando age sozinho.
- Nada altera vida, dano ou itens; as ações passam pelos mesmos caminhos do teclado e do mouse.
- Seu clique e seu movimento sempre vencem qualquer automação.
- Depois de cada etapa: compilar, injeção de teste fora do jogo, e você reinicia pelo `start.sh` para validar.

---

## Etapa 1 — Mira e escolha de alvo

**Objetivo:** a mira deixar de depender só do cursor e errar menos.

| # | O que | Como | Viabilidade |
|---|---|---|---|
| 1.1 | Travar alvo | Tecla fixa o inimigo sob/perto do cursor; a mira e o ataque automático passam a usar o alvo travado até ele morrer, sair do alcance ou você destravar. Marcador visível no alvo. | confirmado (reaproveita `AimAssist.find`) |
| 1.2 | Alternar alvo | Segunda tecla pula para o próximo inimigo válido, por ordem de distância. | confirmado |
| 1.3 | Prioridade de alvo | Opção no menu: mais perto do cursor (atual), mais perto de você, menor vida, chefe primeiro, quem te acertou por último. | confirmado; "quem te acertou" usa o gancho de dano que já existe |
| 1.4 | Força da mira | Controle de 0 a 100%: em vez de grudar no alvo, a mira fica entre o cursor e o alvo na proporção escolhida. | confirmado |
| 1.5 | Antecipação com munição | Somar o modificador de velocidade da flecha/bala em uso (`ArrowItem.modVelocity`, `BulletItem.modVelocity`) ao cálculo atual. | confirmado a API; qual munição o jogo vai gastar é **a investigar** |
| 1.6 | Ataque só quando vale | O ataque automático espera o alvo entrar no alcance real da arma e ter linha de visão; hoje ele pode gastar munição e mana à toa. | confirmado |
| 1.7 | Foco das invocações | Ao travar um alvo, mandar as invocações atacarem o mesmo alvo (o jogo já tem "foco de invocação": `getSummonFocusMob`). | API existe; o caminho para definir o foco pelo cliente é **a investigar** |

- **Arquivos:** `AimAssist.java` (seleção, trava, força), `auto/Combat.java` (1.6), `Config`, `Keys`, `ui/Menu.java`, `Esp.java` (marcador).
- **Configurações novas:** prioridade de alvo, força da mira, travar alvo ligado/desligado, foco das invocações.
- **Teclas novas:** travar alvo e próximo alvo. Sugestão a confirmar contra as teclas do jogo: T e G.
- **Riscos:** trava em alvo que some da tela ou muda de nível (precisa soltar sozinha); força parcial pode parecer "mira solta" com armas de corpo a corpo.
- **Como testar:** boneco de treino e um grupo de zumbis à noite; arco com flechas diferentes em alvo correndo de lado.
- **Tamanho:** pequeno a médio. Edições diretas, sem subagentes; uma investigação curta para 1.5 e 1.7.

---

## Etapa 2 — Defesa e sobrevivência

**Objetivo:** você ver o perigo antes e o assistente reagir quando a coisa aperta.

| # | O que | Como | Viabilidade |
|---|---|---|---|
| 2.1 | Seta de projétil | Indicador na borda da tela para projéteis hostis vindo de fora da visão na sua direção. | confirmado (o ESP já detecta projéteis vindo em você) |
| 2.2 | Áreas de ataque no chão | Desenhar o contorno das áreas de ataque avisadas pelo jogo. Existem eventos próprios para isso (`GroundEffectEvent`, eventos `...Warning...`, ondas de choque). | os eventos existem; formato e raio de cada um são **a investigar**, chefe por chefe |
| 2.3 | Reação de emergência | Abaixo de um limiar de vida, além da poção: acionar a habilidade de conjunto e a de acessório, que o jogo já tem como teclas (`SET_ABILITY`, `TRINKET_ABILITY`). | confirmado que as teclas existem e que dá para simular; se a habilidade equipada é defensiva é **a investigar** |
| 2.4 | Vigia que recua | No modo Vigia com arma de distância, dar passos para longe de inimigos corpo a corpo, dentro de um raio curto do ponto inicial. | confirmado (movimento simulado já é usado na Coleta andando) |
| 2.5 | Reinvocar ajudantes | Com item de invocação na barra e menos invocações que o máximo, usar o item de novo fora de combate intenso. | contar invocações ativas pelo cliente é **a investigar** |
| 2.6 | Medidor de dano recebido | Registrar quem te acertou e quanto, para o aviso "quem te acertou" e para a Etapa 3. | confirmado (mesmo gancho do medidor de DPS, filtrando você como alvo) |

- **Arquivos:** `Esp.java` (2.1, 2.2), novo `auto/Defense.java` (2.3, 2.5), `auto/Autonomous.java` (2.4), `Dps.java` (2.6), `Config`, `Menu`.
- **Configurações novas:** limiar de emergência, quais habilidades usar, recuo do Vigia e raio, reinvocar.
- **Riscos:** 2.2 é o item mais incerto do plano inteiro — pode cobrir só parte dos chefes. 2.3 pode gastar uma habilidade ofensiva com tempo de recarga longo se eu não conseguir classificar; começa desligada. 2.4 pode te encurralar contra parede; precisa checar colisão antes de andar.
- **Como testar:** um chefe inicial para 2.1 e 2.2; inimigos comuns com pouca vida para 2.3; Vigia numa área aberta para 2.4.
- **Tamanho:** médio a grande. Um subagente em sonnet para mapear os eventos de aviso (2.2) e as habilidades (2.3); o resto direto.

---

## Etapa 3 — Informação de combate

**Objetivo:** entender a luta enquanto ela acontece e depois dela.

| # | O que | Como | Viabilidade |
|---|---|---|---|
| 3.1 | Painel de chefe | Quando há chefe: vida, seu DPS nele e tempo estimado até a morte; painel arrastável como os outros. | confirmado |
| 3.2 | Medidor por arma | Separar o dano causado por arma/origem (arma na mão, invocações, efeitos). | parcial: dano direto confirmado; dano de veneno/fogo não traz o autor e fica como "efeitos" |
| 3.3 | Resumo da luta | Ao sair de combate: duração, dano causado e recebido, maior golpe, poções usadas; uma linha no chat e detalhe no menu. | confirmado |
| 3.4 | Checklist pré-luta | Com item de invocação de chefe na mão: lista o que falta — poções de efeito, comida, munição, vida/mana cheias. | confirmado para poções, comida e munição; durabilidade não se aplica se o jogo não tiver |
| 3.5 | Conjuntos de equipamento | O jogo já tem conjuntos de itens (`ITEM_SET_0` a `ITEM_SET_3`). Em vez de recriar, mostrar no painel qual está ativo e permitir trocar automático por situação (ex.: conjunto 2 ao travar um chefe). | confirmado que existem; troca automática é opcional |

- **Arquivos:** `Dps.java` (vira medidor completo), `InfoPanel.java`, novo painel de chefe em `ui/Panels.java`, `Menu`.
- **Configurações novas:** mostrar painel de chefe, resumo no chat, checklist, troca automática de conjunto.
- **Riscos:** baixos; é quase tudo leitura e desenho. Atenção só ao custo por quadro do medidor.
- **Como testar:** boneco de treino para conferir números contra o DPS que o próprio jogo mostra; uma luta de chefe.
- **Tamanho:** médio. Sem subagentes.

---

## Etapa 4 — Funções novas fora do combate

**Objetivo:** tirar tarefas chatas do caminho.

| # | O que | Como | Viabilidade |
|---|---|---|---|
| 4.1 | Localizador de itens | Campo de busca no menu; lista os baús que têm o item, com quantidade, e marca no radar/mundo. | confirmado para baús já carregados perto de você e para o estoque da colônia pelo servidor interno |
| 4.2 | Ajudante de fabricação | Escolher um item e ver a receita, o que você já tem (mochila + baús conhecidos) e o que falta. | confirmado (`Recipes.getRecipesFromResult`, ingredientes por receita) |
| 4.3 | Marcadores no mapa | Tecla cria um marcador onde você está; marcador automático no local da morte. Usa os marcadores do próprio mapa do jogo. | confirmado (`addMapMarker`); se persistem entre sessões é **só em jogo**, senão eu salvo no arquivo de configuração |
| 4.4 | Fazenda | Novo modo autônomo: colher plantações no último estágio ao alcance e replantar se houver semente. | estágios confirmados (`SeedObject.isLastStage`); replantar reutiliza o caminho de "usar item no bloco" |
| 4.5 | Tochas automáticas | Em caverna, com luz abaixo de um limiar e sem tocha por perto, acionar a tecla de tocha do jogo (`PLACE_TORCH`). | confirmado que a tecla existe; onde ela coloca a tocha é **só em jogo** |
| 4.6 | Abrir sem terminal | Um aplicativo/atalho clicável que faz o papel do `start.sh`. | confirmado |

- **Arquivos:** novos `ui/Finder.java`, `ui/Crafting.java`, `auto/Farm.java`, `auto/Torch.java`; `Radar.java`, `Menu`, `Autonomous.java`, `start.sh`.
- **Teclas novas:** criar marcador. O resto fica no menu.
- **Riscos:** 4.1 só enxerga baús cujo conteúdo o jogo já mandou para o cliente; baús longe aparecem como "não visto". 4.4 e 4.5 gastam sementes e tochas, então têm limite por minuto e começam desligadas.
- **Como testar:** base com vários baús para 4.1 e 4.2; uma horta pequena para 4.4; uma caverna para 4.5.
- **Tamanho:** grande; é a etapa com mais código novo. Vale dividir em duas entregas: 4.3 + 4.5 + 4.6 (rápidas) e depois 4.1 + 4.2 + 4.4.

---

## Antes de começar

A versão 2 (menu, painéis arrastáveis, automações e modos autônomos) ainda não foi usada de verdade em jogo. As Etapas 1
a 4 mexem nos mesmos arquivos; se houver defeito na versão 2, ele vai aparecer misturado com as novidades. O ideal é
você jogar um pouco com ela e me contar o que viu antes ou junto da Etapa 1.
