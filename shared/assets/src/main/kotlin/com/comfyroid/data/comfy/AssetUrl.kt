package com.comfyroid.data.comfy

import com.comfyroid.data.Server
import okhttp3.HttpUrl.Companion.toHttpUrl

fun ComfyImage.assetPath(original: Boolean = false): String = when {
    !original && extension == "song" -> "/comfyroid/song"
    type == "archive" -> "/comfyroid/archive"
    else -> "/view"
}

fun imageUrl(server: Server, image: ComfyImage, original: Boolean = false): String {
    val base = server.baseUrl.trimEnd('/')
    if (image.assetId != null && (original || image.extension != "song")) {
        return "$base/api/assets".toHttpUrl().newBuilder()
            .addPathSegment(requireNotNull(image.assetId)).addPathSegment("content").build().toString()
    }
    return (base + image.assetPath(original)).toHttpUrl().newBuilder()
        .addQueryParameter("filename", image.filename)
        .addQueryParameter("subfolder", image.subfolder)
        .addQueryParameter("type", image.type)
        .build().toString()
}
