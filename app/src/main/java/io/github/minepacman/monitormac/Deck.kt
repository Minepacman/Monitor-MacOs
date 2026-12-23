package io.github.minepacman.monitormac

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Botones al estilo Stream Deck: abren apps y cambian de escritorio en la Mac. */
@Composable
fun DeckPage(model: MacModel, wide: Boolean, modifier: Modifier) {
    var editing by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<String?>(null) }       // app elegida al editar
    BackHandler(editing) { if (adding) adding = false else editing = false }
    Column(modifier.fillMaxSize(), Arrangement.spacedBy(12.dp)) {
        val space = Modifier.weight(1f).fillMaxWidth()
        if (adding) Catalog(model, wide, space)
        else Shortcuts(model, wide, editing, picked, space) { app ->
            if (editing) picked = if (picked == app.id) null else app.id else model.open(app)
        }
        model.deckNote?.let { Label(it, 14.sp, lines = 3) }
        Row(Modifier.fillMaxWidth().height(if (wide) 60.dp else 68.dp), Arrangement.spacedBy(10.dp)) {
            val cell = Modifier.weight(1f).fillMaxHeight()
            val deck = model.deck
            val apps = deck?.apps.orEmpty()
            val at = apps.indexOfFirst { it.id == picked }
            fun move(to: Int) = model.arrange(apps.toMutableList().apply { add(to, removeAt(at)) })
            when {
                adding -> Key("Listo", Icons.Done, cell) { adding = false }
                editing -> {
                    Key("Antes", Icons.Left, cell, at > 0) { move(at - 1) }
                    Key("Después", Icons.Right, cell, at in 0 until apps.lastIndex) { move(at + 1) }
                    Key("Quitar", Icons.Remove, cell, at >= 0) { model.arrange(apps - apps[at]); picked = null }
                    Key("Agregar", Icons.Add, cell, deck != null) { adding = true; picked = null }
                    Key("Listo", Icons.Done, cell) { editing = false; picked = null }
                }
                else -> {
                    if (deck?.desktops == true) Key("Anterior", Icons.Left, cell) { model.desktop("izquierda") }
                    Key("Escritorios", Icons.Windows, cell) { model.desktop("todos") }
                    if (deck?.desktops == true) Key("Siguiente", Icons.Right, cell) { model.desktop("derecha") }
                    Key("Editar", Icons.Edit, cell, deck != null) { editing = true }
                }
            }
        }
    }
}

@Composable
private fun Shortcuts(
    model: MacModel, wide: Boolean, editing: Boolean, picked: String?, modifier: Modifier, onTap: (Shortcut) -> Unit,
) {
    val deck = model.deck
    val apps = deck?.apps.orEmpty()
    if (apps.isEmpty()) return Box(modifier, Alignment.Center) {
        Label(if (deck == null) "Cargando…" else if (editing) "Toca Agregar" else "Toca Editar para agregar apps",
            16.sp, color = LocalLook.current.soft)
    }
    val columns = if (wide) (if (apps.size > 8) 6 else 4) else if (apps.size > 8) 3 else 2
    Column(modifier, Arrangement.spacedBy(12.dp)) {
        apps.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth().weight(1f), Arrangement.spacedBy(12.dp)) {
                row.forEach { app ->
                    AppButton(model, app, if (editing) "Elegir ${app.name}" else "Abrir ${app.name}",
                        picked == app.id, Modifier.weight(1f).fillMaxHeight()) { onTap(app) }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Todas las apps de la Mac; al tocar una se agrega o se quita. */
@Composable
private fun Catalog(model: MacModel, wide: Boolean, modifier: Modifier) {
    LaunchedEffect(Unit) { model.loadCatalog() }
    val deck = model.deck ?: return
    val chosen = deck.apps
    val all = model.catalog
    Column(modifier, Arrangement.spacedBy(10.dp)) {
        Label(if (all == null) "Buscando apps…" else "Elige tus apps · ${chosen.size} de ${deck.limit}",
            15.sp, color = LocalLook.current.soft)
        LazyVerticalGrid(GridCells.Fixed(if (wide) 6 else 3), Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(all.orEmpty(), { it.id }) { app ->
                val on = app in chosen
                AppButton(model, app, if (on) "Quitar ${app.name}" else "Agregar ${app.name}", on,
                    Modifier.fillMaxWidth().height(104.dp), on || chosen.size < deck.limit) {
                    model.arrange(if (on) chosen - app else chosen + app)
                }
            }
        }
    }
}

@Composable
private fun AppButton(
    model: MacModel, app: Shortcut, label: String, marked: Boolean, modifier: Modifier,
    enabled: Boolean = true, onClick: () -> Unit,
) {
    LaunchedEffect(app.id, model.online) { model.loadIcon(app.id) }
    val look = LocalLook.current
    GlassButton(label, tapped(onClick),
        if (marked) modifier.border(3.dp, look.ink, CardShape) else modifier, enabled, CardShape) {
        Column(Modifier.padding(10.dp), Arrangement.spacedBy(6.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            val icon = model.icons[app.id]
            if (icon != null) Image(icon, null, Modifier.weight(1f, fill = false))
            Label(app.name, 14.sp, color = if (enabled) look.ink else look.soft)
        }
    }
}

@Composable
private fun Key(name: String, icon: ImageVector, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val look = LocalLook.current
    val tint = if (enabled) look.ink else look.ink.copy(alpha = .35f)
    GlassButton(name, tapped(onClick), modifier, enabled, CardShape) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Glyph(icon, 24.dp, tint = tint)
            Label(name, 12.sp, color = tint)
        }
    }
}

/** Vibra un poco, como una tecla. */
@Composable
private fun tapped(act: () -> Unit): () -> Unit {
    val touch = LocalHapticFeedback.current
    return { touch.performHapticFeedback(HapticFeedbackType.LongPress); act() }
}
