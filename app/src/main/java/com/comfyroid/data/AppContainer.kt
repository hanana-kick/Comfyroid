package com.comfyroid.data

import android.content.Context
import com.comfyroid.data.comfy.ComfyApi

class AppContainer(context: Context) {
    val workflows = AppWorkflowStore(context)
    val serverRepository = ServerRepository(context.applicationContext, workflows)
    val comfyApi = ComfyApi()
}
