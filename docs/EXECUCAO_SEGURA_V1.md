# SYREX Android ↔ bot: execução segura V1

**Entrega para o agente do bot.** O código deste repositório altera apenas o Android. Implementar e testar primeiro o servidor. Sem a rota de autorização, o novo APK retém os pedidos automáticos: não há fallback para USSD offline. Não misturar executores antigos e novos numa fila protegida sem bloquear a entrega aos antigos, incluindo as cópias já guardadas por eles.

## 1. O que o Android faz

- No heartbeat `POST /api/syrex/heartbeat` anuncia `execucao_segura_v1: true` e `aguarda_autorizacao` (contagem local que pode incluir pedido em processamento). Manter `devolver_pedido: true` na resposta para habilitar devolução de pedidos sem recursos. A autorização de envio é obrigatória independentemente dessa flag.
- Reconcilia **por pedido**, não por uma descarga de toda a fila. O ACK WebSocket indica recepção, não execução. Pedidos em revisão ficam em armazenamento persistente separado da fila de novos. Com o serviço activo, revê aproximadamente após 60 s, um pendente por ciclo de revisão (3 s, sujeito à ocupação); a reconexão antecipa a revisão. Sem autorização não marca sucesso nem simula falha da operadora.
- Consulta o bot antes de planear; se não houver recursos pode enviar `DEVOLVER` antes do USSD. Para enviar, pede uma segunda decisão exclusiva. Revalida rede e janela de início no motor. O teste manual local `JOB_TEST_…` não é um pedido automático do bot.
- Guarda a atribuição e a execução localmente, inclusive após reinício. Para uma referência que recebeu uma autorização de início gravada, não pede outra execução automática local. Uma falha depois da reserva exige reconciliação; não criar outra cobrança nem outra referência para contornar o bloqueio.

## 2. Implementar no bot: POST /api/executor/autorizar

Autenticar `token` no corpo, associar `device_id` à fila/conta e verificar os dados contra o pedido pago original. Não confiar no telefone para decidir pagamento, proprietário, produto, valor ou antiguidade. Usar HTTPS. Tempo de espera do app: 6 s por pedido HTTP. Responder HTTP 200 com JSON. Identificadores são strings não vazias; `ok` e `reatribuir` são booleanos. Ecoar exactamente o `ref`, `device_id` e `request_id` de cada chamada, inclusive nas recusas. `request_id` é um UUID novo por consulta; não é a chave de idempotência comercial.

### Fase CONSULTAR — não reserva nem autoriza USSD

```json
{"fase":"CONSULTAR","token":"<token>","device_id":"A","ref":"JOB_001","request_id":"r1","assignment_id":"a1","numero":"258841234567","mb":5000,"tipoPacote":"DIARIO","produtoId":"","precoMT":0,"tentativa":1}
```

Gerar um `assignment_id` único por atribuição e enviá-lo **dentro do pedido** no WebSocket e em `api/executor/next`. A consulta de um pedido legado pode não ter esse campo: só devolver PREPARAR se a propriedade estiver comprovada; atribuir o ID nessa resposta. Se faltar prova, exigir revisão. Se a consulta já possui ID, ele deve coincidir com o devolvido para PREPARAR.

```json
{"ok":true,"ref":"JOB_001","device_id":"A","request_id":"r1","assignment_id":"a1","decisao":"PREPARAR"}
```

Alternativas em ambas as fases:

```json
{"ok":true,"ref":"JOB_001","device_id":"A","request_id":"r1","decisao":"AGUARDAR","motivo":"REVISAO_MANUAL"}
```
```json
{"ok":true,"ref":"JOB_001","device_id":"A","request_id":"r1","decisao":"NAO_EXECUTAR","motivo":"RESOLVIDO_MANUALMENTE"}
```

`AGUARDAR`: nenhuma operação; guarda para reconsulta. `NAO_EXECUTAR`: encerra essa cópia local, sem inventar um resultado financeiro; usar para cancelado, reembolsado, concluído ou atribuição obsoleta. Não usar um erro HTTP para dispensar definitivamente uma cópia. Erros, timeouts e respostas não reconhecidas deixam o pedido em espera antes do início.

### Fase INICIAR — reserva exclusiva e durável

```json
{"fase":"INICIAR","token":"<token>","device_id":"A","ref":"JOB_001","request_id":"r2","assignment_id":"a1","numero":"258841234567","mb":5000,"tipoPacote":"DIARIO","produtoId":"","precoMT":0,"tentativa":1,"sim":"1","parte":1,"partes":1,"mb_parte":5000}
```

Revalidar tudo dentro de uma transacção com bloqueio por pedido. Excluir simultaneamente outra autorização automática, envio manual e reatribuição. Gravar a reserva antes de responder:

```json
{"ok":true,"decisao":"EXECUTAR","device_id":"A","ref":"JOB_001","request_id":"r2","assignment_id":"a1","execution_id":"e1","validade_segundos":15}
```

- `execution_id` único globalmente. Validade inteira de 1 a 15 s; preferir 15. A janela inclui a latência e o app exige 500 ms de margem na recepção. Nunca usar a expiração, a falta de ACK ou o estado offline como prova de que o envio não ocorreu.
- Se a resposta se perder, não criar execução nova. Conservar a reserva e colocar em reconciliação. Pedidos concorrentes de A, B ou operador nunca podem obter autorizações independentes. Tornar o endpoint idempotente por atribuição/execução/parte, inclusive em retransmissões HTTP.
- Split: `mb` é o total original; `parte` começa em 1, `partes` é o total, `mb_parte` é o volume actual. A partir da parte 2 o app inclui o mesmo `execution_id`; responder com ele e um novo prazo para a parte. Validar ordem, dispositivo, SIM e soma autorizada. Não tratar a parte 2 como nova venda. Se faltar autorização após a primeira parte, o app interrompe o split e reporta resultado incerto, sem repetir automaticamente o total.

## 3. Webhook, retorno e reatribuição

`POST /webhook/transferiste` continua a receber os resultados normais. O app acrescenta `assignment_id` e, quando disponível, `execution_id`. Processar pelo ID original da execução; não deixar um callback atrasado mudar o dono de uma atribuição nova. Confirmar callbacks duplicados já aplicados sem repetir efeitos. Resultados parciais ou indeterminados exigem revisão. Preservar compatibilidade para resultados legítimos anteriores à migração.

`DEVOLVER` inclui `assignment_id` quando conhecido. **Alterar a deduplicação V1**: usar `(ref, device_id, assignment_id, status)` para a devolução, não apenas `(ref, device_id)`. Validar propriedade e ausência de execução autorizada. Aceitar, gravar a libertação e responder `200 {"ok":true}`. Repetição da mesma devolução deve receber a mesma confirmação mesmo se B já tiver o pedido. Manter `tentativa:1`, `reentrega:false` numa nova atribuição pré-USSD. Não reenviar ao mesmo telefone num ciclo sem mudança de recursos.

Exemplo de fila com um único executor: A devolve `a1` por falta de MB. Guardar `AGUARDA_RECURSOS`. Após reposição confirmada e apenas se nenhuma execução tiver sido autorizada, entregar a mesma referência a A com `assignment_id:"a2"`. No CONSULTAR responder:

```json
{"ok":true,"ref":"JOB_001","device_id":"A","request_id":"r3","assignment_id":"a2","decisao":"PREPARAR","reatribuir":true}
```

O app exige ID novo no pedido recebido, autorização explícita e confirmação da devolução anterior. Uma referência devolvida por APK antigo sem ID também exige novo ID e `reatribuir:true`. A seguir aplica-se INICIAR normalmente. Nunca reactivar uma atribuição devolvida.

## 4. Regras do servidor para uma ou várias máquinas

1. Medir disponibilidade por fila com heartbeat e margem para oscilações. Se houver outro executor elegível, encaminhar apenas pedidos **sem reserva de execução**. Invalidar a atribuição anterior atomicamente. A não pode executar uma cópia local de B.
2. Sem executor: registar início da interrupção pelo relógio do servidor. Configurar por fila se suspende vendas, aceita para revisão ou oferece processamento manual. Preservar compras pagas; não assumir falha nem reembolsar automaticamente. Proposta: tolerância configurável de 3 min; após esse prazo pôr os pedidos pendentes desde o início da interrupção em `AGUARDA_REVISAO`. Se existir atendimento manual fora do sistema, usar tolerância zero.
3. Regresso: não autorizar em massa pedidos antigos. Manter em revisão até aprovação individual ou em lote. Permitir pedidos novos após reconexão sem esperar a revisão dos antigos. Marcar manualmente assumidos antes do envio e excluir autorizações automáticas em paralelo. Disponibilizar ao operador opções de assumir, confirmar, aguardar e rever. Notificar indisponibilidade e regresso com resumo.
4. Distinguir falta de MB, MT e limite por produto. Com vários aparelhos preferir outro elegível do mesmo grupo. Com todos sem recursos, aguardar reposição. Não escolher dispositivo sem recursos só porque está online.
5. Se houve autorização sem resultado, bloquear redistribuição, inclusive manual. Investigar por histórico, operadora e callbacks. Um envio manual não registado não é detectável pelo Android.

## 5. Aceitação e publicação

Testar com servidor de homologação, sem transferências de clientes: queda antes/depois de INICIAR, timeout após reserva, reinício do app, ACK perdido, cancelamento durante CONSULTAR, concorrência A/B/manual, aprovação de antigas sem travar novas, retorno após recarga com a2, rejeição de a1, duplicação de callbacks e interrupção do split. Testar ainda versão Release minificada. Só publicar o APK após validar a rota e as regras de reserva no bot.
