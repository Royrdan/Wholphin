package com.github.damontecres.wholphin.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Which set of themed rows a profile gets
 */
enum class ThemeAudience(
    val queryValue: String,
) {
    ADULTS("adults"),
    KIDS("kids"),
}

/**
 * What a profile has picked for its themed rows. Until someone picks, it is [AUTOMATIC].
 */
enum class ThemeAudienceChoice {
    AUTOMATIC,
    ADULTS,
    KIDS,
}

/**
 * Which set a profile gets. An explicit pick always wins; otherwise a profile with a parental
 * age limit set in Jellyfin gets the kids set and everyone else the adults set.
 */
fun resolveThemeAudience(
    choice: ThemeAudienceChoice,
    hasParentalLimit: Boolean,
): ThemeAudience =
    when (choice) {
        ThemeAudienceChoice.ADULTS -> ThemeAudience.ADULTS
        ThemeAudienceChoice.KIDS -> ThemeAudience.KIDS
        ThemeAudienceChoice.AUTOMATIC -> if (hasParentalLimit) ThemeAudience.KIDS else ThemeAudience.ADULTS
    }

/**
 * The themed rows that are active today, as served by the catalogue
 * (`GET <address>/api/themes/active?audience=kids|adults`).
 *
 * The catalogue decides what is active and in what order; the app only hides what is not ready.
 */
@Serializable
data class ThemeCatalogue(
    @SerialName("generated_at") val generatedAt: String? = null,
    val audience: String? = null,
    val rows: List<ThemeRow> = emptyList(),
) {
    /**
     * Rows that may be shown, in catalogue order
     */
    val visibleRows: List<ThemeRow> get() = rows.filter { it.isVisible }

    companion object {
        /**
         * A row with fewer ready items than this is hidden
         */
        const val MIN_READY_ITEMS = 3

        val EMPTY = ThemeCatalogue()

        private val json =
            Json {
                ignoreUnknownKeys = true
                isLenient = true
                coerceInputValues = true
            }

        /**
         * Parse the catalogue's answer
         *
         * @throws kotlinx.serialization.SerializationException if it is not a catalogue
         */
        fun parse(text: String): ThemeCatalogue = json.decodeFromString(serializer(), text)
    }
}

@Serializable
data class ThemeRow(
    val id: String,
    val title: String,
    val reason: String? = null,
    val starts: String? = null,
    val ends: String? = null,
    val items: List<ThemeItem> = emptyList(),
) {
    /**
     * Items that exist in Jellyfin, in catalogue order
     */
    val readyItems: List<ThemeItem> get() = items.filter { it.isReady }

    /**
     * Jellyfin ids of the ready items, in catalogue order, without repeats
     */
    val readyIds: List<UUID> get() = readyItems.mapNotNull { it.jellyfinUuid }.distinct()

    /**
     * Whether the row has enough ready items to be shown
     */
    val isVisible: Boolean get() = readyIds.size >= ThemeCatalogue.MIN_READY_ITEMS
}

@Serializable
data class ThemeItem(
    val type: String = "",
    val title: String = "",
    val year: Int? = null,
    @SerialName("tmdb_id") val tmdbId: Long? = null,
    val season: Int? = null,
    val episode: Int? = null,
    @SerialName("episode_title") val episodeTitle: String? = null,
    @SerialName("jellyfin_id") val jellyfinId: String? = null,
    val ready: Boolean = false,
) {
    /**
     * Jellyfin's item id, accepted with or without dashes
     */
    val jellyfinUuid: UUID? get() = parseJellyfinId(jellyfinId)

    /**
     * Ready only if the catalogue says so and it carries a usable Jellyfin id
     */
    val isReady: Boolean get() = ready && jellyfinUuid != null
}

private val HEX_32 = Regex("^[0-9a-fA-F]{32}$")

fun parseJellyfinId(value: String?): UUID? {
    val hex = value?.trim()?.replace("-", "") ?: return null
    if (!HEX_32.matches(hex)) return null
    return UUID.fromString(
        "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
            "${hex.substring(16, 20)}-${hex.substring(20)}",
    )
}

/**
 * Put what Jellyfin returned back into catalogue order. Jellyfin does not promise any order when
 * asked for a list of ids, and silently leaves out ids it does not have (or the profile may not see).
 */
fun <T> orderByCatalogue(
    ids: List<UUID>,
    fetched: List<T>,
    idOf: (T) -> UUID,
): List<T> {
    val byId = fetched.associateBy(idOf)
    return ids.mapNotNull { byId[it] }
}
