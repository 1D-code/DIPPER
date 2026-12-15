package com.example.dipperproxy

/** A classic LCS-based line diff, same family of algorithm real `diff` tools use at
 *  their core. Pure Kotlin -- no Android types -- so it can be unit tested directly. */
object TextDiff {

    sealed class Op {
        abstract val text: String
        data class Same(override val text: String) : Op()
        data class Removed(override val text: String) : Op()
        data class Added(override val text: String) : Op()
    }

    /** Lines above this per side are refused (the O(n*m) DP table would be too large
     *  and too slow on a phone) -- same lesson as the wordlist-editor ANR. */
    const val MAX_LINES = 1500

    class TooLargeException(val aLines: Int, val bLines: Int) : Exception()

    fun diff(textA: String, textB: String): List<Op> {
        val a = textA.split("\n")
        val b = textB.split("\n")
        if (a.size > MAX_LINES || b.size > MAX_LINES) throw TooLargeException(a.size, b.size)
        return diffLines(a, b)
    }

    fun diffLines(a: List<String>, b: List<String>): List<Op> {
        val n = a.size
        val m = b.size
        // dp[i][j] = length of the LCS of a[i until n) and b[j until m)
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val result = ArrayList<Op>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> { result.add(Op.Same(a[i])); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> { result.add(Op.Removed(a[i])); i++ }
                else -> { result.add(Op.Added(b[j])); j++ }
            }
        }
        while (i < n) { result.add(Op.Removed(a[i])); i++ }
        while (j < m) { result.add(Op.Added(b[j])); j++ }
        return result
    }

    fun summary(ops: List<Op>): String {
        val added = ops.count { it is Op.Added }
        val removed = ops.count { it is Op.Removed }
        val same = ops.count { it is Op.Same }
        return if (added == 0 && removed == 0) "Identical ($same lines)"
        else "$added added, $removed removed, $same unchanged"
    }
}

/** A tiny two-slot inbox: "Send to Comparer" from History fills one slot at a time,
 *  pushing the oldest out once both are full, so the two most recently sent items are
 *  always what gets compared. */
object ComparerInbox {
    var slot1: String? = null
        private set
    var slot2: String? = null
        private set

    fun push(text: String) {
        if (slot1 == null) { slot1 = text; return }
        if (slot2 == null) { slot2 = text; return }
        slot1 = slot2
        slot2 = text
    }

    /** Reads and clears, so reopening Comparer standalone later starts empty. */
    fun take(): Pair<String, String> {
        val a = slot1 ?: ""
        val b = slot2 ?: ""
        slot1 = null
        slot2 = null
        return a to b
    }

    fun hasAny(): Boolean = slot1 != null || slot2 != null
}
