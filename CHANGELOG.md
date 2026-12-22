# Novidades do Syrex

## 3.21

- Correção da compilação: a leitura de roaming por cartão usava uma API que não existe; passa a usar o estado de roaming da rede.
- Sincronização periódica (WorkManager) só envia heartbeat quando o ExecutorService está parado; com o serviço a correr, o heartbeat normal já cobre a sincronia.

## 3.20

- Gestor adaptativo de canais no app: observa a saúde do WebSocket e do polling e mantém a regra de que o poll não recebe pedidos com o WebSocket fechado.
- Inteligência de rede SIM: mostra operadora, tipo de rede (2G/3G/4G/5G) e roaming.
- Prevenção de falhas: consolida pedidos indeterminados e erros recentes; um INDETERMINADO continua a não repetir sem confirmação.
- Sincronização periódica com o bot (WorkManager, a cada 15 min, só com rede) quando o motor está ligado.
- Novo painel "Syrex Intelligence" nas Definições, só de leitura, com timeout adaptativo, rede, canais, falhas e sincronia.
- Long polling fica de fora: depende de um endpoint novo no servidor.

## 3.19

- Inteligência USSD (fase 1): o Syrex mede o tempo de resposta de cada passo e guarda as últimas 30 amostras.
- Timeout adaptativo por passo: média + 2 desvios, nunca abaixo do timeout manual das Definições e com teto de 45s.
- Timeouts não entram nas estatísticas, para não confundir lentidão com falha.

## 3.18

- Correção da compilação: leitura do ICCID usa o serial do SIM em vez da API interna do Android.

## 3.17

- Reset automático ao trocar o cartão passa a usar só o ICCID como prova de troca.
- Quando o ICCID não está disponível, o contador não é resetado (evita resets falsos por reinício ou recarga do mesmo cartão).

## 3.16

- Reset automático do contador quando o cartão SIM é trocado: cada slot (SIM 1 ou SIM 2) deteta o cartão novo e zera só esse contador.
- Botões "Reset SIM 1" e "Reset SIM 2" nas Definições para resetar o contador de cada cartão individualmente.
- O reset de todos os contadores mantém-se igual.

## 3.15

- Evita repetir a voz "Devolvendo pedido" quando o bot reenvia um pedido que já tinha sido devolvido.

## 3.14

- Voz "Devolvendo pedido. Motivo: ..." quando o app devolve um pedido ao bot, com o motivo traduzido de forma clara.
- Registo claro da devolução no log e na timeline do pedido ("Devolvido ao bot" com motivo e SIM).

## 3.13

- Alertas: notificação quando um SIM atinge o limite diário e quando a licença expira ou está a expirar (até 3 dias antes).
- Opção nas Definições para ligar/desligar todas as notificações de alerta (falhas, saldo, limite e licença).
- Exportar e importar configurações em JSON: definições gerais e perfis USSD, para restaurar noutro aparelho.
- O restauro não sobrescreve identidade do aparelho, licença nem a fila de pedidos pendentes.

## 3.12

- Sincronização centralizada de caches (saldo MB/MT, contadores e limites de SIM1 e SIM2): qualquer alteração dispara heartbeat com o estado completo para o bot, independentemente da origem (SMS, USSD, execução de pedido, ajuste manual).
- Stores passam a notificar automaticamente as mutações, evitando desfasamento entre app e bot.

## 3.11

- Envio de heartbeat após alteração de saldo/limite (SMS, reset manual, ajuste nas definições, consulta e recarga manual), para o bot libertar bloqueios de devolução quando o recurso se repõe.
- Sincronização de contadores/limites com o bot nos receivers de SMS e em Definições.

## 3.10

- Atualização do app dentro da própria aplicação, com aviso das novidades.
- Download da APK com barra de progresso e verificação SHA-256.
- Verificação automática ao abrir (a cada 24 h) e botão "Procurar atualização" em Definições → Sobre.
- Instalação por cima da versão instalada, sem desinstalar.

## 3.9

- Alinhamento com o novo contrato de segurança do bot (CONSULTAR/INICIAR, heartbeats, callbacks completos).
- Correção da chamada Retrofit na build release (R8).
