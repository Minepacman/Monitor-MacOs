package io.github.minepacman.monitormac

import android.Manifest
import android.app.ActivityManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.random.Random

class MainActivity : ComponentActivity() {
    private val model: MacModel by viewModels()
    private val phone: PhoneModel by viewModels()
    private var adding = 0                 // widget a medio agregar

    private val askCalendar = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        phone.recheck()
        // Si ya se nego dos veces, Android no vuelve a preguntar: solo queda Ajustes.
        if (!ok && !shouldShowRequestPermissionRationale(Manifest.permission.READ_CALENDAR))
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }
    private val askWidget = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) configure() else cancelWidget()
    }
    private val asks = Asks(
        calendar = { askCalendar.launch(Manifest.permission.READ_CALENDAR) },
        notices = {
            try {
                startActivity(if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listenerName(this).flattenToString())
                else Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } catch (_: ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        },
        add = { info ->
            adding = phone.host.allocateAppWidgetId()
            if (phone.manager.bindAppWidgetIdIfAllowed(adding, info.provider)) configure()
            else askWidget.launch(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, adding)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider))
        },
    )

    /** Algunos widgets piden elegir algo (una cuenta, por ejemplo) antes de mostrarse. */
    private fun configure() {
        val info = phone.info(adding) ?: return cancelWidget()
        val optional = Build.VERSION.SDK_INT >= 28 &&
            info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL != 0
        if (info.configure == null || optional) return finishWidget()
        try {
            phone.host.startAppWidgetConfigureActivityForResult(this, adding, 0, CONFIGURE, null)
        } catch (_: RuntimeException) {
            cancelWidget()
        }
    }

    private fun finishWidget() { phone.keep(adding); adding = 0 }

    private fun cancelWidget() { phone.host.deleteAppWidgetId(adding); adding = 0 }

    @Deprecated("AppWidgetHost todavia responde por aqui")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code == CONFIGURE && adding != 0) if (result == RESULT_OK) finishWidget() else cancelWidget()
    }

    override fun onStart() {
        super.onStart()
        phone.host.startListening()
        phone.recheck()
    }

    override fun onStop() {
        super.onStop()
        phone.host.stopListening()
    }

    private companion object { const val CONFIGURE = 7 }

    /** La refraccion necesita Android 13; `--ez ligero true` fuerza el modo ligero. */
    private val lite by lazy {
        Build.VERSION.SDK_INT < 33 || getSystemService(ActivityManager::class.java).isLowRamDevice ||
            intent.getBooleanExtra("ligero", false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        hideBars()
        turn(intent)
        setContent { Panel(model, phone, asks, lite) }
        // 60 cuadros por segundo bastan y gastan menos que 90 o 120.
        window.attributes = window.attributes.apply { preferredRefreshRate = 60f }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {      // en segundo plano no consulta
                launch { model.poll() }
                launch { phone.watch() }
                launch {
                    while (true) {     // sin Mac por 2 minutos, deja apagar la pantalla
                        model.debugOff = Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 1) == 0
                        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        if (model.silence < 120) window.addFlags(flag) else window.clearFlags(flag)
                        delay(5000)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        turn(intent)
    }

    /** Para probar por adb: `am start -n ... --ei giro 1` (1 vertical, 0 horizontal). */
    private fun turn(intent: Intent) {
        requestedOrientation = intent.getIntExtra("giro", ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    private fun hideBars() = WindowCompat.getInsetsController(window, window.decorView).run {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
    }
}

@Composable
private fun Panel(model: MacModel, phone: PhoneModel, asks: Asks, lite: Boolean) {
    val still = model.still
    val look = remember(model.dark, still, lite) { Look(model.dark, still, lite) }
    val backdrop = rememberLayerBackdrop()
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalLook provides look, LocalBackdrop provides backdrop,
        // La letra muy grande del telefono no debe cortar el panel.
        LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.15f)),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            val wide = maxWidth > maxHeight
            Wallpaper(model.cover, look, if (lite) Modifier else Modifier.layerBackdrop(backdrop))
            var page by remember { mutableStateOf(0) }
            var drift by remember { mutableStateOf(IntOffset.Zero) }
            LaunchedEffect(Unit) {           // cuida la pantalla OLED: pasos de 1 dp, sin animar
                val step = density.density.roundToInt().coerceAtLeast(1)
                val limit = 6 * step
                while (true) {
                    delay(20_000)
                    drift = IntOffset(
                        (drift.x + Random.nextInt(-1, 2) * step).coerceIn(-limit, limit),
                        (drift.y + Random.nextInt(-1, 2) * step).coerceIn(-limit, limit))
                }
            }
            Column(
                Modifier.fillMaxSize().offset { drift }
                    .padding(vertical = 16.dp),
                Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally,
            ) {
                val memory = LocalContext.current.getSharedPreferences("panel", 0)
                val pager = rememberPagerState(memory.getInt("pagina", 0)) { Tabs.size }
                val scope = rememberCoroutineScope()
                val go: (Int) -> Unit = { page ->
                    scope.launch { if (still) pager.scrollToPage(page) else pager.animateScrollToPage(page) }
                }
                LaunchedEffect(pager.settledPage) {
                    page = pager.settledPage
                    memory.edit().putInt("pagina", pager.settledPage).apply()
                }
                val owner = LocalLifecycleOwner.current
                LaunchedEffect(pager.settledPage, owner) {     // consulta solo lo que se ve
                    owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        if (pager.settledPage == 2) model.pollSystem()
                        if (pager.settledPage == 4) model.pollDeck()
                    }
                }
                HorizontalPager(pager, Modifier.weight(1f)) { page ->
                    val inside = Modifier.windowInsetsPadding(WindowInsets.displayCutout)
                        .padding(horizontal = if (wide) 28.dp else 18.dp)
                    when (page) {
                        0 -> Home(model, wide, { go(1) }, inside)
                        1 -> PlayerPage(model, wide, inside)
                        2 -> SystemPage(model, wide, inside)
                        3 -> WidgetsPage(phone, asks, wide, inside)
                        else -> DeckPage(model, wide, inside)
                    }
                }
                TabBar(pager, go, min(82.dp, (this@BoxWithConstraints.maxWidth - 34.dp) / Tabs.size))
            }
            if (!model.online) Box(
                Modifier.align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.displayCutout).padding(top = 14.dp)
                    .glass(Capsule(), Color(0xFFB3261E).copy(alpha = .72f))
                    .padding(horizontal = 18.dp, vertical = 9.dp),
            ) { Label(if (model.debugOff) "Activa la depuración USB en Opciones de desarrollador" else "Sin conexión con la Mac", 14.sp, color = Color.White) }
            else if (page != 3) phone.soon?.let {       // Widgets ya muestra la agenda
                MeetingSoon(it, phone.now, Modifier.align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.displayCutout).padding(top = 10.dp).widthIn(max = 560.dp))
            }
        }
    }
}

/** Portada desenfocada, o un degradado si no hay. Estatico: casi no usa GPU. */
@Composable
private fun Wallpaper(cover: Cover?, look: Look, modifier: Modifier) = Crossfade(
    cover?.backdrop to look.dark, modifier.fillMaxSize(),
    if (look.still) snap() else tween(700), label = "fondo",
) { (image, dark) ->
    Canvas(Modifier.fillMaxSize()) {
        if (image != null) {
            // Cubre la pantalla recortando la imagen, sin deformarla.
            val side = maxOf(size.width, size.height).roundToInt()
            drawImage(image, dstSize = IntSize(side, side), filterQuality = FilterQuality.High,
                dstOffset = IntOffset(((size.width - side) / 2).roundToInt(), ((size.height - side) / 2).roundToInt()))
            drawRect(if (dark) Color.Black.copy(alpha = .48f) else Color.White.copy(alpha = .64f))
        } else {
            val c = if (dark) listOf(Color(0xFF1B2A4A), Color(0xFF241B3D), Color(0xFF0A0B10))
            else listOf(Color(0xFFBFD3F2), Color(0xFFDCCFF0), Color(0xFFF1EDE8))
            drawRect(Brush.linearGradient(c, Offset.Zero, Offset(size.width, size.height)))
            drawRect(Brush.radialGradient(
                listOf((if (dark) Color(0xFF2C6E8F) else Color(0xFF9ED8E6)).copy(alpha = .55f), Color.Transparent),
                Offset(size.width * .82f, size.height * .15f), size.maxDimension * .5f))
        }
    }
}

private class Tab(val name: String, val icon: ImageVector)

private val Tabs = listOf(
    Tab("Inicio", Icons.Home), Tab("Reproductor", Icons.Music),
    Tab("Sistema", Icons.System), Tab("Widgets", Icons.Widgets),
    Tab("Accesos", Icons.Deck),
)

@Composable
private fun TabBar(pager: PagerState, go: (Int) -> Unit, width: Dp) {
    val look = LocalLook.current
    Box(Modifier.glass(Capsule(), look.card).padding(5.dp)) {
        Box(                 // la marca sigue al dedo mientras se desliza
            Modifier.offset {
                IntOffset((width.toPx() * (pager.currentPage + pager.currentPageOffsetFraction)).roundToInt(), 0)
            }.width(width).height(48.dp).background(look.track, Capsule()),
        )
        Row {
            Tabs.forEachIndexed { i, t ->
                Column(
                    Modifier.width(width).height(48.dp)
                        .selectable(pager.currentPage == i, null, null, role = Role.Tab) { go(i) },
                    Arrangement.Center, Alignment.CenterHorizontally,
                ) {
                    val tint = if (pager.currentPage == i) look.ink else look.soft
                    if (t.icon === Icons.Widgets) Bouncing(Inbox.rings.values.sum(), Inbox.notices.isNotEmpty(), 9.dp) {
                        Glyph(t.icon, 22.dp, tint = tint)
                    } else Glyph(t.icon, 22.dp, tint = tint)
                    Label(t.name, 11.sp, color = tint)
                }
            }
        }
    }
}
