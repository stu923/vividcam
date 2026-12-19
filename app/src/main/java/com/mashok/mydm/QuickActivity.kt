package com.mashok.mydm

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/** Share target "MyDM Quick": starts the download in best quality in the background and returns to the app you were in. */
class QuickActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent?.getStringExtra(Intent.EXTRA_TEXT)?.let { Regex("https?://\\S+").find(it)?.value }
        if (url == null) Toast.makeText(this, "No link found", Toast.LENGTH_SHORT).show()
        else { Engine.quick(url); Toast.makeText(this, "MyDM: downloading in the background", Toast.LENGTH_LONG).show() }
        finish()
    }
}
