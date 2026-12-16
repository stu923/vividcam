package com.mashok.vividcam

import android.content.Context
import android.net.Uri

object VideoMaskBuilder {
    const val AVAILABLE = false
    fun build(ctx: Context, uri: Uri, progress: (Int) -> Unit): VideoMasks? = null
}
