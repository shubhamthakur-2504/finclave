package com.finclave.parsers

/**
 * A dedup key is what makes ingestion idempotent: two sightings of the same real-world
 * transaction (a shared receipt today, the statement row next month, a notification later)
 * must produce the same key, and two different transactions must not.
 */
object DedupKeys {

    private val REFERENCED_CHANNELS = setOf(Channel.UPI, Channel.IMPS, Channel.NEFT, Channel.RTGS)

    /** True when the transaction carries a payment-network reference (UPI RRN, IMPS/NEFT/RTGS UTR). */
    fun hasNetworkReference(txn: ParsedTransaction): Boolean {
        val ref = txn.refNo ?: return false
        return txn.channel in REFERENCED_CHANNELS && ref.length >= 9
    }

    /**
     * The network reference identifies a transfer whatever the source. Direction is part of the
     * key because a failed payment and its reversal share one reference.
     */
    fun forReference(refNo: String, direction: Direction): String =
        "ref:${refNo.trim().uppercase().trimStart('0')}:${direction.name.first()}"

    /**
     * Keys for every row of one statement, in the statement's (chronological) order.
     * Rows without a network reference are keyed by their content; importing an overlapping
     * statement of the same account later yields the same keys for the shared rows.
     */
    fun forStatement(accountKey: String, transactions: List<ParsedTransaction>): List<String> {
        val seen = HashMap<String, Int>()
        return transactions.map { txn ->
            val base = if (hasNetworkReference(txn)) forReference(txn.refNo!!, txn.direction) else contentKey(accountKey, txn)
            val occurrence = (seen[base] ?: 0) + 1
            seen[base] = occurrence
            // Two rows on one day that are otherwise indistinguishable (two ₹10 chais) stay distinct.
            if (occurrence == 1) base else "$base#$occurrence"
        }
    }

    /**
     * The key for one transaction seen on its own (a bank SMS, a UPI app notification). It is the
     * same key its statement row gets later: the network reference when there is one, otherwise
     * date, amount and running balance, which a bank SMS usually states.
     */
    fun forSingle(accountKey: String, txn: ParsedTransaction): String =
        if (hasNetworkReference(txn)) forReference(txn.refNo!!, txn.direction) else contentKey(accountKey, txn)

    private fun contentKey(accountKey: String, txn: ParsedTransaction): String {
        val shared = "st:$accountKey:${txn.date}:${txn.direction.name.first()}:${txn.amountPaise}"
        // The running balance pins a row down better than its wording, which differs between export formats.
        val balance = txn.balanceAfterPaise
        if (balance != null) return "$shared:b$balance"
        val wording = txn.narration.orEmpty().uppercase().filter { it.isLetterOrDigit() }
        return "$shared:n${Integer.toHexString(wording.hashCode())}"
    }
}
