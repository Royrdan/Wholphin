package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.data.model.BaseItem
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.playStateApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.jellyfin.sdk.model.api.UserItemDataDto
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Handles toggling media as favorited or watched
 */
@Singleton
class FavoriteWatchManager
    @Inject
    constructor(
        private val api: ApiClient,
        private val datePlayedService: DatePlayedService,
    ) {
        suspend fun setWatched(
            itemId: UUID,
            played: Boolean,
        ): UserItemDataDto {
            datePlayedService.invalidate(itemId)
            return if (played) {
                api.playStateApi.markPlayedItem(itemId).content
            } else {
                api.playStateApi.markUnplayedItem(itemId).content
            }
        }

        private val _favoriteChanges = MutableStateFlow(0L)

        /**
         * Bumped after every successful favourite/unfavourite, from any page.
         * Screens that list favourites (which stay alive on the back stack) watch this to refresh.
         */
        val favoriteChanges: StateFlow<Long> = _favoriteChanges

        suspend fun setFavorite(
            itemId: UUID,
            favorite: Boolean,
        ): UserItemDataDto {
            val result =
                if (favorite) {
                    api.userLibraryApi.markFavoriteItem(itemId).content
                } else {
                    api.userLibraryApi.unmarkFavoriteItem(itemId).content
                }
            _favoriteChanges.update { it + 1 }
            return result
        }

        suspend fun removeContinueWatching(item: BaseItem) {
        }
    }
