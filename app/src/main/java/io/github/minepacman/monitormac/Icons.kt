package io.github.minepacman.monitormac

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private fun icon(path: String) = ImageVector.Builder(
    defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
    .addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()

object Icons {
    val Play = icon("M8 5v14l11-7z")
    val Pause = icon("M6 19h4V5H6v14zm8-14v14h4V5h-4z")
    val Next = icon("M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z")
    val Prev = icon("M6 6h2v12H6zM9.5 12l8.5 6V6z")
    val Back = icon("M12 5V1L7 6l5 5V7c3.31 0 6 2.69 6 6s-2.69 6-6 6-6-2.69-6-6H4c0 4.42 3.58 8 8 8s8-3.58 8-8-3.58-8-8-8z")
    val Speaker = icon("M3 9v6h4l5 5V4L7 9H3zM16.5 12c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z")
    val Muted = icon("M3 9v6h4l5 5V4L7 9H3zM21 9.4L19.6 8 17.5 10.1 15.4 8 14 9.4 16.1 11.5 14 13.6 15.4 15 17.5 12.9 19.6 15 21 13.6 18.9 11.5z")
    val Home = icon("M10 20v-6h4v6h5v-8h3L12 3 2 12h3v8z")
    val Music = icon("M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z")
    val System = icon("M5 9.2h3V19H5zM10.6 5h2.8v14h-2.8zM16.2 13H19v6h-2.8z")
    val Deck = icon("M4 5h4v4H4zM10 5h4v4h-4zM16 5h4v4h-4zM4 11h4v4H4zM10 11h4v4h-4zM16 11h4v4h-4zM4 17h16v2H4z")
    val Left = icon("M15.4 7.4L14 6l-6 6 6 6 1.4-1.4L10.8 12z")
    val Right = icon("M8.6 16.6L10 18l6-6-6-6-1.4 1.4 4.6 4.6z")
    val Edit = icon("M3 17.25V21h3.75L17.8 9.94l-3.75-3.75L3 17.25zM20.7 7a1 1 0 0 0 0-1.4l-2.3-2.3a1 1 0 0 0-1.4 0l-1.8 1.8 3.75 3.75L20.7 7z")
    val Add = icon("M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6z")
    val Remove = icon("M5 11h14v2H5z")
    val Done = icon("M9 16.2L4.8 12l-1.4 1.4L9 19 21 7l-1.4-1.4z")
    val Windows = icon("M3 4h11v7H3zM16 4h5v7h-5zM3 13h5v7H3zM10 13h11v7H10z")
    val Widgets = icon("M3 3h8v8H3zM13 3h8v8h-8zM3 13h8v8H3zM13 13h8v8h-8z")
}

@Composable
fun Glyph(icon: ImageVector, size: Dp, modifier: Modifier = Modifier, tint: Color = LocalLook.current.ink) =
    Image(icon, null, modifier.size(size), colorFilter = ColorFilter.tint(tint))
