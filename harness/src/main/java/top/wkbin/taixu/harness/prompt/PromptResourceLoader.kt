package top.wkbin.taixu.harness.prompt

import java.util.concurrent.ConcurrentHashMap

/**
 * Loads classpath prompt templates from `src/main/resources/prompts/...` so both
 * Android runtime and pure-JVM unit tests share the exact same externalized text.
 */
internal object PromptResourceLoader {
    private val cache = ConcurrentHashMap<String, String>()
    private val placeholder = Regex("\\{\\{([A-Z][A-Z0-9_]*)\\}\\}")

    fun read(path: String): String =
        cache.computeIfAbsent(path) {
            val stream = PromptResourceLoader::class.java.classLoader?.getResourceAsStream(path)
                ?: error("Prompt resource not found: $path")
            stream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
        }

    fun render(path: String, variables: Map<String, String> = emptyMap()): String {
        val template = read(path)
        val required = placeholder.findAll(template).map { it.groupValues[1] }.toSet()
        val missing = required - variables.keys
        check(missing.isEmpty()) {
            "Prompt resource $path is missing variables: ${missing.sorted().joinToString()}"
        }
        return required.fold(template) { rendered, name ->
            rendered.replace("{{$name}}", variables.getValue(name))
        }.trim()
    }
}
