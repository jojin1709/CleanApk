package com.cleanapk.patcher

import android.app.Application
import coil.Coil
import coil.ImageLoader
import me.zhanghai.android.appiconloader.coil.AppIconFetcher
import me.zhanghai.android.appiconloader.coil.AppIconKeyer

class CleanApkApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Same zero-lag Coil + AppIconLoader setup used by Morphe Manager
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .components {
                    add(AppIconKeyer())
                    add(AppIconFetcher.Factory(96, false, this@CleanApkApplication))
                }
                .crossfade(false)
                .build()
        )
    }
}
