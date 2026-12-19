# Bruce OTG Deck (Android)

App Android nativo em Kotlin + WebView para controlar o **ESP32-S3 com firmware Bruce** diretamente pelo cabo **USB-OTG** no celular (sem precisar de Wi-Fi e mantendo o 4G/Wi-Fi do aparelho livre).

## Recursos (v2.1)
- **Navigator 4× nítido** com zoom (`Ajustar`, `2x`, `3x`, `4x`), tela cheia, gestos, teclado físico (Bluetooth/DeX), auto-repeat ao segurar `▲`/`▼`, `M` mapeado corretamente para `nav sel 600` (long-press Select), contador de pacotes e **modo Gamepad Paisagem** + vibração tátil.
- **Parser binário USB otimizado:** buffer reaproveitável (sem cópias excessivas), validação de cabeçalho `0xAA` contra ruído serial, suporte a coordenadas `int16` com sinal, limpeza de códigos ANSI nos logs e auto-retry de `display start` na porta `0x303A`.
- **Aba Ações Rápidas:** Studio LED RGB (`GPIO 48` com nomes reais dos 10 efeitos do Bruce, seletor de cor, brilho e persistência local), atalhos `loader open`, Wi-Fi rápido, toasts não-bloqueantes e envio de scripts/arquivos (`storage write <arquivo> <bytes>` suportando >4 KB e `badusb run_from_buffer`).
- **Aba Comandos Visuais:** catálogo interativo em português com busca, filtros por categoria e campos visuais verificados no código-fonte do Bruce (`info`, `settings`, `optionsJSON`, `loader list`, `screen`, `led`, `storage`, `gpio`, `i2c`, `power`).
- **Terminal Serial:** histórico (`▲`/`▼`) e atalhos rápidos.
- **Conexão OTG resiliente:** fila de escrita dedicada (`txExecutor`), `fitsSystemWindows` (sem sobrepor barra de status/gestos), prioridade automática para USB-OTG nativo (`0x303A`) com `DTR=true`, suporte a UART (`CH343`/`CP210x`), proteção contra reset involuntário e ícone adaptativo próprio.

## Como compilar no GitHub Actions
1. Faça push para o branch `main` (`https://github.com/renatopatogov-debug/otgesp-s3-control.git`).
2. No GitHub, abra **Actions → Build Bruce OTG APK** e baixe o artifact **`BruceOTG-debug-apk`** (`app-debug.apk`).
3. Instale no celular conectado ao PC via ADB:
   ```powershell
   E:\platform-tools\adb.exe install -r app-debug.apk
   ```
