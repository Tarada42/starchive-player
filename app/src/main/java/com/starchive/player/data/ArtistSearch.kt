package com.starchive.player.data

import java.util.Locale

/**
 * DJ-only search used by the Android Auto browse tree.
 *
 * Kept free of Android imports so it can be unit-tested directly: the car search path and the
 * voice ("play X on STArchive") path both resolve queries through [rank], so ranking behaviour
 * is identical whichever route the query arrives by.
 *
 * Ordering, in priority order:
 *  1. DJs that are live right now, so a query while someone is streaming puts them on top.
 *  2. Match strength: exact name/id, then starts-with, then contains.
 *  3. Display name, so the same query always produces the same order.
 *
 * Matching is case-insensitive and ignores separators, so "dj cquence", "DJ-Cquence" and
 * "djcquence" all find the same DJ.
 */
object ArtistSearch {

    /**
     * Normalise for comparison: lowercase, letters and digits only, with Danish (and Nordic)
     * letters folded to their ASCII spelling — æ→ae, ø→oe, å→aa — so "aase" finds "Åse" and
     * typing "ae" on a car keyboard finds "Ærø". Accented Latin letters lose the accent.
     */
    private fun normalise(value: String): String {
        val folded = StringBuilder(value.length + 4)
        for (ch in value.lowercase(Locale.ROOT)) {
            when (ch) {
                'æ' -> folded.append("ae")
                'ø' -> folded.append("oe")
                'å' -> folded.append("aa")
                'ä', 'á', 'à', 'â', 'ã' -> folded.append('a')
                'ö', 'ó', 'ò', 'ô', 'õ' -> folded.append('o')
                'ü', 'ú', 'ù', 'û' -> folded.append('u')
                'é', 'è', 'ê', 'ë' -> folded.append('e')
                'í', 'ì', 'î', 'ï' -> folded.append('i')
                'ñ' -> folded.append('n')
                'ç' -> folded.append('c')
                'ß' -> folded.append("ss")
                else -> folded.append(ch)
            }
        }
        return folded.filter { it.isLetterOrDigit() }.toString()
    }

    /**
     * Rank [artists] for [query]. [liveIds] are the ids of DJs currently streaming; they sort
     * ahead of everything else but are never required for a match.
     *
     * Returns an empty list for a blank query — the car shows "No items" rather than the whole roster.
     */
    fun rank(artists: List<Artist>, liveIds: Set<String>, query: String): List<Artist> {
        val raw = query.trim().lowercase(Locale.ROOT)
        if (raw.isBlank()) return emptyList()
        val compact = normalise(query)
        val live = liveIds.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }

        data class Scored(val artist: Artist, val liveRank: Int, val strength: Int)

        return artists.mapNotNull { artist ->
            val name = artist.displayName.lowercase(Locale.ROOT)
            val id = artist.id.lowercase(Locale.ROOT)
            val nameCompact = normalise(artist.displayName)
            val idCompact = normalise(artist.id)

            val strength = when {
                name == raw || id == raw || (compact.isNotEmpty() && (nameCompact == compact || idCompact == compact)) -> 0
                name.startsWith(raw) || id.startsWith(raw) ||
                    (compact.isNotEmpty() && (nameCompact.startsWith(compact) || idCompact.startsWith(compact))) -> 1
                name.contains(raw) || id.contains(raw) ||
                    (compact.isNotEmpty() && (nameCompact.contains(compact) || idCompact.contains(compact))) -> 2
                else -> return@mapNotNull null
            }
            Scored(artist, if (id in live) 0 else 1, strength)
        }
            .sortedWith(
                compareBy<Scored> { it.liveRank }
                    .thenBy { it.strength }
                    .thenBy { it.artist.displayName.lowercase(Locale.ROOT) }
            )
            .map { it.artist }
    }
}
