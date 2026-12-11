package com.mashok.vividcam

import android.content.Context
import android.graphics.Bitmap

/** Lite build: no AI models included. */
object Segmenter {
    fun run(ctx: Context, src: Bitmap): Masks? = null
}
