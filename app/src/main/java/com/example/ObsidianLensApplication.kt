package com.example

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.obsidianlens.core.design.ObsidianImagePipeline

class ObsidianLensApplication : Application(), SingletonImageLoader.Factory {

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ObsidianImagePipeline.createImageLoader(context) {
            add(VaultEncryptedCoilFetcher.Factory())
        }
    }
}
