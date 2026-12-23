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
- **Widgets:** tus próximas reuniones con cuenta regresiva, los avisos pendientes de Slack y Gmail, y los widgets de Android que agregues. Al llegar un aviso, el icono rebota como en el Dock y queda un punto rojo.
- **Accesos:** botones al estilo Stream Deck para abrir apps de la Mac y cambiar de escritorio. Con **Editar** eliges, ordenas y quitas apps desde el teléfono, hasta 12.
- Recordatorio en cualquier página 5 minutos antes de una reunión.
- Sigue el modo claro u oscuro y "Reducir movimiento" de la Mac.
- Mueve ligeramente la imagen de vez en cuando para cuidar pantallas OLED.

## Requisitos

- Una Mac con Apple Silicon y [Homebrew](https://brew.sh). Probado en una MacBook Air M5 con macOS 27.3.1.
- Un teléfono con Android 8 o posterior. Probado en un Samsung Galaxy A17 con Android 16 y en un emulador con Android 8. El vidrio con refracción necesita Android 13; en los anteriores se usa una versión más ligera.
- Las temperaturas usan sensores de la familia M5; en otros chips pueden no aparecer.

## Instalación

**1. Prepara el teléfono** (una sola vez)

1. En **Ajustes → Acerca del teléfono**, toca siete veces **Número de compilación**.
2. En **Opciones de desarrollador**, activa **Depuración por USB**.
3. Solo Samsung: en **Seguridad y privacidad → Bloqueador automático**, apágalo y apaga también **Activar automáticamente**. Si no, vuelve a cortar la conexión a los 30 minutos.
4. Conéctalo a la Mac con un cable de datos y acepta el aviso marcando **Permitir siempre**.

**2. En la Mac**, pega esto en Terminal:

```sh
git clone https://github.com/Minepacman/Monitor-MacOs.git ~/Monitor-MacOs
~/Monitor-MacOs/Instalar.command
```

Instala lo que falte, pone la app en el teléfono y pregunta si quieres que el panel inicie solo con la Mac. Después basta con conectar el cable: la app se abre sola.

| Quiero | Comando |
|---|---|
| Abrir el panel sin inicio automático | `~/Monitor-MacOs/Instalar.command` |
| Quitar el inicio automático | `~/Monitor-MacOs/Instalar.command --quitar` |
| Actualizar | `git -C ~/Monitor-MacOs pull`, y luego `Instalar.command` |
| Ver la app con datos simulados | `python3 ~/Monitor-MacOs/panel_mac.py --demo` |

**3. Reuniones y avisos** (opcional): en la página Widgets toca **Permitir calendario** y **Permitir avisos**.

- Aparecen los calendarios visibles y las notificaciones que lleguen **a ese teléfono**, así que necesita tus cuentas y apps.
- Slack no avisa al teléfono mientras lo usas en la computadora. Para cambiarlo, en Slack abre **Preferencias → Notificaciones** y elige recibirlas en el móvil de inmediato, aunque estés activo.
- Si Android marca el permiso de avisos como restringido, abre la información de la app y elige **⋮ → Permitir ajustes restringidos**.

**4. Cambiar de escritorio** (opcional): la primera vez que toques **Anterior** o **Siguiente** en Accesos, macOS pedirá permiso de Accesibilidad para **Monitor macOS Escritorios**. Actívalo en **Ajustes del Sistema → Privacidad y seguridad → Accesibilidad**.

- Ese permiso deja simular teclas. Por eso lo recibe un ayudante aparte ([`escritorios.c`](escritorios.c), 40 líneas) y no todo Python: solo sabe pulsar Control + flecha y no lee el teclado.
- Sin el permiso, lo demás funciona: abrir apps y el botón **Escritorios** (Mission Control) no lo necesitan.
- El instalador compila el ayudante con `clang`; si falta, macOS ofrece instalar las herramientas de línea de comandos. Si `escritorios.c` cambia en una actualización, macOS pedirá el permiso otra vez.

### Si algo falla

| Mensaje | Solución |
|---|---|
| Sin conexión con la Mac | Revisa el cable y que el panel esté abierto en la Mac |
| Activa la depuración USB | Repite los pasos 2 y 3 del teléfono |
| Hay más de un Android conectado | Deja solo uno |
| En la Mac: Ajustes → … → Accesibilidad | Activa ahí **Monitor macOS Escritorios** para cambiar de escritorio |

## Consumo

Medido en una MacBook Air M5 con el Galaxy A17, en porcentaje de **un** núcleo de la Mac: alrededor de 0.2 % en Inicio, Reproductor, Widgets y Accesos, y 1.4 % en Sistema. Sin teléfono conectado, el panel deja de medir.

## Privacidad y seguridad

- El servidor escucha únicamente en `127.0.0.1`; el teléfono llega por `adb reverse`.
- Valida `Host` y exige el encabezado `X-Panel` en todas las peticiones, para que una página web no pueda usarlo. No es una contraseña: otra app instalada en la Mac o en el teléfono podría consultarlo.
- La app pide acceso a internet, que Android exige incluso para `localhost`, y solo permite conexiones sin cifrar a `localhost`.
- En Accesos, el teléfono solo elige entre las apps instaladas en la Mac y tres órdenes fijas de escritorio: nunca envía rutas ni comandos. La lista se guarda en `~/Library/Application Support/Monitor macOS/accesos.json`.
- El calendario y los avisos son opcionales, solo se leen y no salen del teléfono: no se envían a la Mac ni se guardan. Android no permite limitar el permiso de avisos a unas apps; el panel ignora las que no muestra.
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
