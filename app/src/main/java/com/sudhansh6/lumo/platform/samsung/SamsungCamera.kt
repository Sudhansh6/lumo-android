package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import android.provider.MediaStore

/**
 * PLAT-1: Samsung's camera keeps the Galaxy S9's full pipeline (its HDR and scene processing, Live
 * focus, Pro, super slow-mo, 4K60). Every Lumo photo entry opens it, Lumo's own CameraX capture is only
 * the quick 1080p30 video note (which offers "Samsung camera" for full quality), and the packages its
 * features need are never disabled (SamsungCameraTest checks docs/debloat/DEBLOAT.md).
 */
internal object SamsungCamera {
    const val PACKAGE = "com.sec.android.app.camera"

    /** The camera and what its modes, filters, editing and viewing depend on on One UI 2 (Android 10). */
    val PROTECTED = listOf(
        PACKAGE,
        "com.samsung.android.provider.filterprovider",
        "com.samsung.android.bixbyvision.framework",
        "com.samsung.android.visionintelligence",
        "com.samsung.android.aremoji",
        "com.samsung.android.app.camera.sticker.facearavatar.preload",
        "com.samsung.android.livestickers",
        "com.sec.android.mimage.photoretouching",
        "com.sec.android.gallery3d",
        "com.samsung.android.camerasdkservice"
    )

    /** The still camera: Samsung's when installed, else whatever handles the standard intent. */
    fun still(context: Context): Intent {
        val samsung = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).setPackage(PACKAGE)
        return if (samsung.resolveActivity(context.packageManager) != null) samsung else Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
    }
}
