package com.example.zincdrop.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Lightweight SF-Symbols-inspired vector icons (24dp grid, rounded strokes).
 * Replaces the ~40 MB material-icons-extended dependency with < 4 KB of paths.
 */
object ZincIcons {
    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector {
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()
    }

    private fun ImageVector.Builder.strokePath(block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        )
    }

    val Wifi: ImageVector by lazy {
        icon("Wifi") {
            strokePath {
                moveTo(2.5f, 8.8f)
                quadTo(12f, 1.5f, 21.5f, 8.8f)
                moveTo(5.8f, 12.6f)
                quadTo(12f, 7.8f, 18.2f, 12.6f)
                moveTo(9.1f, 16.4f)
                quadTo(12f, 14f, 14.9f, 16.4f)
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 19.2f)
                arcToRelative(1.3f, 1.3f, 0f, true, true, 0f, 2.6f)
                arcToRelative(1.3f, 1.3f, 0f, true, true, 0f, -2.6f)
            }
        }
    }

    val Speed: ImageVector by lazy {
        icon("Speed") {
            strokePath {
                moveTo(4.2f, 18f)
                arcToRelative(9f, 9f, 0f, true, true, 15.6f, 0f)
                moveTo(12f, 13.5f)
                lineTo(16.2f, 9.2f)
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 12.5f)
                arcToRelative(1.3f, 1.3f, 0f, true, true, 0f, 2.6f)
                arcToRelative(1.3f, 1.3f, 0f, true, true, 0f, -2.6f)
            }
        }
    }

    val Tune: ImageVector by lazy {
        icon("Tune") {
            strokePath {
                moveTo(4f, 7f); lineTo(10f, 7f)
                moveTo(14f, 7f); lineTo(20f, 7f)
                moveTo(12f, 5f); lineTo(12f, 9f)
                moveTo(4f, 12f); lineTo(14f, 12f)
                moveTo(18f, 12f); lineTo(20f, 12f)
                moveTo(16f, 10f); lineTo(16f, 14f)
                moveTo(4f, 17f); lineTo(6f, 17f)
                moveTo(10f, 17f); lineTo(20f, 17f)
                moveTo(8f, 15f); lineTo(8f, 19f)
            }
        }
    }

    val ArrowDown: ImageVector by lazy {
        icon("ArrowDown") {
            strokePath {
                moveTo(12f, 5f); lineTo(12f, 19f)
                moveTo(6.5f, 13.5f); lineTo(12f, 19f); lineTo(17.5f, 13.5f)
            }
        }
    }

    val ArrowUp: ImageVector by lazy {
        icon("ArrowUp") {
            strokePath {
                moveTo(12f, 19f); lineTo(12f, 5f)
                moveTo(6.5f, 10.5f); lineTo(12f, 5f); lineTo(17.5f, 10.5f)
            }
        }
    }

    val Close: ImageVector by lazy {
        icon("Close") {
            strokePath {
                moveTo(6.5f, 6.5f); lineTo(17.5f, 17.5f)
                moveTo(17.5f, 6.5f); lineTo(6.5f, 17.5f)
            }
        }
    }

    val CheckCircle: ImageVector by lazy {
        icon("CheckCircle") {
            strokePath {
                moveTo(12f, 3.2f)
                arcToRelative(8.8f, 8.8f, 0f, true, true, 0f, 17.6f)
                arcToRelative(8.8f, 8.8f, 0f, true, true, 0f, -17.6f)
                moveTo(8.3f, 12.2f); lineTo(10.9f, 14.8f); lineTo(15.8f, 9.6f)
            }
        }
    }

    val File: ImageVector by lazy {
        icon("File") {
            strokePath {
                moveTo(6.5f, 3.5f); lineTo(14f, 3.5f); lineTo(18.5f, 8f)
                lineTo(18.5f, 20.5f); lineTo(6.5f, 20.5f); close()
                moveTo(14f, 3.5f); lineTo(14f, 8f); lineTo(18.5f, 8f)
            }
        }
    }

    val Folder: ImageVector by lazy {
        icon("Folder") {
            strokePath {
                moveTo(3.5f, 6.5f); lineTo(9.2f, 6.5f); lineTo(11f, 8.5f)
                lineTo(20.5f, 8.5f); lineTo(20.5f, 18.5f); lineTo(3.5f, 18.5f); close()
            }
        }
    }

    val Lock: ImageVector by lazy {
        icon("Lock") {
            strokePath {
                moveTo(6.5f, 11f); lineTo(17.5f, 11f); lineTo(17.5f, 19.5f)
                lineTo(6.5f, 19.5f); close()
                moveTo(8.5f, 11f); lineTo(8.5f, 8.2f)
                arcToRelative(3.5f, 3.5f, 0f, true, true, 7f, 0f)
                lineTo(15.5f, 11f)
            }
        }
    }

    val Shield: ImageVector by lazy {
        icon("Shield") {
            strokePath {
                moveTo(12f, 3.2f); lineTo(19f, 6f); lineTo(19f, 11.8f)
                quadTo(19f, 17.6f, 12f, 20.8f)
                quadTo(5f, 17.6f, 5f, 11.8f); lineTo(5f, 6f); close()
                moveTo(9f, 12f); lineTo(11.1f, 14.1f); lineTo(15.2f, 9.9f)
            }
        }
    }

    val Sync: ImageVector by lazy {
        icon("Sync") {
            strokePath {
                moveTo(4.5f, 12f)
                arcToRelative(7.5f, 7.5f, 0f, false, true, 12.8f, -5.3f)
                moveTo(19.5f, 12f)
                arcToRelative(7.5f, 7.5f, 0f, false, true, -12.8f, 5.3f)
                moveTo(17.3f, 3.8f); lineTo(17.3f, 6.7f); lineTo(14.4f, 6.7f)
                moveTo(6.7f, 20.2f); lineTo(6.7f, 17.3f); lineTo(9.6f, 17.3f)
            }
        }
    }

    val Bolt: ImageVector by lazy {
        icon("Bolt") {
            strokePath {
                moveTo(13f, 3f); lineTo(5.5f, 13.5f); lineTo(11.5f, 13.5f)
                lineTo(10.5f, 21f); lineTo(18.5f, 10.5f); lineTo(12.5f, 10.5f); close()
            }
        }
    }

    val Chip: ImageVector by lazy {
        icon("Chip") {
            strokePath {
                moveTo(7f, 7f); lineTo(17f, 7f); lineTo(17f, 17f); lineTo(7f, 17f); close()
                moveTo(10f, 3.5f); lineTo(10f, 7f); moveTo(14f, 3.5f); lineTo(14f, 7f)
                moveTo(10f, 17f); lineTo(10f, 20.5f); moveTo(14f, 17f); lineTo(14f, 20.5f)
                moveTo(3.5f, 10f); lineTo(7f, 10f); moveTo(3.5f, 14f); lineTo(7f, 14f)
                moveTo(17f, 10f); lineTo(20.5f, 10f); moveTo(17f, 14f); lineTo(20.5f, 14f)
            }
        }
    }

    val Layers: ImageVector by lazy {
        icon("Layers") {
            strokePath {
                moveTo(12f, 4f); lineTo(20f, 8.5f); lineTo(12f, 13f); lineTo(4f, 8.5f); close()
                moveTo(4f, 12.5f); lineTo(12f, 17f); lineTo(20f, 12.5f)
                moveTo(4f, 16f); lineTo(12f, 20.5f); lineTo(20f, 16f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        icon("ChevronRight") {
            strokePath {
                moveTo(9.5f, 6.5f); lineTo(15f, 12f); lineTo(9.5f, 17.5f)
            }
        }
    }

    val Trash: ImageVector by lazy {
        icon("Trash") {
            strokePath {
                moveTo(4.5f, 7f); lineTo(19.5f, 7f)
                moveTo(9f, 7f); lineTo(9f, 4.5f); lineTo(15f, 4.5f); lineTo(15f, 7f)
                moveTo(6.5f, 7f); lineTo(7.3f, 19.5f); lineTo(16.7f, 19.5f); lineTo(17.5f, 7f)
            }
        }
    }

    val History: ImageVector by lazy {
        icon("History") {
            strokePath {
                moveTo(4f, 12f)
                arcToRelative(8f, 8f, 0f, true, true, 2.3f, 5.6f)
                moveTo(4f, 7.8f); lineTo(4f, 12f); lineTo(8.2f, 12f)
                moveTo(12f, 8f); lineTo(12f, 12.2f); lineTo(15f, 14f)
            }
        }
    }

    val Photo: ImageVector by lazy {
        icon("Photo") {
            strokePath {
                moveTo(4f, 5.5f); lineTo(20f, 5.5f); lineTo(20f, 18.5f); lineTo(4f, 18.5f); close()
                moveTo(4.5f, 15.8f); lineTo(9.5f, 11.2f); lineTo(14f, 15.2f)
                lineTo(16.5f, 12.8f); lineTo(19.5f, 15.8f)
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(15.2f, 8.6f)
                arcToRelative(1.2f, 1.2f, 0f, true, true, 0f, 2.4f)
                arcToRelative(1.2f, 1.2f, 0f, true, true, 0f, -2.4f)
            }
        }
    }

    val Flashlight: ImageVector by lazy {
        icon("Flashlight") {
            strokePath {
                moveTo(8f, 3.5f); lineTo(16f, 3.5f); lineTo(16f, 7.2f)
                lineTo(14f, 10f); lineTo(14f, 20.5f); lineTo(10f, 20.5f)
                lineTo(10f, 10f); lineTo(8f, 7.2f); close()
                moveTo(12f, 12.5f); lineTo(12f, 15f)
            }
        }
    }

    val QrCode: ImageVector by lazy {
        icon("QrCode") {
            strokePath {
                moveTo(4f, 4f); lineTo(9.5f, 4f); lineTo(9.5f, 9.5f); lineTo(4f, 9.5f); close()
                moveTo(14.5f, 4f); lineTo(20f, 4f); lineTo(20f, 9.5f); lineTo(14.5f, 9.5f); close()
                moveTo(4f, 14.5f); lineTo(9.5f, 14.5f); lineTo(9.5f, 20f); lineTo(4f, 20f); close()
                moveTo(14.5f, 14.5f); lineTo(17f, 14.5f); lineTo(17f, 17f)
                moveTo(19.5f, 14.5f); lineTo(20f, 14.5f)
                moveTo(14.5f, 19.5f); lineTo(17.5f, 19.5f)
                moveTo(19.5f, 17f); lineTo(19.5f, 20f)
            }
        }
    }
}
