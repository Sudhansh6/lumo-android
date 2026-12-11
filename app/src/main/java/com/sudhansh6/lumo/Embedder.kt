package com.sudhansh6.lumo

import android.content.Context
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.text.textembedder.TextEmbedder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface Embedder {
    suspend fun embed(text: String): FloatArray
    fun close() = Unit
}

/** MediaPipe Tasks Text Embedder backed by Google's Universal Sentence Encoder model asset. */
class OnDeviceEmbedder(context: Context) : Embedder {
    private val engine = try {
        TextEmbedder.createFromOptions(
            context.applicationContext,
            TextEmbedder.TextEmbedderOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("universal_sentence_encoder.tflite").build())
                .setL2Normalize(true)
                .build()
        )
    } catch (failure: LinkageError) {
        // Let search fall back to its lexical results on devices without a compatible JNI library.
        throw IllegalStateException("On-device search model unavailable", failure)
    }

    override suspend fun embed(text: String): FloatArray = withContext(Dispatchers.Default) {
        engine.embed(text.take(4_000)).embeddingResult().embeddings().first().floatEmbedding()
    }

    override fun close() = engine.close()
}

