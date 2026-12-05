package io.github.edwiny.assetbrowser.config

import org.tomlj.Toml
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText

/** A configured library folder and how its directory tree maps onto sources and collections. */
data class RootConfig(
    val path: Path,
    /** Segment pattern, e.g. `{source}/{category}/{collection}` followed by a double-star. */
    val layout: Layout,
    /** Extra ignore globs (gitignore-ish, matched against file and directory names). */
    val ignore: List<String> = emptyList(),
)

data class SourceConfig(
    val key: String,
    val name: String? = null,
    val defaultLicense: String? = null,
)

data class AppConfig(
    val port: Int,
    val roots: List<RootConfig>,
    val sources: Map<String, SourceConfig>,
    val dataDir: Path,
    val configFile: Path,
) {
    val dbFile: Path get() = dataDir.resolve("assets.db")
    val cacheDir: Path get() = dataDir.resolve("cache")

    companion object {
        const val DEFAULT_PORT = 7420
        const val DEFAULT_LAYOUT = "{source}/{category}/{collection}/**"

        /**
         * Resolves the config and data directories. `GAB_HOME` puts everything in one folder
         * (handy for development and tests); otherwise `%APPDATA%` / `%LOCALAPPDATA%` are used.
         */
        fun locations(): Pair<Path, Path> {
            System.getenv("GAB_HOME")?.let { val p = Path.of(it); return p.resolve("config.toml") to p }
            val home = Path.of(System.getProperty("user.home"))
            val appData = System.getenv("APPDATA")?.let(Path::of) ?: home.resolve(".config")
            val localAppData = System.getenv("LOCALAPPDATA")?.let(Path::of) ?: home.resolve(".local/share")
            return appData.resolve("GameAssetBrowser/config.toml") to localAppData.resolve("GameAssetBrowser")
        }

        fun load(configFile: Path = locations().first, dataDir: Path = locations().second): AppConfig {
            if (!configFile.exists()) {
                return AppConfig(DEFAULT_PORT, emptyList(), emptyMap(), dataDir, configFile)
            }
            val toml = Toml.parse(configFile)
            require(!toml.hasErrors()) {
                "Invalid config $configFile: " + toml.errors().joinToString { it.toString() }
            }
            val port = toml.getLong("port")?.toInt() ?: DEFAULT_PORT
            val roots = buildList {
                val arr = toml.getArray("roots") ?: return@buildList
                for (i in 0 until arr.size()) {
                    val t = arr.getTable(i)
                    val path = requireNotNull(t.getString("path")) { "roots[$i].path is required" }
                    val ignore: List<String> = t.getArray("ignore")?.toList()?.map { it.toString() } ?: emptyList()
                    add(RootConfig(Path.of(path), Layout.parse(t.getString("layout") ?: DEFAULT_LAYOUT), ignore))
                }
            }
            val sources = buildMap {
                val st = toml.getTable("sources") ?: return@buildMap
                for (key in st.keySet()) {
                    val t = st.getTable(key) ?: continue
                    put(key, SourceConfig(key, t.getString("name"), t.getString("default_license")))
                }
            }
            return AppConfig(port, roots, sources, dataDir, configFile)
        }

        /** Writes a starter config for a single library root. */
        fun writeInitial(configFile: Path, rootPath: Path) {
            configFile.parent.createDirectories()
            val escaped = rootPath.toAbsolutePath().toString()
            configFile.writeText(
                """
                |# Game Asset Browser configuration
                |port = $DEFAULT_PORT
                |
                |[[roots]]
                |path = '$escaped'
                |# How the folder tree maps onto sources and collections (packs).
                |# Tokens: {source} {category} {collection}; the trailing ** is the pack contents.
                |layout = '$DEFAULT_LAYOUT'
                |ignore = []
                |
                |# Per-source settings, keyed by the {source} folder name.
                |# [sources.gmd]
                |# name = "GameDev Market"
                |# default_license = "LicenseRef-GameDevMarket-Pro"
                |""".trimMargin(),
            )
        }
    }
}

/**
 * Parsed layout pattern: a sequence of `{source}`, `{category}` and `{collection}` tokens, one per
 * directory level below the root, ending with `{collection}`. Everything below that is pack content.
 * Without a `{source}` token the root folder's name is used as the source.
 */
data class Layout(val segments: List<String>) {
    /** Number of directory levels (relative to the root) that make up a collection path. */
    val collectionDepth: Int get() = segments.size
    val sourceIndex: Int get() = segments.indexOf("{source}")
    val categoryIndex: Int get() = segments.indexOf("{category}")

    companion object {
        private val TOKENS = setOf("{source}", "{category}", "{collection}")

        fun parse(pattern: String): Layout {
            val parts = pattern.replace('\\', '/').split('/').filter { it.isNotBlank() && it != "**" }
            require(parts.isNotEmpty() && parts.last() == "{collection}" && parts.all { it in TOKENS }) {
                "layout must be made of {source}/{category}/{collection} tokens and end with {collection}: $pattern"
            }
            require(parts.count { it == "{collection}" } == 1 && parts.count { it == "{source}" } <= 1) {
                "layout may contain {collection} once and {source} at most once: $pattern"
            }
            return Layout(parts)
        }
    }
}
