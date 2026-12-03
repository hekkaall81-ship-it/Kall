package com.glassrec.app

import android.content.Context

/** Pengaturan pengguna, disimpan di SharedPreferences. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("glassrec", Context.MODE_PRIVATE)

    /** Skala resolusi dalam persen: 100, 75, 50. */
    var scale: Int
        get() = sp.getInt("scale", 100)
        set(v) = sp.edit().putInt("scale", v).apply()

    var fps: Int
        get() = sp.getInt("fps", 30)
        set(v) = sp.edit().putInt("fps", v).apply()

    var bitrateMbps: Int
        get() = sp.getInt("bitrate", 8)
        set(v) = sp.edit().putInt("bitrate", v).apply()

    var audioMode: AudioMode
        get() = runCatching { AudioMode.valueOf(sp.getString("audio", null) ?: "") }
            .getOrDefault(AudioMode.INTERNAL)
        set(v) = sp.edit().putString("audio", v.name).apply()

    var overlay: Boolean
        get() = sp.getBoolean("overlay", true)
        set(v) = sp.edit().putBoolean("overlay", v).apply()

    var facecam: Boolean
        get() = sp.getBoolean("facecam", false)
        set(v) = sp.edit().putBoolean("facecam", v).apply()
}
