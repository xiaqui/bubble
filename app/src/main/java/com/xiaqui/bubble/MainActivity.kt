package com.xiaqui.bubble

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {
            text = "Bubble Overlay"
            textSize = 28f
            gravity = android.view.Gravity.CENTER
        })
    }
}
