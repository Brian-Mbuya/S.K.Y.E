package com.jarvis.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * The icon set, drawn here rather than pulled in.
 *
 * The app previously used emoji as navigation icons, which render in whatever
 * the system font decides, ignore tint, and sit at the wrong optical weight
 * beside 1.8px strokes. The obvious fix is `material-icons-extended`, but that
 * is a ~10MB dependency for nine glyphs, and the subset that ships with
 * material3 is not something this project should have to guess at.
 *
 * So: nine paths on a 24x24 grid, stroked, no fill. [Icon] applies its `tint`
 * as a colour filter over the whole vector, so the black declared below is
 * never what gets drawn — it is simply a brush that has to exist.
 */
object JarvisIcons {

    private fun stroked(name: String, builder: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(
                name = name,
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            )
            .apply {
                path(
                    fill = null,
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 1.8f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                    pathBuilder = builder,
                )
            }
            .build()

    private fun filled(name: String, builder: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(
                name = name,
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            )
            .apply { path(fill = SolidColor(Color.Black), pathBuilder = builder) }
            .build()

    val Home: ImageVector = stroked("home") {
        moveTo(3f, 10.5f)
        lineTo(12f, 3f)
        lineTo(21f, 10.5f)
        moveTo(5f, 9.5f)
        verticalLineTo(21f)
        horizontalLineTo(19f)
        verticalLineTo(9.5f)
    }

    val Chat: ImageVector = stroked("chat") {
        moveTo(21f, 12f)
        curveTo(21f, 16.4f, 17.4f, 20f, 13f, 20f)
        horizontalLineTo(5f)
        lineTo(3f, 22f)
        verticalLineTo(13f)
        curveTo(3f, 8.6f, 6.6f, 5f, 11f, 5f)
        horizontalLineTo(13f)
        curveTo(17.4f, 5f, 21f, 8.6f, 21f, 12f)
        close()
    }

    val Book: ImageVector = stroked("book") {
        moveTo(4f, 4.5f)
        curveTo(4f, 3.1f, 5.1f, 2f, 6.5f, 2f)
        horizontalLineTo(20f)
        verticalLineTo(20f)
        horizontalLineTo(6.5f)
        curveTo(5.1f, 20f, 4f, 21.1f, 4f, 22f)
        close()
        moveTo(4f, 17.5f)
        horizontalLineTo(20f)
    }

    /** Three bars of different heights — the prototype's Signals glyph. */
    val Signals: ImageVector = stroked("signals") {
        moveTo(12f, 20f)
        verticalLineTo(14f)
        moveTo(5f, 20f)
        verticalLineTo(11f)
        moveTo(19f, 20f)
        verticalLineTo(7f)
    }

    val Settings: ImageVector = stroked("settings") {
        moveTo(15f, 12f)
        curveTo(15f, 13.66f, 13.66f, 15f, 12f, 15f)
        curveTo(10.34f, 15f, 9f, 13.66f, 9f, 12f)
        curveTo(9f, 10.34f, 10.34f, 9f, 12f, 9f)
        curveTo(13.66f, 9f, 15f, 10.34f, 15f, 12f)
        close()
        moveTo(19.4f, 14.5f)
        lineTo(21f, 15.6f)
        lineTo(19.4f, 18.4f)
        lineTo(17.5f, 17.7f)
        lineTo(15.6f, 18.8f)
        lineTo(15.3f, 21f)
        horizontalLineTo(8.7f)
        lineTo(8.4f, 18.8f)
        lineTo(6.5f, 17.7f)
        lineTo(4.6f, 18.4f)
        lineTo(3f, 15.6f)
        lineTo(4.6f, 14.5f)
        verticalLineTo(9.5f)
        lineTo(3f, 8.4f)
        lineTo(4.6f, 5.6f)
        lineTo(6.5f, 6.3f)
        lineTo(8.4f, 5.2f)
        lineTo(8.7f, 3f)
        horizontalLineTo(15.3f)
        lineTo(15.6f, 5.2f)
        lineTo(17.5f, 6.3f)
        lineTo(19.4f, 5.6f)
        lineTo(21f, 8.4f)
        lineTo(19.4f, 9.5f)
        close()
    }

    val History: ImageVector = stroked("history") {
        moveTo(3f, 12f)
        curveTo(3f, 16.97f, 7.03f, 21f, 12f, 21f)
        curveTo(16.97f, 21f, 21f, 16.97f, 21f, 12f)
        curveTo(21f, 7.03f, 16.97f, 3f, 12f, 3f)
        curveTo(8.9f, 3f, 6.17f, 4.57f, 4.55f, 6.96f)
        moveTo(3f, 3f)
        verticalLineTo(8f)
        horizontalLineTo(8f)
        moveTo(12f, 7.5f)
        verticalLineTo(12f)
        lineTo(15f, 14f)
    }

    val Play: ImageVector = filled("play") {
        moveTo(8f, 5.5f)
        verticalLineTo(18.5f)
        lineTo(19f, 12f)
        close()
    }

    val Check: ImageVector = stroked("check") {
        moveTo(4f, 12.5f)
        lineTo(9.5f, 18f)
        lineTo(20f, 6f)
    }

    val ChevronRight: ImageVector = stroked("chevron_right") {
        moveTo(9f, 6f)
        lineTo(15f, 12f)
        lineTo(9f, 18f)
    }

    /** Ask out loud (2026-10-08): a capsule, its stand, its base. */
    val Mic: ImageVector = stroked("mic") {
        moveTo(12f, 3.5f)
        curveTo(10.3f, 3.5f, 9f, 4.8f, 9f, 6.5f)
        verticalLineTo(11.5f)
        curveTo(9f, 13.2f, 10.3f, 14.5f, 12f, 14.5f)
        curveTo(13.7f, 14.5f, 15f, 13.2f, 15f, 11.5f)
        verticalLineTo(6.5f)
        curveTo(15f, 4.8f, 13.7f, 3.5f, 12f, 3.5f)
        close()
        moveTo(6f, 11f)
        curveTo(6f, 14.3f, 8.7f, 17f, 12f, 17f)
        curveTo(15.3f, 17f, 18f, 14.3f, 18f, 11f)
        moveTo(12f, 17f)
        verticalLineTo(20.5f)
        moveTo(9f, 20.5f)
        horizontalLineTo(15f)
    }

    val Plus: ImageVector = stroked("plus") {
        moveTo(12f, 5f)
        verticalLineTo(19f)
        moveTo(5f, 12f)
        horizontalLineTo(19f)
    }

    val Refresh: ImageVector = stroked("refresh") {
        moveTo(20.5f, 12f)
        curveTo(20.5f, 16.7f, 16.7f, 20.5f, 12f, 20.5f)
        curveTo(7.3f, 20.5f, 3.5f, 16.7f, 3.5f, 12f)
        curveTo(3.5f, 7.3f, 7.3f, 3.5f, 12f, 3.5f)
        curveTo(15.1f, 3.5f, 17.8f, 5.2f, 19.3f, 7.6f)
        moveTo(20.5f, 3.5f)
        verticalLineTo(8.5f)
        horizontalLineTo(15.5f)
    }
}
