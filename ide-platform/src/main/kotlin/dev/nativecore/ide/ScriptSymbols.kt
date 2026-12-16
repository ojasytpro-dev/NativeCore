package dev.nativecore.ide

import com.intellij.navigation.ChooseByNameContributor
import com.intellij.navigation.ItemPresentation
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.redhat.devtools.lsp4ij.LanguageServerManager
import nativecore.Json
import org.eclipse.lsp4j.*
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

internal data class Symbol(val label: String, val uri: String, val line: Int, val column: Int, val end: Int = line, val detail: String = "")

@Service(Service.Level.PROJECT)
internal class SymbolCache {
    @Volatile var index = emptyMap<String, List<Symbol>>()
        private set
    @Volatile var libraries = ""
        private set
    private val files = java.util.concurrent.ConcurrentHashMap<String, List<Symbol>>()

    fun enclosing(uri: String?, line: Int): String {
        val symbol = uri?.let { files[it] }?.lastOrNull { line in it.line..it.end } ?: return ""
        return symbol.label + " " + symbol.detail.take(128)
    }
    private var workspace = emptyList<Symbol>()
    private var lastRefresh = 0L
    private val revisions = mutableMapOf<String, Long>()

    @Synchronized private fun publish(uri: String?, values: List<Symbol>, revision: Long) {
        if (uri == null) {
            if (lastRefresh != revision) return
            workspace = values
        } else {
            if (revisions[uri] != revision) return
            files[uri] = values
        }
        index = (workspace.filterNot { files.containsKey(it.uri) } + files.values.flatten())
            .distinct().groupBy { it.label }
    }

    fun update(project: Project, file: VirtualFile) {
        if (!file.isInLocalFileSystem) return
        val uri = file.toNioPath().toUri().toASCIIString()
        val revision = System.nanoTime()
        val scan = synchronized(this) {
            revisions[uri] = revision
            (lastRefresh == 0L || revision - lastRefresh > 30_000_000_000L).also {
                if (it) lastRefresh = revision
            }
        }
        ApplicationManager.getApplication().executeOnPooledThread {
            if (project.isDisposed) return@executeOnPooledThread
            if (scan) libraries = dependencies(project)
            LanguageServerManager.getInstance(project).getLanguageServer("nativecore.typescript", file)
                .thenAccept { item ->
                    val server = item?.server ?: return@thenAccept
                    server.textDocumentService.documentSymbol(DocumentSymbolParams(TextDocumentIdentifier(uri)))
                        .thenAcceptAsync { result ->
                            val symbols = mutableListOf<Symbol>()
                            fun collect(node: DocumentSymbol) {
                                val p = node.selectionRange.start
                                symbols.add(Symbol(node.name, uri, p.line, p.character, node.range.end.line, node.detail.orEmpty()))
                                node.children?.forEach(::collect)
                            }
                            result.orEmpty().forEach { entry ->
                                entry.right?.let(::collect)
                                entry.left?.let { s ->
                                    val p = s.location.range.start
                                    symbols.add(Symbol(s.name, uri, p.line, p.character))
                                }
                            }
                            publish(uri, symbols, revision)
                        }
                    if (scan) server.workspaceService.symbol(WorkspaceSymbolParams("")).thenAcceptAsync { result ->
                        val symbols = mutableListOf<Symbol>()
                        fun collect(name: String, location: Location) {
                            if (!location.uri.startsWith("file:") || "/node_modules/" in location.uri) return
                            val p = location.range.start
                            symbols.add(Symbol(name, location.uri, p.line, p.character))
                        }
                        result?.left?.forEach { collect(it.name, it.location) }
                        result?.right?.forEach { s -> s.location.left?.let { collect(s.name, it) } }
                        publish(null, symbols, revision)
                    }
                }
        }
    }

    private fun dependencies(project: Project) = runCatching {
        val path = Path.of(project.basePath!!, "package.json")
        if (Files.size(path) > 1048576) return@runCatching ""
        val pkg = Json.parse(Files.readString(path)) as Map<*, *>
        (pkg["dependencies"] as? Map<*, *>)?.entries.orEmpty()
            .filter { it.key.toString() in setOf("react-native","react","expo","expo-router","nativewind",
                "zustand","@reduxjs/toolkit","@react-navigation/native") }
            .joinToString(" ") { it.key.toString()+"@"+it.value }
    }.getOrDefault("")
}

class ScriptSymbols : ChooseByNameContributor {
    override fun getNames(project: Project, includeNonProjectItems: Boolean) =
        project.getService(SymbolCache::class.java).index.keys.toTypedArray()
    override fun getItemsByName(name: String, pattern: String, project: Project, includeNonProjectItems: Boolean) =
        project.getService(SymbolCache::class.java).index[name].orEmpty().map { entry ->
            object : NavigationItem, ItemPresentation {
                override fun getName() = entry.label
                override fun getPresentation(): ItemPresentation = this
                override fun getPresentableText() = entry.label
                override fun getLocationString() = entry.uri.substringAfterLast('/')
                override fun getIcon(unused: Boolean) = null
                override fun canNavigate() = !project.isDisposed
                override fun canNavigateToSource() = canNavigate()
                override fun navigate(requestFocus: Boolean) {
                    val file = LocalFileSystem.getInstance().findFileByNioFile(Path.of(URI(entry.uri))) ?: return
                    OpenFileDescriptor(project, file, entry.line, entry.column).navigate(requestFocus)
                }
            }
        }.toTypedArray<NavigationItem>()
}
