#!/usr/bin/env python3
"""Panel de la Mac para un telefono Android conectado por USB.

Uso:   python3 panel_mac.py          (Ctrl+C para salir)
       python3 panel_mac.py --demo   (datos simulados)

Solo usa la libreria estandar y comandos incluidos en macOS (mas adb y media-control).
Escucha unicamente en 127.0.0.1; el telefono entra con `adb reverse`.
"""
import base64
import collections
import ctypes
import hashlib
import json
import os
import re
import shutil
import signal
import struct
import subprocess
import sys
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = 8080
CORES = os.cpu_count() or 1    # el uso por app es sobre toda la Mac, no por nucleo
APP = "io.github.minepacman.monitormac/.MainActivity"   # app del telefono
DEMO = "--demo" in sys.argv
STATE = {"cpu": None, "ram": None, "gpu": None, "energy": None,
         "volume": None, "player": None, "look": None,
         "temp": None}
LAST_SEEN = 0.0            # ultima vez que el telefono pidio datos
WAKE = threading.Event()   # despierta los ciclos cuando vuelve el telefono
ART = {"key": None, "data": None}


def run(cmd, timeout=6, binary=False):
    """Devuelve stdout, o None si el comando falla."""
    try:
        p = subprocess.run(cmd, capture_output=True, timeout=timeout)
    except (OSError, subprocess.TimeoutExpired):
        return None
    if p.returncode != 0:
        return None
    return p.stdout if binary else p.stdout.decode("utf-8", "replace")


# ---------- Recursos ----------
class Cpu:
    """Uso de CPU con host_statistics (API Mach), sin lanzar procesos."""

    def __init__(self):
        self.lib = ctypes.CDLL("/usr/lib/libSystem.B.dylib")
        self.lib.mach_host_self.restype = ctypes.c_uint32
        self.host = self.lib.mach_host_self()
        self.prev = self.ticks()

    def ticks(self):
        buf = (ctypes.c_uint32 * 4)()       # user, system, idle, nice
        n = ctypes.c_uint32(4)
        rc = self.lib.host_statistics(ctypes.c_uint32(self.host), 3,
                                      buf, ctypes.byref(n))
        return list(buf) if rc == 0 else None

    def usage(self):
        now, prev = self.ticks(), self.prev
        self.prev = now
        if not now or not prev:
            return None
        d = [(a - b) % 2 ** 32 for a, b in zip(now, prev)]
        total = sum(d)
        return round(100 * (total - d[2]) / total) if total else None


def fourcc(code):
    return int.from_bytes(code.encode(), "big")


class Temps:
    """Temperatura media de CPU y GPU (AppleSMC, solo lectura, sin sudo)."""

    # Sensores de la familia M5; los que esta Mac no tenga se ignoran.
    KEYS = {"cpu": "Tp00 Tp04 Tp08 Tp0C Tp0G Tp0K Tp0O Tp0R Tp0U Tp0X Tp0a "
                   "Tp0d Tp0g Tp0j Tp0m Tp0p Tp0u Tp0y",
            "gpu": "Tg0U Tg0X Tg0d Tg0g Tg0j Tg1Y Tg1c Tg1g"}

    def __init__(self):
        self.io = ctypes.CDLL(
            "/System/Library/Frameworks/IOKit.framework/IOKit")
        self.io.IOServiceMatching.restype = ctypes.c_void_p
        self.io.IOServiceGetMatchingService.argtypes = [ctypes.c_uint32,
                                                        ctypes.c_void_p]
        self.io.IOConnectCallStructMethod.argtypes = [
            ctypes.c_uint32, ctypes.c_uint32, ctypes.c_void_p,
            ctypes.c_size_t, ctypes.c_void_p, ctypes.POINTER(ctypes.c_size_t)]
        task = ctypes.c_uint32.in_dll(
            ctypes.CDLL("/usr/lib/libSystem.B.dylib"), "mach_task_self_")
        self.conn = ctypes.c_uint32()
        service = self.io.IOServiceGetMatchingService(
            0, self.io.IOServiceMatching(b"AppleSMC"))
        ok = service and self.io.IOServiceOpen(
            service, task, 0, ctypes.byref(self.conn)) == 0
        self.keys = {part: [k for k in names.split()
                            if ok and self.read(k) is not None]
                     for part, names in self.KEYS.items()}

    def read(self, key):
        msg = bytearray(80)                       # SMCKeyData_t
        struct.pack_into("<I", msg, 0, fourcc(key))
        struct.pack_into("<I", msg, 28, 4)        # tamano: un float
        msg[42] = 5                               # leer clave
        out, size = (ctypes.c_char * 80)(), ctypes.c_size_t(80)
        rc = self.io.IOConnectCallStructMethod(
            self.conn, 2, (ctypes.c_char * 80).from_buffer(msg), 80,
            out, ctypes.byref(size))
        if rc != 0 or out.raw[40] != 0:
            return None
        value = struct.unpack_from("<f", out.raw, 48)[0]
        return value if 5 < value < 130 else None

    def usage(self):
        result = {}
        for part, keys in self.keys.items():
            v = [t for t in map(self.read, keys) if t is not None]
            result[part] = round(sum(v) / len(v)) if v else None
        return result


def parse_ram(vm, total):
    page = int(re.search(r"page size of (\d+)", vm).group(1))

    def pages(label):
        m = re.search(re.escape(label) + r":\s+(\d+)", vm)
        return int(m.group(1)) if m else 0
    used = (pages("Anonymous pages") - pages("Pages purgeable")
            + pages("Pages wired down")
            + pages("Pages occupied by compressor")) * page
    return {"pct": round(100 * used / total),
            "used": round(used / 2 ** 30, 1), "total": round(total / 2 ** 30)}


def parse_gpu(txt):
    v = [int(x) for x in re.findall(r'"Device Utilization %"=(\d+)', txt)]
    return max(v) if v else None


def parse_energy(batt, reg):
    m = re.search(r"(\d+)%", batt)
    watts = re.search(r'"SystemLoad"=(\d+)', reg)
    w = int(watts.group(1)) / 1000 if watts else None
    return {"battery": int(m.group(1)) if m else None,
            "ac": "AC Power" in batt,
            "watts": round(w, 1) if w is not None and w < 500 else None}


class Preferences:
    """Lee ajustes de macOS (modo oscuro) al momento y sin lanzar procesos."""

    def __init__(self):
        self.cf = ctypes.CDLL("/System/Library/Frameworks/"
                              "CoreFoundation.framework/CoreFoundation")
        ref = ctypes.c_void_p
        for name, result, args in (
                ("CFStringCreateWithCString", ref,
                 [ref, ctypes.c_char_p, ctypes.c_uint32]),
                ("CFPreferencesAppSynchronize", ctypes.c_bool, [ref]),
                ("CFPreferencesCopyAppValue", ref, [ref, ref]),
                ("CFGetTypeID", ctypes.c_ulong, [ref]),
                ("CFStringGetTypeID", ctypes.c_ulong, []),
                ("CFBooleanGetTypeID", ctypes.c_ulong, []),
                ("CFBooleanGetValue", ctypes.c_bool, [ref]),
                ("CFStringGetCString", ctypes.c_bool,
                 [ref, ctypes.c_char_p, ctypes.c_long, ctypes.c_uint32]),
                ("CFRelease", None, [ref])):
            f = getattr(self.cf, name)
            f.restype, f.argtypes = result, args
        self.names = {}

    def name(self, text):
        if text not in self.names:             # se reutilizan siempre
            self.names[text] = self.cf.CFStringCreateWithCString(
                None, text.encode(), 0x08000100)
        return self.names[text]

    def read(self, key, app=".GlobalPreferences"):
        """Texto del ajuste ("1" o "0" si es si/no), o None si no existe."""
        self.cf.CFPreferencesAppSynchronize(self.name(app))
        value = self.cf.CFPreferencesCopyAppValue(self.name(key),
                                                  self.name(app))
        if not value:
            return None
        try:
            kind = self.cf.CFGetTypeID(value)
            if kind == self.cf.CFBooleanGetTypeID():
                return "1" if self.cf.CFBooleanGetValue(value) else "0"
            buf = ctypes.create_string_buffer(256)
            if (kind == self.cf.CFStringGetTypeID()
                    and self.cf.CFStringGetCString(value, buf, 256,
                                                   0x08000100)):
                return buf.value.decode()
            return None
        finally:
            self.cf.CFRelease(value)


HISTORY = collections.deque(maxlen=150)    # 5 minutos, una muestra cada 2 s


def remember():
    """Agrega la muestra actual; una pausa larga empieza la grafica de cero."""
    now, energy = time.time(), STATE["energy"] or {}
    if HISTORY and now - HISTORY[-1][0] > 30:
        HISTORY.clear()
    HISTORY.append((now, STATE["cpu"], (STATE["ram"] or {}).get("pct"),
                    STATE["gpu"], energy.get("watts")))


class Processes:
    """Apps que mas consumen; solo trabaja cuando se abre la pagina Sistema."""

    def __init__(self):
        self.prev, self.at, self.result = {}, 0, {"cpu": [], "ram": []}
        self.lock = threading.Lock()

    @staticmethod
    def seconds(text):
        total = 0.0
        for part in text.split(":"):
            total = total * 60 + float(part)
        return total

    def top(self):
        with self.lock:
            now = time.time()
            if now - self.at < 2:
                return self.result
            cpu, ram, seen = {}, {}, {}
            for line in (run(["ps", "-Aceo", "pid=,time=,rss=,comm="])
                         or "").splitlines():
                pid, used, rss, name = line.split(None, 3)
                # Suma los auxiliares ("Google Chrome Helper") a su app.
                name = re.sub(r" Helper.*$", "", name.strip())
                if name.startswith("com.apple.WebKit."):
                    name = "Safari (páginas web)"
                seen[pid] = self.seconds(used)
                ram[name] = ram.get(name, 0) + int(rss) / 2 ** 20
                if pid in self.prev:
                    cpu[name] = cpu.get(name, 0) + seen[pid] - self.prev[pid]
            span = now - self.at
            fresh = span < 30         # tras una pausa, espera otra lectura

            def rank(values, scale):
                best = sorted(values.items(), key=lambda kv: -kv[1])[:4]
                return [{"name": n, "value": round(v * scale, 1)}
                        for n, v in best]
            self.result = {"cpu": rank(cpu, 100 / span / CORES) if fresh else [],
                           "ram": rank(ram, 1)}
            self.prev, self.at = seen, now
            return self.result


PROCESSES = Processes()


def system_page():
    rows = list(HISTORY)
    return {"cpu": [r[1] for r in rows], "ram": [r[2] for r in rows],
            "gpu": [r[3] for r in rows], "watts": [r[4] for r in rows],
            "top": PROCESSES.top()}


class Widgets:
    """Imagen de los widgets del escritorio; solo en memoria, nunca en disco."""

    TOOL = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                        "widgets", "widgets")

    def __init__(self):
        self.at, self.data = 0, b'{"widgets":[]}'
        self.lock = threading.Lock()

    def read(self):
        with self.lock:
            if time.time() - self.at > 8:
                self.data = (run([self.TOOL], 10, True)
                             or b'{"error":"captura","widgets":[]}')
                self.at = time.time()
            return self.data


WIDGETS = Widgets()


# ---------- Volumen ----------
class Volume:
    """Volumen de la salida actual con CoreAudio, sin lanzar procesos."""

    def __init__(self):
        base = "/System/Library/Frameworks/%s.framework/%s"
        # AudioToolbox agrega la propiedad del volumen maestro virtual.
        ctypes.CDLL(base % ("AudioToolbox", "AudioToolbox"))
        self.lib = ctypes.CDLL(base % ("CoreAudio", "CoreAudio"))

    @staticmethod
    def address(selector, scope):
        return (ctypes.c_uint32 * 3)(fourcc(selector), fourcc(scope), 0)

    def get(self, obj, selector, scope, kind):
        value, size = kind(), ctypes.c_uint32(4)
        rc = self.lib.AudioObjectGetPropertyData(
            ctypes.c_uint32(obj), self.address(selector, scope),
            ctypes.c_uint32(0), None, ctypes.byref(size), ctypes.byref(value))
        return value.value if rc == 0 else None

    def set(self, selector, value):
        return self.lib.AudioObjectSetPropertyData(
            ctypes.c_uint32(self.device()), self.address(selector, "outp"),
            ctypes.c_uint32(0), None, ctypes.c_uint32(4),
            ctypes.byref(value)) == 0

    def device(self):
        return self.get(1, "dOut", "glob", ctypes.c_uint32) or 0

    def read(self):
        dev = self.device()
        if not dev:
            return None
        level = self.get(dev, "vmvc", "outp", ctypes.c_float)
        return {"level": None if level is None else round(level * 100),
                "muted": bool(self.get(dev, "mute", "outp", ctypes.c_uint32))}

    def set_level(self, level):
        self.set("vmvc", ctypes.c_float(level / 100))
        self.set_muted(False)

    def set_muted(self, muted):
        self.set("mute", ctypes.c_uint32(int(muted)))


VOLUME = None              # se crea al arrancar en una Mac real


# ---------- Reproductor ----------
def find_tool(name):
    """Ruta de un comando, aunque launchd no incluya Homebrew en el PATH."""
    return shutil.which(name) or next(
        (p for p in ("/opt/homebrew/bin/" + name, "/usr/local/bin/" + name)
         if os.path.exists(p)), None)


APP_JXA = """
function run(argv) {
  ObjC.import('AppKit');
  const ws = $.NSWorkspace.sharedWorkspace;
  const url = ws.URLForApplicationWithBundleIdentifier(argv[0]);
  if (url.isNil()) return 'null';
  const icon = ws.iconForFile(url.path);
  const rep = $.NSBitmapImageRep.alloc.initWithBitmapDataPlanesPixelsWidePixelsHighBitsPerSampleSamplesPerPixelHasAlphaIsPlanarColorSpaceNameBytesPerRowBitsPerPixel(
    null, 256, 256, 8, 4, true, false, $.NSDeviceRGBColorSpace, 0, 0);
  $.NSGraphicsContext.setCurrentContext(
    $.NSGraphicsContext.graphicsContextWithBitmapImageRep(rep));
  icon.drawInRect($.NSMakeRect(0, 0, 256, 256));
  const png = rep.representationUsingTypeProperties(4, $({}));
  return JSON.stringify({
    name: ObjC.unwrap($.NSFileManager.defaultManager.displayNameAtPath(url.path)),
    icon: ObjC.unwrap(png.base64EncodedStringWithOptions(0))});
}"""


def phone_image(data):
    """Safari entrega la miniatura en TIFF, que Android no sabe abrir."""
    if data[:3] == b"\xff\xd8\xff" or data[:4] == b"\x89PNG":
        return data
    with tempfile.TemporaryDirectory() as d:
        src, dst = os.path.join(d, "a"), os.path.join(d, "b.jpg")
        with open(src, "wb") as f:
            f.write(data)
        if run(["sips", "-s", "format", "jpeg", src, "--out", dst]) is None:
            return None
        with open(dst, "rb") as f:
            return f.read()


class NowPlaying:
    """Lo que suena en la Mac, sea cual sea la app.

    `media-control stream` solo escribe cuando algo cambia, asi que no hay
    que consultarlo cada rato.
    """

    def __init__(self):
        self.tool = find_tool("media-control")
        self.info, self.apps, self.proc = {}, {}, None

    def start(self):
        if not self.tool:
            print("No encontré media-control. Instálalo con:\n"
                  "  brew install media-control")
            return
        threading.Thread(target=self.listen, daemon=True).start()

    def listen(self):
        while True:
            self.proc = subprocess.Popen(
                [self.tool, "stream", "--micros", "--debounce=300"],
                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
            for line in self.proc.stdout:
                try:
                    self.update(json.loads(line))
                except Exception as e:     # un dato malo no tira el panel
                    print("Aviso:", type(e).__name__, e, file=sys.stderr)
            self.proc.wait()
            self.info, STATE["player"] = {}, None
            time.sleep(5)

    def stop(self):
        if self.proc:
            self.proc.terminate()

    def app(self, bundle):
        """Nombre e icono de una app; se pide una sola vez por app."""
        if bundle not in self.apps:
            out = run(["osascript", "-l", "JavaScript", "-e", APP_JXA, bundle])
            data = json.loads(out) if out else None
            self.apps[bundle] = (
                (data["name"].removesuffix(".app"),
                 base64.b64decode(data["icon"])) if data else (bundle, None))
        return self.apps[bundle]

    def update(self, event):
        new = event["payload"]
        if event.get("diff"):
            self.info.update(new)
        else:
            self.info = dict(new)
        i = {k: v for k, v in self.info.items() if v is not None}
        if not i.get("title"):
            STATE["player"] = None
            return
        bundle = (i.get("parentApplicationBundleIdentifier")
                  or i["bundleIdentifier"])
        name, icon = self.app(bundle)
        if not event.get("diff") or "artworkData" in new:
            raw = i.get("artworkData")
            data = phone_image(base64.b64decode(raw)) if raw else None
            ART.update(data=data, key=hashlib.sha1(data).hexdigest()[:16]
                       if data else None)
        dur = i.get("durationMicros") or 0
        can = {c["id"] for c in i.get("supportedCommands", [])
               if c.get("enabled")}
        STATE["player"] = {
            "app": name, "playing": bool(i.get("playing")),
            "title": i["title"], "artist": i.get("artist", ""),
            "album": i.get("album", ""),
            "duration": dur / 1e6 if 0 < dur < 1e12 else None,
            "elapsed": i.get("elapsedTimeMicros", 0) / 1e6,
            "at": i.get("timestampEpochMicros", time.time() * 1e6) / 1e6,
            "rate": i.get("playbackRate") or 1,
            "art": ART["key"], "icon": bundle if icon else None,
            "next": 4 in can, "prev": 5 in can, "seek": 24 in can}

    def send(self, *args):
        if self.tool:
            run([self.tool, *args])


PLAYING = NowPlaying()


def snapshot():
    """Estado para el telefono, con la posicion calculada a este instante."""
    out = dict(STATE)
    p = out["player"]
    if p:
        p = dict(p)
        at, rate, pos = p.pop("at"), p.pop("rate"), p.pop("elapsed")
        if p["playing"]:
            pos += (time.time() - at) * rate
        p["position"] = max(0, min(pos, p["duration"] or pos))
        out["player"] = p
    return out


# ---------- Ciclos en segundo plano ----------
def loop(seconds, fn):
    def body():
        while True:
            WAKE.clear()
            if time.time() - LAST_SEEN > 10:   # descansar sin telefono
                WAKE.wait()
            try:
                fn()
            except Exception as e:             # un dato malo no tira el panel
                print("Aviso:", type(e).__name__, e, file=sys.stderr)
            time.sleep(seconds)
    threading.Thread(target=body, daemon=True).start()


def start_collectors():
    global VOLUME
    VOLUME = Volume()
    cpu, temps, prefs = Cpu(), Temps(), Preferences()
    total = int(run(["sysctl", "-n", "hw.memsize"]) or 0)

    def metrics():
        STATE["cpu"] = cpu.usage()
        vm = run(["vm_stat"])
        STATE["ram"] = parse_ram(vm, total) if vm and total else None
        STATE["gpu"] = parse_gpu(
            run(["ioreg", "-r", "-d", "1", "-w", "0", "-c",
                 "IOAccelerator"]) or "")
        remember()

    def heat():
        STATE["temp"] = temps.usage()

    def energy():
        STATE["energy"] = parse_energy(
            run(["pmset", "-g", "batt"]) or "",
            run(["ioreg", "-r", "-w", "0", "-n", "AppleSmartBattery"]) or "")

    def volume():
        STATE["volume"] = VOLUME.read()

    def look():
        STATE["look"] = {
            "dark": prefs.read("AppleInterfaceStyle") == "Dark",
            "still": prefs.read("reduceMotion",
                                "com.apple.universalaccess") == "1"}

    loop(2, metrics)
    loop(4, heat)
    loop(10, energy)
    loop(2, volume)
    loop(1, look)
    PLAYING.start()


def start_demo():
    STATE.update(cpu=23, ram={"pct": 61, "used": 9.8, "total": 16}, gpu=12,
                 energy={"battery": 84, "ac": True, "watts": 7.4},
                 volume={"level": 45, "muted": False},
                 temp={"cpu": 58, "gpu": 54},
                 look={"dark": True, "still": False},
                 player={"app": "Demo", "playing": True, "icon": None,
                         "title": "Una canción con nombre bastante largo",
                         "artist": "Artista de prueba", "album": "Demo",
                         "elapsed": 74, "at": time.time(), "rate": 1,
                         "duration": 215, "art": None,
                         "next": True, "prev": True, "seek": True})


def phone_link():
    """Mantiene `adb reverse` activo y abre el panel al conectar."""
    adb = find_tool("adb")
    if not adb:
        print("No encontré adb. Instálalo con:\n"
              "  brew install --cask android-platform-tools")
        return
    last = None
    while True:
        out = run([adb, "devices"], 15) or ""
        ready = re.findall(r"^(\S+)\tdevice$", out, re.M)
        status = ("ok" if len(ready) == 1 else "varios" if ready else
                  "permiso" if "\tunauthorized" in out else "no")
        if ready and status == "ok":
            base = [adb, "-s", ready[0]]
            links = run(base + ["reverse", "--list"]) or ""
            port = "tcp:%d" % PORT
            if port not in links:
                if run(base + ["reverse", port, port]) is None:
                    status = "error"
                else:
                    linked = time.time()
                    time.sleep(3)      # la app ya abierta se reconecta sola
                    if LAST_SEEN < linked:
                        run(base + ["shell", "am", "start", "-n", APP])
        if status != last:
            print({"ok": "Teléfono conectado. Abriendo la app Panel Mac.",
                   "varios": "Hay más de un Android conectado; deja solo uno.",
                   "permiso": "Acepta el aviso de depuración en el teléfono.",
                   "error": "No pude crear el enlace USB (adb reverse).",
                   "no": "Esperando el teléfono por USB..."}[status],
                  flush=True)
            last = status
        time.sleep(5)


# ---------- Servidor ----------
class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def reply(self, code, body=b"", ctype="application/json"):
        if isinstance(body, (dict, list)):
            body = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Frame-Options", "DENY")
        self.end_headers()
        self.wfile.write(body)

    def trusted(self):
        # Host: evita que una pagina web alcance el panel via DNS rebinding.
        # X-Panel: impide que otros sitios lean datos o manden ordenes (CSRF).
        return (self.headers.get("Host") in ("localhost:%d" % PORT,
                                             "127.0.0.1:%d" % PORT)
                and self.headers.get("X-Panel") == "1")

    def do_GET(self):
        global LAST_SEEN
        if not self.trusted():
            return self.reply(403)
        path = self.path.split("?")[0]
        if path == "/api/state":
            LAST_SEEN = time.time()
            WAKE.set()
            self.reply(200, snapshot())
        elif path == "/api/system":
            self.reply(200, system_page())
        elif path == "/api/widgets":
            self.reply(200, WIDGETS.read())
        elif path == "/art":
            data = ART["data"]
            if data:
                self.reply(200, data, "image/png"
                           if data[:4] == b"\x89PNG" else "image/jpeg")
            else:
                self.reply(404)
        elif path == "/icon":
            p = STATE["player"]
            icon = PLAYING.apps.get(p["icon"]) if p else None
            if icon and icon[1]:
                self.reply(200, icon[1], "image/png")
            else:
                self.reply(404)
        else:
            self.reply(404)

    def do_POST(self):
        if not self.trusted():
            return self.reply(403)
        try:
            size = min(int(self.headers.get("Content-Length", 0)), 1000)
            data = json.loads(self.rfile.read(size))
            if self.path == "/api/volume":
                level = max(0, min(100, int(data["level"])))
                if DEMO:
                    STATE["volume"] = {"level": level, "muted": False}
                else:
                    VOLUME.set_level(level)
                    STATE["volume"] = VOLUME.read()
            elif self.path == "/api/mute":
                muted = bool(data["muted"])
                if DEMO:
                    STATE["volume"]["muted"] = muted
                else:
                    VOLUME.set_muted(muted)
                    STATE["volume"] = VOLUME.read()
            elif self.path == "/api/player":
                action, p = data["action"], STATE["player"]
                # Safari no acepta "alternar", solo play y pause.
                toggle = "pause" if p and p["playing"] else "play"
                cmd = {"toggle": toggle, "next": "next-track",
                       "prev": "previous-track", "seek": "seek"}[action]
                args = [cmd]
                if action == "seek":
                    args.append(str(max(0.0, float(data["position"]))))
                if DEMO:
                    if action == "toggle":
                        p["playing"] = not p["playing"]
                elif p:
                    PLAYING.send(*args)
                    for _ in range(12):    # espera el aviso del stream
                        if STATE["player"] is not p:
                            break
                        time.sleep(0.1)
            else:
                return self.reply(404)
        except (ValueError, KeyError, TypeError):
            return self.reply(400)
        self.reply(200, snapshot())


def main():
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    if not DEMO and sys.platform != "darwin":
        sys.exit("Este panel es para macOS (usa --demo para probarlo).")
    try:
        server = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    except OSError:
        sys.exit("El puerto %d está ocupado. ¿Ya está abierto el panel?"
                 % PORT)
    if DEMO:
        start_demo()
        print("Demo: abre la app Panel Mac en el teléfono.", flush=True)
        threading.Thread(target=phone_link, daemon=True).start()
    else:
        start_collectors()
        threading.Thread(target=phone_link, daemon=True).start()
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nPanel cerrado.")
    finally:
        PLAYING.stop()


if __name__ == "__main__":
    main()
