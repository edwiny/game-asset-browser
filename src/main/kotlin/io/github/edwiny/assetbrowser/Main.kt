package io.github.edwiny.assetbrowser

import io.github.edwiny.assetbrowser.config.AppConfig
import io.github.edwiny.assetbrowser.db.Database
import io.github.edwiny.assetbrowser.license.LicenseService
import io.github.edwiny.assetbrowser.mcp.AssetMcp
import io.github.edwiny.assetbrowser.media.Thumbnailer
import io.github.edwiny.assetbrowser.scan.Scanner
import io.github.edwiny.assetbrowser.search.SearchService
import io.github.edwiny.assetbrowser.service.AssetService
import io.github.edwiny.assetbrowser.service.BoardService
import io.github.edwiny.assetbrowser.service.TagService
import io.github.edwiny.assetbrowser.service.VendorService
import io.github.edwiny.assetbrowser.web.Services
import io.github.edwiny.assetbrowser.web.module
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.modelcontextprotocol.kotlin.sdk.server.StdioServerTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.system.exitProcess

private const val USAGE = """Game Asset Browser

Usage:
  asset-browser init <library-folder>   Write a starter config pointing at a library folder
  asset-browser serve [--port N] [--no-scan]
                                        Start the UI/API on http://127.0.0.1:<port> (scans on startup).
                                        MCP (Streamable HTTP) is served at http://127.0.0.1:<port>/mcp
  asset-browser scan                    Run a scan and exit
  asset-browser mcp                     MCP over stdio (for clients that launch servers themselves).
                                        Uses the same database; doesn't scan.

Environment:
  GAB_HOME   Keep config.toml and data in this folder instead of %APPDATA% / %LOCALAPPDATA%
"""

fun main(args: Array<String>) {
    val cmd = args.firstOrNull() ?: "serve"
    val (configFile, dataDir) = AppConfig.locations()
    when (cmd) {
        "init" -> {
            val folder = args.getOrNull(1)?.let(Path::of) ?: fail("init needs a library folder")
            if (!folder.exists()) fail("Folder not found: $folder")
            if (configFile.exists() && "--force" !in args) fail("Config already exists: $configFile (use --force to overwrite)")
            AppConfig.writeInitial(configFile, folder)
            println("Wrote $configFile")
        }
        "scan" -> {
            val config = loadConfig(configFile, dataDir)
            Database(config.dbFile).use { db ->
                val scanner = Scanner(config, db)
                scanner.scanNow()
                println(scanner.status.lastSummary)
                scanner.status.errors.forEach { println("  ! $it") }
            }
        }
        "serve" -> {
            val config = loadConfig(configFile, dataDir)
            val port = args.indexOf("--port").takeIf { it >= 0 }?.let { args.getOrNull(it + 1)?.toIntOrNull() } ?: config.port
            val db = Database(config.dbFile)
            val scanner = Scanner(config, db)
            val services = services(config, db, scanner)
            if ("--no-scan" !in args) scanner.scanAsync()
            println("Game Asset Browser on http://127.0.0.1:$port  (MCP: http://127.0.0.1:$port/mcp, config: ${config.configFile}, data: ${config.dataDir})")
            embeddedServer(Netty, port = port, host = "127.0.0.1") { module(services, port) }.start(wait = true)
        }
        "mcp" -> {
            // stdout carries JSON-RPC only. Libraries that print to System.out (kotlin-logging's startup banner)
            // are redirected to stderr; the transport keeps the real stdout.
            val stdout = System.out
            System.setOut(System.err)
            val config = loadConfig(configFile, dataDir)
            val db = Database(config.dbFile)
            val server = AssetMcp(services(config, db, scanner = null), allowRescan = false).create()
            runBlocking {
                val transport = StdioServerTransport(System.`in`.asSource().buffered(), stdout.asSink().buffered())
                val closed = CompletableDeferred<Unit>()
                val session = server.createSession(transport)
                session.onClose { closed.complete(Unit) }
                closed.await()
            }
            db.close()
        }
        "help", "--help", "-h" -> println(USAGE)
        else -> fail("Unknown command: $cmd\n\n$USAGE")
    }
}

private fun services(config: AppConfig, db: Database, scanner: Scanner?): Services {
    val assets = AssetService(db)
    return Services(
        assets = assets,
        search = SearchService(db),
        vendor = VendorService(assets, config.roots.map { it.path }),
        thumbs = Thumbnailer(config.cacheDir),
        scanner = scanner,
        tags = TagService(db),
        licenses = LicenseService(db),
        boards = BoardService(db),
        roots = config.roots.map { it.path.toString() },
    )
}

private fun loadConfig(configFile: Path, dataDir: Path): AppConfig {
    val config = AppConfig.load(configFile, dataDir)
    if (config.roots.isEmpty()) fail("No library roots configured. Run: asset-browser init <library-folder>   (config: $configFile)")
    return config
}

private fun fail(msg: String): Nothing {
    System.err.println(msg)
    exitProcess(1)
}
