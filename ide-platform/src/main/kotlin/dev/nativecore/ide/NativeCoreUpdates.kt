package dev.nativecore.ide

import com.intellij.ide.AppLifecycleListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.util.concurrency.AppExecutorUtil
import java.io.IOException
import java.nio.file.Path

/** One check per IDE session, independent of the lazy project backend. */
class NativeCoreUpdates : AppLifecycleListener {
    private val log = Logger.getInstance(javaClass)
    @Volatile private var child: Process? = null
    private val home = Path.of(PathManager.getHomePath())
    private val base = if (home.parent?.fileName?.toString() == "versions") home.parent.parent else home

    override fun appStarted() {
        val app = ApplicationManager.getApplication()
        if (app.isHeadlessEnvironment || app.isUnitTestMode) return
        AppExecutorUtil.getAppExecutorService().execute {
            try {
                val updater = ProcessBuilder(NativeCorePaths.engine().toString(), "check_for_updates")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start()
                child = updater
                updater.inputStream.bufferedReader().use { input ->
                    var reply = input.readLine() ?: return@execute
                    if (reply.startsWith("available ")) {
                        updater.outputStream.bufferedWriter().use { it.write("download_update\n") }
                        reply = input.readLine() ?: return@execute
                    }
                    val version = Regex("""ready (\d+\.\d+\.\d+)""").matchEntire(reply)?.groupValues?.get(1)
                        ?: return@execute
                    app.invokeLater {
                        ready = "Update v$version ready — Restart to apply"
                        for (project in ProjectManager.getInstance().openProjects) {
                            WindowManager.getInstance().getStatusBar(project)
                                ?.updateWidget(NativeCoreStatusBarWidgetFactory.ID)
                        }
                    }
                }
            } catch (e: IOException) {
                log.info("NativeCore update check unavailable", e)
            } finally {
                child?.destroy()
                child = null
            }
        }
    }

    override fun appWillBeClosed(isRestart: Boolean) {
        child?.destroy()
        if (!restartRequested || isRestart) return
        try {
            val launcher = ProcessBuilder(base.resolve("bin/nativecore-launcher.exe").toString())
            launcher.environment()["NATIVECORE_RESTART_PID"] = ProcessHandle.current().pid().toString()
            launcher.start()
        } catch (e: IOException) {
            log.warn("Reopen NativeCore to apply the staged update", e)
        }
    }

    companion object {
        @JvmStatic @Volatile var ready: String? = null
            private set
        private var restartRequested = false

        @JvmStatic fun restart() {
            restartRequested = true
            ApplicationManager.getApplication().exit()
        }
    }
}
