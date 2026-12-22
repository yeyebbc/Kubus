package io.github.slopcommunistcooperative.meowmos.util

import io.github.slopcommunistcooperative.meowmos.data.local.entity.MemoEntity
import io.github.slopcommunistcooperative.meowmos.data.local.entity.SpaceMemoEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

fun memoMatchesSearch(content: String, query: String?): Boolean =
    query.isNullOrEmpty() || content.contains(query, ignoreCase = true)

/** Archived memos to append to search results; empty unless enabled AND a query is typed. */
fun archivedSearchResults(
    archived: List<MemoEntity>,
    query: String?,
    enabled: Boolean,
): List<MemoEntity> {
    if (!enabled || query.isNullOrEmpty()) return emptyList()
    return archived.filter { it.archived && !it.isDeleted && memoMatchesSearch(it.content, query) }
}

/** Positions refer to the same snapshot as the library: own memos followed by other authors. */
class MemoSearchIndex(
    private val own: List<MemoEntity>,
    private val others: List<SpaceMemoEntity>,
) {
    private val newestFirst by lazy {
        (0 until own.size + others.size).sortedByDescending { i ->
            if (i < own.size) own[i].date else others[i - own.size].date
        }
    }

    suspend fun matchingIndices(query: String, textOnly: Boolean, placesOnly: Boolean): List<Int> =
        withContext(Dispatchers.Default) {
            val term = query.trim()
            newestFirst.filter { i ->
                ensureActive()
                if (i < own.size) {
                    val memo = own[i]
                    !memo.isDeleted && (!placesOnly || memo.location != null) &&
                        (!textOnly || memo.content.isNotEmpty() && memo.resources.isEmpty()) &&
                        memoMatchesSearch(memo.content, term)
                } else {
                    val memo = others[i - own.size]
                    !memo.isDeleted && (!placesOnly || memo.location != null) &&
                        (memoMatchesSearch(memo.content, term) || memoMatchesSearch(memo.creatorName.orEmpty(), term)) &&
                        (!textOnly || memo.content.isNotEmpty() && memo.parsedResources.isEmpty())
                }
            }
        }
}
