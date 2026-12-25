package dev.nativecore.ide

/** Conservative local fallback for the time before project-wide typing is ready. */
internal object StateBindings {
    data class Binding(val component: String, val name: String, val setter: String) {
        val valueProp get() = if (component == "Modal") "visible" else "value"
        val changeProp get() = when (component) {
            "TextInput" -> "onChangeText"
            "Switch" -> "onValueChange"
            else -> "onRequestClose"
        }
        val change get() = if (component == "Modal") "() => $setter(false)" else setter
        val attributes get() = "$valueProp={$name} $changeProp={$change}"
    }

    private val state = Regex("""(?m)^[ \t]*const\s+\[\s*([a-zA-Z_$][\w$]*)\s*,\s*([a-zA-Z_$][\w$]*)\s*]\s*=\s*(?:React\.)?useState\s*(?:<\s*(string|boolean)\s*>)?\s*\(\s*(true\b|false\b|["'])""")
    private val scope = Regex("""(?m)^[ \t]*(?:export\s+(?:default\s+)?)?(?:function\s+[A-Z]\w*|const\s+[A-Z]\w*\s*=\s*(?:\([^)]*\)|\w+)\s*=>)""")
    private val opening = Regex("""<(TextInput|Switch|Modal)\b([^<>]*)$""")
    private val attribute = Regex("""\b(\w+)\s*=\s*\{\s*(\w+)\s*}""")

    fun available(source: String, component: String): List<Binding> {
        val start = scope.findAll(source).lastOrNull()?.range?.first ?: 0
        return state.findAll(source, start).mapNotNull { match ->
            val (name, setter, type, initial) = match.destructured
            val boolean = initial == "true" || initial == "false"
            if (boolean != (component != "TextInput") ||
                type.isNotEmpty() && type != (if (boolean) "boolean" else "string")) null
            else Binding(component, name, setter)
        }.toList().asReversed()
    }

    fun options(before: String, after: String): Map<String, Binding> {
        val tag = opening.find(before.takeLast(1024)) ?: return emptyMap()
        if (before.lastOrNull()?.isWhitespace() != true) return emptyMap()
        val attrs = tag.groupValues[2]
        if (attrs.count { it == '"' } % 2 != 0 || attrs.count { it == '\'' } % 2 != 0 ||
            attrs.count { it == '{' } != attrs.count { it == '}' }) return emptyMap()
        val all = attrs + " " + after.substringBefore('>').substringBefore('<')
        if ("{..." in all) return emptyMap()
        val assigned = attribute.findAll(all).associate { it.groupValues[1] to it.groupValues[2] }
        val result = linkedMapOf<String,Binding>()
        for (binding in available(before,tag.groupValues[1])) {
            val value = binding.valueProp
            val event = binding.changeProp
            if (Regex("""\b$event\s*=""").containsMatchIn(all)) continue
            if (!Regex("""\b$value\s*=""").containsMatchIn(all)) result[binding.attributes] = binding
            else if (assigned[value] == binding.name) result["$event={"+binding.change+"}"] = binding
        }
        return result
    }
}
