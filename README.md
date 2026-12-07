# Bruce OTG Deck (Android)

App Android nativo em Kotlin + WebView para controlar o **ESP32-S3 com firmware Bruce** diretamente pelo cabo **USB-OTG** no celular (sem precisar de Wi-Fi e mantendo o 4G/Wi-Fi do aparelho livre).

## Recursos (v2.0)
- **Navigator 4× nítido** com zoom (`Ajustar`, `2x`, `3x`, `4x`), tela cheia, gestos na tela e **modo Gamepad Paisagem** (tela no centro + controles nas laterais) + feedback tátil (vibração).
- **Aba Ações Rápidas:** Studio LED RGB (`GPIO 48` com seletor de cor, brilho e efeitos), atalhos `loader open` (`WiFi`, `BLE`, `BadUSB`, `IR`, `RF`, `RFID`, `LittleFS`, `WebUI`), configuração rápida de Wi-Fi e envio de scripts/arquivos (`storage write` e `badusb run_from_buffer`).
- **Aba Comandos Visuais:** catálogo interativo em português com busca, filtros por categoria e campos visuais para identificar e enviar comandos auxiliares (`info`, `settings`, `optionsJSON`, `screen`, `led`, `storage`, `gpio`, `i2c`, `power`).
- **Terminal Serial:** histórico de comandos (`▲`/`▼`) e atalhos rápidos.
- **Conexão OTG resiliente:** prioridade automática para USB-OTG nativo (`0x303A`) com `DTR=true`, suporte a UART (`CH343`/`CP210x`), proteção contra reset involuntário e ícone adaptativo próprio.

## Como compilar no GitHub Actions
1. Faça push para o branch `main` (`https://github.com/renatopatogov-debug/otgesp-s3-control.git`).
2. No GitHub, abra **Actions → Build Bruce OTG APK** e baixe o artifact **`BruceOTG-debug-apk`** (`app-debug.apk`).
3. Instale no celular conectado ao PC via ADB:
   ```powershell
   E:\platform-tools\adb.exe install -r app-debug.apk
   ```
