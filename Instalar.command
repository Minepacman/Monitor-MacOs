#!/bin/bash
# Doble clic: instala lo que falte, pone la app en el telefono e inicia el panel.
# Repetirlo es seguro: solo hace lo que falta.
#   ./Instalar.command --quitar   deja de iniciar el panel con la sesion
VERSION=1.2.0
APK=https://github.com/Minepacman/Monitor-MacOs/releases/download/v$VERSION/monitor-macos.apk
APP=io.github.minepacman.monitormac
AGENT="$HOME/Library/LaunchAgents/$APP.plist"
cd "$(dirname "$0")" || exit 1
export PATH="$PATH:/opt/homebrew/bin:/usr/local/bin"

stop() { echo; echo "$1"; exit 1; }

if [ "$1" = "--quitar" ]; then
    launchctl bootout "gui/$(id -u)/$APP" 2>/dev/null
    rm -f "$AGENT"
    echo "Listo: el panel ya no inicia solo."
    exit 0
fi

echo "1/3  Herramientas de la Mac"
if ! command -v adb >/dev/null || ! command -v media-control >/dev/null; then
    command -v brew >/dev/null || stop "Falta Homebrew. Instálalo desde https://brew.sh y vuelve a abrir este archivo."
    command -v media-control >/dev/null || brew install media-control || stop "No se pudo instalar media-control."
    command -v adb >/dev/null || brew install --cask android-platform-tools || stop "No se pudo instalar adb."
fi

# Ayudante para cambiar de escritorio. Solo se compila si cambia, porque
# macOS olvida el permiso de Accesibilidad al recompilarlo.
HELPER="$HOME/Library/Application Support/Monitor macOS/Monitor macOS Escritorios.app"
if ! cmp -s escritorios.c "$HELPER/Contents/Resources/escritorios.c"; then
    rm -rf "$HELPER"
    mkdir -p "$HELPER/Contents/MacOS" "$HELPER/Contents/Resources"
    cat > "$HELPER/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>CFBundleIdentifier</key><string>$APP.escritorios</string>
<key>CFBundleName</key><string>Monitor macOS Escritorios</string>
<key>CFBundleExecutable</key><string>escritorios</string>
<key>CFBundlePackageType</key><string>APPL</string>
<key>CFBundleShortVersionString</key><string>1.0</string>
<key>LSUIElement</key><true/>
</dict></plist>
PLIST
    if clang -O2 -Wall -framework ApplicationServices escritorios.c -o "$HELPER/Contents/MacOS/escritorios" &&
        cp escritorios.c "$HELPER/Contents/Resources/" && codesign --force -s - "$HELPER" 2>/dev/null; then
        echo "     Para cambiar de escritorio desde el teléfono, macOS pedirá Accesibilidad la primera vez."
    else
        rm -rf "$HELPER"
        echo "     No se pudo preparar el cambio de escritorio; lo demás funciona."
    fi
fi

echo "2/3  Teléfono"
adb start-server >/dev/null 2>&1
last=""
while true; do
    list=$(adb devices | sed 1d | grep -v '^emulator-' | grep .)
    ready=$(echo "$list" | awk '$2 == "device" { print $1 }')
    if [ "$(echo "$ready" | grep -c .)" = 1 ]; then break; fi
    case "$list" in
        *unauthorized*) now="     Acepta el aviso de depuración en el teléfono (marca \"Permitir siempre\")." ;;
        "") now="     Conéctalo por USB con la depuración USB activada (pasos en el README)." ;;
        *) now="     Deja conectado un solo Android." ;;
    esac
    [ "$now" != "$last" ] && echo "$now"
    last=$now
    sleep 2
done
installed=$(adb -s "$ready" shell dumpsys package $APP </dev/null | tr -d '\r' | sed -n 's/.*versionName=//p' | head -1)
if [ "$installed" != "$VERSION" ]; then
    folder=$(mktemp -d)
    echo "     Descargando la app..."
    curl -fL --progress-bar "$APK" -o "$folder/panel.apk" || stop "No se pudo descargar la app."
    adb -s "$ready" install -r "$folder/panel.apk" </dev/null || stop "No se pudo instalar. En Samsung, apaga el Bloqueador automático."
fi

echo "3/3  Panel"
if [ ! -f "$AGENT" ]; then
    printf "     ¿Iniciar el panel solo, cada vez que enciendas la Mac? (s/N) "
    read -r answer
    case "$answer" in [sS]*)
        mkdir -p "$(dirname "$AGENT")"
        /usr/bin/python3 - "$AGENT" "$APP" "$(command -v python3)" "$PWD/panel_mac.py" <<'PY'
import plistlib, sys
path, label, python, script = sys.argv[1:]
with open(path, "wb") as f:
    plistlib.dump({"Label": label, "RunAtLoad": True, "KeepAlive": True,
                   "ProgramArguments": [python, "-B", script]}, f)
PY
    esac
fi
if [ -f "$AGENT" ]; then
    launchctl bootout "gui/$(id -u)/$APP" 2>/dev/null
    sleep 1
    launchctl bootstrap "gui/$(id -u)" "$AGENT" || stop "macOS no permitió el inicio automático."
    echo "Listo. Ya puedes cerrar esta ventana. Para quitarlo: ./Instalar.command --quitar"
else
    echo "Listo. Deja esta ventana abierta mientras uses el panel."
    exec python3 -B panel_mac.py
fi
