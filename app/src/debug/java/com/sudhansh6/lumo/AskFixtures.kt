package com.sudhansh6.lumo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * DEBUG-only typed-card fixtures for K's phone checks (docs/RULES.md "Real data").
 * Everything is invented and "[Test]"-prefixed. Fixtures are Lumo's own notifications under
 * [LumoNotificationListener.DEBUG_TEST_TAG_PREFIX], indexed in the same shape the listener uses, so
 * cleanup removes exactly what was created by tag and index id. Nothing here reads real data.
 *
 *   adb shell am broadcast -a com.sudhansh6.lumo.DEBUG_ASK_FIXTURES -p com.sudhansh6.lumo --es action post
 *   adb shell am broadcast -a com.sudhansh6.lumo.DEBUG_ASK_FIXTURES -p com.sudhansh6.lumo --es action ride      (test pickup)
 *   adb shell am broadcast -a com.sudhansh6.lumo.DEBUG_ASK_FIXTURES -p com.sudhansh6.lumo --es action cleanup
 */
class AskFixtures : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread {
            try {
                when (intent.getStringExtra("action")) {
                    "post" -> post(context)
                    "cleanup" -> cleanup(context)
                    // Ride compare: pin an invented pickup (a public landmark) so tests never read the real location.
                    "ride" -> RideCompare.setDebugPickup(context, LatLng(12.9763, 77.5929))
                }
            } finally { pending.finish() }
        }.start()
    }

    private data class Fixture(val id: Int, val app: String, val title: String, val text: String)

    private val fixtures = listOf(
        Fixture(9101, "[Test] Test Air", "[Test] Flight LM 101 is on time", "Springfield to Shelbyville · TST → FAK. Departs 9:25 PM, arrives 11:40 PM. Terminal 2 Gate B7"),
        Fixture(9102, "[Test] Acme Store", "[Test] Shipped", "Your order of Acme Rocket Skates has shipped"),
        Fixture(9103, "[Test] Amazon", "[Test] Order confirmed", "Your order of Acme Anvil for ₹1,234 is confirmed"),
        Fixture(9104, "[Test] Amazon", "[Test] Order confirmed", "Your order of Acme Jet Pack for ₹9,999 is confirmed"),
    )

    private fun tag(fixture: Fixture) = "${LumoNotificationListener.DEBUG_TEST_TAG_PREFIX}ask.${fixture.id}"

    private fun post(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Lumo test fixtures", NotificationManager.IMPORTANCE_LOW))
        fixtures.forEach { fixture ->
            val notification = Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(fixture.title).setContentText(fixture.text)
                .setStyle(Notification.BigTextStyle().bigText(fixture.text))
                .setSubText(fixture.app).build()
            manager.notify(tag(fixture), fixture.id, notification)
        }
    }

    private fun cleanup(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        fixtures.forEach { fixture ->
            manager.cancel(tag(fixture), fixture.id)
        }
        runCatching { manager.deleteNotificationChannel(CHANNEL) }
        RideCompare.setDebugPickup(context, null)
    }

    private companion object { const val CHANNEL = "lumo.debug.ask.fixtures" }
}
