package dev.mirutime.data.library

import androidx.room3.Embedded
import androidx.room3.RoomRawQuery
import androidx.sqlite.SQLiteStatement

/**
 * Library list sorts. Each has its own key: LastRead by lastReadAt, Added by
 * the moment the book joined the library, LastUpdate by the newest chapter
 * update (falling back to the join time for never-updated books).
 */
enum class LibrarySort {
    LastRead,
    LastUpdate,
    Added,
    Title,
    Unread,
}

enum class LibrarySortDirection { Asc, Desc }

/**
 * Stored contentType values are the app's current exact names; an unknown
 * value still counts as Novel in the mapper, but filtering matches the stored
 * string so a filter never silently widens the result.
 */
enum class LibraryContentType(val stored: String) {
    Novel("Novel"),
    Manga("Manga"),
    Video("Video"),
    Audio("Audio"),
    ;

    companion object {
        fun fromStored(raw: String): LibraryContentType =
            entries.firstOrNull { it.stored == raw } ?: Novel
    }
}

/** SQL-level filters; all values are bound, never interpolated. */
data class LibraryPageFilters(
    // Empty = every shelf (the "All" tab).
    val shelfIds: Set<String> = emptySet(),
    val sources: Set<String> = emptySet(),
    val contentType: LibraryContentType? = null,
    val genres: Set<String> = emptySet(),
)

/**
 * Opaque page position. Callers should pass back exactly what the previous
 * page returned; [sort] and [direction] guard against paging after a change.
 */
data class LibraryPageCursor(
    val sort: LibrarySort,
    val direction: LibrarySortDirection,
    val bookId: Long,
    val lastReadAt: Long? = null,
    val addedAt: Long? = null,
    val sortKey: Long? = null,
    val title: String? = null,
    val unreadCount: Int? = null,
)

data class LibraryPage(
    val books: List<BookEntity>,
    val nextCursor: LibraryPageCursor?,
    val hasMore: Boolean,
    val total: Int,
)

data class LibraryFacets(
    val sources: List<String>,
    val genres: List<LibraryGenreFacet>,
)

/**
 * Outcome of [LibraryRepository.backfillSearchIndex]: [books] indexed, and the
 * [missingRows] count the index is short of (0 = the run is complete).
 */
data class SearchBackfillReport(
    val books: Int,
    val missingRows: Int,
)

data class ShelfSummary(
    val shelfId: String,
    val bookCount: Int,
    val coverUrl: String?,
    val coverTitle: String?,
    val coverBookId: Long? = null,
)

public data class LibraryPageRow(
    @Embedded val book: BookEntity,
    val unreadCount: Int,
)

public data class GenreNameRow(val name: String)

public data class BookGenreNameRow(val bookId: Long, val name: String)

// One raw genre spelling plus where it came from: tagHits counts the books that
// carry it as a tag, hits counts every book row the spelling appeared on.
public data class GenreFacetRow(val name: String, val tagHits: Int, val hits: Int)

public data class ShelfSummaryRow(
    val shelfId: String,
    val bookCount: Int,
    val coverUrl: String?,
    val coverTitle: String?,
    val coverBookId: Long?,
)

// shelfId is nullable only so a row without a shelf cannot crash the read;
// callers drop those, since such a book belongs to no tab.
public data class ShelfCountRow(val shelfId: String?, val bookCount: Int)

internal data class LibraryQueryPlan(
    val sql: String,
    val args: List<Any?>,
)

internal const val LibraryPageSize = 60

// Timestamps are epoch millis, so -1 sorts before every real value. This keeps
// unread books last in DESC and first in ASC, matching the current UI order.
private const val LastReadKey = "COALESCE(b.lastReadAt, -1)"

// "Joined the library": addedAt alone is the first time the row existed, which
// can predate adding (browsed from a catalog first).
private const val AddedKey = "COALESCE(b.addedToLibraryAt, b.addedAt)"
private const val LastUpdateKey = "COALESCE(b.lastUpdateAt, b.addedToLibraryAt, b.addedAt)"

private const val UnreadExpr =
    "MAX(b.totalChapters - (SELECT COUNT(*) FROM chapters c " +
        "WHERE c.bookId = b.bookId AND c.read = 1 AND c.removedAt IS NULL), 0)"

/**
 * Keyset page query. Each sort has its own key expression:
 * - LastRead: [LastReadKey] DESC with addedAt/bookId ties;
 * - Added: [AddedKey] = COALESCE(addedToLibraryAt, addedAt);
 * - LastUpdate: [LastUpdateKey] = COALESCE(lastUpdateAt, addedToLibraryAt, addedAt);
 * - Title: case-insensitive ASC with bookId ties;
 * - Unread: unread-chapter count ASC with bookId ties.
 * Asc/Desc either keeps or reverses that base order, exactly like
 * LibraryScreen's comparator. Search does not use this path.
 *
 * Title's COLLATE NOCASE folds ASCII only, so non-ASCII titles (Cyrillic)
 * still sort byte-wise; a real locale order needs a normalised lower-case column.
 */
internal fun libraryPageQuery(
    limit: Int,
    cursor: LibraryPageCursor?,
    filters: LibraryPageFilters,
    sort: LibrarySort,
    direction: LibrarySortDirection,
): LibraryQueryPlan {
    val pageSize = limit.coerceAtLeast(1)
    val where = WhereParts()
    where.addFilters(filters)
    if (cursor != null && cursor.sort == sort && cursor.direction == direction) {
        where.addCursor(sort, direction, cursor)
    }
    val unreadSelect = if (sort == LibrarySort.Unread) {
        "$UnreadExpr AS unreadCount"
    } else {
        "0 AS unreadCount"
    }
    val sql = "SELECT b.*, $unreadSelect FROM books b WHERE ${where.sql()} " +
        "ORDER BY ${orderBy(sort, direction)} LIMIT ?"
    return LibraryQueryPlan(sql, where.args + (pageSize + 1))
}

internal fun libraryCountQuery(filters: LibraryPageFilters): LibraryQueryPlan {
    val where = WhereParts()
    where.addFilters(filters)
    return LibraryQueryPlan("SELECT COUNT(*) FROM books b WHERE ${where.sql()}", where.args)
}

/**
 * Per-shelf counters keep every filter except the shelf selection: selecting
 * one tab must not zero the other tabs. Search runs through the FTS index (same
 * MATCH as [LibraryDao.searchBooks]) but stays a facet like any other filter.
 */
internal fun libraryShelfCountQuery(
    filters: LibraryPageFilters,
    match: String? = null,
): LibraryQueryPlan {
    val where = WhereParts()
    where.addFilters(filters.copy(shelfIds = emptySet()))
    val join = if (match == null) {
        ""
    } else {
        "JOIN book_search ON book_search.rowid = b.bookId "
    }
    val matchClause = if (match == null) "" else "book_search MATCH ? AND "
    return LibraryQueryPlan(
        "SELECT b.shelfId AS shelfId, COUNT(*) AS bookCount FROM books b " +
            "$join" +
            "WHERE $matchClause${where.sql()} GROUP BY b.shelfId",
        if (match == null) where.args else listOf(match) + where.args,
    )
}

internal fun libraryUrlsQuery(filters: LibraryPageFilters): LibraryQueryPlan {
    val where = WhereParts()
    where.addFilters(filters)
    return LibraryQueryPlan(
        "SELECT DISTINCT b.url FROM books b WHERE ${where.sql()} ORDER BY b.url",
        where.args,
    )
}

internal fun libraryGenresQuery(): LibraryQueryPlan = LibraryQueryPlan(
    """
    SELECT name, SUM(from_tag) AS tagHits, COUNT(DISTINCT bookId) AS hits FROM (
        SELECT t.name AS name, 1 AS from_tag, b.bookId AS bookId
        FROM book_tags bt
        INNER JOIN tags t ON t.tagId = bt.tagId
        INNER JOIN books b ON b.bookId = bt.bookId
        WHERE b.inLibrary = 1
        UNION ALL
        SELECT je.value AS name, 0 AS from_tag, b.bookId AS bookId
        FROM books b,
            json_each(CASE WHEN json_valid(b.genresJson) THEN b.genresJson ELSE '[]' END) je
        WHERE b.inLibrary = 1
    )
    WHERE name IS NOT NULL AND name != ''
    GROUP BY name
    ORDER BY name
    """.trimIndent(),
    emptyList(),
)

internal fun LibraryQueryPlan.toRawQuery(): RoomRawQuery = RoomRawQuery(sql) { statement ->
    args.forEachIndexed { index, value -> statement.bind(index + 1, value) }
}

internal fun LibraryPageRow.toCursor(
    sort: LibrarySort,
    direction: LibrarySortDirection,
): LibraryPageCursor = when (sort) {
    LibrarySort.LastRead -> LibraryPageCursor(
        sort = sort,
        direction = direction,
        bookId = book.bookId,
        lastReadAt = book.lastReadAt,
        addedAt = book.addedAt,
    )

    LibrarySort.Added -> LibraryPageCursor(
        sort = sort,
        direction = direction,
        bookId = book.bookId,
        sortKey = book.addedToLibraryAt ?: book.addedAt,
    )

    LibrarySort.LastUpdate -> LibraryPageCursor(
        sort = sort,
        direction = direction,
        bookId = book.bookId,
        sortKey = book.lastUpdateAt ?: book.addedToLibraryAt ?: book.addedAt,
    )

    LibrarySort.Title -> LibraryPageCursor(
        sort = sort,
        direction = direction,
        bookId = book.bookId,
        title = book.title,
    )

    LibrarySort.Unread -> LibraryPageCursor(
        sort = sort,
        direction = direction,
        bookId = book.bookId,
        unreadCount = unreadCount,
    )
}

private fun SQLiteStatement.bind(index: Int, value: Any?) {
    when (value) {
        null -> bindNull(index)
        is String -> bindText(index, value)
        is Long -> bindLong(index, value)
        is Int -> bindLong(index, value.toLong())
        is Boolean -> bindLong(index, if (value) 1L else 0L)
        else -> error("Unsupported library page bind: ${value::class}")
    }
}

private class WhereParts {
    private val clauses = mutableListOf<String>()
    val args = mutableListOf<Any?>()

    private fun bind(value: Any?): String {
        args += value
        return "?"
    }

    private fun bindAll(values: Collection<Any?>): String = values.joinToString(", ") { bind(it) }

    fun sql(): String = clauses.joinToString(" AND ")

    fun addFilters(filters: LibraryPageFilters) {
        clauses += "b.inLibrary = 1"
        filters.shelfIds.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { ids ->
            clauses += "b.shelfId IN (${bindAll(ids.sorted())})"
        }
        if (filters.sources.isNotEmpty()) {
            val sources = filters.sources.sorted()
            clauses += "b.installId IN (${bindAll(sources)})"
        }
        filters.contentType?.let { type ->
            // Matches the mapper: valueOf() failure falls back to Novel, so a
            // row with an unknown stored value is still a Novel filter hit.
            clauses += when (type) {
                LibraryContentType.Novel ->
                    "(b.contentType = 'Novel' OR b.contentType NOT IN ('Manga', 'Video', 'Audio'))"
                LibraryContentType.Manga, LibraryContentType.Video, LibraryContentType.Audio ->
                    "b.contentType = ${bind(type.stored)}"
            }
        }
        if (filters.genres.isNotEmpty()) {
            val genres = filters.genres.sorted()
            // Tags win in the mapper, but the filter accepts either source so
            // a genresJson-only book is not hidden by an empty tag row.
            val tagSlots = bindAll(genres)
            val jsonSlots = bindAll(genres)
            clauses += "(" +
                "EXISTS (SELECT 1 FROM book_tags bt " +
                "INNER JOIN tags t ON t.tagId = bt.tagId " +
                "WHERE bt.bookId = b.bookId AND t.name IN ($tagSlots)) OR " +
                "EXISTS (SELECT 1 FROM json_each(CASE WHEN json_valid(b.genresJson) " +
                "THEN b.genresJson ELSE '[]' END) je WHERE je.value IN ($jsonSlots))" +
                ")"
        }
    }

    fun addCursor(
        sort: LibrarySort,
        direction: LibrarySortDirection,
        cursor: LibraryPageCursor,
    ) {
        val descending = direction == LibrarySortDirection.Desc
        when (sort) {
            LibrarySort.Added, LibrarySort.LastUpdate -> {
                val expr = if (sort == LibrarySort.Added) AddedKey else LastUpdateKey
                val key = requireNotNull(cursor.sortKey) { "cursor sortKey required for keyset paging" }
                if (descending) {
                    clauses += "($expr < ${bind(key)} OR " +
                        "($expr = ${bind(key)} AND b.bookId > ${bind(cursor.bookId)}))"
                } else {
                    clauses += "($expr > ${bind(key)} OR " +
                        "($expr = ${bind(key)} AND b.bookId < ${bind(cursor.bookId)}))"
                }
            }

            LibrarySort.LastRead -> {
                val key = cursor.lastReadAt ?: -1L
                val addedAt = cursor.addedAt ?: 0L
                if (descending) {
                    clauses += "(" +
                        "$LastReadKey < ${bind(key)} OR " +
                        "($LastReadKey = ${bind(key)} AND " +
                        "(b.addedAt < ${bind(addedAt)} OR " +
                        "(b.addedAt = ${bind(addedAt)} AND b.bookId > ${bind(cursor.bookId)})))" +
                        ")"
                } else {
                    clauses += "(" +
                        "$LastReadKey > ${bind(key)} OR " +
                        "($LastReadKey = ${bind(key)} AND " +
                        "(b.addedAt > ${bind(addedAt)} OR " +
                        "(b.addedAt = ${bind(addedAt)} AND b.bookId < ${bind(cursor.bookId)})))" +
                        ")"
                }
            }

            LibrarySort.Title -> {
                val title = cursor.title.orEmpty()
                // NOCASE must match ORDER BY, or pages skip/repeat mixed-case titles.
                if (descending) {
                    clauses += "(b.title COLLATE NOCASE < ${bind(title)} OR " +
                        "(b.title COLLATE NOCASE = ${bind(title)} AND b.bookId < ${bind(cursor.bookId)}))"
                } else {
                    clauses += "(b.title COLLATE NOCASE > ${bind(title)} OR " +
                        "(b.title COLLATE NOCASE = ${bind(title)} AND b.bookId > ${bind(cursor.bookId)}))"
                }
            }

            LibrarySort.Unread -> {
                val unread = cursor.unreadCount ?: 0
                if (descending) {
                    clauses += "($UnreadExpr < ${bind(unread)} OR " +
                        "($UnreadExpr = ${bind(unread)} AND b.bookId < ${bind(cursor.bookId)}))"
                } else {
                    clauses += "($UnreadExpr > ${bind(unread)} OR " +
                        "($UnreadExpr = ${bind(unread)} AND b.bookId > ${bind(cursor.bookId)}))"
                }
            }
        }
    }
}

private fun orderBy(sort: LibrarySort, direction: LibrarySortDirection): String {
    val descending = direction == LibrarySortDirection.Desc
    return when (sort) {
        LibrarySort.LastRead ->
            if (descending) {
                "$LastReadKey DESC, b.addedAt DESC, b.bookId ASC"
            } else {
                "$LastReadKey ASC, b.addedAt ASC, b.bookId DESC"
            }

        LibrarySort.Added, LibrarySort.LastUpdate -> {
            val expr = if (sort == LibrarySort.Added) AddedKey else LastUpdateKey
            if (descending) "$expr DESC, b.bookId ASC" else "$expr ASC, b.bookId DESC"
        }

        LibrarySort.Title ->
            if (descending) {
                "b.title COLLATE NOCASE DESC, b.bookId DESC"
            } else {
                "b.title COLLATE NOCASE ASC, b.bookId ASC"
            }

        LibrarySort.Unread ->
            if (descending) {
                "$UnreadExpr DESC, b.bookId DESC"
            } else {
                "$UnreadExpr ASC, b.bookId ASC"
            }
    }
}
