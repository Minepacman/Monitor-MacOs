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
WAKE = threading.Event()   # despierta al recolector cuando vuelve el telefono
CHANGED = threading.Condition()
VERSION = 0                # sube al cambiar algo que el telefono debe ver ya


def publish(key, value):
    """Guarda un dato y, si cambio, responde de inmediato al telefono."""
    global VERSION
    if STATE[key] != value:
        with CHANGED:
            STATE[key] = value
            VERSION += 1
            CHANGED.notify_all()


def wait_change(version, seconds):
    with CHANGED:
        CHANGED.wait_for(lambda: VERSION != version, seconds)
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
class Kernel:
    """CPU y memoria con la API Mach, sin lanzar procesos."""

    def __init__(self):
        self.lib = ctypes.CDLL("/usr/lib/libSystem.B.dylib")
        self.lib.mach_host_self.restype = ctypes.c_uint32
        self.host = ctypes.c_uint32(self.lib.mach_host_self())
        self.page = os.sysconf("SC_PAGE_SIZE")
        self.total = self.page * os.sysconf("SC_PHYS_PAGES")
        self.prev = self.ticks()

    def ticks(self):
        buf = (ctypes.c_uint32 * 4)()       # user, system, idle, nice
        n = ctypes.c_uint32(4)
        rc = self.lib.host_statistics(self.host, 3, buf, ctypes.byref(n))
        return list(buf) if rc == 0 else None

    def cpu(self):
        now, prev = self.ticks(), self.prev
        self.prev = now
        if not now or not prev:
            return None
        d = [(a - b) % 2 ** 32 for a, b in zip(now, prev)]
        total = sum(d)
        return round(100 * (total - d[2]) / total) if total else None

    def ram(self):
        """Misma cuenta que "Memoria usada" en Monitor de Actividad."""
        buf = ctypes.create_string_buffer(152)            # vm_statistics64
        n = ctypes.c_uint32(38)
        if self.lib.host_statistics64(self.host, 4, buf, ctypes.byref(n)):
            return None
        wired, = struct.unpack_from("<I", buf, 12)
        purgeable, = struct.unpack_from("<I", buf, 88)
        compressor, = struct.unpack_from("<I", buf, 128)
        anonymous, = struct.unpack_from("<I", buf, 140)
        used = (anonymous - purgeable + wired + compressor) * self.page
        return {"pct": round(100 * used / self.total),
                "used": round(used / 2 ** 30, 1),
                "total": round(self.total / 2 ** 30)}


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


class CoreFoundation:
    """Lo minimo de CoreFoundation para leer valores del sistema."""

    UTF8 = 0x08000100

    def __init__(self):
        self.lib = ctypes.CDLL("/System/Library/Frameworks/"
                               "CoreFoundation.framework/CoreFoundation")
        ref, num = ctypes.c_void_p, ctypes.c_ulong
        for name, result, args in (
                ("CFStringCreateWithCString", ref,
                 [ref, ctypes.c_char_p, ctypes.c_uint32]),
                ("CFStringGetCString", ctypes.c_bool,
                 [ref, ctypes.c_char_p, ctypes.c_long, ctypes.c_uint32]),
                ("CFDictionaryGetValue", ref, [ref, ref]),
                ("CFNumberGetValue", ctypes.c_bool,
                 [ref, ctypes.c_long, ref]),
                ("CFBooleanGetValue", ctypes.c_bool, [ref]),
                ("CFPreferencesAppSynchronize", ctypes.c_bool, [ref]),
                ("CFPreferencesCopyAppValue", ref, [ref, ref]),
                ("CFGetTypeID", num, [ref]), ("CFStringGetTypeID", num, []),
                ("CFBooleanGetTypeID", num, []),
                ("CFNumberGetTypeID", num, []),
                ("CFDictionaryGetTypeID", num, []),
                ("CFRelease", None, [ref])):
            f = getattr(self.lib, name)
            f.restype, f.argtypes = result, args
        self.names = {}

    def name(self, text):
        if text not in self.names:             # se reutilizan siempre
            self.names[text] = self.lib.CFStringCreateWithCString(
                None, text.encode(), self.UTF8)
        return self.names[text]

    def value(self, ref, keys=()):
        """Convierte a Python; de un diccionario solo saca `keys`."""
        if not ref:
            return None
        lib, kind = self.lib, self.lib.CFGetTypeID(ref)
        if kind == lib.CFBooleanGetTypeID():
            return bool(lib.CFBooleanGetValue(ref))
        if kind == lib.CFNumberGetTypeID():
            n = ctypes.c_int64()
            lib.CFNumberGetValue(ref, 4, ctypes.byref(n))
            return n.value
        if kind == lib.CFStringGetTypeID():
            buf = ctypes.create_string_buffer(256)
            ok = lib.CFStringGetCString(ref, buf, 256, self.UTF8)
            return buf.value.decode() if ok else None
        if kind == lib.CFDictionaryGetTypeID():
            return {k: self.value(lib.CFDictionaryGetValue(ref, self.name(k)))
                    for k in keys}
        return None

    def take(self, ref, keys=()):
        """Como `value`, y libera la referencia recibida."""
        try:
            return self.value(ref, keys)
        finally:
            if ref:
                self.lib.CFRelease(ref)


class Hardware:
    """GPU y bateria desde el registro de IOKit, sin lanzar `ioreg`."""

    def __init__(self, cf):
        self.cf = cf
        self.io = ctypes.CDLL(
            "/System/Library/Frameworks/IOKit.framework/IOKit")
        self.io.IOServiceMatching.restype = ctypes.c_void_p
        self.io.IOServiceGetMatchingService.argtypes = [ctypes.c_uint32,
                                                        ctypes.c_void_p]
        self.io.IORegistryEntryCreateCFProperty.restype = ctypes.c_void_p
        self.io.IORegistryEntryCreateCFProperty.argtypes = [
            ctypes.c_uint32, ctypes.c_void_p, ctypes.c_void_p,
            ctypes.c_uint32]
        self.graphics = self.service("IOAccelerator")
        self.battery = self.service("AppleSmartBattery")

    def service(self, name):
        return self.io.IOServiceGetMatchingService(
            0, self.io.IOServiceMatching(name.encode()))

    def read(self, service, key, keys=()):
        return self.cf.take(self.io.IORegistryEntryCreateCFProperty(
            service, self.cf.name(key), None, 0), keys) if service else None

    def gpu(self):
        key = "Device Utilization %"
        stats = self.read(self.graphics, "PerformanceStatistics", (key,))
        return (stats or {}).get(key)

    def energy(self):
        now = self.read(self.battery, "CurrentCapacity")
        full = self.read(self.battery, "MaxCapacity")
        power = self.read(self.battery, "PowerTelemetryData", ("SystemLoad",))
        load = (power or {}).get("SystemLoad")
        ac = self.read(self.battery, "ExternalConnected")
        charging = self.read(self.battery, "IsCharging")
        adapter = self.read(self.battery, "AdapterDetails", ("Watts",))
        return {"battery": round(100 * now / full) if now is not None and full
                else None,
                "ac": ac is not False,       # sin bateria: siempre conectada
                "charging": charging is True,
                "adapter": (adapter or {}).get("Watts"),
                "watts": round(load / 1000, 1)
                if load is not None and 0 <= load < 500000 else None}


class Preferences:
    """Ajustes de macOS (modo oscuro) al momento."""

    def __init__(self, cf):
        self.cf = cf

    def read(self, key, app=".GlobalPreferences"):
        self.cf.lib.CFPreferencesAppSynchronize(self.cf.name(app))
        return self.cf.take(self.cf.lib.CFPreferencesCopyAppValue(
            self.cf.name(key), self.cf.name(app)))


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
            if now - self.at < 3:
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
  const url = argv[0].startsWith('/') ? $.NSURL.fileURLWithPath(argv[0])
    : ws.URLForApplicationWithBundleIdentifier(argv[0]);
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


NAMES_JXA = """
function run(argv) {
  ObjC.import('Foundation');
  const files = $.NSFileManager.defaultManager;
  return JSON.stringify(argv.map(p => ObjC.unwrap(files.displayNameAtPath(p))));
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
            self.info = {}
            publish("player", None)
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
            publish("player", None)
            return
        bundle = (i.get("parentApplicationBundleIdentifier")
                  or i["bundleIdentifier"])
        name, icon = self.app(bundle)
        if not event.get("diff") or "artworkData" in new:
            raw = i.get("artworkData")
            data = base64.b64decode(raw) if raw else None
            ART.update(data=data, key=hashlib.sha1(data).hexdigest()[:16]
                       if data else None)
        dur = i.get("durationMicros") or 0
        can = {c["id"] for c in i.get("supportedCommands", [])
               if c.get("enabled")}
        publish("player", {
            "app": name, "playing": bool(i.get("playing")),
            "title": i["title"], "artist": i.get("artist", ""),
            "album": i.get("album", ""),
            "duration": dur / 1e6 if 0 < dur < 1e12 else None,
            "elapsed": i.get("elapsedTimeMicros", 0) / 1e6,
            "at": i.get("timestampEpochMicros", time.time() * 1e6) / 1e6,
            "rate": i.get("playbackRate") or 1,
            "art": ART["key"], "icon": bundle if icon else None,
            "next": 4 in can, "prev": 5 in can, "seek": 24 in can})

    def send(self, *args):
        if self.tool:
            run([self.tool, *args])


PLAYING = NowPlaying()


def snapshot():
    """Estado para el telefono, con la posicion calculada a este instante."""
    out = dict(STATE, v=VERSION)
    p = out["player"]
    if p:
        p = dict(p)
        at, rate, pos = p.pop("at"), p.pop("rate"), p.pop("elapsed")
        if p["playing"]:
            pos += (time.time() - at) * rate
        p["position"] = max(0, min(pos, p["duration"] or pos))
        out["player"] = p
    return out


# ---------- Accesos ----------
class Deck:
    """Botones para abrir apps y cambiar de escritorio.

    El telefono solo elige entre estas apps y ordenes: nunca manda rutas ni
    comandos.
    """

    HOME = os.path.expanduser("~/Library/Application Support/Monitor macOS")
    LIST = os.path.join(HOME, "accesos.json")
    HELPER = os.path.join(HOME, "Monitor macOS Escritorios.app")
    FOLDERS = ("/Applications", "/System/Applications",
               "/System/Cryptexes/App/System/Applications",
               os.path.expanduser("~/Applications"))
    DEFAULT = ("Music", "Safari", "Claude", "Terminal")
    LIMIT = 12

    def __init__(self):
        self.lock = threading.Lock()       # un cambio de escritorio a la vez
        self.icons = threading.Lock()      # un icono a la vez: cuida la CPU
        self.names = {}
        self.demo = None

    def installed(self):
        """Apps de la Mac, tambien las que estan una carpeta mas adentro."""
        found = {}

        def look(folder, deeper):
            try:
                items = sorted(os.listdir(folder))
            except OSError:
                return
            for item in items:
                path = os.path.join(folder, item)
                if item.startswith("."):
                    continue
                if item.endswith(".app"):
                    found.setdefault(item[:-4], path)
                elif deeper and os.path.isdir(path):
                    look(path, False)
        for folder in self.FOLDERS:
            look(folder, True)
        return {hashlib.sha1(p.encode()).hexdigest()[:12]: p
                for p in found.values()}

    def chosen(self, apps):
        """Identificadores elegidos, en orden; omite las desinstaladas."""
        names = self.demo or self.DEFAULT
        if not self.demo:
            try:
                with open(self.LIST, encoding="utf-8") as f:
                    names = json.load(f)
            except (OSError, ValueError):
                pass
        ids = {os.path.basename(p)[:-4]: k for k, p in apps.items()}
        return [ids[n] for n in names if n in ids][:self.LIMIT]

    def label(self, apps):
        """Nombres como los muestra el Finder ("Música", no "Music")."""
        new = [p for p in apps.values() if p not in self.names]
        if new:
            out = run(["osascript", "-l", "JavaScript", "-e", NAMES_JXA, *new])
            shown = json.loads(out) if out else map(os.path.basename, new)
            self.names.update(
                (p, n.removesuffix(".app")) for p, n in zip(new, shown))
        return [{"id": k, "name": self.names[p]} for k, p in apps.items()]

    def page(self):
        apps = self.installed()
        return {"apps": self.label({k: apps[k] for k in self.chosen(apps)}),
                "desktops": os.path.isdir(self.HELPER), "limit": self.LIMIT}

    def catalog(self):
        return {"apps": sorted(self.label(self.installed()),
                               key=lambda a: a["name"].casefold())}

    def save(self, ids):
        apps = self.installed()
        if not isinstance(ids, list) or len(ids) > self.LIMIT:
            raise ValueError("lista")
        names = [os.path.basename(apps[k])[:-4] for k in dict.fromkeys(ids)]
        if DEMO:
            self.demo = names or ("",)
            return
        os.makedirs(self.HOME, exist_ok=True)
        with open(self.LIST + ".nuevo", "w", encoding="utf-8") as f:
            json.dump(names, f, ensure_ascii=False, indent=1)
        os.replace(self.LIST + ".nuevo", self.LIST)

    def icon(self, key):
        path = self.installed().get(key)
        if not path:
            return None
        with self.icons:           # sin el enlace, o saldria con flecha de alias
            return PLAYING.app(os.path.realpath(path))[1]

    def open(self, key):
        path = self.installed()[key]
        return DEMO or run(["open", path]) is not None

    def go(self, where):
        """Devuelve "ok", "permiso" o "error"."""
        if where not in ("izquierda", "derecha", "todos"):
            raise ValueError(where)
        if DEMO:
            return "ok"
        if where == "todos":
            return "error" if run(["open", "-a", "Mission Control"]) is None \
                else "ok"
        with self.lock, tempfile.TemporaryDirectory() as d:
            # Con `open`, macOS pide el permiso al ayudante y no a Python.
            out = os.path.join(d, "salida")
            open(out, "w").close()
            if run(["open", "-n", "-g", "-W", "--stdout", out, self.HELPER,
                    "--args", where], 4) is None:
                return "error"
            with open(out) as f:
                return f.read().strip() or "error"


DECK = Deck()


# ---------- Recolector ----------
def start_collectors():
    global VOLUME
    VOLUME = Volume()
    cf = CoreFoundation()
    kernel, temps, hardware = Kernel(), Temps(), Hardware(cf)
    prefs = Preferences(cf)

    def look():
        publish("look", {
            "dark": prefs.read("AppleInterfaceStyle") == "Dark",
            "still": prefs.read("reduceMotion",
                                "com.apple.universalaccess") in (True, 1)})

    def metrics():
        STATE["cpu"], STATE["ram"] = kernel.cpu(), kernel.ram()
        STATE["gpu"] = hardware.gpu()
        remember()

    def heat():
        STATE["temp"] = temps.usage()

    def energy():
        STATE["energy"] = hardware.energy()

    def volume():
        publish("volume", VOLUME.read())

    tasks = ((1, look), (1, volume), (10, energy), (4, heat), (2, metrics))

    def body():
        turn = 0
        while True:
            WAKE.clear()
            if time.time() - LAST_SEEN > 10:   # sin telefono, consumo cero
                WAKE.wait()
                kernel.cpu()                   # olvida el periodo dormido
                turn = 0
            for every, task in tasks:
                if turn % every:
                    continue
                try:
                    task()
                except Exception as e:         # un dato malo no tira el panel
                    print("Aviso:", type(e).__name__, e, file=sys.stderr)
            turn += 1
            time.sleep(1)
    threading.Thread(target=body, daemon=True).start()
    PLAYING.start()


def start_demo():
    STATE.update(cpu=23, ram={"pct": 61, "used": 9.8, "total": 16}, gpu=12,
                 energy={"battery": 84, "ac": True, "watts": 7.4,
                         "charging": False, "adapter": 60},
                 volume={"level": 45, "muted": False},
                 temp={"cpu": 58, "gpu": 54},
                 look={"dark": True, "still": False},
                 player={"app": "Demo", "playing": True, "icon": None,
                         "title": "Una canción con nombre bastante largo",
                         "artist": "Artista de prueba", "album": "Demo",
                         "elapsed": 74, "at": time.time(), "rate": 1,
                         "duration": 215, "art": None,
                         "next": True, "prev": True, "seek": True})


TRACKER = {"proc": None}   # para cerrarlo junto con el panel


def device_lists(adb):
    """`adb track-devices` avisa al conectar o quitar el cable: sin sondeo."""
    while True:
        proc = TRACKER["proc"] = subprocess.Popen([adb, "track-devices"],
                                stdout=subprocess.PIPE,
                                stderr=subprocess.DEVNULL)
        try:
            while True:
                size = proc.stdout.read(4)
                if len(size) < 4:
                    break
                yield proc.stdout.read(int(size, 16)).decode()
        finally:
            proc.kill()
            proc.wait()
        yield ""
        time.sleep(5)


def open_link(adb, serial):
    """Crea el enlace USB y abre la app si no esta abierta."""
    base, port = [adb, "-s", serial], "tcp:%d" % PORT
    if run(base + ["reverse", port, port]) is None:
        return "error"
    linked = time.time()
    time.sleep(4)                  # la app ya abierta se reconecta sola
    if LAST_SEEN < linked:
        out = run(base + ["shell", "am", "start", "-n", APP, "2>&1"]) or ""
        if "Error" in out:
            return "app"
    return "ok"


def phone_link():
    adb = find_tool("adb")
    if not adb:
        print("No encontré adb. Instálalo con:\n"
              "  brew install --cask android-platform-tools")
        return
    last = linked = None
    for text in device_lists(adb):
        found = dict(line.split("\t")[:2] for line in text.splitlines()
                     if "\t" in line and not line.startswith("emulator-"))
        ready = [k for k, state in found.items() if state == "device"]
        if len(ready) != 1:
            linked = None
            status = ("varios" if ready else "permiso"
                      if "unauthorized" in found.values() else "no")
        elif ready[0] != linked:
            linked = ready[0]
            status = open_link(adb, linked)
        if status != last:
            print({"ok": "Teléfono conectado.",
                   "app": "Falta la app en el teléfono. Abre Instalar.command.",
                   "varios": "Hay más de un Android conectado; deja solo uno.",
                   "permiso": "Acepta el aviso de depuración en el teléfono.",
                   "error": "No pude crear el enlace USB (adb reverse).",
                   "no": "Esperando el teléfono por USB..."}[status],
                  flush=True)
            last = status


# ---------- Servidor ----------
class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"      # una sola conexion para todo
    timeout = 30
    wbufsize = 65536                   # encabezado y cuerpo en un solo envio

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
        if code >= 400:                # puede quedar cuerpo sin leer
            self.send_header("Connection", "close")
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
        path, _, query = self.path.partition("?")
        if path == "/api/state":
            LAST_SEEN = time.time()
            WAKE.set()
            seen = re.fullmatch(r"wait=(\d{1,9})", query)
            if seen:                   # espera 2 s, o menos si algo cambia
                wait_change(int(seen.group(1)), 2)
            self.reply(200, snapshot())
        elif path == "/api/system":
            self.reply(200, system_page())
        elif path == "/api/deck":
            self.reply(200, DECK.page())
        elif path == "/api/apps":
            self.reply(200, DECK.catalog())
        elif path == "/deck/icon":
            icon = DECK.icon(query)
            if icon:
                self.reply(200, icon, "image/png")
            else:
                self.reply(404)
        elif path == "/art":
            data = ART["data"]
            if data:                   # solo se convierte si el telefono la pide
                data = phone_image(data)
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
                    publish("volume", VOLUME.read())
            elif self.path == "/api/mute":
                muted = bool(data["muted"])
                if DEMO:
                    STATE["volume"]["muted"] = muted
                else:
                    VOLUME.set_muted(muted)
                    publish("volume", VOLUME.read())
            elif self.path == "/api/deck":
                if "apps" in data:
                    DECK.save(data["apps"])
                    result = "ok"
                elif "app" in data:
                    result = "ok" if DECK.open(data["app"]) else "error"
                else:
                    result = DECK.go(data["desktop"])
                return self.reply(200, {"result": result})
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
                    with CHANGED:          # espera el aviso del stream
                        CHANGED.wait_for(
                            lambda: STATE["player"] is not p, 1.2)
            else:
                return self.reply(404)
        except (ValueError, KeyError, TypeError):
            return self.reply(400)
        self.reply(200, snapshot())


def main():
    for end in (signal.SIGTERM, signal.SIGHUP):      # tambien al cerrar Terminal
        signal.signal(end, lambda *_: sys.exit(0))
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
        if TRACKER["proc"]:
            TRACKER["proc"].kill()


if __name__ == "__main__":
    main()
