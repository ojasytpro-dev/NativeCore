package dev.nativecore.ide

import com.intellij.ide.AppLifecycleListener
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.util.concurrency.AppExecutorUtil
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

/** Checks GitHub Releases for OTA patches at startup and on manual check, then hands off to nativecore-launcher. */
class NativeCoreUpdates : AppLifecycleListener {
    private val home = Path.of(PathManager.getHomePath())
    private val base = if (home.parent?.fileName?.toString() == "versions") home.parent.parent else home

    override fun appStarted() {
        val app = ApplicationManager.getApplication()
        if (app.isHeadlessEnvironment || app.isUnitTestMode) return
        checkNow(null, manual = false)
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
        private val log = Logger.getInstance(NativeCoreUpdates::class.java)
        private val inFlight = AtomicBoolean(false)
        @Volatile private var child: Process? = null
        @Volatile private var readyVersion: String? = null
        @Volatile private var notifiedVersion: String? = null
        private var restartRequested = false

        @JvmStatic @Volatile var ready: String? = null
            private set

        @JvmStatic @Volatile var downloading: String? = null
            private set

        @JvmStatic @JvmOverloads fun checkNow(project: Project? = null, manual: Boolean = true) {
            val app = ApplicationManager.getApplication() ?: return
            if (app.isHeadlessEnvironment || app.isUnitTestMode) return

            readyVersion?.let { version ->
                if (manual) showReadyNotification(project, version)
                return
            }

            if (!inFlight.compareAndSet(false, true)) {
                if (manual) {
                    val active = downloading
                    val message = if (active != null) "Downloading NativeCore v$active in background..."
                        else "Checking GitHub Releases for NativeCore updates..."
                    notify(project, "NativeCore Updates", message, NotificationType.INFORMATION)
                }
                return
            }

            AppExecutorUtil.getAppExecutorService().execute {
                try {
                    val updater = ProcessBuilder(NativeCorePaths.engine().toString(), "check_for_updates")
                        .redirectError(ProcessBuilder.Redirect.PIPE).start()
                    child = updater
                    var stagedVersion: String? = null
                    updater.inputStream.bufferedReader().use { input ->
                        var reply = input.readLine()
                        if (reply != null && reply.startsWith("available ")) {
                            val available = reply.removePrefix("available ").trim()
                            updateStatusBar(downloadingVersion = available, readyText = null)
                            if (manual) {
                                notify(project, "NativeCore Update Available",
                                    "Downloading NativeCore v$available in background...", NotificationType.INFORMATION)
                            }
                            updater.outputStream.bufferedWriter().use { it.write("download_update\n") }
                            reply = input.readLine()
                        }
                        if (reply != null) {
                            stagedVersion = Regex("""ready (\d+\.\d+\.\d+)""").matchEntire(reply.trim())?.groupValues?.get(1)
                        }
                    }
                    val stderr = updater.errorStream.bufferedReader().use { it.readText().trim() }
                    val exitCode = updater.waitFor()
                    val readyVer = stagedVersion
                    if (readyVer != null) {
                        readyVersion = readyVer
                        updateStatusBar(downloadingVersion = null, readyText = "Update v$readyVer ready — Restart to apply")
                        if (manual || notifiedVersion != readyVer) {
                            notifiedVersion = readyVer
                            showReadyNotification(project, readyVer)
                        }
                    } else {
                        updateStatusBar(downloadingVersion = null, readyText = null)
                        if (exitCode != 0) {
                            log.warn("NativeCore update check exited with $exitCode: $stderr")
                            if (manual) {
                                val detail = if (stderr.isNotEmpty()) stderr else "Exit code $exitCode"
                                notify(project, "NativeCore Update Failed", detail, NotificationType.WARNING)
                            }
                        } else if (manual) {
                            val current = ApplicationInfo.getInstance().fullVersion
                            notify(project, "NativeCore is Up to Date",
                                "You are running NativeCore v$current.", NotificationType.INFORMATION)
                        }
                    }
                } catch (e: Exception) {
                    updateStatusBar(downloadingVersion = null, readyText = null)
                    log.info("NativeCore update check unavailable", e)
                    if (manual) {
                        notify(project, "NativeCore Update Unavailable",
                            e.message ?: "Unable to reach GitHub Releases.", NotificationType.WARNING)
                    }
                } finally {
                    child?.destroy()
                    child = null
                    inFlight.set(false)
                }
            }
        }

        private fun updateStatusBar(downloadingVersion: String?, readyText: String?) {
            val app = ApplicationManager.getApplication() ?: return
            app.invokeLater {
                downloading = downloadingVersion
                ready = readyText
                for (project in ProjectManager.getInstance().openProjects) {
                    WindowManager.getInstance().getStatusBar(project)
                        ?.updateWidget(NativeCoreStatusBarWidgetFactory.ID)
                }
            }
        }

        private fun notify(project: Project?, title: String, content: String, type: NotificationType) {
            val app = ApplicationManager.getApplication() ?: return
            app.invokeLater {
                val target = project?.takeUnless { it.isDisposed }
                    ?: ProjectManager.getInstance().openProjects.firstOrNull { !it.isDisposed }
                NotificationGroupManager.getInstance().getNotificationGroup("NativeCore")
                    .createNotification(title, content, type)
                    .notify(target)
            }
        }

        private fun showReadyNotification(project: Project?, version: String) {
            val app = ApplicationManager.getApplication() ?: return
            app.invokeLater {
                val target = project?.takeUnless { it.isDisposed }
                    ?: ProjectManager.getInstance().openProjects.firstOrNull { !it.isDisposed }
                NotificationGroupManager.getInstance().getNotificationGroup("NativeCore")
                    .createNotification("NativeCore v$version Ready",
                        "Update v$version has been downloaded and staged. Restart NativeCore to apply.",
                        NotificationType.INFORMATION)
                    .addAction(NotificationAction.createSimpleExpiring("Restart to Apply") { restart() })
                    .notify(target)
            }
        }

        @JvmStatic fun restart() {
            restartRequested = true
            ApplicationManager.getApplication().exit()
        }
    }
}
