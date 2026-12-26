package com.example.ui.icons

import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.ui.graphics.vector.ImageVector

internal val vectorFolder: ImageVector by lazy {
    materialIcon(name = "AppIcons.Folder") {
        materialPath {
            moveTo(10.0f, 4.0f); horizontalLineTo(4.0f); curveToRelative(-1.1f, 0f, -1.99f, 0.9f, -1.99f, 2f)
            lineTo(2f, 18.0f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(16.0f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f); verticalLineTo(8.0f); curveToRelative(0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f)
            horizontalLineToRelative(-8.0f); lineToRelative(-2.0f, -2.0f); close()
        }
    }
}

internal val vectorFolderOpen: ImageVector by lazy {
    materialIcon(name = "AppIcons.FolderOpen") {
        materialPath {
            moveTo(20.0f, 6.0f); horizontalLineToRelative(-8.0f); lineToRelative(-2.0f, -2.0f); lineTo(4.0f, 4.0f)
            curveToRelative(-1.1f, 0f, -1.99f, 0.9f, -1.99f, 2f); lineTo(2f, 18.0f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
            horizontalLineToRelative(16.0f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f); lineTo(22.0f, 8.0f)
            curveToRelative(0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f); close(); moveTo(20.0f, 18.0f); lineTo(4.0f, 18.0f)
            lineTo(4.0f, 8.0f); horizontalLineToRelative(16.0f); verticalLineToRelative(10.0f); close()
        }
    }
}

internal val vectorFolderZip: ImageVector by lazy {
    materialIcon(name = "AppIcons.FolderZip") {
        materialPath {
            moveTo(20.0f, 6.0f); horizontalLineToRelative(-8.0f); lineToRelative(-2.0f, -2.0f); horizontalLineTo(4.0f)
            curveTo(2.9f, 4.0f, 2.01f, 4.9f, 2.01f, 6.0f); lineTo(2f, 18.0f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
            horizontalLineToRelative(16.0f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f); verticalLineTo(8.0f)
            curveTo(22.0f, 6.9f, 21.1f, 6.0f, 20.0f, 6.0f); close(); moveTo(18.0f, 12.0f); horizontalLineToRelative(-2.0f)
            verticalLineToRelative(2f); horizontalLineToRelative(2f); verticalLineToRelative(2f); horizontalLineToRelative(-2.0f)
            verticalLineToRelative(2f); horizontalLineToRelative(-2.0f); verticalLineToRelative(-2.0f)
            horizontalLineToRelative(2f); verticalLineToRelative(-2.0f); horizontalLineToRelative(-2.0f)
            verticalLineToRelative(-2.0f); horizontalLineToRelative(2f); verticalLineToRelative(-2.0f)
            horizontalLineToRelative(-2.0f); verticalLineTo(8.0f); horizontalLineToRelative(2f); verticalLineToRelative(2f)
            horizontalLineToRelative(2f); verticalLineTo(12.0f); close()
        }
    }
}

internal val vectorHub: ImageVector by lazy {
    materialIcon(name = "AppIcons.Hub") {
        materialPath {
            moveTo(8.4f, 18.2f); curveTo(8.78f, 18.7f, 9.0f, 19.32f, 9.0f, 20.0f); curveToRelative(0f, 1.66f, -1.34f, 3.0f, -3.0f, 3.0f)
            reflectiveCurveToRelative(-3.0f, -1.34f, -3.0f, -3.0f); reflectiveCurveToRelative(1.34f, -3.0f, 3.0f, -3.0f)
            curveToRelative(0.44f, 0f, 0.85f, 0.09f, 1.23f, 0.26f); lineToRelative(1.41f, -1.77f); curveToRelative(-0.92f, -1.03f, -1.29f, -2.39f, -1.09f, -3.69f)
            lineToRelative(-2.03f, -0.68f); curveTo(4.98f, 11.95f, 4.06f, 12.5f, 3.0f, 12.5f); curveToRelative(-1.66f, 0f, -3.0f, -1.34f, -3.0f, -3.0f)
            reflectiveCurveToRelative(1.34f, -3.0f, 3.0f, -3.0f); reflectiveCurveToRelative(3.0f, 1.34f, 3.0f, 3.0f)
            curveToRelative(0f, 0.07f, 0f, 0.14f, -0.01f, 0.21f); lineToRelative(2.03f, 0.68f); curveToRelative(0.64f, -1.21f, 1.82f, -2.09f, 3.22f, -2.32f)
            lineToRelative(0f, -2.16f); curveTo(9.96f, 5.57f, 9.0f, 4.4f, 9.0f, 3.0f); curveToRelative(0f, -1.66f, 1.34f, -3.0f, 3.0f, -3.0f)
            reflectiveCurveToRelative(3.0f, 1.34f, 3.0f, 3.0f); curveToRelative(0f, 1.4f, -0.96f, 2.57f, -2.25f, 2.91f)
            verticalLineToRelative(2.16f); curveToRelative(1.4f, 0.23f, 2.58f, 1.11f, 3.22f, 2.32f); lineToRelative(2.03f, -0.68f)
            curveTo(18.0f, 9.64f, 18.0f, 9.57f, 18.0f, 9.5f); curveToRelative(0f, -1.66f, 1.34f, -3.0f, 3.0f, -3.0f)
            reflectiveCurveToRelative(3.0f, 1.34f, 3.0f, 3.0f); reflectiveCurveToRelative(-1.34f, 3.0f, -3.0f, 3.0f)
            curveToRelative(-1.06f, 0f, -1.98f, -0.55f, -2.52f, -1.37f); lineToRelative(-2.03f, 0.68f)
            curveToRelative(0.2f, 1.29f, -0.16f, 2.65f, -1.09f, 3.69f); lineToRelative(1.41f, 1.77f); curveTo(17.15f, 17.09f, 17.56f, 17.0f, 18.0f, 17.0f)
            curveToRelative(1.66f, 0f, 3.0f, 1.34f, 3.0f, 3.0f); reflectiveCurveToRelative(-1.34f, 3.0f, -3.0f, 3.0f)
            reflectiveCurveToRelative(-3.0f, -1.34f, -3.0f, -3.0f); curveToRelative(0f, -0.68f, 0.22f, -1.3f, 0.6f, -1.8f)
            lineToRelative(-1.41f, -1.77f); curveToRelative(-1.35f, 0.75f, -3.01f, 0.76f, -4.37f, 0f)
            lineTo(8.4f, 18.2f); close()
        }
    }
}

internal val vectorKey: ImageVector by lazy {
    materialIcon(name = "AppIcons.Key") {
        materialPath {
            moveTo(21.0f, 10.0f); horizontalLineToRelative(-8.35f); curveTo(11.83f, 7.67f, 9.61f, 6.0f, 7.0f, 6.0f)
            curveToRelative(-3.31f, 0f, -6.0f, 2.69f, -6.0f, 6.0f); reflectiveCurveToRelative(2.69f, 6.0f, 6.0f, 6.0f)
            curveToRelative(2.61f, 0f, 4.83f, -1.67f, 5.65f, -4.0f); horizontalLineTo(13.0f); lineToRelative(2f, 2f)
            lineToRelative(2f, -2.0f); lineToRelative(2f, 2f); lineToRelative(4.0f, -4.04f); lineTo(21.0f, 10.0f)
            close(); moveTo(7.0f, 15.0f); curveToRelative(-1.65f, 0f, -3.0f, -1.35f, -3.0f, -3.0f); curveToRelative(0f, -1.65f, 1.35f, -3.0f, 3.0f, -3.0f)
            reflectiveCurveToRelative(3.0f, 1.35f, 3.0f, 3.0f); curveTo(10.0f, 13.65f, 8.65f, 15.0f, 7.0f, 15.0f)
            close()
        }
    }
}

internal val vectorLockOpen: ImageVector by lazy {
    materialIcon(name = "AppIcons.LockOpen") {
        materialPath {
            moveTo(12.0f, 17.0f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f); reflectiveCurveToRelative(-0.9f, -2.0f, -2.0f, -2.0f)
            reflectiveCurveToRelative(-2.0f, 0.9f, -2.0f, 2f); reflectiveCurveToRelative(0.9f, 2f, 2f, 2f)
            close(); moveTo(18.0f, 8.0f); horizontalLineToRelative(-1.0f); lineTo(17.0f, 6.0f); curveToRelative(0f, -2.76f, -2.24f, -5.0f, -5.0f, -5.0f)
            reflectiveCurveTo(7.0f, 3.24f, 7.0f, 6.0f); horizontalLineToRelative(1.9f); curveToRelative(0f, -1.71f, 1.39f, -3.1f, 3.1f, -3.1f)
            curveToRelative(1.71f, 0f, 3.1f, 1.39f, 3.1f, 3.1f); verticalLineToRelative(2f); lineTo(6.0f, 8.0f)
            curveToRelative(-1.1f, 0f, -2.0f, 0.9f, -2.0f, 2f); verticalLineToRelative(10.0f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
            horizontalLineToRelative(12.0f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f); lineTo(20.0f, 10.0f)
            curveToRelative(0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f); close(); moveTo(18.0f, 20.0f); lineTo(6.0f, 20.0f)
            lineTo(6.0f, 10.0f); horizontalLineToRelative(12.0f); verticalLineToRelative(10.0f); close()
        }
    }
}

internal val vectorMemory: ImageVector by lazy {
    materialIcon(name = "AppIcons.Memory") {
        materialPath {
            moveTo(15.0f, 9.0f); lineTo(9.0f, 9.0f); verticalLineToRelative(6.0f); horizontalLineToRelative(6.0f)
            lineTo(15.0f, 9.0f); close(); moveTo(13.0f, 13.0f); horizontalLineToRelative(-2.0f); verticalLineToRelative(-2.0f)
            horizontalLineToRelative(2f); verticalLineToRelative(2f); close(); moveTo(21.0f, 11.0f); lineTo(21.0f, 9.0f)
            horizontalLineToRelative(-2.0f); lineTo(19.0f, 7.0f); curveToRelative(0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f)
            horizontalLineToRelative(-2.0f); lineTo(15.0f, 3.0f); horizontalLineToRelative(-2.0f); verticalLineToRelative(2f)
            horizontalLineToRelative(-2.0f); lineTo(11.0f, 3.0f); lineTo(9.0f, 3.0f); verticalLineToRelative(2f)
            lineTo(7.0f, 5.0f); curveToRelative(-1.1f, 0f, -2.0f, 0.9f, -2.0f, 2f); verticalLineToRelative(2f)
            lineTo(3.0f, 9.0f); verticalLineToRelative(2f); horizontalLineToRelative(2f); verticalLineToRelative(2f)
            lineTo(3.0f, 13.0f); verticalLineToRelative(2f); horizontalLineToRelative(2f); verticalLineToRelative(2f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(2f); verticalLineToRelative(2f)
            horizontalLineToRelative(2f); verticalLineToRelative(-2.0f); horizontalLineToRelative(2f)
            verticalLineToRelative(2f); horizontalLineToRelative(2f); verticalLineToRelative(-2.0f); horizontalLineToRelative(2f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f); verticalLineToRelative(-2.0f); horizontalLineToRelative(2f)
            verticalLineToRelative(-2.0f); horizontalLineToRelative(-2.0f); verticalLineToRelative(-2.0f)
            horizontalLineToRelative(2f); close(); moveTo(17.0f, 17.0f); lineTo(7.0f, 17.0f); lineTo(7.0f, 7.0f)
            horizontalLineToRelative(10.0f); verticalLineToRelative(10.0f); close()
        }
    }
}

internal val vectorNoteAdd: ImageVector by lazy {
    materialIcon(name = "AppIcons.NoteAdd") {
        materialPath {
            moveTo(14.0f, 2f); lineTo(6.0f, 2f); curveToRelative(-1.1f, 0f, -1.99f, 0.9f, -1.99f, 2f)
            lineTo(4.0f, 20.0f); curveToRelative(0f, 1.1f, 0.89f, 2f, 1.99f, 2f); lineTo(18.0f, 22.0f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f); lineTo(20.0f, 8.0f); lineToRelative(-6.0f, -6.0f)
            close(); moveTo(16.0f, 16.0f); horizontalLineToRelative(-3.0f); verticalLineToRelative(3.0f)
            horizontalLineToRelative(-2.0f); verticalLineToRelative(-3.0f); lineTo(8.0f, 16.0f); verticalLineToRelative(-2.0f)
            horizontalLineToRelative(3.0f); verticalLineToRelative(-3.0f); horizontalLineToRelative(2f)
            verticalLineToRelative(3.0f); horizontalLineToRelative(3.0f); verticalLineToRelative(2f); close()
            moveTo(13.0f, 9.0f); lineTo(13.0f, 3.5f); lineTo(18.5f, 9.0f); lineTo(13.0f, 9.0f); close()
        }
    }
}

internal val vectorPhotoLibrary: ImageVector by lazy {
    materialIcon(name = "AppIcons.PhotoLibrary") {
        materialPath {
            moveTo(22.0f, 16.0f); lineTo(22.0f, 4.0f); curveToRelative(0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f)
            lineTo(8.0f, 2f); curveToRelative(-1.1f, 0f, -2.0f, 0.9f, -2.0f, 2f); verticalLineToRelative(12.0f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(12.0f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f)
            close(); moveTo(11.0f, 12.0f); lineToRelative(2.03f, 2.71f); lineTo(16.0f, 11.0f); lineToRelative(4.0f, 5.0f)
            lineTo(8.0f, 16.0f); lineToRelative(3.0f, -4.0f); close(); moveTo(2f, 6.0f); verticalLineToRelative(14.0f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(14.0f); verticalLineToRelative(-2.0f)
            lineTo(4.0f, 20.0f); lineTo(4.0f, 6.0f); lineTo(2f, 6.0f); close()
        }
    }
}

internal val vectorPublic: ImageVector by lazy {
    materialIcon(name = "AppIcons.Public") {
        materialPath {
            moveTo(12.0f, 2f); curveTo(6.48f, 2f, 2f, 6.48f, 2f, 12.0f); reflectiveCurveToRelative(4.48f, 10.0f, 10.0f, 10.0f)
            reflectiveCurveToRelative(10.0f, -4.48f, 10.0f, -10.0f); reflectiveCurveTo(17.52f, 2f, 12.0f, 2f)
            close(); moveTo(11.0f, 19.93f); curveToRelative(-3.95f, -0.49f, -7.0f, -3.85f, -7.0f, -7.93f)
            curveToRelative(0f, -0.62f, 0.08f, -1.21f, 0.21f, -1.79f); lineTo(9.0f, 15.0f); verticalLineToRelative(1f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); verticalLineToRelative(1.93f); close(); moveTo(17.9f, 17.39f)
            curveToRelative(-0.26f, -0.81f, -1.0f, -1.39f, -1.9f, -1.39f); horizontalLineToRelative(-1.0f)
            verticalLineToRelative(-3.0f); curveToRelative(0f, -0.55f, -0.45f, -1.0f, -1.0f, -1.0f); lineTo(8.0f, 12.0f)
            verticalLineToRelative(-2.0f); horizontalLineToRelative(2f); curveToRelative(0.55f, 0f, 1f, -0.45f, 1f, -1.0f)
            lineTo(11.0f, 7.0f); horizontalLineToRelative(2f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f)
            verticalLineToRelative(-0.41f); curveToRelative(2.93f, 1.19f, 5.0f, 4.06f, 5.0f, 7.41f); curveToRelative(0f, 2.08f, -0.8f, 3.97f, -2.1f, 5.39f)
            close()
        }
    }
}

internal val vectorRadioButtonUnchecked: ImageVector by lazy {
    materialIcon(name = "AppIcons.RadioButtonUnchecked") {
        materialPath {
            moveTo(12.0f, 2f); curveTo(6.48f, 2f, 2f, 6.48f, 2f, 12.0f); reflectiveCurveToRelative(4.48f, 10.0f, 10.0f, 10.0f)
            reflectiveCurveToRelative(10.0f, -4.48f, 10.0f, -10.0f); reflectiveCurveTo(17.52f, 2f, 12.0f, 2f)
            close(); moveTo(12.0f, 20.0f); curveToRelative(-4.42f, 0f, -8.0f, -3.58f, -8.0f, -8.0f); reflectiveCurveToRelative(3.58f, -8.0f, 8.0f, -8.0f)
            reflectiveCurveToRelative(8.0f, 3.58f, 8.0f, 8.0f); reflectiveCurveToRelative(-3.58f, 8.0f, -8.0f, 8.0f)
            close()
        }
    }
}

internal val vectorSave: ImageVector by lazy {
    materialIcon(name = "AppIcons.Save") {
        materialPath {
            moveTo(17.0f, 3.0f); lineTo(5.0f, 3.0f); curveToRelative(-1.11f, 0f, -2.0f, 0.9f, -2.0f, 2f)
            verticalLineToRelative(14.0f); curveToRelative(0f, 1.1f, 0.89f, 2f, 2f, 2f); horizontalLineToRelative(14.0f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f); lineTo(21.0f, 7.0f); lineToRelative(-4.0f, -4.0f)
            close(); moveTo(12.0f, 19.0f); curveToRelative(-1.66f, 0f, -3.0f, -1.34f, -3.0f, -3.0f); reflectiveCurveToRelative(1.34f, -3.0f, 3.0f, -3.0f)
            reflectiveCurveToRelative(3.0f, 1.34f, 3.0f, 3.0f); reflectiveCurveToRelative(-1.34f, 3.0f, -3.0f, 3.0f)
            close(); moveTo(15.0f, 9.0f); lineTo(5.0f, 9.0f); lineTo(5.0f, 5.0f); horizontalLineToRelative(10.0f)
            verticalLineToRelative(4.0f); close()
        }
    }
}

internal val vectorSecurity: ImageVector by lazy {
    materialIcon(name = "AppIcons.Security") {
        materialPath {
            moveTo(12.0f, 1f); lineTo(3.0f, 5.0f); verticalLineToRelative(6.0f); curveToRelative(0f, 5.55f, 3.84f, 10.74f, 9.0f, 12.0f)
            curveToRelative(5.16f, -1.26f, 9.0f, -6.45f, 9.0f, -12.0f); lineTo(21.0f, 5.0f); lineToRelative(-9.0f, -4.0f)
            close(); moveTo(12.0f, 11.99f); horizontalLineToRelative(7.0f); curveToRelative(-0.53f, 4.12f, -3.28f, 7.79f, -7.0f, 8.94f)
            lineTo(12.0f, 12.0f); lineTo(5.0f, 12.0f); lineTo(5.0f, 6.3f); lineToRelative(7.0f, -3.11f)
            verticalLineToRelative(8.8f); close()
        }
    }
}

internal val vectorSpaceBar: ImageVector by lazy {
    materialIcon(name = "AppIcons.SpaceBar") {
        materialPath {
            moveTo(18.0f, 9.0f); verticalLineToRelative(4.0f); horizontalLineTo(6.0f); verticalLineTo(9.0f)
            horizontalLineTo(4.0f); verticalLineToRelative(6.0f); horizontalLineToRelative(16.0f); verticalLineTo(9.0f)
            close()
        }
    }
}

internal val vectorStop: ImageVector by lazy {
    materialIcon(name = "AppIcons.Stop") {
        materialPath {
            moveTo(6.0f, 6.0f); horizontalLineToRelative(12.0f); verticalLineToRelative(12.0f); horizontalLineTo(6.0f)
            close()
        }
    }
}

internal val vectorSwapHoriz: ImageVector by lazy {
    materialIcon(name = "AppIcons.SwapHoriz") {
        materialPath {
            moveTo(6.99f, 11.0f); lineTo(3.0f, 15.0f); lineToRelative(3.99f, 4.0f); verticalLineToRelative(-3.0f)
            horizontalLineTo(14.0f); verticalLineToRelative(-2.0f); horizontalLineTo(6.99f); verticalLineToRelative(-3.0f)
            close(); moveTo(21.0f, 9.0f); lineToRelative(-3.99f, -4.0f); verticalLineToRelative(3.0f)
            horizontalLineTo(10.0f); verticalLineToRelative(2f); horizontalLineToRelative(7.01f); verticalLineToRelative(3.0f)
            lineTo(21.0f, 9.0f); close()
        }
    }
}

internal val vectorSync: ImageVector by lazy {
    materialIcon(name = "AppIcons.Sync") {
        materialPath {
            moveTo(12.0f, 4.0f); lineTo(12.0f, 1f); lineTo(8.0f, 5.0f); lineToRelative(4.0f, 4.0f); lineTo(12.0f, 6.0f)
            curveToRelative(3.31f, 0f, 6.0f, 2.69f, 6.0f, 6.0f); curveToRelative(0f, 1.01f, -0.25f, 1.97f, -0.7f, 2.8f)
            lineToRelative(1.46f, 1.46f); curveTo(19.54f, 15.03f, 20.0f, 13.57f, 20.0f, 12.0f); curveToRelative(0f, -4.42f, -3.58f, -8.0f, -8.0f, -8.0f)
            close(); moveTo(12.0f, 18.0f); curveToRelative(-3.31f, 0f, -6.0f, -2.69f, -6.0f, -6.0f); curveToRelative(0f, -1.01f, 0.25f, -1.97f, 0.7f, -2.8f)
            lineTo(5.24f, 7.74f); curveTo(4.46f, 8.97f, 4.0f, 10.43f, 4.0f, 12.0f); curveToRelative(0f, 4.42f, 3.58f, 8.0f, 8.0f, 8.0f)
            verticalLineToRelative(3.0f); lineToRelative(4.0f, -4.0f); lineToRelative(-4.0f, -4.0f); verticalLineToRelative(3.0f)
            close()
        }
    }
}

internal val vectorTerminal: ImageVector by lazy {
    materialIcon(name = "AppIcons.Terminal") {
        materialPath {
            moveTo(20.0f, 4.0f); horizontalLineTo(4.0f); curveTo(2.89f, 4.0f, 2f, 4.9f, 2f, 6.0f); verticalLineToRelative(12.0f)
            curveToRelative(0f, 1.1f, 0.89f, 2f, 2f, 2f); horizontalLineToRelative(16.0f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f)
            verticalLineTo(6.0f); curveTo(22.0f, 4.9f, 21.11f, 4.0f, 20.0f, 4.0f); close(); moveTo(20.0f, 18.0f)
            horizontalLineTo(4.0f); verticalLineTo(8.0f); horizontalLineToRelative(16.0f); verticalLineTo(18.0f)
            close(); moveTo(18.0f, 17.0f); horizontalLineToRelative(-6.0f); verticalLineToRelative(-2.0f)
            horizontalLineToRelative(6.0f); verticalLineTo(17.0f); close(); moveTo(7.5f, 17.0f); lineToRelative(-1.41f, -1.41f)
            lineTo(8.67f, 13.0f); lineToRelative(-2.59f, -2.59f); lineTo(7.5f, 9.0f); lineToRelative(4.0f, 4.0f)
            lineTo(7.5f, 17.0f); close()
        }
    }
}

internal val vectorTune: ImageVector by lazy {
    materialIcon(name = "AppIcons.Tune") {
        materialPath {
            moveTo(3.0f, 17.0f); verticalLineToRelative(2f); horizontalLineToRelative(6.0f); verticalLineToRelative(-2.0f)
            lineTo(3.0f, 17.0f); close(); moveTo(3.0f, 5.0f); verticalLineToRelative(2f); horizontalLineToRelative(10.0f)
            lineTo(13.0f, 5.0f); lineTo(3.0f, 5.0f); close(); moveTo(13.0f, 21.0f); verticalLineToRelative(-2.0f)
            horizontalLineToRelative(8.0f); verticalLineToRelative(-2.0f); horizontalLineToRelative(-8.0f)
            verticalLineToRelative(-2.0f); horizontalLineToRelative(-2.0f); verticalLineToRelative(6.0f)
            horizontalLineToRelative(2f); close(); moveTo(7.0f, 9.0f); verticalLineToRelative(2f); lineTo(3.0f, 11.0f)
            verticalLineToRelative(2f); horizontalLineToRelative(4.0f); verticalLineToRelative(2f); horizontalLineToRelative(2f)
            lineTo(9.0f, 9.0f); lineTo(7.0f, 9.0f); close(); moveTo(21.0f, 13.0f); verticalLineToRelative(-2.0f)
            lineTo(11.0f, 11.0f); verticalLineToRelative(2f); horizontalLineToRelative(10.0f); close()
            moveTo(15.0f, 9.0f); horizontalLineToRelative(2f); lineTo(17.0f, 7.0f); horizontalLineToRelative(4.0f)
            lineTo(21.0f, 5.0f); horizontalLineToRelative(-4.0f); lineTo(17.0f, 3.0f); horizontalLineToRelative(-2.0f)
            verticalLineToRelative(6.0f); close()
        }
    }
}

internal val vectorUploadFile: ImageVector by lazy {
    materialIcon(name = "AppIcons.UploadFile") {
        materialPath {
            moveTo(14.0f, 2f); lineTo(6.0f, 2f); curveToRelative(-1.1f, 0f, -1.99f, 0.9f, -1.99f, 2f)
            lineTo(4.0f, 20.0f); curveToRelative(0f, 1.1f, 0.89f, 2f, 1.99f, 2f); lineTo(18.0f, 22.0f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f); lineTo(20.0f, 8.0f); lineToRelative(-6.0f, -6.0f)
            close(); moveTo(18.0f, 20.0f); lineTo(6.0f, 20.0f); lineTo(6.0f, 4.0f); horizontalLineToRelative(7.0f)
            verticalLineToRelative(5.0f); horizontalLineToRelative(5.0f); verticalLineToRelative(11.0f)
            close(); moveTo(8.0f, 15.01f); lineToRelative(1.41f, 1.41f); lineTo(11.0f, 14.84f); lineTo(11.0f, 19.0f)
            horizontalLineToRelative(2f); verticalLineToRelative(-4.16f); lineToRelative(1.59f, 1.59f)
            lineTo(16.0f, 15.01f); lineTo(12.01f, 11.0f); close()
        }
    }
}

internal val vectorVisibility: ImageVector by lazy {
    materialIcon(name = "AppIcons.Visibility") {
        materialPath {
            moveTo(12.0f, 4.5f); curveTo(7.0f, 4.5f, 2.73f, 7.61f, 1f, 12.0f); curveToRelative(1.73f, 4.39f, 6.0f, 7.5f, 11.0f, 7.5f)
            reflectiveCurveToRelative(9.27f, -3.11f, 11.0f, -7.5f); curveToRelative(-1.73f, -4.39f, -6.0f, -7.5f, -11.0f, -7.5f)
            close(); moveTo(12.0f, 17.0f); curveToRelative(-2.76f, 0f, -5.0f, -2.24f, -5.0f, -5.0f); reflectiveCurveToRelative(2.24f, -5.0f, 5.0f, -5.0f)
            reflectiveCurveToRelative(5.0f, 2.24f, 5.0f, 5.0f); reflectiveCurveToRelative(-2.24f, 5.0f, -5.0f, 5.0f)
            close(); moveTo(12.0f, 9.0f); curveToRelative(-1.66f, 0f, -3.0f, 1.34f, -3.0f, 3.0f); reflectiveCurveToRelative(1.34f, 3.0f, 3.0f, 3.0f)
            reflectiveCurveToRelative(3.0f, -1.34f, 3.0f, -3.0f); reflectiveCurveToRelative(-1.34f, -3.0f, -3.0f, -3.0f)
            close()
        }
    }
}

internal val vectorVisibilityOff: ImageVector by lazy {
    materialIcon(name = "AppIcons.VisibilityOff") {
        materialPath {
            moveTo(12.0f, 7.0f); curveToRelative(2.76f, 0f, 5.0f, 2.24f, 5.0f, 5.0f); curveToRelative(0f, 0.65f, -0.13f, 1.26f, -0.36f, 1.83f)
            lineToRelative(2.92f, 2.92f); curveToRelative(1.51f, -1.26f, 2.7f, -2.89f, 3.43f, -4.75f)
            curveToRelative(-1.73f, -4.39f, -6.0f, -7.5f, -11.0f, -7.5f); curveToRelative(-1.4f, 0f, -2.74f, 0.25f, -3.98f, 0.7f)
            lineToRelative(2.16f, 2.16f); curveTo(10.74f, 7.13f, 11.35f, 7.0f, 12.0f, 7.0f); close(); moveTo(2f, 4.27f)
            lineToRelative(2.28f, 2.28f); lineToRelative(0.46f, 0.46f); curveTo(3.08f, 8.3f, 1.78f, 10.02f, 1f, 12.0f)
            curveToRelative(1.73f, 4.39f, 6.0f, 7.5f, 11.0f, 7.5f); curveToRelative(1.55f, 0f, 3.03f, -0.3f, 4.38f, -0.84f)
            lineToRelative(0.42f, 0.42f); lineTo(19.73f, 22.0f); lineTo(21.0f, 20.73f); lineTo(3.27f, 3.0f)
            lineTo(2f, 4.27f); close(); moveTo(7.53f, 9.8f); lineToRelative(1.55f, 1.55f); curveToRelative(-0.05f, 0.21f, -0.08f, 0.43f, -0.08f, 0.65f)
            curveToRelative(0f, 1.66f, 1.34f, 3.0f, 3.0f, 3.0f); curveToRelative(0.22f, 0f, 0.44f, -0.03f, 0.65f, -0.08f)
            lineToRelative(1.55f, 1.55f); curveToRelative(-0.67f, 0.33f, -1.41f, 0.53f, -2.2f, 0.53f)
            curveToRelative(-2.76f, 0f, -5.0f, -2.24f, -5.0f, -5.0f); curveToRelative(0f, -0.79f, 0.2f, -1.53f, 0.53f, -2.2f)
            close(); moveTo(11.84f, 9.02f); lineToRelative(3.15f, 3.15f); lineToRelative(0.02f, -0.16f)
            curveToRelative(0f, -1.66f, -1.34f, -3.0f, -3.0f, -3.0f); lineToRelative(-0.17f, 0.01f); close()
        }
    }
}

internal val vectorVpnKey: ImageVector by lazy {
    materialIcon(name = "AppIcons.VpnKey") {
        materialPath {
            moveTo(12.65f, 10.0f); curveTo(11.83f, 7.67f, 9.61f, 6.0f, 7.0f, 6.0f); curveToRelative(-3.31f, 0f, -6.0f, 2.69f, -6.0f, 6.0f)
            reflectiveCurveToRelative(2.69f, 6.0f, 6.0f, 6.0f); curveToRelative(2.61f, 0f, 4.83f, -1.67f, 5.65f, -4.0f)
            horizontalLineTo(17.0f); verticalLineToRelative(4.0f); horizontalLineToRelative(4.0f); verticalLineToRelative(-4.0f)
            horizontalLineToRelative(2f); verticalLineToRelative(-4.0f); horizontalLineTo(12.65f); close()
            moveTo(7.0f, 14.0f); curveToRelative(-1.1f, 0f, -2.0f, -0.9f, -2.0f, -2.0f); reflectiveCurveToRelative(0.9f, -2.0f, 2f, -2.0f)
            reflectiveCurveToRelative(2f, 0.9f, 2f, 2f); reflectiveCurveToRelative(-0.9f, 2f, -2.0f, 2f)
            close()
        }
    }
}

internal val vectorExtensionOutlined: ImageVector by lazy {
    materialIcon(name = "AppIcons.ExtensionOutlined") {
        materialPath {
            moveTo(10.5f, 4.5f); curveToRelative(0.28f, 0f, 0.5f, 0.22f, 0.5f, 0.5f); verticalLineToRelative(2f)
            horizontalLineToRelative(6.0f); verticalLineToRelative(6.0f); horizontalLineToRelative(2f)
            curveToRelative(0.28f, 0f, 0.5f, 0.22f, 0.5f, 0.5f); reflectiveCurveToRelative(-0.22f, 0.5f, -0.5f, 0.5f)
            horizontalLineToRelative(-2.0f); verticalLineToRelative(6.0f); horizontalLineToRelative(-2.12f)
            curveToRelative(-0.68f, -1.75f, -2.39f, -3.0f, -4.38f, -3.0f); reflectiveCurveToRelative(-3.7f, 1.25f, -4.38f, 3.0f)
            horizontalLineTo(4.0f); verticalLineToRelative(-2.12f); curveToRelative(1.75f, -0.68f, 3.0f, -2.39f, 3.0f, -4.38f)
            curveToRelative(0f, -1.99f, -1.24f, -3.7f, -2.99f, -4.38f); lineTo(4.0f, 7.0f); horizontalLineToRelative(6.0f)
            verticalLineTo(5.0f); curveToRelative(0f, -0.28f, 0.22f, -0.5f, 0.5f, -0.5f); moveToRelative(0f, -2.0f)
            curveTo(9.12f, 2.5f, 8.0f, 3.62f, 8.0f, 5.0f); horizontalLineTo(4.0f); curveToRelative(-1.1f, 0f, -1.99f, 0.9f, -1.99f, 2f)
            verticalLineToRelative(3.8f); horizontalLineToRelative(0.29f); curveToRelative(1.49f, 0f, 2.7f, 1.21f, 2.7f, 2.7f)
            reflectiveCurveToRelative(-1.21f, 2.7f, -2.7f, 2.7f); horizontalLineTo(2f); verticalLineTo(20.0f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(3.8f); verticalLineToRelative(-0.3f)
            curveToRelative(0f, -1.49f, 1.21f, -2.7f, 2.7f, -2.7f); reflectiveCurveToRelative(2.7f, 1.21f, 2.7f, 2.7f)
            verticalLineToRelative(0.3f); horizontalLineTo(17.0f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f)
            verticalLineToRelative(-4.0f); curveToRelative(1.38f, 0f, 2.5f, -1.12f, 2.5f, -2.5f); reflectiveCurveTo(20.38f, 11.0f, 19.0f, 11.0f)
            verticalLineTo(7.0f); curveToRelative(0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f); horizontalLineToRelative(-4.0f)
            curveToRelative(0f, -1.38f, -1.12f, -2.5f, -2.5f, -2.5f); close()
        }
    }
}

internal val vectorFolderOutlined: ImageVector by lazy {
    materialIcon(name = "AppIcons.FolderOutlined") {
        materialPath {
            moveTo(9.17f, 6.0f); lineToRelative(2f, 2f); horizontalLineTo(20.0f); verticalLineToRelative(10.0f)
            horizontalLineTo(4.0f); verticalLineTo(6.0f); horizontalLineToRelative(5.17f); moveTo(10.0f, 4.0f)
            horizontalLineTo(4.0f); curveToRelative(-1.1f, 0f, -1.99f, 0.9f, -1.99f, 2f); lineTo(2f, 18.0f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(16.0f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f)
            verticalLineTo(8.0f); curveToRelative(0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f); horizontalLineToRelative(-8.0f)
            lineToRelative(-2.0f, -2.0f); close()
        }
    }
}

internal val vectorStarOutline: ImageVector by lazy {
    materialIcon(name = "AppIcons.StarOutline") {
        materialPath {
            moveTo(22.0f, 9.24f); lineToRelative(-7.19f, -0.62f); lineTo(12.0f, 2f); lineTo(9.19f, 8.63f)
            lineTo(2f, 9.24f); lineToRelative(5.46f, 4.73f); lineTo(5.82f, 21.0f); lineTo(12.0f, 17.27f)
            lineTo(18.18f, 21.0f); lineToRelative(-1.63f, -7.03f); lineTo(22.0f, 9.24f); close(); moveTo(12.0f, 15.4f)
            lineToRelative(-3.76f, 2.27f); lineToRelative(1f, -4.28f); lineToRelative(-3.32f, -2.88f)
            lineToRelative(4.38f, -0.38f); lineTo(12.0f, 6.1f); lineToRelative(1.71f, 4.04f); lineToRelative(4.38f, 0.38f)
            lineToRelative(-3.32f, 2.88f); lineToRelative(1f, 4.28f); lineTo(12.0f, 15.4f); close()
        }
    }
}

internal val vectorMic: ImageVector by lazy {
    materialIcon(name = "AppIcons.Mic") {
        materialPath {
            moveTo(12.0f, 14.0f)
            curveToRelative(1.66f, 0.0f, 2.99f, -1.34f, 2.99f, -3.0f)
            lineTo(15.0f, 5.0f)
            curveToRelative(0.0f, -1.66f, -1.34f, -3.0f, -3.0f, -3.0f)
            reflectiveCurveTo(9.0f, 3.34f, 9.0f, 5.0f)
            verticalLineToRelative(6.0f)
            curveToRelative(0.0f, 1.66f, 1.34f, 3.0f, 3.0f, 3.0f)
            close()
            moveTo(17.3f, 11.0f)
            curveToRelative(0.0f, 3.0f, -2.54f, 5.1f, -5.3f, 5.1f)
            reflectiveCurveTo(6.7f, 14.0f, 6.7f, 11.0f)
            horizontalLineTo(5.0f)
            curveToRelative(0.0f, 3.41f, 2.72f, 6.23f, 6.0f, 6.72f)
            verticalLineTo(21.0f)
            horizontalLineToRelative(2.0f)
            verticalLineToRelative(-3.28f)
            curveToRelative(3.28f, -0.48f, 6.0f, -3.3f, 6.0f, -6.72f)
            horizontalLineToRelative(-1.7f)
            close()
        }
    }
}

internal val vectorTouchApp: ImageVector by lazy {
    materialIcon(name = "AppIcons.TouchApp") {
        materialPath {
            moveTo(12.0f, 2.0f)
            curveToRelative(-5.52f, 0.0f, -10.0f, 4.48f, -10.0f, 10.0f)
            reflectiveCurveToRelative(4.48f, 10.0f, 10.0f, 10.0f)
            reflectiveCurveToRelative(10.0f, -4.48f, 10.0f, -10.0f)
            reflectiveCurveTo(17.52f, 2.0f, 12.0f, 2.0f)
            close()
            moveTo(12.0f, 20.0f)
            curveToRelative(-4.42f, 0.0f, -8.0f, -3.58f, -8.0f, -8.0f)
            reflectiveCurveToRelative(3.58f, -8.0f, 8.0f, -8.0f)
            reflectiveCurveToRelative(8.0f, 3.58f, 8.0f, 8.0f)
            reflectiveCurveToRelative(-3.58f, 8.0f, -8.0f, 8.0f)
            close()
            moveTo(12.0f, 7.0f)
            curveToRelative(-2.76f, 0.0f, -5.0f, 2.24f, -5.0f, 5.0f)
            reflectiveCurveToRelative(2.24f, 5.0f, 5.0f, 5.0f)
            reflectiveCurveToRelative(5.0f, -2.24f, 5.0f, -5.0f)
            reflectiveCurveToRelative(-2.24f, -5.0f, -5.0f, -5.0f)
            close()
            moveTo(12.0f, 15.0f)
            curveToRelative(-1.66f, 0.0f, -3.0f, -1.34f, -3.0f, -3.0f)
            reflectiveCurveToRelative(1.34f, -3.0f, 3.0f, -3.0f)
            reflectiveCurveToRelative(3.0f, 1.34f, 3.0f, 3.0f)
            reflectiveCurveToRelative(-1.34f, 3.0f, -3.0f, 3.0f)
            close()
            moveTo(12.0f, 10.5f)
            curveToRelative(-0.83f, 0.0f, -1.5f, 0.67f, -1.5f, 1.5f)
            reflectiveCurveToRelative(0.67f, 1.5f, 1.5f, 1.5f)
            reflectiveCurveToRelative(1.5f, -0.67f, 1.5f, -1.5f)
            reflectiveCurveToRelative(-0.67f, -1.5f, -1.5f, -1.5f)
            close()
        }
    }
}
