package com.sudhansh6.lumo

import android.app.Notification
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Local classification only; no download, persistence, extracted content or network fallback. */
internal class NotificationClassifier(context: Context) {
    private val appContext = context.applicationContext
    private val lock = Mutex()
    private val head by lazy(LazyThreadSafetyMode.NONE) {
        appContext.assets.open("notification-classifier.tsv").bufferedReader().use(NotificationClassifierHead::read)
    }
    private var encoder: OnDeviceEmbedder? = null

    suspend fun classify(title: String, text: String, pkg: String, category: String?): NotificationClassification {
        val input = notificationClassifierInput(title, text)
        val diningPromo = acceptsDiningPromo(pkg, category)
        if (input.isEmpty() || (!acceptsSource(pkg, category) && !diningPromo)) return NotificationClassification.Unknown
        return lock.withLock {
            try {
                withContext(Dispatchers.Default) {
                    val classifier = head
                    val engine = encoder ?: OnDeviceEmbedder(appContext).also { encoder = it }
                    val result = classifier.predict(engine.embed(input))
                    if (diningPromo && result.acceptedKind != NotificationMeaningKind.PROMO) NotificationClassification.Unknown else result
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                NotificationClassification.Unknown
            } catch (_: LinkageError) {
                NotificationClassification.Unknown
            }
        }
    }

    suspend fun close() = lock.withLock {
        withContext(Dispatchers.Default) {
            encoder?.close()
            encoder = null
        }
    }

    companion object {
        private val excludedCategories = setOf(Notification.CATEGORY_PROMO, Notification.CATEGORY_RECOMMENDATION,
            Notification.CATEGORY_EMAIL, Notification.CATEGORY_SYSTEM, Notification.CATEGORY_SERVICE, Notification.CATEGORY_STATUS)

        /** A dining promo can reach only the dedicated deal projector, never business triage. */
        fun acceptsDiningPromo(pkg: String, category: String?): Boolean = category == Notification.CATEGORY_PROMO &&
            pkg in setOf(TypedCardRules.ZOMATO, TypedCardRules.SWIGGY)

        /** The semantic head is text-only. Metadata can veto a source, never supply a positive class. */
        fun acceptsSource(pkg: String, category: String?): Boolean = pkg.isNotBlank() && category !in excludedCategories
    }
}
