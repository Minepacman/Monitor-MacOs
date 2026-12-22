# Monitor macOS

Convierte un teléfono Android en un panel para tu Mac, conectado **solo por USB**. App nativa con estilo Liquid Glass y un servidor local en Python, sin nube ni cuentas.

![Inicio](docs/inicio.png)

| Reproductor | Sistema |
|---|---|
| ![Reproductor](docs/reproductor.png) | ![Sistema](docs/sistema.png) |

| Modo claro | Vertical |
|---|---|
| ![Modo claro](docs/inicio-claro.png) | <img src="docs/vertical.png" width="220" alt="Vista vertical"> |

*Capturas reales de la app con datos de ejemplo.*

## Qué hace

- **Inicio:** hora, fecha, lo que suena y resumen de la Mac.
- **Reproductor:** portada, adelantar, pausa, cambio de pista y volumen. Funciona con Apple Music, YouTube en el navegador y otras apps que informen a macOS lo que reproducen.
- **Sistema:** CPU, RAM, GPU y energía de los últimos 5 minutos, temperaturas y las apps que más consumen.
- **Widgets:** muestra los widgets del escritorio de la Mac. Son solo para ver.
- Sigue el modo claro u oscuro y "Reducir movimiento" de la Mac.
- Mueve ligeramente la imagen cada minuto para cuidar pantallas OLED.

## Requisitos

- Una Mac con Apple Silicon y [Homebrew](https://brew.sh). Probado en una MacBook Air M5 con macOS 27.3.1.
- Un teléfono con Android 13 o posterior. Probado en un Samsung Galaxy A17 con Android 16.
- Las temperaturas usan sensores de la familia M5; en otros chips pueden no aparecer.

## Instalación

1. En la Mac:

   ```sh
   brew install media-control
   brew install --cask android-platform-tools
   git clone https://github.com/Minepacman/Monitor-MacOs.git
   cd Monitor-MacOs
   ```

2. En el teléfono, activa **Opciones de desarrollador → Depuración por USB** y conéctalo. En Samsung, el Bloqueador automático la impide.
3. Descarga el APK desde [Releases](https://github.com/Minepacman/Monitor-MacOs/releases/latest) e instálalo:

   ```sh
   adb install monitor-macos-1.0.apk
   ```

4. Inicia el servidor. La app se abre sola al conectar el cable:

   ```sh
   python3 panel_mac.py
   ```

Para probar la app con datos simulados: `python3 panel_mac.py --demo`.

### Widgets (opcional)

Necesita las herramientas de Xcode y el permiso de **Grabación de pantalla** para la app desde la que inicias el servidor:

```sh
swiftc -O widgets/widgets.swift -o widgets/widgets
```

El programa solo captura las ventanas de los widgets del escritorio. No captura otras ventanas ni guarda imágenes.

## Privacidad y seguridad

- El servidor escucha únicamente en `127.0.0.1`; el teléfono llega por `adb reverse`.
- Valida `Host` y exige el encabezado `X-Panel` en todas las peticiones, para que una página web no pueda usarlo. No es una contraseña: otra app instalada en la Mac o en el teléfono podría consultarlo.
- La app solo pide acceso a internet, que Android exige incluso para `localhost`, y solo permite conexiones sin cifrar a `localhost`.
- No necesita `sudo`.
- La depuración USB da mucho control sobre el teléfono: autoriza solo computadoras de confianza.

## Compilar la app

Requiere JDK 17 o posterior y el SDK de Android con la plataforma 37.2:

```sh
./gradlew :app:assembleRelease
```

## Limitaciones

macOS no ofrece una API pública para saber qué se está reproduciendo. `media-control` usa una vía no oficial que una actualización de Apple podría cerrar.

## Créditos

- [media-control](https://github.com/ungive/media-control) y [mediaremote-adapter](https://github.com/ungive/mediaremote-adapter), de ungive
- [Backdrop](https://github.com/Kyant0/AndroidLiquidGlass), de Kyant: efecto de vidrio
- [Stats](https://github.com/exelban/stats), de exelban: referencia de los sensores del M5

Proyecto independiente, sin relación con Apple.
