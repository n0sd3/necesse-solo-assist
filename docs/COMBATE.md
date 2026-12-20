# Categoria Combate

Menu (tecla do menu) → aba **Combate**, com as subabas **Aim, Attack, Movement, Defense, Visuals e Bosses**. No topo de
cada subaba há uma linha de estado ao vivo, atualizada 4 vezes por segundo. A lista "Ativo" do painel de informações
também mostra cada função ligada e o que ela está fazendo. Cada função tem um atalho próprio na aba Atalhos. Os novos
atalhos vêm sem tecla, porque todas as letras livres já estão em uso.

Só funciona em mundo **singleplayer** (`Ctx.current()`). Ações (atacar, andar, beber) passam pelos mesmos caminhos da
entrada real: `tryAttack` com a recarga do jogo (`Act.readyToAttack`), teclas simuladas (`InputFake`) e as ações rápidas
de poção. Nada altera vida, dano ou inventário. O movimento simulado fica desligado quando o servidor exige autoridade
estrita, e as suas teclas e cliques sempre vencem.

## Funções

| Subaba | Função | Config / atalho | Como funciona |
|---|---|---|---|
| Aim | Aimbot | `aimAssist`, `keyAimToggle` | Alvo pelo FOV e pela prioridade; previsão com a velocidade real do projétil (`Lead`). |
| Aim | Silent aim | `aimSilent`, `keySilentAim` | Reescreve só o ponto do ataque (patches `AimAttack` e `AimHandler*`); cursor e câmera não se mexem. Desligado, o ponto de ataque desliza até o alvo (`aimSmooth`). |
| Aim | FOV | `aimFovMode`, `aimRadius`, `aimFovDeg` | Raio em volta do cursor, ou cone a partir do jogador. |
| Aim | Target lock | `keyTargetLock`, `keyTargetCycle` | Já existia; agora exposto por `AimAssist.lockedMob()`. |
| Aim | Target priority | `aimPriority`, `aimTypeFirst`, `keyPriorityCycle` | 7 modos: cursor, distância, menor vida, chefe, último atacante, **ameaça**, **tipo** (chefe / atirador / rápido / forte). |
| Attack | Triggerbot | `fightTrigger`, `keyTrigger` | Ataca quando o cursor está dentro da caixa de um inimigo que está ao alcance e com linha de tiro. |
| Attack | Kill aura | `fightAura`, `keyAura` | Escolhe o melhor alvo ao alcance da arma e ataca com `Combat.attack` (mira silenciosa). |
| Attack | Auto combat | `fightAuto`, `keyAutoCombat` | Ver "Auto combate" abaixo. |
| Attack | NPC na frente | `avoidNpcFire` | Ataques automáticos esperam quando um morador, viajante ou animal está entre você e o alvo; o auto combate dá um passo para o lado. Invocações, mascotes e montarias não contam. |
| Attack | Auto weapon | `autoBestWeapon`, `fightWeaponContext` | Arma por faixa de alcance; com chefe por perto, a de maior DPS. |
| Movement | Auto dodge | `autoEvade`, `dodgeAreas`, `dodgeMelee` | Lê `FightThreats`: projéteis, áreas de dano ativas, investidas e avisos de chefe. |
| Movement | Auto kite | `fightKite`, `kiteMinTiles/MaxTiles` | Com arma a distância: recua abaixo do mínimo, aproxima acima do máximo (no auto combate) e anda de lado dentro da faixa. |
| Defense | Auto escape | `fightEscape`, `escapeHealth`, `escapeDanger` | Corre para a direção com mais espaço livre, para longe do perigo, pela camada de esquiva. Tem prioridade sobre todo o movimento. |
| Defense | Auto heal | `autoPotion`, `healPredict` | Também bebe antes, se o dano a caminho levaria a vida abaixo do limite. |
| Defense | Auto buff | `autoBuffPotions`, `buffBossOnly`, `buffMinEnemies` | Só em combate, com N inimigos perto. |
| Visuals | Projectile ESP | `espProjectiles`, `projTrajectory`, `projImpact` | Trajetória até o fim do alcance e ponto de maior aproximação, com o tempo até lá. |
| Visuals | Danger zone ESP | `espGroundAreas`, `dangerTelegraphs` | Áreas ativas, mais os avisos de chefe e de investidas, que pulsam conforme o tempo restante. |
| Attack | Alcance do auto combate | `showAutoRange` | Círculo amarelo em volta do jogador com o alcance em que o auto combate nota inimigos (`autoCombatTiles`). Acompanha o jogador. |
| Visuals / Movement | Destino do movimento | `showMoveIntent` | Seta das teclas simuladas, rota, ponto de destino, motivo ("Auto combate: indo ate Zumbi") Laranja = esquiva/fuga. |
| Visuals | Combat ESP | `combatEsp`, `cesp*` | Vida, distância, armadura e resistência, ameaça e fase do chefe. |
| Bosses | Boss assist | `bossAssist`, `bossAnnounce`, `bossFocus`, `bossHud` | Fase pela vida e pelo estado de cada chefe (lido por reflexão em cache) e ataque iminente. Os avisos alimentam a esquiva e o ESP. |

## Auto combate

1. **Escolha do alvo:** só entram inimigos a até `autoCombatTiles` de você. A distância é sempre contada a partir da sua posição atual: não há ponto fixo nem raio para respeitar.
   Primeiro vêm os que dá para acertar agora (ao alcance, com linha de tiro livre), depois os que estão à vista, e por
   último os que estão atrás de parede. Dentro de cada grupo vale a prioridade de alvo (o chefe vem antes com
   `bossFocus`).
2. **Troca de alvo:** o alvo é mantido por pelo menos 1 s. Troca quando ele fica 1,5 s sem poder ser acertado e outro
   pode, ou quando aparece um 25 % melhor (`autoSwitchTarget`).
3. **Movimento:**
   - Com um NPC na linha de tiro, dá um passo para o lado.
   - Se dá para acertar, para: com arma a distância, assim que a linha está livre; corpo a corpo, a 70 % do alcance.
   - Se não dá para acertar, anda até o alvo pelo pathfinding do jogo.
   - Sem inimigos, fica parado onde está.
4. **Desistência:** larga o alvo e o ignora por 6 s quando não há caminho, quando fica preso (1,5 s sem sair do lugar),
   ou quando passa 10 s sem alcançá-lo.
5. **Ataque:** o alvo que o personagem persegue é o mesmo que ele ataca. A kill aura ataca o mesmo alvo quando ele
   pode ser acertado.

## Prioridade entre automações

- **Movimento:** fuga > esquiva (camada `InputFake.evade`) > kite > perseguição.
- **Ataque:** é decidido à parte do movimento, por um único controlador (`auto/FightCore`), com o dono `InputFake.COMBAT`.
- **Ataque da tecla de mirar:** o ataque automático com a tecla segurada (`Combat`) tem prioridade. O FightCore solta as teclas dele e espera.
- **Modos autônomos:** com um modo autônomo ativo, o FightCore solta tudo e não age.
- **Fuga e modo autônomo:** a fuga roda antes do Autonomous, que para sozinho com a vida baixa.

## Módulos

`auto/FightThreats`, `auto/FightBosses` e `auto/FightTargets` montam os dados uma vez por tick. `auto/FightCore` é o
controlador. Os visuais ficam em `FightEsp` e os indicadores em `FightStatus`. A matemática pura está em
`util/FightMath` e `util/ThreatMath`, com testes em `./test.sh`. Tudo é recarregável a quente, e nenhum patch novo
foi criado.

## Limitações conhecidas

- **Nada disso foi validado dentro do jogo.** Só a compilação e os testes de lógica pura passaram. Tempos, raios e a
  sensação da mira precisam de ajuste em luta real.
- **Aimbot visível:** o jogo não expõe como mover o cursor do sistema. Sem a mira silenciosa, a suavização move o
  ponto de ataque, não o cursor.
- **Personagem virado para o alvo:** com a mira silenciosa, o personagem vira para o alvo durante o golpe. Isso vem da
  simulação local do jogo.
- **Auto buff:** a ação do jogo bebe todas as poções de efeito pendentes de uma vez, então não dá para escolher uma.
- **Auto dodge:**
  - Projéteis são previstos em linha reta; teleguiados e curvos não.
  - A saída de uma área usa o centro do retângulo dela, não a borda mais próxima.
  - Inimigo parado ao lado não conta como investida.
- **Boss assist:** só os chefes da tabela têm ataques reconhecidos: Rainha Aranha, Mãe Slime, Protetor do Mal, Rainha
  Cryo, Mago Caído, Campeão Solar, Cacique, Guardião da Praga, Imperatriz Aranha, Dançarina da Lua e Bruxa
  Amaldiçoada. Os demais só têm fases pela vida. Alguns raios e tempos são estimados: pouso de 96 px, investida do
  Cacique e tempo de pouso da rainha.
- **Dano estimado:**
  - Muitas áreas e mobs não expõem o dano no cliente, então o dano previsto pode ficar abaixo do real e a ameaça
    usa vida e armadura como substituto.
  - O tipo "atirador" só vê projéteis cujo dono ainda é conhecido.
- **Paredes:** as checagens olham só os blocos, então o personagem pode enroscar em quinas.
- **Desempenho:** as varreduras usam os iteradores das listas do jogo (um iterador por varredura, como o código que já
  existia).
