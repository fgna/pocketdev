package de.fgna.pocketdev.project

/** One app of a project. [path] is null if it has several APKs and none of them is the obvious one. */
data class ApkApp(val module: String, val name: String, val path: String?)

/** A repository may contain several apps, each in a Gradle module of its own. */
object ApkApps {
    private const val OUTPUT = "/build/outputs/apk/"
    private const val INSTRUMENTATION = "/build/outputs/apk/androidTest/"

    /** The folder of the module that an APK belongs to. The project folder itself is ".". */
    fun module(path: String): String {
        val rooted = "/" + path.removePrefix("./")
        val folder = if (OUTPUT in rooted) rooted.substringBefore(OUTPUT) else rooted.substringBeforeLast('/')
        return folder.removePrefix("/").ifEmpty { "." }
    }

    private fun variant(path: String) = "/$path".substringAfter(OUTPUT, "").substringBeforeLast('/', "")

    /** Test helpers are no apps, unless there is nothing else. */
    fun withoutTests(paths: Collection<String>): List<String> =
        paths.filterNot { INSTRUMENTATION in "/$it" }.ifEmpty { paths.toList() }

    /** [configured] is the APK chosen for the project. Other apps use the same variant, such as debug. */
    fun of(paths: Collection<String>, configured: String, projectName: String): List<ApkApp> {
        val known = withoutTests(paths).let { if (configured.isBlank() || configured in it) it else it + configured }
        val modules = known.groupBy(::module).toSortedMap()
        val names = modules.keys.associateWith { name(it, projectName) }
        return modules.map { (module, candidates) ->
            val path = candidates.singleOrNull() ?: configured.takeIf { it in candidates }
                ?: candidates.singleOrNull { configured.isNotBlank() && variant(it) == variant(configured) }
            val name = names.getValue(module)
            ApkApp(module, if (names.values.count { it.equals(name, ignoreCase = true) } > 1) module else name, path)
        }
    }

    /** Most main apps are in a folder that is just called app, which says nothing. */
    fun name(module: String, projectName: String): String {
        val folders = module.split('/').filterNot { it == "." }
        val own = folders.dropLastWhile { it == "app" || it == "android" }.lastOrNull() ?: return projectName
        return own.replaceFirstChar { it.uppercase() }
    }
}
