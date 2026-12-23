package com.github.damontecres.wholphin.test

import com.github.damontecres.wholphin.data.model.ThemeAudience
import com.github.damontecres.wholphin.data.model.ThemeAudienceChoice
import com.github.damontecres.wholphin.data.model.resolveThemeAudience
import com.github.damontecres.wholphin.data.model.HomeRowConfig
import com.github.damontecres.wholphin.data.model.ThemeCatalogue
import com.github.damontecres.wholphin.data.model.ThemeItem
import com.github.damontecres.wholphin.data.model.ThemeRow
import com.github.damontecres.wholphin.data.model.orderByCatalogue
import com.github.damontecres.wholphin.data.model.parseJellyfinId
import com.github.damontecres.wholphin.services.HomeRowConfigDisplay
import com.github.damontecres.wholphin.services.expandThemedRows
import com.github.damontecres.wholphin.ui.util.StringStringProvider
import kotlinx.serialization.SerializationException
import org.junit.Assert
import org.junit.Test
import java.util.UUID

class TestThemeCatalogue {
    companion object {
        // The example from the contract, with a full-length Jellyfin id
        private val CONTRACT_EXAMPLE =
            """
            {
              "generated_at": "2026-12-21T17:00:00Z",
              "audience": "kids",
              "rows": [
                {
                  "id": "christmas-movie-night-2026",
                  "title": "Christmas Movie Night",
                  "reason": "Five days to Christmas",
                  "starts": "2026-12-01",
                  "ends": "2026-12-27",
                  "items": [
                    {
                      "type": "movie",
                      "title": "Arthur Christmas",
                      "year": 2011,
                      "tmdb_id": 51052,
                      "jellyfin_id": "f50208ffb2b660a343ce679ea4c8414f",
                      "ready": true
                    },
                    {
                      "type": "episode",
                      "title": "Bluey",
                      "tmdb_id": 82728,
                      "season": 2,
                      "episode": 51,
                      "episode_title": "Christmas Swim",
                      "jellyfin_id": null,
                      "ready": false
                    }
                  ]
                }
              ]
            }
            """.trimIndent()

        private fun id(n: Int): String = "%032x".format(n)

        private fun ready(n: Int) = ThemeItem(type = "movie", title = "Film $n", jellyfinId = id(n), ready = true)

        private fun notReady(n: Int) = ThemeItem(type = "movie", title = "Film $n", jellyfinId = null, ready = false)

        private fun row(
            id: String,
            vararg items: ThemeItem,
        ) = ThemeRow(id = id, title = "Title of $id", items = items.toList())
    }

    @Test
    fun `Contract example parses`() {
        val catalogue = ThemeCatalogue.parse(CONTRACT_EXAMPLE)
        Assert.assertEquals("kids", catalogue.audience)
        Assert.assertEquals(1, catalogue.rows.size)
        val row = catalogue.rows.first()
        Assert.assertEquals("christmas-movie-night-2026", row.id)
        Assert.assertEquals("Christmas Movie Night", row.title)
        Assert.assertEquals("Five days to Christmas", row.reason)
        Assert.assertEquals(2, row.items.size)

        val film = row.items[0]
        Assert.assertEquals("movie", film.type)
        Assert.assertEquals(2011, film.year)
        Assert.assertEquals(51052L, film.tmdbId)
        Assert.assertTrue(film.isReady)
        Assert.assertEquals(UUID.fromString("f50208ff-b2b6-60a3-43ce-679ea4c8414f"), film.jellyfinUuid)

        val episode = row.items[1]
        Assert.assertEquals("episode", episode.type)
        Assert.assertEquals(2, episode.season)
        Assert.assertEquals(51, episode.episode)
        Assert.assertEquals("Christmas Swim", episode.episodeTitle)
        Assert.assertNull(episode.jellyfinUuid)
        Assert.assertFalse(episode.isReady)
    }

    @Test
    fun `Unknown fields and missing optional fields are tolerated`() {
        val catalogue =
            ThemeCatalogue.parse(
                """{"rows":[{"id":"a","title":"A","pinned":true,"items":[{"type":"series","title":"X","min_age":4}]}],"extra":1}""",
            )
        Assert.assertEquals(1, catalogue.rows.size)
        Assert.assertFalse(catalogue.rows[0].items[0].isReady)
        Assert.assertTrue(ThemeCatalogue.parse("""{"rows":[]}""").rows.isEmpty())
    }

    @Test
    fun `Something that is not a catalogue is rejected`() {
        // e.g. the address answering with a web page
        Assert.assertThrows(SerializationException::class.java) {
            ThemeCatalogue.parse("<!doctype html><html><title>404 - Page Not Found</title></html>")
        }
        Assert.assertThrows(SerializationException::class.java) {
            ThemeCatalogue.parse("""{"rows":[{"title":"row without an id"}]}""")
        }
    }

    @Test
    fun `Jellyfin ids are accepted with or without dashes`() {
        val expected = UUID.fromString("0d6dab90-738e-e298-3013-d5630e2634de")
        Assert.assertEquals(expected, parseJellyfinId("0d6dab90738ee2983013d5630e2634de"))
        Assert.assertEquals(expected, parseJellyfinId("0d6dab90-738e-e298-3013-d5630e2634de"))
        Assert.assertEquals(expected, parseJellyfinId(" 0D6DAB90738EE2983013D5630E2634DE "))
        Assert.assertNull(parseJellyfinId(null))
        Assert.assertNull(parseJellyfinId(""))
        Assert.assertNull(parseJellyfinId("0a1b..."))
        Assert.assertNull(parseJellyfinId("not-an-id"))
    }

    @Test
    fun `Ready needs both the flag and a usable id`() {
        Assert.assertTrue(ready(1).isReady)
        Assert.assertFalse(notReady(1).isReady)
        // flag set but no id, or a broken id
        Assert.assertFalse(ThemeItem(jellyfinId = null, ready = true).isReady)
        Assert.assertFalse(ThemeItem(jellyfinId = "0a1b...", ready = true).isReady)
        // id present but not flagged ready
        Assert.assertFalse(ThemeItem(jellyfinId = id(1), ready = false).isReady)
    }

    @Test
    fun `Only ready items are kept and in catalogue order`() {
        val row = row("r", ready(5), notReady(9), ready(2), ready(7), notReady(1))
        Assert.assertEquals(listOf("Film 5", "Film 2", "Film 7"), row.readyItems.map { it.title })
        Assert.assertEquals(listOf(5, 2, 7).map { parseJellyfinId(id(it)) }, row.readyIds)
    }

    @Test
    fun `A row with fewer than 3 ready items is hidden`() {
        Assert.assertFalse(row("none").isVisible)
        Assert.assertFalse(row("two", ready(1), ready(2), notReady(3), notReady(4)).isVisible)
        Assert.assertTrue(row("three", ready(1), notReady(3), ready(2), ready(4)).isVisible)
        // The same title listed twice counts once
        Assert.assertFalse(row("repeat", ready(1), ready(1), ready(2)).isVisible)

        val catalogue =
            ThemeCatalogue(
                rows =
                    listOf(
                        row("b", ready(1), ready(2), ready(3)),
                        row("hidden", ready(1), ready(2)),
                        row("a", ready(4), ready(5), ready(6), ready(7)),
                    ),
            )
        // Hidden row dropped, the others stay in catalogue order
        Assert.assertEquals(listOf("b", "a"), catalogue.visibleRows.map { it.id })
    }

    @Test
    fun `Fetched items go back into catalogue order and missing ones are skipped`() {
        val ids = listOf(3, 1, 4, 2).map { parseJellyfinId(id(it))!! }
        // Jellyfin answers in its own order and leaves out what it does not have
        val fetched = listOf(ids[3], ids[0], ids[1])
        Assert.assertEquals(listOf(ids[0], ids[1], ids[3]), orderByCatalogue(ids, fetched) { it })
        Assert.assertTrue(orderByCatalogue(ids, emptyList<UUID>()) { it }.isEmpty())
    }

    @Test
    fun `All active themes home row becomes one row per theme`() {
        val before = HomeRowConfigDisplay(0, StringStringProvider("Continue"), HomeRowConfig.ContinueWatching())
        val all = HomeRowConfigDisplay(1, StringStringProvider("All"), HomeRowConfig.ThemedRow())
        val single =
            HomeRowConfigDisplay(2, StringStringProvider("One"), HomeRowConfig.ThemedRow(themeId = "pinned", title = "Pinned"))
        val after = HomeRowConfigDisplay(3, StringStringProvider("My List"), HomeRowConfig.Watchlist())
        val themes = listOf(row("x", ready(1), ready(2), ready(3)), row("y", ready(4), ready(5), ready(6)))

        val result = expandThemedRows(listOf(before, all, single, after), themes)

        Assert.assertEquals(5, result.size)
        Assert.assertEquals(before, result[0])
        Assert.assertEquals(HomeRowConfig.ThemedRow(themeId = "x", title = "Title of x"), result[1].config)
        Assert.assertEquals(StringStringProvider("Title of x"), result[1].title)
        Assert.assertEquals(HomeRowConfig.ThemedRow(themeId = "y", title = "Title of y"), result[2].config)
        // A row pinned to one theme and other kinds of row are untouched
        Assert.assertEquals(single, result[3])
        Assert.assertEquals(after, result[4])
        // Every row keeps a distinct id
        Assert.assertEquals(result.size, result.map { it.id }.toSet().size)

        // Nothing active: the placeholder row disappears
        Assert.assertEquals(listOf(before, single, after), expandThemedRows(listOf(before, all, single, after), emptyList()))
    }

    @Test
    fun `Nothing picked means kids for a profile with an age limit and adults otherwise`() {
        Assert.assertEquals(ThemeAudience.KIDS, resolveThemeAudience(ThemeAudienceChoice.AUTOMATIC, hasParentalLimit = true))
        Assert.assertEquals(ThemeAudience.ADULTS, resolveThemeAudience(ThemeAudienceChoice.AUTOMATIC, hasParentalLimit = false))
    }

    @Test
    fun `An explicit pick always wins over the age limit`() {
        Assert.assertEquals(ThemeAudience.ADULTS, resolveThemeAudience(ThemeAudienceChoice.ADULTS, hasParentalLimit = true))
        Assert.assertEquals(ThemeAudience.ADULTS, resolveThemeAudience(ThemeAudienceChoice.ADULTS, hasParentalLimit = false))
        Assert.assertEquals(ThemeAudience.KIDS, resolveThemeAudience(ThemeAudienceChoice.KIDS, hasParentalLimit = true))
        Assert.assertEquals(ThemeAudience.KIDS, resolveThemeAudience(ThemeAudienceChoice.KIDS, hasParentalLimit = false))
    }

    @Test
    fun `The pick is one of three states and automatic comes first`() {
        // The settings list is built in this order: Automatic, Adults, Kids
        Assert.assertEquals(
            listOf(ThemeAudienceChoice.AUTOMATIC, ThemeAudienceChoice.ADULTS, ThemeAudienceChoice.KIDS),
            ThemeAudienceChoice.entries.toList(),
        )
        Assert.assertEquals(listOf("adults", "kids"), ThemeAudience.entries.map { it.queryValue })
    }

    @Test
    fun `Themed row survives being saved and loaded`() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val config: HomeRowConfig = HomeRowConfig.ThemedRow(themeId = "christmas-movie-night-2026", title = "Christmas Movie Night")
        val text = json.encodeToString(HomeRowConfig.serializer(), config)
        Assert.assertTrue(text.contains("\"ThemedRow\""))
        Assert.assertEquals(config, json.decodeFromString(HomeRowConfig.serializer(), text))
    }
}
