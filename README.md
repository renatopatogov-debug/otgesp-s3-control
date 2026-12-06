# Bruce OTG Navigator (Android)

App Android nativo em Kotlin + WebView para controlar o **ESP32-S3 com firmware Bruce** diretamente pelo cabo **USB-OTG** no celular (sem precisar de Wi-Fi e sem atrapalhar o 4G/Wi-Fi do aparelho).

## Recursos
- Conecta via **USB-OTG** na porta **USB-OTG esquerda (`0x303A`)** ou **UART direita (`CH343 / 0x1A86`)** sem root (`usb-serial-for-android`).
- Streaming em tempo real da tela via `display start` / `display dump` em Canvas 4× nítido.
- D-Pad ergonômico, gestos na tela (deslizar = setas, toque = OK, segurar = Voltar), tela cheia e terminal serial.

## Como compilar no GitHub Actions (APK pronto na nuvem)
1. Crie um repositório no GitHub (ex.: `bruce-otg-app`).
2. Dentro da pasta `BruceOTGApp`, rode:
   ```powershell
   git init
   git branch -M main
   git add .
   git commit -m "Initial Bruce OTG Navigator Android app"
   git remote add origin https://github.com/renatopatogov-debug/otgesp-s3-control.git
   git push -u origin main
   ```
3. No GitHub, abra a aba **Actions → Build Bruce OTG APK** e baixe o artifact **`BruceOTG-debug-apk`** (`app-debug.apk`).
4. Para instalar no celular conectado ao PC com Depuração USB:
   ```powershell
   E:\platform-tools\adb.exe install -r app-debug.apk
   ```
