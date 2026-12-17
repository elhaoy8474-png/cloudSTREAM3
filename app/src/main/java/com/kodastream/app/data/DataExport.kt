package com.kodastream.app.data

import android.content.Context
import android.net.Uri
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.mapper
import com.lagradost.cloudstream3.plugins.ExtensionStore
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.plugins.RepositoryData
import java.time.Instant

const val DATA_EXPORT_VERSION = 2

/**
 * Version 1 files have no extension-repository section. They are still read,
 * with that section empty, so a backup taken before repositories were carried
 * keeps working instead of failing to import.
 */
const val MIN_SUPPORTED_EXPORT_VERSION = 1

@JsonIgnoreProperties(ignoreUnknown = true)
data class DataExport(
    @JsonProperty("version") val version: Int = DATA_EXPORT_VERSION,
    @JsonProperty("exported_at") val exportedAt: String = Instant.now().toString(),
    @JsonProperty("library") val library: LibraryExport = LibraryExport(),
    @JsonProperty("history") val history: HistoryExport = HistoryExport(),
    @JsonProperty("watched") val watched: WatchedExport = WatchedExport(),
    @JsonProperty("search_history") val searchHistory: List<String> = emptyList(),
    @JsonProperty("app_prefs") val appPrefs: Map<String, Any?> = emptyMap(),
    @JsonProperty("extension_repositories") val repositories: RepositoriesExport = RepositoriesExport(),
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class LibraryExport(
    @JsonProperty("favorites") val favorites: List<LibraryStore.LibraryItem> = emptyList(),
    @JsonProperty("watchlist") val watchlist: List<LibraryStore.LibraryItem> = emptyList(),
    @JsonProperty("favorite_categories") val favoriteCategories: List<FavoriteCategory> = emptyList(),
    @JsonProperty("favorite_category_mappings") val favoriteCategoryMappings: Map<String, String> = emptyMap(),
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class HistoryExport(
    @JsonProperty("entries") val entries: List<HistoryStore.HistoryEntry> = emptyList(),
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class WatchedExport(
    @JsonProperty("entries") val entries: List<WatchedStore.WatchedEntry> = emptyList(),
)

/**
 * One extension repository the user added. Only the address and its label
 * travel: the plugins installed from it are files, not data, and stay out of
 * the backup.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class RepositoryExport(
    @JsonProperty("name") val name: String = "",
    @JsonProperty("url") val url: String = "",
    @JsonProperty("icon_url") val iconUrl: String? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class RepositoriesExport(
    @JsonProperty("entries") val entries: List<RepositoryExport> = emptyList(),
)

enum class ImportMode {
    MERGE,
    REPLACE,
}

data class ImportSectionSummary(
    val incomingCount: Int,
    val overwriteCount: Int,
)

data class ImportSummary(
    val favorites: ImportSectionSummary,
    val watchlist: ImportSectionSummary,
    val history: ImportSectionSummary,
    val watched: ImportSectionSummary,
    val searchHistory: ImportSectionSummary,
    val appPrefs: ImportSectionSummary,
    val repositories: ImportSectionSummary,
) {
    val totalIncoming: Int
        get() = favorites.incomingCount + watchlist.incomingCount + history.incomingCount +
            watched.incomingCount + searchHistory.incomingCount + appPrefs.incomingCount +
            repositories.incomingCount

    val totalOverwritten: Int
        get() = favorites.overwriteCount + watchlist.overwriteCount + history.overwriteCount +
            watched.overwriteCount + searchHistory.overwriteCount + appPrefs.overwriteCount +
            repositories.overwriteCount
}

/** Pure merge logic and validation for DataExport documents. */
object DataExportLogic {
    fun validateVersion(version: Int) {
        if (version < MIN_SUPPORTED_EXPORT_VERSION || version > DATA_EXPORT_VERSION) {
            throw IllegalArgumentException(
                "Unsupported backup version: $version " +
                    "(supported $MIN_SUPPORTED_EXPORT_VERSION..$DATA_EXPORT_VERSION)"
            )
        }
    }

    fun parseAndValidate(json: String): DataExport {
        val data = mapper.readValue<DataExport>(json)
        validateVersion(data.version)
        return data
    }

    fun toJson(data: DataExport): String {
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(data)
    }

    fun mergeLibrary(target: LibraryExport, source: LibraryExport): LibraryExport {
        fun mergeItems(
            targetItems: List<LibraryStore.LibraryItem>,
            sourceItems: List<LibraryStore.LibraryItem>,
        ): List<LibraryStore.LibraryItem> {
            val map = LinkedHashMap<String, LibraryStore.LibraryItem>()
            for (item in targetItems) {
                map["${item.apiName}|${item.url}"] = item
            }
            for (sourceItem in sourceItems) {
                val key = "${sourceItem.apiName}|${sourceItem.url}"
                val existing = map[key]
                if (existing == null || sourceItem.addedAt >= existing.addedAt) {
                    map[key] = sourceItem
                }
            }
            return map.values.sortedByDescending { it.addedAt }
        }

        val mergedCategories = (target.favoriteCategories.associateBy { it.id } + source.favoriteCategories.associateBy { it.id })
            .values.toList()
        val mergedMappings = target.favoriteCategoryMappings + source.favoriteCategoryMappings

        return LibraryExport(
            favorites = mergeItems(target.favorites, source.favorites),
            watchlist = mergeItems(target.watchlist, source.watchlist),
            favoriteCategories = mergedCategories,
            favoriteCategoryMappings = mergedMappings,
        )
    }

    fun mergeHistory(
        target: HistoryExport,
        source: HistoryExport,
        maxEntries: Int = 200,
    ): HistoryExport {
        val map = LinkedHashMap<String, HistoryStore.HistoryEntry>()
        for (entry in target.entries) {
            map[entry.key] = entry
        }
        for (sourceEntry in source.entries) {
            val existing = map[sourceEntry.key]
            if (existing == null || sourceEntry.lastWatchedAt >= existing.lastWatchedAt) {
                map[sourceEntry.key] = sourceEntry
            }
        }
        val merged = map.values.sortedByDescending { it.lastWatchedAt }.take(maxEntries)
        return HistoryExport(entries = merged)
    }

    fun mergeWatched(target: WatchedExport, source: WatchedExport): WatchedExport {
        val map = LinkedHashMap<String, WatchedStore.WatchedEntry>()
        for (entry in target.entries) {
            map[entry.key] = entry
        }
        for (sourceEntry in source.entries) {
            val existing = map[sourceEntry.key]
            if (existing == null || sourceEntry.watchedAt >= existing.watchedAt) {
                map[sourceEntry.key] = sourceEntry
            }
        }
        return WatchedExport(entries = map.values.sortedByDescending { it.watchedAt })
    }

    /**
     * Union by address. A repository the device already has keeps its own
     * label and icon, because that is what the user sees on the extensions
     * screen today; an address the device does not have is added as it is in
     * the file.
     */
    fun mergeRepositories(
        target: RepositoriesExport,
        source: RepositoriesExport,
    ): RepositoriesExport {
        val byUrl = LinkedHashMap<String, RepositoryExport>()
        for (entry in target.entries) {
            val url = entry.url.trim()
            if (url.isNotEmpty()) byUrl[url] = entry.copy(url = url)
        }
        for (entry in source.entries) {
            val url = entry.url.trim()
            if (url.isEmpty() || byUrl.containsKey(url)) continue
            byUrl[url] = entry.copy(url = url)
        }
        return RepositoriesExport(entries = byUrl.values.toList())
    }

    fun mergeSearchHistory(
        target: List<String>,
        source: List<String>,
        max: Int = 20,
    ): List<String> {
        val combined = ArrayList<String>(source.size + target.size)
        val seen = HashSet<String>()
        // Source queries first (newest imported queries take priority)
        for (q in source) {
            val trimmed = q.trim()
            if (trimmed.length >= 2 && seen.add(trimmed.lowercase())) {
                combined.add(trimmed)
            }
        }
        // Then existing queries
        for (q in target) {
            val trimmed = q.trim()
            if (trimmed.length >= 2 && seen.add(trimmed.lowercase())) {
                combined.add(trimmed)
            }
        }
        return combined.take(max)
    }

    fun mergePrefs(target: Map<String, Any?>, source: Map<String, Any?>): Map<String, Any?> {
        val filteredTarget = target.filter { (k, _) -> AppPrefs.isExportablePrefKey(k) }
        val filteredSource = source.filter { (k, _) -> AppPrefs.isExportablePrefKey(k) }
        return filteredTarget + filteredSource
    }

    fun merge(target: DataExport, source: DataExport): DataExport {
        validateVersion(source.version)
        return DataExport(
            version = DATA_EXPORT_VERSION,
            exportedAt = Instant.now().toString(),
            library = mergeLibrary(target.library, source.library),
            history = mergeHistory(target.history, source.history),
            watched = mergeWatched(target.watched, source.watched),
            searchHistory = mergeSearchHistory(target.searchHistory, source.searchHistory),
            appPrefs = mergePrefs(target.appPrefs, source.appPrefs),
            repositories = mergeRepositories(target.repositories, source.repositories),
        )
    }

    fun computeSummary(target: DataExport, source: DataExport): ImportSummary {
        fun computeSection(targetKeys: Set<String>, sourceKeys: List<String>): ImportSectionSummary {
            var overwrite = 0
            for (k in sourceKeys) {
                if (k in targetKeys) overwrite++
            }
            return ImportSectionSummary(incomingCount = sourceKeys.size, overwriteCount = overwrite)
        }

        val targetFavKeys = target.library.favorites.map { "${it.apiName}|${it.url}" }.toSet()
        val sourceFavKeys = source.library.favorites.map { "${it.apiName}|${it.url}" }
        val favSummary = computeSection(targetFavKeys, sourceFavKeys)

        val targetWatchlistKeys = target.library.watchlist.map { "${it.apiName}|${it.url}" }.toSet()
        val sourceWatchlistKeys = source.library.watchlist.map { "${it.apiName}|${it.url}" }
        val watchlistSummary = computeSection(targetWatchlistKeys, sourceWatchlistKeys)

        val targetHistoryKeys = target.history.entries.map { it.key }.toSet()
        val sourceHistoryKeys = source.history.entries.map { it.key }
        val historySummary = computeSection(targetHistoryKeys, sourceHistoryKeys)

        val targetWatchedKeys = target.watched.entries.map { it.key }.toSet()
        val sourceWatchedKeys = source.watched.entries.map { it.key }
        val watchedSummary = computeSection(targetWatchedKeys, sourceWatchedKeys)

        val targetSearchKeys = target.searchHistory.map { it.trim().lowercase() }.toSet()
        val sourceSearchKeys = source.searchHistory.map { it.trim().lowercase() }
        val searchSummary = computeSection(targetSearchKeys, sourceSearchKeys)

        val targetPrefKeys = target.appPrefs.filter { (k, _) -> AppPrefs.isExportablePrefKey(k) }.keys
        val sourcePrefKeys = source.appPrefs.filter { (k, _) -> AppPrefs.isExportablePrefKey(k) }.keys.toList()
        val prefSummary = computeSection(targetPrefKeys, sourcePrefKeys)

        val targetRepoUrls = target.repositories.entries
            .map { it.url.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        val sourceRepoUrls = source.repositories.entries
            .map { it.url.trim() }
            .filter { it.isNotEmpty() }
        val repoSummary = computeSection(targetRepoUrls, sourceRepoUrls)

        return ImportSummary(
            favorites = favSummary,
            watchlist = watchlistSummary,
            history = historySummary,
            watched = watchedSummary,
            searchHistory = searchSummary,
            appPrefs = prefSummary,
            repositories = repoSummary,
        )
    }
}

/** Android Context and SAF bridge for exporting and importing data. */
object DataExportManager {
    fun createExport(context: Context): DataExport {
        return DataExport(
            version = DATA_EXPORT_VERSION,
            exportedAt = Instant.now().toString(),
            library = LibraryExport(
                favorites = LibraryStore.favorites(context),
                watchlist = LibraryStore.watchlist(context),
                favoriteCategories = FavoriteCategoryStore.categories(context),
                favoriteCategoryMappings = FavoriteCategoryStore.mappings(context),
            ),
            history = HistoryExport(
                entries = HistoryStore.current(context),
            ),
            watched = WatchedExport(
                entries = WatchedStore.getEntries(context),
            ),
            searchHistory = SearchHistoryStore.current(context),
            appPrefs = AppPrefs.getExportablePrefs(context),
            repositories = RepositoriesExport(
                entries = PluginManager.getRepositories(context).map { repo ->
                    RepositoryExport(name = repo.name, url = repo.url, iconUrl = repo.iconUrl)
                },
            ),
        )
    }

    fun exportToUri(context: Context, uri: Uri): Result<Unit> = runCatching {
        val export = createExport(context)
        val json = DataExportLogic.toJson(export)
        context.contentResolver.openOutputStream(uri)?.use { output ->
            output.write(json.toByteArray(Charsets.UTF_8))
        } ?: throw IllegalStateException("Could not open output stream for URI: $uri")
    }

    fun readFromUri(context: Context, uri: Uri): Result<DataExport> = runCatching {
        val json = context.contentResolver.openInputStream(uri)?.use { input ->
            input.bufferedReader(Charsets.UTF_8).readText()
        } ?: throw IllegalStateException("Could not open input stream for URI: $uri")
        DataExportLogic.parseAndValidate(json)
    }

    /**
     * Applies an already-parsed backup. The file itself is validated before
     * this runs, so a malformed or unsupported file never reaches storage.
     * What is left is a write that fails halfway: every section is written
     * here, and if any of them throws, the snapshot taken at the start is put
     * back so the device is not left holding half of the file.
     *
     * A process death in the middle of this cannot be undone here; that would
     * need a recovery pass at the next start, which this build does not have.
     */
    fun applyImport(context: Context, mode: ImportMode, imported: DataExport) {
        val current = createExport(context)
        val dataToApply = when (mode) {
            ImportMode.MERGE -> DataExportLogic.merge(current, imported)
            ImportMode.REPLACE -> {
                // A version 1 file has no repository section at all. Replacing
                // with one must not be read as "delete every repository".
                if (imported.version >= DATA_EXPORT_VERSION) {
                    imported
                } else {
                    imported.copy(repositories = current.repositories)
                }
            }
        }

        try {
            restoreAll(context, dataToApply, replace = (mode == ImportMode.REPLACE))
        } catch (t: Throwable) {
            runCatching { restoreAll(context, current, replace = true) }
            throw t
        }
    }

    /** Writes every section of [data]. Kept apart so a failed import can roll back. */
    private fun restoreAll(context: Context, data: DataExport, replace: Boolean) {
        LibraryStore.restore(
            context = context,
            favorites = data.library.favorites,
            watchlist = data.library.watchlist,
        )
        FavoriteCategoryStore.restoreAll(
            context = context,
            categories = data.library.favoriteCategories,
            mappings = data.library.favoriteCategoryMappings,
            replace = replace,
        )
        HistoryStore.restore(context, data.history.entries)
        WatchedStore.restore(context, data.watched.entries)
        SearchHistoryStore.restore(context, data.searchHistory)
        AppPrefs.restorePrefs(
            context = context,
            newPrefs = data.appPrefs,
            replace = replace,
        )
        ExtensionStore.saveRepositories(
            context = context,
            repos = data.repositories.entries
                .filter { it.url.isNotBlank() }
                .map { RepositoryData(name = it.name, url = it.url, iconUrl = it.iconUrl) }
                .distinctBy { it.url },
        )
        PluginManager.notifyRepositoriesChanged()
    }
}
