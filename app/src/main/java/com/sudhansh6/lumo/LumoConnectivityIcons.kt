package com.sudhansh6.lumo

import androidx.compose.ui.graphics.vector.ImageVector

internal object LumoConnectivityIcons {
    val wifi0 by lazy { lumoStrokeVector("wifi-0") { strokeCircle(12f, 19f, 1f) } }
    val wifi1 by lazy { lumoStrokeVector("wifi-1") {
        moveTo(8.2f, 11.8f); cubicTo(10.3f, 9.8f, 13.7f, 9.8f, 15.8f, 11.8f)
        strokeCircle(12f, 19f, 1f)
    } }
    val wifi2 by lazy { lumoStrokeVector("wifi-2") {
        moveTo(5.3f, 8.9f); cubicTo(9f, 5.5f, 15f, 5.5f, 18.7f, 8.9f)
        moveTo(8.2f, 11.8f); cubicTo(10.3f, 9.8f, 13.7f, 9.8f, 15.8f, 11.8f)
        strokeCircle(12f, 19f, 1f)
    } }
    val wifi3 by lazy { lumoStrokeVector("wifi-3") {
        moveTo(3f, 6.2f); cubicTo(8.1f, 1.8f, 15.9f, 1.8f, 21f, 6.2f)
        moveTo(5.3f, 8.9f); cubicTo(9f, 5.5f, 15f, 5.5f, 18.7f, 8.9f)
        moveTo(8.2f, 11.8f); cubicTo(10.3f, 9.8f, 13.7f, 9.8f, 15.8f, 11.8f)
        strokeCircle(12f, 19f, 1f)
    } }
    val wifiOff by lazy { lumoStrokeVector("wifi-off") {
        moveTo(3f, 6.2f); cubicTo(8.1f, 1.8f, 15.9f, 1.8f, 21f, 6.2f)
        moveTo(5.3f, 8.9f); cubicTo(9f, 5.5f, 15f, 5.5f, 18.7f, 8.9f)
        moveTo(8.2f, 11.8f); cubicTo(10.3f, 9.8f, 13.7f, 9.8f, 15.8f, 11.8f)
        strokeLine(4f, 4f, 20f, 20f)
        strokeCircle(12f, 19f, 1f)
    } }

    val bluetooth by lazy { lumoStrokeVector("bluetooth") {
        strokeLine(12f, 3f, 12f, 21f)
        strokeLine(12f, 3f, 20f, 10f)
        strokeLine(20f, 10f, 12f, 17f)
        strokeLine(12f, 17f, 17f, 21f)
        strokeLine(17f, 21f, 17f, 17f)
        strokeLine(17f, 17f, 5f, 7f)
        strokeLine(5f, 17f, 17f, 7f)
        strokeLine(17f, 7f, 17f, 3f)
        strokeLine(17f, 3f, 12f, 7f)
    } }
    val bluetoothOff by lazy { lumoStrokeVector("bluetooth-off") {
        strokeLine(12f, 3f, 12f, 21f)
        strokeLine(12f, 3f, 20f, 10f)
        strokeLine(20f, 10f, 12f, 17f)
        strokeLine(12f, 17f, 17f, 21f)
        strokeLine(17f, 21f, 17f, 17f)
        strokeLine(5f, 17f, 17f, 7f)
        strokeLine(17f, 7f, 17f, 3f)
        strokeLine(17f, 3f, 12f, 7f)
        strokeLine(4f, 4f, 20f, 20f)
    } }
    val bluetoothConnected by lazy { lumoStrokeVector("bluetooth-connected") {
        strokeLine(12f, 3f, 12f, 21f)
        strokeLine(12f, 3f, 19f, 9f)
        strokeLine(19f, 9f, 12f, 15f)
        strokeLine(12f, 15f, 16f, 19f)
        strokeLine(16f, 19f, 16f, 16f)
        strokeLine(5f, 8f, 16f, 17f)
        strokeLine(5f, 16f, 16f, 7f)
        strokeCircle(20f, 19f, 2f)
    } }

    val battery0 by lazy { battery("battery-0", 0) }
    val battery25 by lazy { battery("battery-25", 1) }
    val battery50 by lazy { battery("battery-50", 2) }
    val battery75 by lazy { battery("battery-75", 3) }
    val battery100 by lazy { battery("battery-100", 4) }
    val batteryCharging by lazy { lumoStrokeVector("battery-charging") {
        batteryOutline()
        moveTo(13f, 8f); lineTo(9.7f, 12.4f); lineTo(12.4f, 12.4f); lineTo(10.9f, 16f)
        moveTo(11f, 12.4f); lineTo(14.4f, 12.4f); lineTo(12.2f, 16f)
    } }

    val ringer by lazy { lumoStrokeVector("ringer") {
        moveTo(6f, 16f); cubicTo(7.2f, 14.7f, 7.5f, 13.2f, 7.5f, 10.5f); cubicTo(7.5f, 7.5f, 9.3f, 5.5f, 12f, 5.5f)
        cubicTo(14.7f, 5.5f, 16.5f, 7.5f, 16.5f, 10.5f); cubicTo(16.5f, 13.2f, 16.8f, 14.7f, 18f, 16f)
        strokeLine(6f, 16f, 18f, 16f)
        moveTo(10f, 18f); cubicTo(10.5f, 20f, 13.5f, 20f, 14f, 18f)
        moveTo(4.8f, 9f); cubicTo(5f, 6.3f, 6.3f, 4.5f, 8.4f, 3.5f)
        moveTo(19.2f, 9f); cubicTo(19f, 6.3f, 17.7f, 4.5f, 15.6f, 3.5f)
    } }
    val vibrate by lazy { lumoStrokeVector("vibrate") {
        strokeRoundRect(7f, 4f, 17f, 20f, 2f)
        strokeLine(10f, 17f, 14f, 17f)
        moveTo(3.5f, 8f); cubicTo(2f, 10f, 2f, 14f, 3.5f, 16f)
        moveTo(20.5f, 8f); cubicTo(22f, 10f, 22f, 14f, 20.5f, 16f)
    } }
    val silent by lazy { lumoStrokeVector("silent") {
        moveTo(6f, 16f); cubicTo(7.2f, 14.7f, 7.5f, 13.2f, 7.5f, 10.5f); cubicTo(7.5f, 7.5f, 9.3f, 5.5f, 12f, 5.5f)
        cubicTo(14.7f, 5.5f, 16.5f, 7.5f, 16.5f, 10.5f); cubicTo(16.5f, 13.2f, 16.8f, 14.7f, 18f, 16f)
        strokeLine(6f, 16f, 18f, 16f)
        moveTo(10f, 18f); cubicTo(10.5f, 20f, 13.5f, 20f, 14f, 18f)
        strokeLine(4f, 4f, 20f, 20f)
    } }

    private fun battery(name: String, bars: Int) = lumoStrokeVector(name) {
        batteryOutline()
        val x = when (bars) { 1 -> 6.8f; 2 -> 6.8f; 3 -> 6.8f; else -> 6.8f }
        val end = when (bars) { 1 -> 8.5f; 2 -> 11f; 3 -> 14f; 4 -> 17.5f; else -> x }
        if (bars > 0) strokeLine(x, 9f, end, 9f)
        if (bars > 1) strokeLine(x, 12f, end, 12f)
        if (bars > 2) strokeLine(x, 15f, end, 15f)
    }
}

private fun androidx.compose.ui.graphics.vector.PathBuilder.batteryOutline() {
    strokeRoundRect(2.5f, 6.5f, 20.5f, 17.5f, 2.2f)
    strokeLine(21f, 10f, 22f, 10f)
    strokeLine(22f, 10f, 22f, 14f)
}
