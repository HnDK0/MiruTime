package dev.mirutime.data.library

// One rule for tag identity: the importer already folded case and whitespace
// runs, so genre facets must use exactly the same key or "Action" and "action"
// split into two chips.
private val WhitespaceRun = Regex("\\s+")

/**
 * Stable genre identity: case and whitespace runs are ignored, everything else
 * (punctuation, script) is part of the key. "Sci-Fi" != "SciFi" and
 * "Fantasy" != "Фэнтези" stay separate genres.
 */
public fun genreKey(name: String): String =
    name.trim().lowercase().replace(WhitespaceRun, " ")

/**
 * One genre chip. [key] is what gets persisted and compared, [label] is the
 * spelling shown to the user, [variants] are the raw names the SQL filter must
 * match (the DB keeps every spelling as it came from a plugin).
 */
public data class LibraryGenreFacet(
    val key: String,
    val label: String,
    val variants: List<String>,
)

/**
 * Groups raw genre spellings (one row per spelling, with its book counts) into
 * one facet per [genreKey]. The label prefers: a spelling that came from a tag,
 * then the one on most books, then mixed case over ALL CAPS/all lower, then the
 * smaller string — so the chip order is stable across loads.
 */
public fun libraryGenreFacets(rows: List<GenreFacetRow>): List<LibraryGenreFacet> =
    rows.filter { it.name.isNotBlank() }
        .groupBy { genreKey(it.name) }
        .map { (key, group) ->
            val label = group.sortedWith(
                compareByDescending<GenreFacetRow> { it.tagHits > 0 }
                    .thenByDescending { it.hits }
                    .thenByDescending { it.name.hasMixedCase() }
                    .thenBy { it.name },
            ).first().name
            LibraryGenreFacet(
                key = key,
                label = label,
                variants = group.map { it.name }.distinct().sorted(),
            )
        }
        .sortedBy { it.key }

// "Action" and "Гарем" beat "ACTION"/"action": a human-readable label wins over
// the all-caps / all-lower spelling when the counts tie.
private fun String.hasMixedCase(): Boolean =
    any { it.isUpperCase() } && any { it.isLowerCase() }
