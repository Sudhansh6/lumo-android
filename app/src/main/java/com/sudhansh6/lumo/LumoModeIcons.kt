package com.sudhansh6.lumo

internal object LumoModeIcons {
    val dnd by lazy { lumoStrokeVector("do-not-disturb") {
        strokeCircle(12f, 12f, 8.5f)
        strokeLine(8f, 12f, 16f, 12f)
    } }
    val focus by lazy { lumoStrokeVector("focus") {
        strokeCircle(12f, 12f, 6f)
        strokeCircle(12f, 12f, 1.5f)
        strokeLine(12f, 2f, 12f, 4f)
        strokeLine(12f, 20f, 12f, 22f)
        strokeLine(2f, 12f, 4f, 12f)
        strokeLine(20f, 12f, 22f, 12f)
    } }
    val sleep by lazy { lumoStrokeVector("sleep") {
        moveTo(15.5f, 3.8f); cubicTo(14.6f, 6.2f, 15.1f, 9.5f, 17.2f, 11.7f)
        cubicTo(19.3f, 13.8f, 20f, 17f, 19f, 19.4f)
        cubicTo(14.9f, 22.2f, 9.5f, 21.7f, 6f, 18.2f)
        cubicTo(2.5f, 14.7f, 2f, 9.3f, 4.8f, 5.2f)
        cubicTo(7.1f, 4.2f, 10.1f, 4.6f, 12.1f, 6.1f)
        cubicTo(13.2f, 5.1f, 14.3f, 4.4f, 15.5f, 3.8f)
    } }
    val out by lazy { lumoStrokeVector("out") {
        strokeRoundRect(4f, 3f, 15f, 21f, 1.5f)
        strokeLine(8f, 12f, 21f, 12f)
        strokeLine(17f, 8f, 21f, 12f)
        strokeLine(17f, 16f, 21f, 12f)
        strokeLine(9f, 8f, 9f, 8.1f)
    } }
    val drive by lazy { lumoStrokeVector("drive") {
        moveTo(3f, 15f); lineTo(4.5f, 9.5f); cubicTo(4.9f, 8.3f, 5.8f, 7.5f, 7f, 7.5f); lineTo(17f, 7.5f)
        cubicTo(18.2f, 7.5f, 19.1f, 8.3f, 19.5f, 9.5f); lineTo(21f, 15f); lineTo(21f, 18f)
        cubicTo(21f, 18.6f, 20.6f, 19f, 20f, 19f); lineTo(18f, 19f); lineTo(17f, 17f); lineTo(7f, 17f); lineTo(6f, 19f); lineTo(4f, 19f)
        cubicTo(3.4f, 19f, 3f, 18.6f, 3f, 18f); close()
        strokeLine(3f, 13f, 21f, 13f)
        strokeCircle(7f, 15f, 1f)
        strokeCircle(17f, 15f, 1f)
    } }
    val torch by lazy { lumoStrokeVector("torch") {
        moveTo(8f, 3f); lineTo(16f, 3f); lineTo(18f, 8f); lineTo(15f, 11f); lineTo(15f, 20f)
        cubicTo(15f, 21.1f, 14.1f, 22f, 13f, 22f); lineTo(11f, 22f); cubicTo(9.9f, 22f, 9f, 21.1f, 9f, 20f)
        lineTo(9f, 11f); lineTo(6f, 8f); close()
        strokeLine(9f, 6f, 15f, 6f)
    } }
    val rotate by lazy { lumoStrokeVector("rotate") {
        moveTo(20f, 8f); cubicTo(18.5f, 4.9f, 15.6f, 3f, 12f, 3f); cubicTo(7.1f, 3f, 3f, 7.1f, 3f, 12f)
        strokeLine(20f, 4f, 20f, 8f); strokeLine(16f, 8f, 20f, 8f)
        moveTo(4f, 16f); cubicTo(5.5f, 19.1f, 8.4f, 21f, 12f, 21f); cubicTo(16.9f, 21f, 21f, 16.9f, 21f, 12f)
        strokeLine(4f, 20f, 4f, 16f); strokeLine(4f, 16f, 8f, 16f)
    } }
    val timer by lazy { lumoStrokeVector("timer") {
        strokeCircle(12f, 13f, 8.5f)
        strokeLine(12f, 13f, 12f, 8f); strokeLine(12f, 13f, 16f, 15f)
        strokeLine(9f, 2.5f, 15f, 2.5f); strokeLine(12f, 2.5f, 12f, 4.5f)
        strokeLine(18.5f, 6.5f, 20.5f, 4.5f)
    } }
    val camera by lazy { lumoStrokeVector("camera") {
        strokeRoundRect(3f, 6.5f, 21f, 19.5f, 2f)
        strokeLine(8f, 6.5f, 9.5f, 4f); strokeLine(9.5f, 4f, 14.5f, 4f); strokeLine(14.5f, 4f, 16f, 6.5f)
        strokeCircle(12f, 13f, 4f)
        strokeCircle(18f, 9.5f, 0.7f)
    } }
    val settings by lazy { lumoStrokeVector("settings") {
        strokeCircle(12f, 12f, 3.2f)
        strokeCircle(12f, 12f, 8.2f)
        strokeLine(12f, 2f, 12f, 4f); strokeLine(12f, 20f, 12f, 22f)
        strokeLine(2f, 12f, 4f, 12f); strokeLine(20f, 12f, 22f, 12f)
        strokeLine(4.9f, 4.9f, 6.3f, 6.3f); strokeLine(17.7f, 17.7f, 19.1f, 19.1f)
        strokeLine(4.9f, 19.1f, 6.3f, 17.7f); strokeLine(17.7f, 6.3f, 19.1f, 4.9f)
    } }
    val apps by lazy { lumoStrokeVector("apps") {
        strokeRoundRect(3f, 3f, 9.5f, 9.5f, 1.3f)
        strokeRoundRect(14.5f, 3f, 21f, 9.5f, 1.3f)
        strokeRoundRect(3f, 14.5f, 9.5f, 21f, 1.3f)
        strokeRoundRect(14.5f, 14.5f, 21f, 21f, 1.3f)
    } }
    val brightness by lazy { lumoStrokeVector("brightness") {
        strokeCircle(12f, 12f, 4f)
        strokeLine(12f, 2f, 12f, 5f); strokeLine(12f, 19f, 12f, 22f)
        strokeLine(2f, 12f, 5f, 12f); strokeLine(19f, 12f, 22f, 12f)
        strokeLine(4.9f, 4.9f, 7f, 7f); strokeLine(17f, 17f, 19.1f, 19.1f)
        strokeLine(4.9f, 19.1f, 7f, 17f); strokeLine(17f, 7f, 19.1f, 4.9f)
    } }
    val volume by lazy { lumoStrokeVector("volume") {
        moveTo(3f, 9f); lineTo(7f, 9f); lineTo(12f, 5f); lineTo(12f, 19f); lineTo(7f, 15f); lineTo(3f, 15f); close()
        moveTo(16f, 9f); cubicTo(18.2f, 10.6f, 18.2f, 13.4f, 16f, 15f)
        moveTo(18.5f, 6.5f); cubicTo(22f, 9.5f, 22f, 14.5f, 18.5f, 17.5f)
    } }
    val search by lazy { lumoStrokeVector("search") {
        strokeCircle(10.5f, 10.5f, 6.5f)
        strokeLine(15.5f, 15.5f, 21f, 21f)
    } }
}
