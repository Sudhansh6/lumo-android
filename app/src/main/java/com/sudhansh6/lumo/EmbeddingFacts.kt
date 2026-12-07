package com.sudhansh6.lumo

/**
 * SET-3: what Settings says about embeddings: what each control turns on and what it costs. Every embedding
 * in Lumo comes from [OnDeviceEmbedder] (Google's Universal Sentence Encoder, bundled in the APK); nothing
 * calls a cloud embedding API. The numbers are tied to the bundled model by EmbeddingFactsTest.
 */
internal object EmbeddingFacts {
    /** The bundled encoder's vector size (the notification classifier head is trained on the same vectors). */
    const val DIMENSIONS = 100
    const val BYTES_PER_ITEM = DIMENSIONS * 4 // float32, as SearchIndex.saveVector stores them
    const val MODEL_MB = 6 // universal_sentence_encoder.tflite, already part of the installed app
    const val MIN_QUERY_CHARS = 4 // Search embeds queries this long (shorter ones are names, matched by letters)
    const val ITEMS_PER_RUN = 300 // IndexCatchUpWorker embeds up to this many new items per background run
    const val RUN_BUDGET_MS = 20_000L // and stops after this long, so one run never holds the phone busy

    fun searchByMeaning(on: Boolean): String =
        (if (on) "On: " else "Off: ") +
            "Search also finds apps, notes, messages and notifications that mean what you typed, not only the same words " +
            "(for searches of $MIN_QUERY_CHARS+ characters). Lumo indexes up to $ITEMS_PER_RUN new items per background run. " +
            "Cost: free, on this phone. The bundled ${MODEL_MB} MB model runs locally; each indexed item keeps $BYTES_PER_ITEM bytes, " +
            "and indexing uses a little battery while it runs. Nothing is sent to Google or an AI service."

    const val CLOUD =
        "Lumo never sends text to Google Cloud for embeddings, so they cost nothing. Search mixes notes, messages and " +
            "notifications, and none of them is cleared to leave the phone for this."

    const val ALWAYS_ON =
        "With this switch on or off, the same local model sorts notifications for the Inbox, checks text for private " +
            "details before anything goes to the cloud, and groups what Lumo learns in Mind. Nothing leaves the phone."
}
