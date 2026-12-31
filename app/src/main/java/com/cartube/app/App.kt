package com.cartube.app

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Format.res = resources
        YouTubeApi.init(this)
    }
}
