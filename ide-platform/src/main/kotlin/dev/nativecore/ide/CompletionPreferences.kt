package dev.nativecore.ide

import com.intellij.codeInsight.lookup.*
import com.intellij.openapi.components.*
import com.intellij.openapi.util.Key
import java.security.MessageDigest
import java.util.Base64

private val choice = Key.create<String>("nativecore.acceptedChoice")
private val identifier = Regex("[A-Za-z_$][A-Za-z0-9_$]{0,63}")
private val contextTokens = Regex("""[A-Za-z0-9_$]+|[^\s]""")
private val openingTag = Regex("""<([A-Z][\w.]+)\s[^<>]*$""")

// Keep a rolling history in the IDE's project cache. Never serialize source or labels.
@Service(Service.Level.PROJECT)
@State(name = "NativeCoreCompletionPreferences", storages = [Storage(StoragePathMacros.CACHE_FILE)])
class CompletionPreferences : PersistentStateComponent<CompletionPreferences.History> {
    class History(var choices: List<String> = emptyList())
    @Volatile private var history = History()

    override fun getState() = history
    override fun loadState(state: History) { history = History(state.choices.takeLast(512)) }

    fun accepted(item: LookupElement) {
        val key = item.getUserData(choice) ?: return
        history = History(history.choices.takeLast(511) + key)
    }

    fun forContext(source: String): Ranking {
        val suffix = source.takeLast(256)
        val context = openingTag.find(suffix)?.let { "props:" + it.groupValues[1] }
            ?: contextTokens.findAll(suffix).map { it.value }.toList().takeLast(2).joinToString(" ")
        return Ranking(context, history.choices)
    }

    class Ranking(private val context: String, choices: List<String>) {
        private val digest = MessageDigest.getInstance("SHA-256")
        private val weights = mutableMapOf<String, Double>()
        init {
            // Halve the contribution of a choice every 64 subsequent acceptances.
            var weight = 1.0
            for (key in choices.asReversed()) {
                weights[key] = (weights[key] ?: 0.0) + weight
                weight *= 0.989228013
            }
        }

        fun rank(item: LookupElement, label: String, probability: Double): Double {
            if (context.isEmpty() || !identifier.matches(label)) return probability
            val bytes = digest.digest((context + "\n" + label).toByteArray())
            val key = Base64.getEncoder().encodeToString(bytes.copyOf(16))
            item.putUserData(choice, key)
            val frequency = weights[key] ?: return probability
            return probability + 0.8 * frequency / (1.0 + frequency)
        }
    }
}

class AcceptedCompletionListener : LookupManagerListener {
    override fun activeLookupChanged(oldLookup: Lookup?, newLookup: Lookup?) {
        newLookup?.addLookupListener(object : LookupListener {
            override fun itemSelected(event: LookupEvent) {
                val item = event.item ?: return
                if (item.getUserData(choice) != null)
                    event.lookup.project.getService(CompletionPreferences::class.java).accepted(item)
            }
        })
    }
}
