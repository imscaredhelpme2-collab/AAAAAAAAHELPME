package org.example.sipbridge.sms

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/** Runs shell commands (uid 2000) through Shizuku. Used only to swap the SMS role holder. */
object ShizukuShell {
    private const val REQUEST_CODE = 4711

    fun isRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean = runCatching {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun requestPermission() { runCatching { Shizuku.requestPermission(REQUEST_CODE) } }

    /** Blocking. Returns exit code and combined stdout/stderr. */
    fun run(command: String): Pair<Int, String> {
        // Shizuku.newProcess() is private in API 13+, but is still the simplest way to run one command.
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
        ).apply { isAccessible = true }
        val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
        val output = process.inputStream.bufferedReader().readText() + process.errorStream.bufferedReader().readText()
        return process.waitFor() to output
    }
}
