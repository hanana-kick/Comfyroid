package com.comfyroid.data

import android.content.Context
import com.comfyroid.data.comfy.ComfyApi

class AppContainer(context: Context) {
    val serverRepository = ServerRepository(context.applicationContext)
    val comfyApi = ComfyApi()
}
