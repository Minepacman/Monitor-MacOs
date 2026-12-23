package io.github.minepacman.monitormac

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

data class Player(
    val app: String, val playing: Boolean, val title: String, val artist: String,
    val duration: Double?, val position: Double, val receivedAt: Long,
    val art: String?, val icon: String?,
    val next: Boolean, val prev: Boolean, val seek: Boolean,
) {
    /** Posicion actual sin volver a preguntarle a la Mac. */
    fun positionAt(now: Long): Double {
        val p = if (playing) position + (now - receivedAt) / 1000.0 else position
        return p.coerceIn(0.0, duration ?: Double.MAX_VALUE)
    }
}

data class MacState(
    val cpu: Int?, val gpu: Int?,
    val cpuTemp: Int?, val gpuTemp: Int?,
    val ram: Int?, val ramUsed: Double?, val ramTotal: Int?,
    val battery: Int?, val plugged: Boolean, val charging: Boolean,
    val watts: Double?, val adapter: Int?,
    val volume: Int?, val muted: Boolean,
    val dark: Boolean, val still: Boolean,
    val player: Player?, val version: Int,
)

class Usage(val name: String, val value: Double)

/** Graficas de los ultimos minutos y apps que mas consumen. */
class SystemInfo(
    val cpu: List<Float?>, val ram: List<Float?>, val gpu: List<Float?>, val watts: List<Float?>,
    val topCpu: List<Usage>, val topRam: List<Usage>,
)

/** Una app de la pagina Accesos. */
data class Shortcut(val id: String, val name: String)

class Deck(val apps: List<Shortcut>, val desktops: Boolean, val limit: Int)

/** Portada nitida y su version desenfocada para el fondo. */
class Cover(val key: String, val image: ImageBitmap, val backdrop: ImageBitmap?)

private const val BASE = "http://localhost:8080"

private fun JSONObject.obj(k: String) = optJSONObject(k)
private fun JSONObject.int(k: String) = if (isNull(k)) null else optInt(k)
private fun JSONObject.num(k: String) = if (isNull(k)) null else optDouble(k)
private fun JSONObject.str(k: String) = if (isNull(k)) null else optString(k)

private fun parse(text: String): MacState {
    val j = JSONObject(text)
    val ram = j.obj("ram")
    val energy = j.obj("energy")
    val look = j.obj("look")
    return MacState(
        cpu = j.int("cpu"), gpu = j.int("gpu"),
        cpuTemp = j.obj("temp")?.int("cpu"), gpuTemp = j.obj("temp")?.int("gpu"),
        ram = ram?.int("pct"), ramUsed = ram?.num("used"), ramTotal = ram?.int("total"),
        battery = energy?.int("battery"), plugged = energy?.optBoolean("ac") == true,
        charging = energy?.optBoolean("charging") == true, adapter = energy?.int("adapter"),
        watts = energy?.num("watts"),
        volume = j.obj("volume")?.int("level"), muted = j.obj("volume")?.optBoolean("muted") == true,
        version = j.optInt("v"),
        dark = look?.optBoolean("dark") ?: true, still = look?.optBoolean("still") ?: false,
        player = j.obj("player")?.let {
            Player(
                it.getString("app"), it.getBoolean("playing"), it.getString("title"),
                it.optString("artist"), it.num("duration"), it.num("position") ?: 0.0,
                SystemClock.elapsedRealtime(), it.str("art"), it.str("icon"),
                it.optBoolean("next"), it.optBoolean("prev"), it.optBoolean("seek"),
            )
        },
    )
}

private fun JSONObject.series(k: String): List<Float?> = getJSONArray(k).let { a ->
    List(a.length()) { if (a.isNull(it)) null else a.getDouble(it).toFloat() }
}

private fun JSONObject.usages(k: String) = getJSONArray(k).let { a ->
    List(a.length()) { a.getJSONObject(it).run { Usage(getString("name"), getDouble("value")) } }
}

private fun JSONObject.shortcuts() = getJSONArray("apps").let { a ->
    List(a.length()) { a.getJSONObject(it).run { Shortcut(getString("id"), getString("name")) } }
}

private fun parseSystem(text: String) = JSONObject(text).run {
    val top = getJSONObject("top")
    SystemInfo(series("cpu"), series("ram"), series("gpu"), series("watts"),
        top.usages("cpu"), top.usages("ram"))
}

private fun request(path: String, body: JSONObject? = null): ByteArray {
    val c = URL(BASE + path).openConnection() as HttpURLConnection
    try {
        c.connectTimeout = 3000
        c.readTimeout = 6000
        c.setRequestProperty("X-Panel", "1")
        if (body != null) {
            c.requestMethod = "POST"
            c.setRequestProperty("Content-Type", "application/json")
            c.doOutput = true
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        return c.inputStream.use { it.readBytes() }     // la conexion se reutiliza
    } catch (e: Exception) {
        c.disconnect()
        throw e
    }
}

class MacModel : ViewModel() {
    var state by mutableStateOf<MacState?>(null)
        private set
    var online by mutableStateOf(true)
        private set
    var cover by mutableStateOf<Cover?>(null)
        private set
    var system by mutableStateOf<SystemInfo?>(null)
        private set
    var deck by mutableStateOf<Deck?>(null)
        private set
    var deckNote by mutableStateOf<String?>(null)       // aviso breve tras una orden
        private set
    var catalog by mutableStateOf<List<Shortcut>?>(null)     // apps instaladas en la Mac
        private set
    val icons = mutableStateMapOf<String, ImageBitmap>()
    private var noteJob: Job? = null
    private var saveJob: Job? = null
    private var unsaved: List<Shortcut>? = null
    private var deckEdits = 0      // descarta listas anteriores a un cambio
    var debugOff by mutableStateOf(false)      // depuracion USB apagada en el telefono
    private var wanted: Int? = null
    private var volumeJob: Job? = null
    private var lastSeen = SystemClock.elapsedRealtime()
    private var orders = 0      // descarta lecturas anteriores a una orden

    // Cada parte de la pantalla se redibuja solo si cambia lo que ella usa.
    val player by derivedStateOf { state?.player }
    val dark by derivedStateOf { state?.dark ?: true }
    val still by derivedStateOf { state?.still ?: false }

    /** Segundos sin respuesta: sirve para dejar que la pantalla se apague. */
    val silence get() = (SystemClock.elapsedRealtime() - lastSeen) / 1000

    suspend fun poll() {
        while (true) {
            val before = orders
            // La Mac responde al cambiar algo, o a los 2 segundos.
            val path = if (online) state?.let { "/api/state?wait=${it.version}" } else null
            try {
                val s = withContext(Dispatchers.IO) { parse(String(request(path ?: "/api/state"))) }
                if (before == orders) accept(s)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                online = false
            }
            delay(if (online) 100 else 2000)
        }
    }

    suspend fun pollSystem() = every(4000) {
        system = withContext(Dispatchers.IO) { parseSystem(String(request("/api/system"))) }
    }

    suspend fun pollDeck() = every(15_000) {
        val before = deckEdits
        val fresh = withContext(Dispatchers.IO) {
            JSONObject(String(request("/api/deck"))).run { Deck(shortcuts(), optBoolean("desktops"), optInt("limit", 12)) }
        }
        if (before == deckEdits && saveJob?.isActive != true) deck = fresh
    }

    suspend fun loadCatalog() {
        try {
            catalog = withContext(Dispatchers.IO) { JSONObject(String(request("/api/apps"))).shortcuts() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            note("No se pudieron leer las apps de la Mac")
        }
    }

    /** Se pide solo el icono que se ve, y una vez. */
    suspend fun loadIcon(id: String) {
        if (id in icons) return
        try {
            withContext(Dispatchers.IO) {
                request("/deck/icon?$id").let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()
            }?.let { icons[id] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // sin icono queda el nombre
        }
    }

    /** Guarda en la Mac; con varios cambios seguidos solo manda el ultimo. */
    fun arrange(apps: List<Shortcut>) {
        val d = deck ?: return
        deck = Deck(apps, d.desktops, d.limit)
        deckEdits++
        unsaved = apps
        if (saveJob?.isActive == true) return
        saveJob = viewModelScope.launch {
            while (true) {
                val next = unsaved ?: break
                unsaved = null
                try {
                    withContext(Dispatchers.IO) {
                        request("/api/deck", JSONObject().put("apps", JSONArray(next.map { it.id })))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    note("No se pudieron guardar los accesos")
                }
            }
        }
    }

    fun open(app: Shortcut) = order(JSONObject().put("app", app.id), "No se pudo abrir ${app.name}")

    /** `where`: izquierda, derecha o todos. */
    fun desktop(where: String) = order(JSONObject().put("desktop", where), "No se pudo cambiar de escritorio")

    private fun order(body: JSONObject, failed: String) {
        viewModelScope.launch {
            val note = try {
                when (withContext(Dispatchers.IO) { JSONObject(String(request("/api/deck", body))).getString("result") }) {
                    "ok" -> null
                    "permiso" -> "En la Mac: Ajustes → Privacidad y seguridad → Accesibilidad, activa Monitor macOS Escritorios"
                    else -> failed
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed
            }
            note(note)
        }
    }

    private fun note(text: String?) {
        noteJob?.cancel()
        deckNote = text
        if (text != null) noteJob = viewModelScope.launch { delay(8000); deckNote = null }
    }

    /** Solo corre mientras su pagina esta abierta. */
    private suspend fun every(pause: Long, read: suspend () -> Unit) {
        while (true) {
            val ok = try {
                read()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false             // el aviso de conexion lo da poll()
            }
            delay(if (ok) pause else 2000)
        }
    }

    private suspend fun accept(s: MacState) {
        val old = state?.player
        val new = s.player
        // Si la posicion es la esperada, conserva el objeto y no redibuja nada.
        state = if (old != null && new != null &&
            new.copy(position = old.position, receivedAt = old.receivedAt) == old &&
            abs(new.position - old.positionAt(new.receivedAt)) < 1
        ) s.copy(player = old) else s
        online = true
        lastSeen = SystemClock.elapsedRealtime()
        loadCover(s.player)
    }

    private suspend fun loadCover(p: Player?) {
        val key = p?.art ?: p?.icon
        if (key == cover?.key) return
        cover = if (p == null || key == null) null else try {
            withContext(Dispatchers.IO) {
                val raw = request(if (p.art != null) "/art" else "/icon")
                val full = BitmapFactory.decodeByteArray(raw, 0, raw.size)
                    ?: error("imagen no valida")
                val side = maxOf(full.width, full.height)
                val image = if (side <= 1200) full else Bitmap.createScaledBitmap(
                    full, full.width * 1200 / side, full.height * 1200 / side, true)
                Cover(key, image.asImageBitmap(),
                    if (p.art != null) blurred(full).asImageBitmap() else null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    fun toggle() {
        val s = state ?: return
        val p = s.player ?: return
        val now = SystemClock.elapsedRealtime()
        state = s.copy(player = p.copy(
            playing = !p.playing, position = p.positionAt(now), receivedAt = now))
        send(JSONObject().put("action", "toggle"))
    }

    fun skip(action: String) = send(JSONObject().put("action", action))

    fun jump(seconds: Double) {
        val p = state?.player ?: return
        seekTo(p.positionAt(SystemClock.elapsedRealtime()) + seconds)
    }

    fun seekTo(position: Double) {
        val s = state ?: return
        val p = s.player ?: return
        val now = SystemClock.elapsedRealtime()
        val target = position.coerceIn(0.0, p.duration ?: Double.MAX_VALUE)
        state = s.copy(player = p.copy(position = target, receivedAt = now))
        send(JSONObject().put("action", "seek").put("position", target))
    }

    /** Al arrastrar solo se manda el ultimo valor, sin acumular peticiones. */
    fun setVolume(level: Int) {
        val s = state ?: return
        state = s.copy(volume = level, muted = false)
        wanted = level
        orders++
        if (volumeJob?.isActive == true) return
        volumeJob = viewModelScope.launch {
            while (true) {
                val next = wanted ?: break
                wanted = null
                post("/api/volume", JSONObject().put("level", next))
            }
        }
    }

    fun toggleMute() {
        val s = state ?: return
        state = s.copy(muted = !s.muted)
        viewModelScope.launch { post("/api/mute", JSONObject().put("muted", !s.muted)) }
    }

    private fun send(body: JSONObject) {
        viewModelScope.launch { post("/api/player", body) }
    }

    private suspend fun post(path: String, body: JSONObject) {
        val mine = ++orders
        try {
            val s = withContext(Dispatchers.IO) { parse(String(request(path, body))) }
            if (mine == orders) accept(s)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            online = false
        }
    }
}

/** Desenfoque por software una sola vez por portada: el fondo queda estatico. */
private fun blurred(src: Bitmap): Bitmap {
    val w = 96
    val h = 96
    val small = Bitmap.createScaledBitmap(
        Bitmap.createScaledBitmap(src, w * 2, h * 2, true), w, h, true)
        .copy(Bitmap.Config.ARGB_8888, false)
    var px = IntArray(w * h)
    small.getPixels(px, 0, w, 0, 0, w, h)
    repeat(3) {
        px = boxBlur(px, w, h, 5)       // horizontal, y transpone
        px = boxBlur(px, h, w, 5)       // vertical, y vuelve a su lugar
    }
    return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
}

private fun boxBlur(px: IntArray, w: Int, h: Int, r: Int): IntArray {
    val out = IntArray(px.size)
    val n = 2 * r + 1
    for (y in 0 until h) for (x in 0 until w) {
        var red = 0; var green = 0; var blue = 0
        for (k in -r..r) {
            val c = px[y * w + (x + k).coerceIn(0, w - 1)]
            red += c shr 16 and 255; green += c shr 8 and 255; blue += c and 255
        }
        out[x * h + y] = (255 shl 24) or (red / n shl 16) or (green / n shl 8) or (blue / n)
    }
    return out
}
