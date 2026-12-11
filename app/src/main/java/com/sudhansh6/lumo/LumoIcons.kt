package com.sudhansh6.lumo

import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Public Lumo stroke glyph catalog: 24 dp viewport, 1.75 dp stroke, rounded caps and joins. */
object LumoIcons {
    const val GridSizeDp = 24
    const val StrokeWidthDp = 1.75f
    data class Named(val name: String, val image: ImageVector)

    val wifi0 get() = LumoConnectivityIcons.wifi0
    val wifi1 get() = LumoConnectivityIcons.wifi1
    val wifi2 get() = LumoConnectivityIcons.wifi2
    val wifi3 get() = LumoConnectivityIcons.wifi3
    val wifiOff get() = LumoConnectivityIcons.wifiOff
    val bluetooth get() = LumoConnectivityIcons.bluetooth
    val bluetoothOff get() = LumoConnectivityIcons.bluetoothOff
    val bluetoothConnected get() = LumoConnectivityIcons.bluetoothConnected
    val battery0 get() = LumoConnectivityIcons.battery0
    val battery25 get() = LumoConnectivityIcons.battery25
    val battery50 get() = LumoConnectivityIcons.battery50
    val battery75 get() = LumoConnectivityIcons.battery75
    val battery100 get() = LumoConnectivityIcons.battery100
    val batteryCharging get() = LumoConnectivityIcons.batteryCharging
    val ringer get() = LumoConnectivityIcons.ringer
    val vibrate get() = LumoConnectivityIcons.vibrate
    val silent get() = LumoConnectivityIcons.silent
    val dnd get() = LumoModeIcons.dnd
    val focus get() = LumoModeIcons.focus
    val sleep get() = LumoModeIcons.sleep
    val out get() = LumoModeIcons.out
    val drive get() = LumoModeIcons.drive
    val torch get() = LumoModeIcons.torch
    val rotate get() = LumoModeIcons.rotate
    val timer get() = LumoModeIcons.timer
    val camera get() = LumoModeIcons.camera
    val settings get() = LumoModeIcons.settings
    val apps get() = LumoModeIcons.apps
    val brightness get() = LumoModeIcons.brightness
    val volume get() = LumoModeIcons.volume
    val search get() = LumoModeIcons.search
    val ask get() = LumoContentIcons.ask
    val orb get() = LumoContentIcons.orb
    val mic get() = LumoContentIcons.mic
    val note get() = LumoContentIcons.note
    val journal get() = LumoContentIcons.journal
    val page get() = LumoContentIcons.page
    val space get() = LumoContentIcons.space
    val calendar get() = LumoContentIcons.calendar
    val ride get() = LumoContentIcons.ride
    val flight get() = LumoContentIcons.flight
    val packageBox get() = LumoContentIcons.packageBox
    val food get() = LumoContentIcons.food
    val payment get() = LumoContentIcons.payment
    val link get() = LumoContentIcons.link
    val file get() = LumoContentIcons.file
    val image get() = LumoContentIcons.image
    val check get() = LumoContentIcons.check
    val chevron get() = LumoContentIcons.chevron
    val close get() = LumoContentIcons.close
    val more get() = LumoContentIcons.more

    val all: List<Named> by lazy {
        listOf(
            Named("Wi-Fi off", wifiOff), Named("Wi-Fi 0", wifi0), Named("Wi-Fi 1", wifi1), Named("Wi-Fi 2", wifi2), Named("Wi-Fi 3", wifi3),
            Named("Bluetooth off", bluetoothOff), Named("Bluetooth on", bluetooth), Named("Bluetooth connected", bluetoothConnected),
            Named("Battery 0%", battery0), Named("Battery 25%", battery25), Named("Battery 50%", battery50),
            Named("Battery 75%", battery75), Named("Battery 100%", battery100), Named("Battery charging", batteryCharging),
            Named("Ringer", ringer), Named("Vibrate", vibrate), Named("Silent", silent),
            Named("Do not disturb", dnd), Named("Focus", focus), Named("Sleep", sleep), Named("Out", out), Named("Drive", drive),
            Named("Torch", torch), Named("Rotate", rotate), Named("Timer", timer), Named("Camera", camera),
            Named("Settings", settings), Named("Apps", apps), Named("Brightness", brightness), Named("Volume", volume), Named("Search", search),
            Named("Agent", ask), Named("Orb", orb), Named("Mic", mic), Named("Note", note), Named("Journal", journal),
            Named("Page", page), Named("Space", space), Named("Calendar", calendar), Named("Ride", ride), Named("Flight", flight),
            Named("Package", packageBox), Named("Food", food), Named("Payment", payment), Named("Link", link),
            Named("File", file), Named("Image", image), Named("Check", check), Named("Chevron", chevron), Named("Close", close), Named("More", more)
        )
    }
}

internal fun lumoStrokeVector(name: String, drawing: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name, LumoIcons.GridSizeDp.dp, LumoIcons.GridSizeDp.dp, LumoIcons.GridSizeDp.toFloat(), LumoIcons.GridSizeDp.toFloat()).apply {
        path(
            fill = null,
            stroke = SolidColor(LumoPalette.Label),
            strokeLineWidth = LumoIcons.StrokeWidthDp,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) { drawing() }
    }.build()

internal fun PathBuilder.cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
    curveTo(x1, y1, x2, y2, x3, y3)
}

internal fun PathBuilder.strokeLine(x1: Float, y1: Float, x2: Float, y2: Float) {
    moveTo(x1, y1)
    lineTo(x2, y2)
}

internal fun PathBuilder.strokeCircle(cx: Float, cy: Float, radius: Float) {
    val k = radius * 0.5522848f
    moveTo(cx, cy - radius)
    cubicTo(cx + k, cy - radius, cx + radius, cy - k, cx + radius, cy)
    cubicTo(cx + radius, cy + k, cx + k, cy + radius, cx, cy + radius)
    cubicTo(cx - k, cy + radius, cx - radius, cy + k, cx - radius, cy)
    cubicTo(cx - radius, cy - k, cx - k, cy - radius, cx, cy - radius)
    close()
}

internal fun PathBuilder.strokeRoundRect(left: Float, top: Float, right: Float, bottom: Float, radius: Float) {
    val k = radius * 0.5522848f
    moveTo(left + radius, top)
    lineTo(right - radius, top)
    cubicTo(right - radius + k, top, right, top + radius - k, right, top + radius)
    lineTo(right, bottom - radius)
    cubicTo(right, bottom - radius + k, right - radius + k, bottom, right - radius, bottom)
    lineTo(left + radius, bottom)
    cubicTo(left + radius - k, bottom, left, bottom - radius + k, left, bottom - radius)
    lineTo(left, top + radius)
    cubicTo(left, top + radius - k, left + radius - k, top, left + radius, top)
}
