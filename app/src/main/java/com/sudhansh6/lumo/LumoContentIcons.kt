package com.sudhansh6.lumo

internal object LumoContentIcons {
    val ask by lazy { lumoStrokeVector("ask") {
        moveTo(4f, 5f); cubicTo(4f, 3.9f, 4.9f, 3f, 6f, 3f); lineTo(18f, 3f); cubicTo(19.1f, 3f, 20f, 3.9f, 20f, 5f)
        lineTo(20f, 14f); cubicTo(20f, 15.1f, 19.1f, 16f, 18f, 16f); lineTo(10f, 16f); lineTo(5f, 20f); lineTo(5f, 16f)
        cubicTo(4.4f, 15.7f, 4f, 15f, 4f, 14f); close()
        strokeCircle(8f, 9.5f, 0.7f); strokeCircle(12f, 9.5f, 0.7f); strokeCircle(16f, 9.5f, 0.7f)
    } }
    val orb by lazy { lumoStrokeVector("orb") {
        moveTo(12f, 2f); cubicTo(13.2f, 7.5f, 16.5f, 10.8f, 22f, 12f)
        cubicTo(16.5f, 13.2f, 13.2f, 16.5f, 12f, 22f)
        cubicTo(10.8f, 16.5f, 7.5f, 13.2f, 2f, 12f)
        cubicTo(7.5f, 10.8f, 10.8f, 7.5f, 12f, 2f)
        strokeCircle(12f, 12f, 2f)
    } }
    val mic by lazy { lumoStrokeVector("mic") {
        moveTo(12f, 3f); cubicTo(9.8f, 3f, 8f, 4.8f, 8f, 7f); lineTo(8f, 12f); cubicTo(8f, 14.2f, 9.8f, 16f, 12f, 16f)
        cubicTo(14.2f, 16f, 16f, 14.2f, 16f, 12f); lineTo(16f, 7f); cubicTo(16f, 4.8f, 14.2f, 3f, 12f, 3f)
        moveTo(4f, 11f); lineTo(4f, 12f); cubicTo(4f, 16.4f, 7.6f, 20f, 12f, 20f); cubicTo(16.4f, 20f, 20f, 16.4f, 20f, 12f); lineTo(20f, 11f)
        strokeLine(12f, 20f, 12f, 22f); strokeLine(9f, 22f, 15f, 22f)
    } }
    val note by lazy { lumoStrokeVector("note") {
        strokeRoundRect(4f, 3f, 20f, 21f, 2f)
        strokeLine(8f, 8f, 16f, 8f); strokeLine(8f, 12f, 16f, 12f); strokeLine(8f, 16f, 13f, 16f)
    } }
    val journal by lazy { lumoStrokeVector("journal") {
        moveTo(6f, 3f); lineTo(18f, 3f); cubicTo(19.1f, 3f, 20f, 3.9f, 20f, 5f); lineTo(20f, 19f); cubicTo(20f, 20.1f, 19.1f, 21f, 18f, 21f); lineTo(6f, 21f)
        cubicTo(4.9f, 21f, 4f, 20.1f, 4f, 19f); lineTo(4f, 5f); cubicTo(4f, 3.9f, 4.9f, 3f, 6f, 3f); close()
        strokeLine(8f, 3.5f, 8f, 20.5f); strokeLine(11f, 8f, 17f, 8f); strokeLine(11f, 12f, 17f, 12f); strokeLine(11f, 16f, 16f, 16f)
    } }
    val page by lazy { lumoStrokeVector("page") {
        moveTo(6f, 3f); lineTo(14f, 3f); lineTo(19f, 8f); lineTo(19f, 20f); cubicTo(19f, 20.6f, 18.6f, 21f, 18f, 21f); lineTo(6f, 21f); cubicTo(5.4f, 21f, 5f, 20.6f, 5f, 20f); lineTo(5f, 4f); cubicTo(5f, 3.4f, 5.4f, 3f, 6f, 3f); close()
        strokeLine(14f, 3f, 14f, 8f); strokeLine(14f, 8f, 19f, 8f)
        strokeLine(8f, 12f, 16f, 12f); strokeLine(8f, 16f, 16f, 16f)
    } }
    val space by lazy { lumoStrokeVector("space") {
        strokeCircle(12f, 12f, 7.5f)
        strokeCircle(12f, 12f, 2.3f)
        moveTo(12f, 1.5f); cubicTo(8.5f, 4.6f, 8.5f, 19.4f, 12f, 22.5f)
        moveTo(12f, 1.5f); cubicTo(15.5f, 4.6f, 15.5f, 19.4f, 12f, 22.5f)
    } }
    val calendar by lazy { lumoStrokeVector("calendar") {
        strokeRoundRect(3f, 5f, 21f, 21f, 2f)
        strokeLine(3f, 9f, 21f, 9f); strokeLine(8f, 3f, 8f, 7f); strokeLine(16f, 3f, 16f, 7f)
        strokeCircle(8f, 13f, 0.55f); strokeCircle(12f, 13f, 0.55f); strokeCircle(16f, 13f, 0.55f)
        strokeCircle(8f, 17f, 0.55f); strokeCircle(12f, 17f, 0.55f); strokeCircle(16f, 17f, 0.55f)
    } }
    val ride by lazy { lumoStrokeVector("ride") {
        moveTo(3f, 15f); lineTo(5f, 9f); cubicTo(5.4f, 7.8f, 6.4f, 7f, 7.6f, 7f); lineTo(16.4f, 7f)
        cubicTo(17.6f, 7f, 18.6f, 7.8f, 19f, 9f); lineTo(21f, 15f); lineTo(21f, 18f); lineTo(3f, 18f); close()
        strokeLine(3f, 13f, 21f, 13f); strokeCircle(7f, 18f, 1.8f); strokeCircle(17f, 18f, 1.8f)
    } }
    val flight by lazy { lumoStrokeVector("flight") {
        moveTo(12f, 2f); lineTo(14f, 10f); lineTo(21f, 14f); lineTo(21f, 16f); lineTo(14f, 14f); lineTo(14f, 19f)
        lineTo(17f, 21f); lineTo(17f, 22f); lineTo(12f, 20f); lineTo(7f, 22f); lineTo(7f, 21f); lineTo(10f, 19f)
        lineTo(10f, 14f); lineTo(3f, 16f); lineTo(3f, 14f); lineTo(10f, 10f); close()
    } }
    val packageBox by lazy { lumoStrokeVector("package") {
        strokeRoundRect(3f, 6f, 21f, 20f, 2f)
        strokeLine(3f, 10f, 21f, 10f); strokeLine(12f, 10f, 12f, 20f)
        strokeLine(7f, 3f, 17f, 3f); strokeLine(7f, 3f, 7f, 6f); strokeLine(17f, 3f, 17f, 6f)
    } }
    val food by lazy { lumoStrokeVector("food") {
        moveTo(5f, 13f); cubicTo(5.5f, 17.3f, 8.2f, 20f, 12f, 20f); cubicTo(15.8f, 20f, 18.5f, 17.3f, 19f, 13f); close()
        strokeLine(4f, 13f, 20f, 13f)
        strokeLine(7f, 3f, 7f, 9f); strokeLine(4.5f, 3f, 4.5f, 7f); strokeLine(9.5f, 3f, 9.5f, 7f); strokeLine(7f, 9f, 7f, 12f)
        moveTo(16f, 3f); cubicTo(13f, 6f, 13f, 9f, 15f, 11f); strokeLine(16f, 3f, 16f, 21f)
    } }
    val payment by lazy { lumoStrokeVector("payment") {
        strokeRoundRect(2.5f, 5f, 21.5f, 19f, 2f)
        strokeLine(3f, 9f, 21f, 9f); strokeLine(6f, 15f, 10f, 15f); strokeLine(6f, 17f, 8f, 17f)
    } }
    val link by lazy { lumoStrokeVector("link") {
        moveTo(10f, 14f); lineTo(8f, 16f); cubicTo(6.3f, 17.7f, 3.7f, 17.7f, 2f, 16f); cubicTo(0.3f, 14.3f, 0.3f, 11.7f, 2f, 10f); lineTo(6f, 6f)
        cubicTo(7.7f, 4.3f, 10.3f, 4.3f, 12f, 6f)
        moveTo(14f, 10f); lineTo(16f, 8f); cubicTo(17.7f, 6.3f, 20.3f, 6.3f, 22f, 8f); cubicTo(23.7f, 9.7f, 23.7f, 12.3f, 22f, 14f); lineTo(18f, 18f)
        cubicTo(16.3f, 19.7f, 13.7f, 19.7f, 12f, 18f)
        strokeLine(8f, 12f, 16f, 12f)
    } }
    val file by lazy { lumoStrokeVector("file") {
        moveTo(6f, 3f); lineTo(14f, 3f); lineTo(19f, 8f); lineTo(19f, 20f); cubicTo(19f, 20.6f, 18.6f, 21f, 18f, 21f); lineTo(6f, 21f); cubicTo(5.4f, 21f, 5f, 20.6f, 5f, 20f); lineTo(5f, 4f); cubicTo(5f, 3.4f, 5.4f, 3f, 6f, 3f); close()
        strokeLine(14f, 3f, 14f, 8f); strokeLine(14f, 8f, 19f, 8f)
    } }
    val image by lazy { lumoStrokeVector("image") {
        strokeRoundRect(3f, 4f, 21f, 20f, 2f)
        strokeCircle(8f, 9f, 1.5f)
        moveTo(4f, 17f); lineTo(9f, 12f); lineTo(12f, 15f); lineTo(15f, 11f); lineTo(20f, 17f)
    } }
    val check by lazy { lumoStrokeVector("check") { strokeLine(4f, 12.5f, 9.5f, 18f); strokeLine(9.5f, 18f, 20f, 6f) } }
    val chevron by lazy { lumoStrokeVector("chevron") { strokeLine(9f, 5f, 16f, 12f); strokeLine(16f, 12f, 9f, 19f) } }
    val close by lazy { lumoStrokeVector("close") { strokeLine(6f, 6f, 18f, 18f); strokeLine(18f, 6f, 6f, 18f) } }
    val more by lazy { lumoStrokeVector("more") { strokeCircle(12f, 5f, 1f); strokeCircle(12f, 12f, 1f); strokeCircle(12f, 19f, 1f) } }
}
