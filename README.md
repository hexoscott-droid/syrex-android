# Syrex Android

App Android do Syrex — executor de transferências de saldo (MB/MT) via USSD, com sincronização com o bot skybyte-syrex.

## Funcionalidades

- Motor de transferências automático por USSD (SIM 1 e SIM 2).
- Sincronização de saldos, contadores e limites com o bot (heartbeat).
- Fila local persistente de pedidos.
- Atualização in-app do APK.
- Diagnóstico, logs e catálogo de pacotes.

## Estrutura do projeto

```
app/            # Módulo Android (Kotlin)
.github/        # Workflows (CI/CD, publicação de APK)
docs/           # Documentação técnica
```

## Build

Compilação feita no GitHub Actions (workflow `Gerar APK release`), disparado em push para `main`. O APK é assinado, publicado no bot e disponibilizado como artifact e GitHub Release.

## Autor

S.R.C

## Licença

Uso privado.
