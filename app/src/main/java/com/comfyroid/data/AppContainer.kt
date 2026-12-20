package com.comfyroid.data

import android.content.Context
import com.comfyroid.data.comfy.ComfyApi

class AppContainer(context: Context) {
    val comfyApi = ComfyApi()
    val workflows = AppWorkflowStore(comfyApi)
    val serverRepository = ServerRepository(context.applicationContext)
}
