package com.mashok.vividcam

import android.content.Context
import android.net.Uri

object VideoMaskBuilder {
    const val AVAILABLE = false
    fun build(ctx: Context, uri: Uri, forcedStride: Int = 0, progress: (Int) -> Unit): VideoMasks? = null
}
