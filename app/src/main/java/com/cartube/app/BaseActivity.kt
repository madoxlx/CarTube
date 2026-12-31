package com.cartube.app

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

open class BaseActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Format.res = resources
    }

    override fun onResume() {
        super.onResume()
        Format.res = resources
    }
}
