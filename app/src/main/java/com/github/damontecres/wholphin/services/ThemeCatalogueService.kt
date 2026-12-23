package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.data.model.ThemeAudienceChoice
import com.github.damontecres.wholphin.data.model.resolveThemeAudience
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import androidx.datastore.core.DataStore
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.HomeRowConfig
import com.github.damontecres.wholphin.data.model.ThemeAudience
import com.github.damontecres.wholphin.data.model.ThemeCatalogue
import com.github.damontecres.wholphin.data.model.ThemeRow
import com.github.damontecres.wholphin.data.model.orderByCatalogue
import com.github.damontecres.wholphin.preferences.AppPreferences
import com.github.damontecres.wholphin.services.hilt.StandardOkHttpClient
import com.github.damontecres.wholphin.ui.HomeItemFields
import com.github.damontecres.wholphin.ui.util.StringStringProvider
import com.github.damontecres.wholphin.util.WholphinDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.request.GetItemsRequest
import timber.log.Timber
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where a catalogue answer came from
 */
enum class ThemeCatalogueSource {
    /** Fresh from the catalogue address */
    LIVE,

    /** The address could not be reached, this is the last good answer kept on the device */
    SAVED,

    /** The address could not be reached and nothing has been kept yet */
    NONE,
}

data class ThemeCatalogueResult(
    val catalogue: ThemeCatalogue,
    val source: ThemeCatalogueSource,
)

/**
 * Reads the themed rows ("For You") from the catalogue address, keeps the last good answer on the
 * device and falls back to it when the address cannot be reached.
 *
 * Rows are filled by asking Jellyfin for the catalogue's item ids. The app never searches by name.
 */
@Singleton
class ThemeCatalogueService
    @Inject
    constructor(
        private val api: ApiClient,
        @param:StandardOkHttpClient okHttpClient: OkHttpClient,
        private val preferences: DataStore<AppPreferences>,
        private val keyValueService: KeyValueService,
        private val serverRepository: ServerRepository,
    ) {
        // The catalogue is on the home network: fail fast so pages fall back to the kept copy
        // instead of hanging when it is down.
        private val client =
            okHttpClient
                .newBuilder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .callTimeout(5, TimeUnit.SECONDS)
                .build()

        private data class Cached(
            val key: String,
            val result: ThemeCatalogueResult,
            val atMs: Long,
        )

        private val mutex = Mutex()
        private var cached: Cached? = null

        /**
         * Goes up by one whenever a profile's kids/adults pick changes, so pages showing themed
         * rows can reload straight away instead of waiting for the cache to run out.
         */
        val changes = MutableStateFlow(0)

        /**
         * What the profile has picked. Nothing saved means [ThemeAudienceChoice.AUTOMATIC].
         */
        fun choiceFlow(userId: UUID): Flow<ThemeAudienceChoice> =
            keyValueService
                .get(userId, CHOICE_KEY, ThemeAudienceChoice.AUTOMATIC.name)
                .map { name -> ThemeAudienceChoice.entries.firstOrNull { it.name == name } ?: ThemeAudienceChoice.AUTOMATIC }

        /**
         * Whether Jellyfin has a parental age limit set for this profile (only known for the
         * profile that is signed in)
         */
        fun hasParentalLimit(userId: UUID): Boolean =
            serverRepository.currentUserDto
                ?.takeIf { it.id == userId }
                ?.policy
                ?.maxParentalRating != null

        suspend fun getAudience(userId: UUID): ThemeAudience {
            val choice = choiceFlow(userId).first()
            val limited = hasParentalLimit(userId)
            val audience = resolveThemeAudience(choice, limited)
            log("profile choice=$choice ageLimit=$limited -> ${audience.queryValue}")
            return audience
        }

        suspend fun setChoice(
            userId: UUID,
            choice: ThemeAudienceChoice,
        ) {
            keyValueService.save(userId, CHOICE_KEY, choice.name)
            mutex.withLock { cached = null }
            changes.update { it + 1 }
        }

        suspend fun catalogueUrl(): String =
            preferences.data
                .first()
                .themesCatalogueUrl
                .ifBlank { DEFAULT_CATALOGUE_URL }

        /**
         * The rows active today for the given (default: current) profile's audience.
         *
         * Never throws: if the address cannot be reached, the last good answer is returned.
         */
        suspend fun activeCatalogue(
            userId: UUID? = serverRepository.currentUser?.id,
            force: Boolean = false,
        ): ThemeCatalogueResult =
            mutex.withLock {
                val audience = userId?.let { getAudience(it) } ?: ThemeAudience.ADULTS
                val baseUrl = catalogueUrl()
                val key = "$baseUrl|${audience.queryValue}"
                val now = System.currentTimeMillis()
                cached?.let {
                    val maxAge =
                        if (it.result.source == ThemeCatalogueSource.LIVE) LIVE_CACHE_MS else FALLBACK_CACHE_MS
                    if (!force && it.key == key && now - it.atMs < maxAge) {
                        return@withLock it.result
                    }
                }
                val result = load(baseUrl, audience)
                cached = Cached(key, result, now)
                result
            }

        private suspend fun load(
            baseUrl: String,
            audience: ThemeAudience,
        ): ThemeCatalogueResult {
            val savedKey = SAVED_KEY_PREFIX + audience.queryValue
            try {
                val text = withContext(WholphinDispatchers.IO) { download(baseUrl, audience) }
                val catalogue = ThemeCatalogue.parse(text)
                try {
                    keyValueService.save(savedKey, text)
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    Timber.w(ex, "Could not keep themed rows for later")
                }
                log("live audience=${audience.queryValue} rows=${catalogue.rows.size} visible=${catalogue.visibleRows.size}")
                return ThemeCatalogueResult(catalogue, ThemeCatalogueSource.LIVE)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                log("unreachable (${ex.javaClass.simpleName}: ${ex.message}), using kept copy")
            }
            val saved =
                try {
                    keyValueService.get<String>(savedKey).first()?.let { ThemeCatalogue.parse(it) }
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    Timber.w(ex, "Kept themed rows are unreadable")
                    null
                }
            return if (saved != null) {
                log("kept copy audience=${audience.queryValue} rows=${saved.rows.size} visible=${saved.visibleRows.size}")
                ThemeCatalogueResult(saved, ThemeCatalogueSource.SAVED)
            } else {
                ThemeCatalogueResult(ThemeCatalogue.EMPTY, ThemeCatalogueSource.NONE)
            }
        }

        private fun download(
            baseUrl: String,
            audience: ThemeAudience,
        ): String {
            val url =
                baseUrl
                    .trim()
                    .trimEnd('/')
                    .toHttpUrlOrNull()
                    ?.newBuilder()
                    ?.addPathSegments("api/themes/active")
                    ?.addQueryParameter("audience", audience.queryValue)
                    ?.build()
                    ?: throw IOException("Not a web address: $baseUrl")
            val request =
                Request
                    .Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .get()
                    .build()
            return client.newCall(request).execute().use {
                if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                it.body.string()
            }
        }

        /**
         * Fetch a row's ready items from Jellyfin by id, in catalogue order.
         *
         * Returns an empty list (= hide the row) if fewer than [ThemeCatalogue.MIN_READY_ITEMS]
         * come back, e.g. because the profile is not allowed to see them.
         */
        suspend fun fetchItems(
            row: ThemeRow,
            userId: UUID?,
            useSeries: Boolean = true,
        ): List<BaseItem> {
            val ids = row.readyIds
            if (ids.size < ThemeCatalogue.MIN_READY_ITEMS) return emptyList()
            val fetched =
                try {
                    getByIds(ids, userId)
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    // One id Jellyfin chokes on must not blank the whole row: ask one by one
                    Timber.w(ex, "Themed row %s: fetch by ids failed, retrying one by one", row.id)
                    ids.flatMap { id ->
                        try {
                            getByIds(listOf(id), userId)
                        } catch (ex: CancellationException) {
                            throw ex
                        } catch (ex: Exception) {
                            emptyList()
                        }
                    }
                }
            val ordered = orderByCatalogue(ids, fetched) { it.id }
            log("row ${row.id}: asked ${ids.size} got ${ordered.size}")
            return if (ordered.size < ThemeCatalogue.MIN_READY_ITEMS) {
                emptyList()
            } else {
                ordered.map { BaseItem(it, useSeries) }
            }
        }

        private suspend fun getByIds(
            ids: List<UUID>,
            userId: UUID?,
        ): List<BaseItemDto> =
            api.itemsApi
                .getItems(
                    GetItemsRequest(
                        userId = userId,
                        ids = ids,
                        fields = HomeItemFields,
                        enableUserData = true,
                    ),
                ).content.items

        /**
         * Replace each "all active themes" home row with one row per theme that is active now, so
         * the home page shows them as separate rows in catalogue order.
         */
        suspend fun expandForHome(settings: HomePageResolvedSettings): HomePageResolvedSettings {
            val hasAllThemesRow =
                settings.rows.any {
                    val config = it.config
                    config is HomeRowConfig.ThemedRow && config.themeId == null
                }
            if (!hasAllThemesRow) return settings
            val themes = activeCatalogue(settings.userId).catalogue.visibleRows
            return settings.copy(rows = expandThemedRows(settings.rows, themes))
        }

        private fun log(message: String) {
            // Timber is silent in release builds, and this is the only way to see from outside
            // whether the rows came from the address or from the kept copy.
            android.util.Log.i(LOG_TAG, message)
        }

        companion object {
            const val DEFAULT_CATALOGUE_URL = "http://jfresolve.internal:8765"
            const val LOG_TAG = "WholphinThemes"
            // Not "themes_audience": the first build kept a plain Adults/Kids value under that
            // name, and that must never be read back as a deliberate pick.
            private const val CHOICE_KEY = "themes_audience_choice"
            private const val SAVED_KEY_PREFIX = "themes_last_good_"
            private const val LIVE_CACHE_MS = 5 * 60 * 1000L
            private const val FALLBACK_CACHE_MS = 60 * 1000L
        }
    }

/**
 * Replace each "all active themes" row (a [HomeRowConfig.ThemedRow] without a theme id) with one
 * row per given theme. Rows for a single theme, and every other kind of row, are left alone.
 */
fun expandThemedRows(
    rows: List<HomeRowConfigDisplay>,
    themes: List<ThemeRow>,
): List<HomeRowConfigDisplay> =
    rows.flatMapIndexed { index, row ->
        val config = row.config
        if (config is HomeRowConfig.ThemedRow && config.themeId == null) {
            themes.mapIndexed { themeIndex, theme ->
                HomeRowConfigDisplay(
                    // Negative so it can never collide with a real row's id
                    id = -(1000 * (index + 1) + themeIndex),
                    title = StringStringProvider(theme.title),
                    config = config.copy(themeId = theme.id, title = theme.title),
                )
            }
        } else {
            listOf(row)
        }
    }
