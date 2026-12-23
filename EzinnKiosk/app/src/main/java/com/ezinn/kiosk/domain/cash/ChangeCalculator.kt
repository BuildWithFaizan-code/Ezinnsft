package com.ezinn.kiosk.domain.cash

import com.ezinn.kiosk.domain.model.DenominationStock
import com.ezinn.kiosk.domain.model.KioskCurrency

data class ChangePlan(
    val possible: Boolean,
    val notesToDispense: Map<Long, Int>,
    val totalCents: Long,
    val reason: String = ""
)

data class CurrencyInhibitDecision(
    val currency: KioskCurrency,
    val allowedDenominationsCents: List<Long>,
    val inhibitedDenominationsCents: List<Long>,
    val maxSingleNoteAcceptedCents: Long,
    val exactChangeWarning: Boolean,
    val reason: String
)

/**
 * Bounded Subset-Sum Change Solver & Dynamic ITL Channel Inhibit Calculator.
 * Prevents "stuck without change" traps BEFORE the guest inserts a large bill.
 */
object ChangeCalculator {

    val USD_DENOMS_CENTS = listOf(100L, 200L, 500L, 1000L, 2000L, 5000L, 10000L)
    val EUR_DENOMS_CENTS = listOf(500L, 1000L, 2000L, 5000L, 10000L, 20000L, 50000L)

    fun allowedDenominationsFor(currency: KioskCurrency): List<Long> =
        if (currency == KioskCurrency.USD) USD_DENOMS_CENTS else EUR_DENOMS_CENTS

    /**
     * Finds a valid note combination summing to [targetCents] using available recycler stock.
     * Uses bounded DFS with memoization over descending denominations (handles non-greedy gaps such as
     * dispensing 60 using 20x3 when 50s are empty).
     */
    fun solveChangePlan(targetCents: Long, stock: List<DenominationStock>): ChangePlan =
        solvePlanInternal(targetCents, stock, exactOnly = true)

    /**
     * Finds the exact change plan if possible, or else the largest payable subset <= [targetCents]
     * from [stock]. Prevents sending doomed DispenseValue commands when only a $20 note (or partial
     * float) is stored in the ITL payout unit.
     */
    fun solveMaxPayablePlan(targetCents: Long, stock: List<DenominationStock>): ChangePlan =
        solvePlanInternal(targetCents, stock, exactOnly = false)

    private fun solvePlanInternal(
        targetCents: Long,
        stock: List<DenominationStock>,
        exactOnly: Boolean
    ): ChangePlan {
        if (targetCents == 0L) {
            return ChangePlan(possible = true, notesToDispense = emptyMap(), totalCents = 0L)
        }
        if (targetCents < 0L) {
            return ChangePlan(false, emptyMap(), 0L, "Negative payout amount")
        }

        val available = stock
            .filter { it.recyclerCount > 0 && it.valueCents > 0 }
            .sortedByDescending { it.valueCents }

        if (available.isEmpty()) {
            return ChangePlan(false, emptyMap(), 0L, "Recycler float empty")
        }

        val values = available.map { it.valueCents }
        val counts = available.map { it.recyclerCount }
        val suffixMax = LongArray(available.size + 1)
        for (i in available.indices.reversed()) {
            suffixMax[i] = suffixMax[i + 1] + values[i] * counts[i]
        }

        if (exactOnly && suffixMax[0] < targetCents) {
            return ChangePlan(false, emptyMap(), 0L, "Insufficient total recycler float")
        }

        val chosen = IntArray(available.size)
        val bestChosen = IntArray(available.size)
        var bestSum = 0L
        val deadStates = HashSet<Long>()

        fun dfs(idx: Int, rem: Long, currentSum: Long): Boolean {
            if (currentSum > bestSum) {
                bestSum = currentSum
                chosen.copyInto(bestChosen)
            }
            if (rem == 0L) return true
            if (idx >= values.size) return false
            if (exactOnly && rem > suffixMax[idx]) return false
            if (!exactOnly && currentSum + suffixMax[idx] <= bestSum) return false

            val stateKey = (idx.toLong() shl 48) xor rem
            if (stateKey in deadStates) return false

            val v = values[idx]
            val maxTake = minOf(counts[idx].toLong(), rem / v).toInt()
            for (take in maxTake downTo 0) {
                chosen[idx] = take
                if (dfs(idx + 1, rem - take * v, currentSum + take * v)) {
                    return true
                }
            }
            chosen[idx] = 0
            if (exactOnly || currentSum + suffixMax[idx] <= bestSum) {
                deadStates.add(stateKey)
            }
            return false
        }

        val exactFound = dfs(0, targetCents, 0L)
        return when {
            exactFound -> {
                val result = linkedMapOf<Long, Int>()
                for (i in available.indices) {
                    if (chosen[i] > 0) result[values[i]] = chosen[i]
                }
                ChangePlan(possible = true, notesToDispense = result, totalCents = targetCents)
            }
            !exactOnly && bestSum > 0L -> {
                val result = linkedMapOf<Long, Int>()
                for (i in available.indices) {
                    if (bestChosen[i] > 0) result[values[i]] = bestChosen[i]
                }
                ChangePlan(
                    possible = false,
                    notesToDispense = result,
                    totalCents = bestSum,
                    reason = "Partial payout possible ($bestSum of $targetCents cents)"
                )
            }
            else -> ChangePlan(false, emptyMap(), 0L, "Cannot form exact change from available notes")
        }
    }

    /**
     * Given [remainingDueCents] and current recycler inventory for [currency], determines which
     * bill denominations should be accepted vs dynamically inhibited on ITL Spectral Payout.
     */
    fun computeDynamicInhibits(
        currency: KioskCurrency,
        remainingDueCents: Long,
        inventory: List<DenominationStock>
    ): CurrencyInhibitDecision {
        val currencyStock = inventory.filter { it.currency == currency }
        val allDenoms = allowedDenominationsFor(currency)
        val allowed = mutableListOf<Long>()
        val inhibited = mutableListOf<Long>()

        for (denom in allDenoms) {
            val stockEntry = currencyStock.firstOrNull { it.valueCents == denom }
            if (stockEntry != null && !stockEntry.allowedByConfig) {
                inhibited.add(denom)
                continue
            }

            if (denom <= remainingDueCents) {
                // Exact or partial payment with no change triggered yet.
                allowed.add(denom)
            } else {
                val potentialChange = denom - remainingDueCents
                val plan = solveChangePlan(potentialChange, currencyStock)
                if (plan.possible) {
                    allowed.add(denom)
                } else {
                    inhibited.add(denom)
                }
            }
        }

        // If every single bill larger than remainingDueCents fails exact change (e.g. $4 owed, $5 bill only),
        // keep smallest bill open ONLY if we explicitly flag exact-change warning, or allow exact bills.
        val exactWarning = inhibited.isNotEmpty()
        val maxAllowed = allowed.maxOrNull() ?: 0L
        val reason = when {
            allowed.isEmpty() -> "No valid notes can settle remaining ${currency.formatCents(remainingDueCents)} without unavailable change."
            inhibited.isNotEmpty() -> "High bills (${inhibited.joinToString { currency.formatCents(it) }}) temporarily disabled due to change float."
            else -> "All ${currency.code} denominations active."
        }

        return CurrencyInhibitDecision(
            currency = currency,
            allowedDenominationsCents = allowed,
            inhibitedDenominationsCents = inhibited,
            maxSingleNoteAcceptedCents = maxAllowed,
            exactChangeWarning = exactWarning,
            reason = reason
        )
    }
}
