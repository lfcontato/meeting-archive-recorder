# Meeting Archive Recorder

Base de aplicativo para gravar tela e audio em:

- Windows
- Linux
- Android

## Windows

Para usar no Windows, baixe o build da aplicacao desktop e execute o atalho `run-windows.bat`.

- Pasta do arquivo: [desktop/build/libs/](desktop/build/libs/)
- Arquivo principal: [MeetingArchiveRecorder.jar](desktop/build/libs/MeetingArchiveRecorder.jar)
- Atalho de abertura: `run-windows.bat`
- Requisito: Java 17+ instalado no Windows

Se voce quiser publicar um pacote pronto para download, esse JAR e o artefato a distribuir.

## O que esta base entrega

- Interface simples de iniciar/parar gravacao
- Captura de desktop via `ffmpeg` no Windows e Linux
- Captura de tela no Android via `MediaProjection`
- Captura de microfone no Android
- Estrutura separada para evoluir captura de audio interno depois

## Observacoes importantes

- Use apenas onde voce tiver autorizacao para gravar.
- Em desktop, a captura de audio depende do dispositivo/driver disponivel.
- Em Linux, esta base assume sessao X11. Wayland costuma precisar de integracao extra.
- No Android, esta base grava a tela e o microfone. Captura de audio interno pode ser adicionada como proxima etapa.

## Estrutura

- `desktop/` app Kotlin/JVM com Compose Desktop e `ffmpeg`
- `mobile/` app Android com Jetpack Compose e `MediaProjection`

## Proximo passo sugerido

Se voce quiser, eu posso transformar isso em um projeto com um unico comando de build por plataforma e adicionar selecao de dispositivo de audio no desktop.
