package de.jw.einkaufsliste.data.repo

import de.jw.einkaufsliste.core.geo.SearchArea
import de.jw.einkaufsliste.core.match.ShopMatcher
import de.jw.einkaufsliste.core.model.GeoPoint
import de.jw.einkaufsliste.core.model.ShopMatch
import de.jw.einkaufsliste.data.db.AppDatabase
import de.jw.einkaufsliste.data.db.toPurchaseInfo
import de.jw.einkaufsliste.feature.shops.ShopRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Combines open items, cached shops and purchase history into "which shop nearby has what". */
class MatchService(
    private val db: AppDatabase,
    private val itemRepository: ItemRepository,
    private val shopRepository: ShopRepository,
) {
    /** Matches within [radiusMeters] of [here], best first; see [matchesIn]. */
    suspend fun matchesAround(here: GeoPoint, radiusMeters: Double): List<ShopMatch> =
        matchesIn(SearchArea.circle(here, radiusMeters))

    /**
     * Matches in [area] (a circle, or the pill along the way the user moved), best first. Uses
     * only cached shops (no network). Matching runs on [Dispatchers.Default]: thousands of shops
     * around a city centre take a while.
     */
    suspend fun matchesIn(area: SearchArea): List<ShopMatch> {
        val items = itemRepository.openItemsForMatching()
        if (items.isEmpty()) return emptyList()
        val shops = shopRepository.shopsIn(area)
        if (shops.isEmpty()) return emptyList()
        val since = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(PURCHASE_HISTORY_DAYS)
        val purchases = db.purchaseDao().getSince(since).map { it.toPurchaseInfo() }
        return withContext(Dispatchers.Default) { ShopMatcher.match(area, shops, items, purchases) }
    }

    private companion object {
        const val PURCHASE_HISTORY_DAYS = 365L
    }
}
