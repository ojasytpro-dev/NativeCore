package dev.nativecore.ide

import com.intellij.codeInsight.completion.*
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.util.concurrency.AppExecutorUtil
import nativecore.Json
import java.io.BufferedReader
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

@Service(Service.Level.PROJECT)
class PredictionService(private val project: Project) : Disposable {
    private val started = AtomicBoolean()
    private val busy = AtomicBoolean()
    private val executor = AppExecutorUtil.getAppExecutorService()
    private val socket = Socket()
    @Volatile private var process: Process? = null
    @Volatile private var reader: BufferedReader? = null

    fun start() {
        val root = project.basePath ?: return
        if (!started.compareAndSet(false, true)) return
        executor.execute {
            try {
                val exe = NativeCorePaths.engine().resolveSibling("nativecore-engine.exe")
                if (!Files.isRegularFile(exe) || socket.isClosed) return@execute
                val child = ProcessBuilder(exe.toString(), exe.resolveSibling("models").toString(), root)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start()
                process = child
                if (socket.isClosed) {
                    child.destroy()
                    return@execute
                }
                val secret = UUID.randomUUID().toString()
                child.outputStream.bufferedWriter().use { it.write(secret + "\n") }
                val port = child.inputStream.bufferedReader().use { it.readLine()?.toIntOrNull() }
                    ?: throw IOException("Predictor unavailable")
                socket.connect(InetSocketAddress("127.0.0.1", port), 1000)
                socket.tcpNoDelay = true
                socket.soTimeout = 1000
                socket.getOutputStream().write(secret.toByteArray())
                val input = socket.getInputStream().bufferedReader()
                if (input.readLine() != "ready") throw IOException("Predictor handshake failed")
                // The caller's 15 ms deadline is independent of draining a late reply.
                reader = input
            } catch (e: IOException) {
                if (!socket.isClosed) Logger.getInstance(javaClass).debug(e)
                dispose()
            }
        }
    }

    fun predict(source: String, deadline: Long): Map<String, Double> {
        val input = reader ?: return emptyMap()
        if (!busy.compareAndSet(false, true)) return emptyMap()
        // Never queue stale keystrokes. One round trip supplies both ranking and injection.
        val response = executor.submit(Callable {
            try {
                if (System.nanoTime() >= deadline) return@Callable emptyMap<String, Double>()
                val request = Json.stringify(mapOf("method" to "predict_next", "source" to source, "top_k" to 32))
                socket.getOutputStream().write((request + "\n").toByteArray())
                val result = Json.parse(input.readLine() ?: throw IOException()) as Map<*, *>
                (result["items"] as List<*>).associate {
                    val pair = it as List<*>
                    pair[0] as String to (pair[1] as Number).toDouble()
                }
            } catch (e: IOException) {
                dispose()
                emptyMap()
            } finally {
                busy.set(false)
            }
        })
        return try {
            response.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
        } catch (_: TimeoutException) {
            emptyMap()
        } catch (_: ExecutionException) {
            emptyMap()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            emptyMap()
        }
    }

    override fun dispose() {
        reader = null
        socket.close()
        process?.destroy()
    }
}

private val score = Key.create<Double>("nativecore.symbol.probability")

class NativeCoreCompletionWeigher : CompletionWeigher() {
    override fun weigh(element: LookupElement, location: CompletionLocation): Double =
        element.getUserData(score) ?: 0.0
}

class NativeCoreNeuralCompletionContributor : CompletionContributor(), DumbAware {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        if (parameters.completionType != CompletionType.BASIC ||
            parameters.originalFile.virtualFile?.extension !in setOf("ts", "tsx", "js", "jsx") ||
            ApplicationManager.getApplication().isDispatchThread) return
        val project = parameters.originalFile.project
        if (!TrustedProjects.isProjectTrusted(project)) return
        val service = project.getService(PredictionService::class.java)
        service.start()
        val deadline = System.nanoTime() + 15_000_000L
        val document = parameters.editor.document
        val end = (parameters.offset - result.prefixMatcher.prefix.length).coerceIn(0, document.textLength)
        val source = document.getText(TextRange(maxOf(0, end - 4096), end))
        val predictions = service.predict(source, deadline)
        val preferences = project.getService(CompletionPreferences::class.java).forContext(source)

        // Preserve semantic completion insert handlers, imports, prefix matchers and sorters.
        val seen = mutableSetOf<String>()
        result.runRemainingContributors(parameters) { completion ->
            val item = completion.lookupElement
            // vtsls appends '?' to optional props. Keep the actual LSP item intact.
            val label = item.lookupString.removeSuffix("?")
            seen.add(label)
            item.putUserData(score, preferences.rank(item, label, predictions[label] ?: 0.0))
            result.passResult(completion)
        }
        for ((label, probability) in predictions) {
            if (probability < 0.35 || label in seen) continue
            val item = LookupElementBuilder.create(label).withTypeText("★ NativeCore", true)
            item.putUserData(score, preferences.rank(item, label, probability))
            result.addElement(item)
        }
    }
}
