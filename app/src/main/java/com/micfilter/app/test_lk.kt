package com.micfilter.app
import io.livekit.android.room.Room
import io.livekit.android.renderer.SurfaceViewRenderer
fun test(room: Room, r: SurfaceViewRenderer) {
    room.initVideoRenderer(r)
}
