package com.starchive.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistSearchTest {

    private fun dj(id: String, name: String = id) = Artist(id, name, null, null)

    private val roster = listOf(
        dj("djcquence"),
        dj("djdarklight"),
        dj("djfuzzy"),
        dj("baylightbrew"),
        dj("beatmixxtv"),
        dj("blaugrana"),
        dj("bwprincess"),
        dj("adamrackham"),
    )

    @Test
    fun blankQueryReturnsNothing() {
        assertEquals(emptyList<Artist>(), ArtistSearch.rank(roster, emptySet(), "   "))
    }

    @Test
    fun matchesOnIdAndDisplayNameCaseInsensitively() {
        val byId = ArtistSearch.rank(roster, emptySet(), "BAYLIGHT")
        assertEquals(listOf("baylightbrew"), byId.map { it.id })

        val byName = ArtistSearch.rank(
            roster.map { if (it.id == "bwprincess") it.copy(displayName = "BW Princess") else it },
            emptySet(),
            "princess",
        )
        assertEquals(listOf("bwprincess"), byName.map { it.id })
    }

    @Test
    fun ignoresSeparatorsInQuery() {
        // "dj cquence" must still find the DJ whose id has no space.
        assertEquals(listOf("djcquence"), ArtistSearch.rank(roster, emptySet(), "dj cquence").map { it.id })
        assertEquals(listOf("djcquence"), ArtistSearch.rank(roster, emptySet(), "DJ-Cquence").map { it.id })
    }

    @Test
    fun exactBeatsPrefixBeatsContains() {
        val ranked = ArtistSearch.rank(roster, emptySet(), "djf").map { it.id }
        // djfuzzy is the only prefix match for "djf"
        assertEquals("djfuzzy", ranked.first())

        val broader = ArtistSearch.rank(roster, emptySet(), "dj").map { it.id }
        // all dj* DJs, alphabetical within the same strength
        assertEquals(listOf("djcquence", "djdarklight", "djfuzzy"), broader)
    }

    @Test
    fun liveDjsSortFirstEvenWhenTheirMatchIsWeaker() {
        // "b" matches baylightbrew/beatmixxtv/blaugrana/bwprincess; blaugrana is live so it leads,
        // even though alphabetically it is not first.
        val ranked = ArtistSearch.rank(roster, setOf("blaugrana"), "b").map { it.id }
        assertEquals("blaugrana", ranked.first())
        assertEquals(listOf("baylightbrew", "beatmixxtv", "bwprincess"), ranked.drop(1))
    }

    @Test
    fun liveFlagIsCaseInsensitive() {
        val ranked = ArtistSearch.rank(roster, setOf("BLAUGRANA"), "b").map { it.id }
        assertEquals("blaugrana", ranked.first())
    }

    @Test
    fun noMatchesIsEmptyNotTheWholeRoster() {
        assertTrue(ArtistSearch.rank(roster, emptySet(), "zzz").isEmpty())
    }

    @Test
    fun queryStableAcrossRepeatedCalls() {
        val first = ArtistSearch.rank(roster, emptySet(), "b").map { it.id }
        val second = ArtistSearch.rank(roster, emptySet(), "b").map { it.id }
        assertEquals(first, second)
    }

    @Test
    fun `finds Danish DJs typed without their special letters`() {
        val artists = listOf(dj("aase", "Åse Ørsted"), dj("bjorn", "Bjørn"))
        val aase = ArtistSearch.rank(artists, emptySet(), "aase")
        val bjorn = ArtistSearch.rank(artists, emptySet(), "bjorn")
        assertEquals(listOf("aase"), aase.map { it.id })
        assertEquals(listOf("bjorn"), bjorn.map { it.id })
    }

    @Test
    fun `finds ASCII-named DJs typed with Danish letters`() {
        val artists = listOf(dj("aase", "Aase"), dj("boegh", "Boegh"))
        assertEquals(listOf("aase"), ArtistSearch.rank(artists, emptySet(), "åse").map { it.id })
        assertEquals(listOf("boegh"), ArtistSearch.rank(artists, emptySet(), "bøgh").map { it.id })
    }

    @Test
    fun `folds other accents and the german sharp s`() {
        val artists = listOf(dj("rene", "René"), dj("strasse", "Straße"))
        assertEquals(listOf("rene"), ArtistSearch.rank(artists, emptySet(), "rene").map { it.id })
        assertEquals(listOf("strasse"), ArtistSearch.rank(artists, emptySet(), "strasse").map { it.id })
    }
}
