package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.WatchlistDao
import com.github.damontecres.wholphin.data.model.WatchlistItem
import com.github.damontecres.wholphin.ui.HomeItemFields
import com.github.damontecres.wholphin.util.GetItemsRequestHandler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.request.GetItemsRequest
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The user's "watch later" list ("My List").
 *
 * Stored locally, per-user, as a set of item ids. A movie stays a movie and a series stays a series
 * - unlike a Jellyfin playlist, which explodes a series into every episode. The home row hides items
 * once they have been watched (see the Watchlist row in HomeSettingsService).
 */
@Singleton
class WatchlistService
    @Inject
    constructor(
        private val api: ApiClient,
        private val serverRepository: ServerRepository,
        private val watchlistDao: WatchlistDao,
    ) {
        private val _changes = MutableStateFlow(0L)

        /**
         * Bumped after every add/remove. Anything showing the list (the home "My List" row, the
         * My List buttons) watches this so a change made on one screen shows up on every other
         * screen straight away - without it the home row kept the list it loaded at start-up.
         */
        val changes: StateFlow<Long> = _changes.asStateFlow()

        /** Ids currently on the current user's watchlist, most-recently-added first. */
        suspend fun itemIds(): List<UUID> {
            val userRowId = serverRepository.currentUser?.rowId ?: return emptyList()
            return watchlistDao.getItemIds(userRowId)
        }

        /** @return true when the item was added (false = no user signed in, nothing stored). */
        suspend fun add(itemId: UUID): Boolean {
            val userRowId = serverRepository.currentUser?.rowId ?: return false
            watchlistDao.insert(
                WatchlistItem(
                    userId = userRowId,
                    itemId = itemId,
                    addedAt = System.currentTimeMillis(),
                ),
            )
            _changes.value += 1
            return true
        }

        suspend fun remove(itemId: UUID) {
            val userRowId = serverRepository.currentUser?.rowId ?: return
            watchlistDao.delete(userRowId, itemId)
            _changes.value += 1
        }

        /** The watchlisted items resolved from the server (movies/series), newest first. */
        suspend fun items(
            userId: UUID,
            fields: List<ItemFields> = HomeItemFields,
        ): List<BaseItemDto> = resolve(userId, fields).map { it.first }

        /**
         * The items the home "My List" row shows: everything on the list except things that were
         * watched AFTER being added (hide-but-keep). Something already watched when it was added
         * (a re-watch) still shows - before, it vanished the moment it was added, which looked like
         * the add had failed.
         */
        suspend fun visibleItems(
            userId: UUID,
            fields: List<ItemFields> = HomeItemFields,
        ): List<BaseItemDto> =
            resolve(userId, fields)
                .filterNot { (item, addedAt) -> watchedSinceAdded(item, addedAt) }
                .map { it.first }

        private fun watchedSinceAdded(
            item: BaseItemDto,
            addedAt: Long,
        ): Boolean {
            val userData = item.userData ?: return false
            if (userData.played != true) return false
            // Old rows (before addedAt was recorded) or no last-played date: keep the old rule.
            val lastPlayed = userData.lastPlayedDate ?: return true
            if (addedAt <= 0L) return true
            // The SDK hands dates over as local time in the device's zone.
            val added = LocalDateTime.ofInstant(Instant.ofEpochMilli(addedAt), ZoneId.systemDefault())
            return lastPlayed.isAfter(added)
        }

        private suspend fun resolve(
            userId: UUID,
            fields: List<ItemFields>,
        ): List<Pair<BaseItemDto, Long>> {
            val userRowId = serverRepository.currentUser?.rowId ?: return emptyList()
            val entries = watchlistDao.getEntries(userRowId)
            if (entries.isEmpty()) return emptyList()
            val ids = entries.map { it.itemId }
            val items =
                GetItemsRequestHandler
                    .execute(
                        api,
                        GetItemsRequest(
                            ids = ids,
                            userId = userId,
                            fields = fields,
                            enableTotalRecordCount = false,
                        ),
                    ).content.items
                    .orEmpty()
            // GetItems does not honour the requested id order; restore watchlist order.
            val order = ids.withIndex().associate { (index, id) -> id to index }
            val addedAt = entries.associate { it.itemId to it.addedAt }
            return items
                .sortedBy { order[it.id] ?: Int.MAX_VALUE }
                .map { it to (addedAt[it.id] ?: 0L) }
        }
    }
