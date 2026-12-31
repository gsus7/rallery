package com.winegrower.rallery

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import com.winegrower.rallery.core.MediaThumbFetcher
import com.winegrower.rallery.core.SafePictureFetcher
import com.winegrower.rallery.editor.TextFont

class RalleryApplication : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        TextFont.assets = assets
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components {
            add(MediaThumbFetcher.Factory())
            add(SafePictureFetcher.Factory())
            add(VideoFrameDecoder.Factory())
        }
        .crossfade(true)
        .build()
}
