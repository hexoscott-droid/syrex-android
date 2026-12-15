package com.meganet.syrex.remote

import android.media.projection.MediaProjection

object RemoteSupportHolder {
    @Volatile var projection: MediaProjection? = null
    @Volatile var active: Boolean = false
}
