package ir.aks_yar.app

import kotlin.math.abs
import kotlin.math.max

/**
 * Groups exact duplicates and visually similar burst shots.
 *
 * Burst-time proximity is only used as an additional candidate signal:
 * images still need to pass a visual-hash and aspect-ratio check.
 */
object Grouping {
    private const val HASH_THRESHOLD = 10
    private const val BURST_HASH_THRESHOLD = 16
    private const val BURST_WINDOW_SECONDS = 20L
    private const val CHUNKS = 11
    private const val CHUNK_BITS = 6

    fun build(items: List<PhotoItem>): List<PhotoGroup> {
        if (items.size < 2) return emptyList()

        val parent = IntArray(items.size) { it }

        fun root(value: Int): Int {
            var i = value
            while (parent[i] != i) {
                parent[i] = parent[parent[i]]
                i = parent[i]
            }
            return i
        }

        fun union(a: Int, b: Int) {
            val ra = root(a)
            val rb = root(b)
            if (ra != rb) parent[rb] = ra
        }

        val hashBuckets = HashMap<String, MutableList<Int>>()
        val exactHashes = HashMap<String, Int>()
        val timeBuckets = HashMap<Long, MutableList<Int>>()

        items.forEachIndexed { index, photo ->
            val candidates = LinkedHashSet<Int>()

            // Exact duplicate candidates.
            exactHashes[photo.sha256]?.let(candidates::add)

            // Perceptual-hash candidates. For <=10 differing bits, at least
            // one of these 11 chunks must match exactly.
            for (chunk in 0 until CHUNKS) {
                val bits = if (chunk == CHUNKS - 1) 4 else CHUNK_BITS
                val shift = chunk * CHUNK_BITS
                val mask = (1L shl bits) - 1L
                val part = (photo.dHash ushr shift) and mask
                hashBuckets["$chunk:$part"]?.let(candidates::addAll)
            }

            // Burst candidates: photos taken within a short time window.
            // They are still checked for visual similarity below.
            val timeKey = photo.dateAdded / BURST_WINDOW_SECONDS
            for (nearbyKey in (timeKey - 1)..(timeKey + 1)) {
                timeBuckets[nearbyKey]?.let(candidates::addAll)
            }

            for (otherIndex in candidates) {
                val other = items[otherIndex]
                val sameVisual = visuallySimilar(photo, other, HASH_THRESHOLD)
                val nearbyBurst = abs(photo.dateAdded - other.dateAdded) <= BURST_WINDOW_SECONDS &&
                    visuallySimilar(photo, other, BURST_HASH_THRESHOLD)

                if (photo.sha256 == other.sha256 || sameVisual || nearbyBurst) {
                    union(index, otherIndex)
                }
            }

            // Index current image for subsequent images.
            for (chunk in 0 until CHUNKS) {
                val bits = if (chunk == CHUNKS - 1) 4 else CHUNK_BITS
                val shift = chunk * CHUNK_BITS
                val mask = (1L shl bits) - 1L
                val key = "$chunk:${(photo.dHash ushr shift) and mask}"
                hashBuckets.getOrPut(key) { mutableListOf() }.add(index)
            }
            exactHashes[photo.sha256] = index
            timeBuckets.getOrPut(timeKey) { mutableListOf() }.add(index)
        }

        return items.indices
            .groupBy { root(it) }
            .values
            .mapNotNull { indexes ->
                val group = indexes.map { items[it] }
                if (group.size < 2) null
                else PhotoGroup(
                    id = group.first().id,
                    photos = group,
                    exact = group.all { it.sha256 == group.first().sha256 }
                )
            }
            .sortedByDescending { it.photos.size }
    }

    private fun visuallySimilar(
        a: PhotoItem,
        b: PhotoItem,
        threshold: Int
    ): Boolean {
        if (a.width <= 0 || a.height <= 0 || b.width <= 0 || b.height <= 0) {
            return false
        }

        val ratioA = a.width.toDouble() / a.height
        val ratioB = b.width.toDouble() / b.height
        val ratioDifference = abs(ratioA - ratioB) / max(ratioA, ratioB)

        if (ratioDifference > 0.12) return false

        return java.lang.Long.bitCount(a.dHash xor b.dHash) <= threshold
    }
}
