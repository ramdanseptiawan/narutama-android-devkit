package id.narutama.devkit.core.editor

import java.io.File

enum class IndexedSymbolKind(val badge: String) {
    CLASS("CLS"),
    INTERFACE("INT"),
    OBJECT("OBJ"),
    FUNCTION("FUN"),
    PROPERTY("VAL"),
    RESOURCE("RES"),
    CATALOG_LIB("LIB"),
    CATALOG_PLUGIN("PLG")
}

data class IndexedSymbol(
    val name: String,
    val qualifiedName: String,
    val kind: IndexedSymbolKind,
    val relativePath: String,
    val line: Int,
    val detail: String = ""
)

data class VersionCatalogEntry(
    val section: String,
    val alias: String,
    val kotlinAccessor: String,
    val coordinate: String,
    val versionRef: String?,
    val resolvedVersion: String?,
    val line: Int
)

/**
 * Parses `gradle/libs.versions.toml` into structured Version Catalog entries
 * for quick inspection and `libs.*` autocomplete (prd.md IDE-08).
 */
object VersionCatalogInspector {
    private val sectionRegex = Regex("""^\s*\[([a-zA-Z0-9_-]+)\]\s*$""")
    private val kvRegex = Regex("""^\s*([a-zA-Z0-9_.-]+)\s*=\s*(.+?)\s*$""")
    private val quotedStringRegex = Regex("""^"([^"]*)"$""")
    private val moduleAttrRegex = Regex("""module\s*=\s*"([^"]+)"""")
    private val groupAttrRegex = Regex("""group\s*=\s*"([^"]+)"""")
    private val nameAttrRegex = Regex("""name\s*=\s*"([^"]+)"""")
    private val idAttrRegex = Regex("""id\s*=\s*"([^"]+)"""")
    private val versionRefAttrRegex = Regex("""version\.ref\s*=\s*"([^"]+)"""")
    private val versionDirectAttrRegex = Regex("""(?:^|[,\s{])version\s*=\s*"([^"]+)"""")

    fun parse(tomlContent: String): List<VersionCatalogEntry> {
        val versions = LinkedHashMap<String, String>()
        val rawEntries = mutableListOf<Triple<String, String, Pair<String, Int>>>()
        var currentSection = ""

        tomlContent.lines().forEachIndexed { idx, rawLine ->
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) return@forEachIndexed
            val sec = sectionRegex.matchEntire(line)
            if (sec != null) {
                currentSection = sec.groupValues[1].lowercase()
                return@forEachIndexed
            }
            val kv = kvRegex.matchEntire(line) ?: return@forEachIndexed
            val key = kv.groupValues[1]
            val value = kv.groupValues[2]
            if (currentSection == "versions") {
                val ver = quotedStringRegex.matchEntire(value)?.groupValues?.get(1) ?: value.trim('"')
                versions[key] = ver
            } else if (currentSection == "libraries" || currentSection == "plugins") {
                rawEntries += Triple(currentSection, key, value to (idx + 1))
            }
        }

        return rawEntries.map { (section, alias, pair) ->
            val (value, lineNumber) = pair
            val accessor = buildString {
                append(if (section == "plugins") "libs.plugins." else "libs.")
                append(alias.replace('-', '.').replace('_', '.'))
            }
            val versionRef = versionRefAttrRegex.find(value)?.groupValues?.get(1)
            val directVersion = versionDirectAttrRegex.find(value)?.groupValues?.get(1)
            val resolvedVersion = versionRef?.let { versions[it] } ?: directVersion
            val coordinate = when (section) {
                "plugins" -> idAttrRegex.find(value)?.groupValues?.get(1)
                    ?: quotedStringRegex.matchEntire(value)?.groupValues?.get(1)
                    ?: value
                else -> {
                    moduleAttrRegex.find(value)?.groupValues?.get(1)
                        ?: run {
                            val grp = groupAttrRegex.find(value)?.groupValues?.get(1)
                            val nm = nameAttrRegex.find(value)?.groupValues?.get(1)
                            if (grp != null && nm != null) "$grp:$nm" else value.trim('"')
                        }
                }
            }
            VersionCatalogEntry(
                section = section,
                alias = alias,
                kotlinAccessor = accessor,
                coordinate = coordinate,
                versionRef = versionRef,
                resolvedVersion = resolvedVersion,
                line = lineNumber
            )
        }
    }
}

/**
 * Tier 1 Zero-JVM Project-Wide Symbol Index (prd.md IDE-08; architecture.md §8.2).
 * Indexes Kotlin/Java declarations, Android `R.*` XML/drawable resources, and `libs.versions.toml`
 * keys for instant `< 50 ms` Go-to-Definition, Go-to-Symbol, and completion on all devices.
 */
class ProjectSymbolIndex {
    @Volatile
    private var indexedSymbols: List<IndexedSymbol> = emptyList()

    @Volatile
    private var catalogEntries: List<VersionCatalogEntry> = emptyList()

    val symbols: List<IndexedSymbol> get() = indexedSymbols
    val versionCatalog: List<VersionCatalogEntry> get() = catalogEntries

    fun indexWorkspace(projectRoot: File): List<IndexedSymbol> {
        if (!projectRoot.isDirectory) {
            indexedSymbols = emptyList()
            catalogEntries = emptyList()
            return emptyList()
        }
        val collected = ArrayList<IndexedSymbol>(256)
        val parsedCatalog = ArrayList<VersionCatalogEntry>()
        val rootPath = projectRoot.canonicalFile.toPath()

        projectRoot.walkTopDown()
            .onEnter { dir ->
                val name = dir.name
                name !in IGNORED_DIRS && !name.startsWith(".")
            }
            .filter { it.isFile && it.length() <= MAX_INDEX_FILE_BYTES }
            .forEach { file ->
                val relPath = runCatching {
                    rootPath.relativize(file.canonicalFile.toPath()).toString().replace('\\', '/')
                }.getOrNull() ?: return@forEach

                when {
                    relPath.endsWith(".kt") || relPath.endsWith(".java") -> {
                        val content = runCatching { file.readText() }.getOrNull() ?: return@forEach
                        collected += indexSourceFile(relPath, content)
                    }
                    relPath.endsWith("libs.versions.toml") -> {
                        val content = runCatching { file.readText() }.getOrNull() ?: return@forEach
                        val entries = VersionCatalogInspector.parse(content)
                        parsedCatalog += entries
                        entries.forEach { e ->
                            collected += IndexedSymbol(
                                name = e.kotlinAccessor,
                                qualifiedName = e.coordinate,
                                kind = if (e.section == "plugins") IndexedSymbolKind.CATALOG_PLUGIN else IndexedSymbolKind.CATALOG_LIB,
                                relativePath = relPath,
                                line = e.line,
                                detail = e.resolvedVersion?.let { "${e.coordinate}:$it" } ?: e.coordinate
                            )
                        }
                    }
                    relPath.contains("/res/values") && relPath.endsWith(".xml") -> {
                        val content = runCatching { file.readText() }.getOrNull() ?: return@forEach
                        collected += indexXmlValues(relPath, content)
                    }
                    relPath.contains("/res/drawable") && (relPath.endsWith(".xml") || relPath.endsWith(".png") || relPath.endsWith(".webp")) -> {
                        val baseName = file.nameWithoutExtension
                        collected += IndexedSymbol(
                            name = "R.drawable.$baseName",
                            qualifiedName = "R.drawable.$baseName",
                            kind = IndexedSymbolKind.RESOURCE,
                            relativePath = relPath,
                            line = 1,
                            detail = "Drawable resource"
                        )
                    }
                    relPath.contains("/res/layout") && relPath.endsWith(".xml") -> {
                        val baseName = file.nameWithoutExtension
                        collected += IndexedSymbol(
                            name = "R.layout.$baseName",
                            qualifiedName = "R.layout.$baseName",
                            kind = IndexedSymbolKind.RESOURCE,
                            relativePath = relPath,
                            line = 1,
                            detail = "Layout resource"
                        )
                    }
                }
            }

        indexedSymbols = collected
        catalogEntries = parsedCatalog
        return collected
    }

    fun indexInMemory(filesByRelativePath: Map<String, String>): List<IndexedSymbol> {
        val collected = ArrayList<IndexedSymbol>()
        val parsedCatalog = ArrayList<VersionCatalogEntry>()
        filesByRelativePath.forEach { (relPath, content) ->
            when {
                relPath.endsWith(".kt") || relPath.endsWith(".java") -> collected += indexSourceFile(relPath, content)
                relPath.endsWith("libs.versions.toml") -> {
                    val entries = VersionCatalogInspector.parse(content)
                    parsedCatalog += entries
                    entries.forEach { e ->
                        collected += IndexedSymbol(
                            name = e.kotlinAccessor,
                            qualifiedName = e.coordinate,
                            kind = if (e.section == "plugins") IndexedSymbolKind.CATALOG_PLUGIN else IndexedSymbolKind.CATALOG_LIB,
                            relativePath = relPath,
                            line = e.line,
                            detail = e.resolvedVersion?.let { "${e.coordinate}:$it" } ?: e.coordinate
                        )
                    }
                }
                relPath.contains("/res/values") && relPath.endsWith(".xml") -> collected += indexXmlValues(relPath, content)
            }
        }
        indexedSymbols = collected
        catalogEntries = parsedCatalog
        return collected
    }

    fun resolveDefinition(identifier: String): List<IndexedSymbol> {
        val clean = identifier.trim()
        if (clean.isEmpty()) return emptyList()
        return indexedSymbols.filter {
            it.name == clean || it.qualifiedName == clean || it.name.endsWith(".$clean")
        }
    }

    fun search(query: String, limit: Int = 50): List<IndexedSymbol> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return indexedSymbols.take(limit)
        return indexedSymbols
            .filter { it.name.lowercase().contains(q) || it.qualifiedName.lowercase().contains(q) }
            .sortedBy {
                when {
                    it.name.equals(q, ignoreCase = true) -> 0
                    it.name.startsWith(q, ignoreCase = true) -> 1
                    else -> 2
                }
            }
            .take(limit)
    }

    fun complete(prefix: String, limit: Int = 25): List<IndexedSymbol> {
        val p = prefix.trim()
        if (p.isEmpty()) return emptyList()
        return indexedSymbols
            .filter { it.name.startsWith(p, ignoreCase = true) }
            .take(limit)
    }

    companion object {
        private const val MAX_INDEX_FILE_BYTES = 512L * 1024L
        private val IGNORED_DIRS = setOf("build", ".gradle", ".git", ".idea", "node_modules", "bin", "out")

        private val packageRegex = Regex("""^\s*package\s+([a-zA-Z0-9_.]+)""")
        private val declRegex = Regex(
            """^\s*(?:@[A-Za-z0-9_]+(?:\([^)]*\))?\s+)*(?:(?:public|private|protected|internal|open|abstract|sealed|data|value|enum|annotation|override|suspend|inline|final|static|tailrec|operator|infix|const)\s+)*(class|interface|object|fun|val|var|typealias)\s+(?:<[^>]+>\s+)?([A-Za-z_][A-Za-z0-9_]*)"""
        )
        private val xmlResRegex = Regex("""<(string|color|dimen|style|bool|integer)\s+name="([^"]+)"""")

        fun indexSourceFile(relativePath: String, content: String): List<IndexedSymbol> {
            val out = ArrayList<IndexedSymbol>()
            var pkg = ""
            content.lines().forEachIndexed { idx, line ->
                if (pkg.isEmpty()) {
                    packageRegex.find(line)?.let { pkg = it.groupValues[1] }
                }
                val match = declRegex.find(line) ?: return@forEachIndexed
                val kw = match.groupValues[1]
                val name = match.groupValues[2]
                val kind = when (kw) {
                    "class", "typealias" -> IndexedSymbolKind.CLASS
                    "interface" -> IndexedSymbolKind.INTERFACE
                    "object" -> IndexedSymbolKind.OBJECT
                    "fun" -> IndexedSymbolKind.FUNCTION
                    else -> IndexedSymbolKind.PROPERTY
                }
                // Skip local variables heavily indented inside function bodies (> 8 spaces)
                if ((kw == "val" || kw == "var") && line.takeWhile { it == ' ' }.length > 4) {
                    return@forEachIndexed
                }
                out += IndexedSymbol(
                    name = name,
                    qualifiedName = if (pkg.isNotEmpty()) "$pkg.$name" else name,
                    kind = kind,
                    relativePath = relativePath,
                    line = idx + 1,
                    detail = line.trim().take(80)
                )
            }
            return out
        }

        fun indexXmlValues(relativePath: String, content: String): List<IndexedSymbol> {
            val out = ArrayList<IndexedSymbol>()
            content.lines().forEachIndexed { idx, line ->
                xmlResRegex.findAll(line).forEach { m ->
                    val type = m.groupValues[1]
                    val name = m.groupValues[2]
                    val symName = "R.$type.$name"
                    out += IndexedSymbol(
                        name = symName,
                        qualifiedName = symName,
                        kind = IndexedSymbolKind.RESOURCE,
                        relativePath = relativePath,
                        line = idx + 1,
                        detail = "<$type name=\"$name\">"
                    )
                }
            }
            return out
        }
    }
}
