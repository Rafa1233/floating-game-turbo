package id.floatingturbo

import kotlin.system.exitProcess

class ShizukuShellService : IShizukuShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun enableFreeform(): String {
        return try {
            val r1 = exec("settings", "put", "global", "enable_freeform_support", "1")
            val r2 = exec("settings", "put", "global", "force_resizable_activities", "1")
            if (r1.first == 0 && r2.first == 0) {
                "OK: Freeform OS diaktifkan. Restart HP jika belum berpengaruh."
            } else {
                "ERR: ${r1.second} ${r2.second}".trim()
            }
        } catch (t: Throwable) {
            "ERR: ${t.message}"
        }
    }

    override fun launchFreeform(pkg: String, cls: String): String {
        return try {
            val (code, out) = exec(
                "am", "start",
                "--windowingMode", "5",
                "-n", "$pkg/$cls"
            )
            if (code == 0 && !out.contains("Error:", ignoreCase = true)) {
                "OK:$out"
            } else {
                "ERR:$out"
            }
        } catch (t: Throwable) {
            "ERR:${t.message}"
        }
    }

    private fun exec(vararg cmd: String): Pair<Int, String> {
        val process = ProcessBuilder(*cmd)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText().trim()
        val code = process.waitFor()
        return code to output
    }
}
