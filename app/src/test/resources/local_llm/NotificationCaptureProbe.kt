package com.sudhansh6.lumo

import android.app.Notification
import android.app.Person
import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.os.Looper
import java.io.File

/** On-device synthetic integration test. Does not install an APK, post notifications or read live notifications. */
object NotificationCaptureProbe {
    @JvmStatic fun main(args: Array<String>) {
        try {
            Looper.prepareMainLooper()
            val thread = Class.forName("android.app.ActivityThread")
            val base = thread.getDeclaredMethod("systemMain").invoke(null)
            val system = thread.getDeclaredMethod("getSystemContext").invoke(base) as Context
            // A standalone shell process has no installed application context for the optional WAL settings lookup.
            Class.forName("android.database.sqlite.SQLiteCompatibilityWalFlags").getDeclaredMethod("init", String::class.java)
                .invoke(null, "legacy_compatibility_wal_enabled=false")
            val root = File(args.single())
            val ctx = object : ContextWrapper(system) {
                override fun getApplicationContext(): Context = this
                override fun getDatabasePath(name: String): File = File(root, name)
                override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                    openOrCreateDatabase(name, mode, factory, null)
                override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, handler: DatabaseErrorHandler?): SQLiteDatabase =
                    SQLiteDatabase.openDatabase(File(root, name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, handler)
            }
            run(ctx, root)
            println("PASS: API ${android.os.Build.VERSION.SDK_INT}, platform styles, metadata-only diagnostics, v3 migration, structured history, FTS, expiry and purge")
            kotlin.system.exitProcess(0)
        } catch (error: Throwable) {
            error.printStackTrace()
            kotlin.system.exitProcess(1)
        }
    }

    @Suppress("DEPRECATION")
    private fun run(ctx: Context, root: File) {
        fun builder() = Notification.Builder(ctx, "test")
        fun read(notification: Notification) = NotificationCapture.read(notification, "Invented channel")
        val standard = builder().setContentTitle("[Test] Aster notes").setContentText("Preview marker").setSubText("Sub marker")
            .setContentInfo("Info marker").addAction(Notification.Action.Builder(null, "Invented action", null).build()).build()
        val plain = read(standard)
        check(plain.title == "[Test] Aster notes" && plain.text == "Preview marker" && plain.subText == "Sub marker" && plain.infoText == "Info marker")
        check(plain.actionLabels == listOf("Invented action") && plain.channelName == "Invented channel")
        val inbox = builder().setStyle(Notification.InboxStyle().setBigContentTitle("Expanded inbox").setSummaryText("Inbox summary")
            .addLine("First invented line").addLine("Second invented line")).build()
        check(read(inbox).textLines == listOf("First invented line", "Second invented line"))
        check(read(inbox).titleBig == "Expanded inbox" && read(inbox).summaryText == "Inbox summary")
        val image = builder().setStyle(Notification.BigPictureStyle().bigPicture(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888))).build()
        check(read(image).picture && !plain.picture)
        val summary = builder().setGroup("mail").setGroupSummary(true).build()
        val firstChild = builder().setGroup("mail").setContentTitle("[Test] First child").setContentText("First preview")
            .setStyle(Notification.BigTextStyle().bigText("Original long-text style")).build()
        val secondChild = builder().setGroup("mail").setContentTitle("[Test] Second child").setContentText("Second preview")
            .setStyle(Notification.BigTextStyle().bigText("Second child includes auberginezebra")).build()
        check(!NotificationCapture.isChild(summary.flags) && NotificationCapture.isChild(firstChild.flags) && NotificationCapture.isChild(secondChild.flags))
        check(read(firstChild).bigText == "Original long-text style")
        // Simulate an exact long field delivered by Android, independent of the builder's own length limit.
        val full = "beginningspindle " + "Invented paragraph. ".repeat(440) + " terminalorchid"
        firstChild.extras.putCharSequence(Notification.EXTRA_BIG_TEXT, full)
        val first = read(firstChild)
        check(first.bigText == full && first.text == "First preview")
        val diagnostic = NotificationCapture.diagnostic("test.mail", firstChild.extras, first).format()
        check("BIG_TEXT" in diagnostic && "bigTextChars=${full.length}" in diagnostic && "terminalorchid" !in diagnostic && "First child" !in diagnostic)
        val sender = Person.Builder().setName("Nim Vale").build()
        fun message(text: String, time: Long) = Notification.MessagingStyle.Message(text, time, sender)
        fun chat(vararg messages: Notification.MessagingStyle.Message): NotificationContent {
            val style = Notification.MessagingStyle(Person.Builder().setName("Local User").build())
                .setConversationTitle("Fictional Club").setGroupConversation(true).addHistoricMessage(message("firstpetal", 10L))
            messages.forEach { style.addMessage(it) }
            return read(builder().setStyle(style).build())
        }
        val update1 = chat(message("nextpebble", 20L), message("oldcopper", 30L))
        val update2 = chat(message("oldcopper", 30L), message("newpaper", 40L))
        check(update2.groupConversation == true && update2.conversationTitle == "Fictional Club")
        check(update2.historicMessages.single().text == "firstpetal")
        check(update2.messages.last() == NotificationMessage("newpaper", "Nim Vale", 40L))

        val now = System.currentTimeMillis()
        SQLiteDatabase.openOrCreateDatabase(File(root, "lumo-search.db"), null).use { old ->
            old.execSQL("CREATE VIRTUAL TABLE documents USING fts4(id UNINDEXED, title, body, source, path, updatedAt UNINDEXED, tokenize=unicode61)")
            old.execSQL("CREATE TABLE vectors(id TEXT PRIMARY KEY NOT NULL, value BLOB NOT NULL, updatedAt INTEGER NOT NULL)")
            old.execSQL("INSERT INTO documents VALUES ('legacy', 'Legacy', 'retainedlegacy', 'notes', 'notes/test', $now)")
            old.version = 3
        }
        fun save(key: String, content: NotificationContent, at: Long = now): Boolean = SearchIndex.saveNotification(ctx,
            NotificationSnapshot(key, "test.publisher", content, null, at, at), "Invented App", requireNotNull(content.forLocalStorage()))
        check(SearchIndex.search(ctx, "retainedlegacy").single().id == "legacy")
        check(save("child-a", first) && save("child-b", read(secondChild)))
        check(SearchIndex.search(ctx, "terminalorchid").single().id == "notification:child-a")
        check(SearchIndex.search(ctx, "auberginezebra").single().id == "notification:child-b")
        check(SearchIndex.notificationHistory(ctx, "child-a").single().content.bigText == full)
        check(save("thread", update1) && save("thread", update2) && !save("thread", update2))
        check(SearchIndex.search(ctx, "nextpebble").single().id == "notification:thread")
        check(SearchIndex.search(ctx, "oldcopper").count { it.id == "notification:thread" } == 1)
        val thread = SearchIndex.notificationHistory(ctx, "thread")
        check(thread.size == 2 && mergeNotificationMessages(thread.map { it.content.allMessages() }).map { it.text } ==
            listOf("firstpetal", "nextpebble", "oldcopper", "newpaper"))
        check("nextpebble" in thread.completeNotificationText() && "newpaper" in thread.completeNotificationText())
        SearchIndex.deleteNotification(ctx, "thread")
        check(SearchIndex.notificationHistory(ctx, "thread").isEmpty() && SearchIndex.search(ctx, "oldcopper").isEmpty())
        check(save("expired", NotificationContent(text = "expiredtestsource"), NotificationIndexing.cutoff(now) - 1))
        SearchIndex.pruneNotifications(ctx, now)
        check(SearchIndex.search(ctx, "expiredtestsource").isEmpty() && SearchIndex.notificationHistory(ctx, "expired", now).isEmpty())
        check(first.copy(summaryText = "api key: exampleSecretToken").forLocalStorage() == null)
        check(first.copy(bigText = full + "\nYour verification code is 123456").forLocalStorage() == null)
    }
}
