package com.sift.clean

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CleanLog {
    private var file: File? = null
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    fun init(context: Context) {
        if (file == null) file = File(context.getExternalFilesDir(null), "clean.log")
    }

    @Synchronized
    fun add(line: String) {
        file?.appendText("[${fmt.format(Date())}] $line\n")
    }

    @Synchronized
    fun read(maxChars: Int = 20000): String {
        val f = file ?: return "(log not ready)"
        if (!f.exists()) return "(log empty)"
        val t = f.readText()
        return if (t.length > maxChars) t.takeLast(maxChars) else t
    }

    @Synchronized
    fun clear() {
        file?.writeText("")
    }
}
