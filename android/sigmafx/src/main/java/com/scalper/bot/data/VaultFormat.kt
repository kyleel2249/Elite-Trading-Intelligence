package com.scalper.bot.data

/** Which input of the API vault form a validation problem belongs to. */
enum class VaultField { KEY, SECRET, EXTRA }

data class VaultProblem(val field: VaultField, val message: String)

/**
 * Pure (Android-free) helpers for the API vault: venue naming, masking and input validation.
 * Kept separate from [SecureStore] so the rules can be unit-tested on the JVM.
 */
object VaultFormat {
    val VENUES: List<String> = listOf("Bitget")

    private const val MAX_KEY = 256
    private const val MAX_SECRET = 512
    private const val MAX_EXTRA = 512

    fun normalizeVenue(venue: String): String = venue.trim().lowercase()

    fun displayName(venue: String): String = when (normalizeVenue(venue)) {
        "bitget" -> "Bitget"
        else -> venue.trim()
    }

    /** Shows only the last four characters of a credential. */
    fun mask(value: String): String = if (value.length <= 4) "••••" else "••••" + value.takeLast(4)

    /** Venue-specific form labels: key, secret, extra (null when the venue has no third field). */
    fun labels(venue: String): Triple<String, String, String?> = when (normalizeVenue(venue)) {
        "bitget" -> Triple("Bitget API Key", "Bitget API Secret", "Bitget Passphrase")
        else -> Triple("${displayName(venue)} API Key", "${displayName(venue)} API Secret", null)
    }

    /** Returns the first problem found, or null when the input can be stored. */
    fun validate(venue: String, key: String, secret: String, extra: String): VaultProblem? {
        val v = normalizeVenue(venue)
        if (v !in VENUES.map { normalizeVenue(it) }) {
            return VaultProblem(VaultField.KEY, "Unknown venue \"${venue.trim()}\".")
        }
        val name = displayName(v)
        val cleanKey = key.trim()
        val cleanSecret = secret.trim()
        val cleanExtra = extra.trim()

        if (cleanKey.isEmpty()) {
            return VaultProblem(VaultField.KEY, "Enter your $name API key.")
        }
        if (cleanKey.length > MAX_KEY) {
            return VaultProblem(VaultField.KEY, "That value is too long to be a valid $name API key.")
        }
        if (cleanKey.any { it.isWhitespace() }) {
            return VaultProblem(VaultField.KEY, "This field contains spaces or line breaks. Copy it again without them.")
        }

        if (cleanSecret.isEmpty()) {
            return VaultProblem(VaultField.SECRET, "Enter your $name API secret.")
        }
        if (cleanSecret.length > MAX_SECRET) {
            return VaultProblem(VaultField.SECRET, "That value is too long to be a valid $name secret.")
        }
        if (cleanSecret.any { it.isWhitespace() }) {
            return VaultProblem(VaultField.SECRET, "This field contains spaces or line breaks. Copy it again without them.")
        }

        when (v) {
            "bitget" -> {
                if (cleanExtra.isEmpty()) return VaultProblem(VaultField.EXTRA, "Enter your Bitget API passphrase.")
                if (cleanExtra.length > MAX_EXTRA || cleanExtra.any { it == '\n' || it == '\r' }) {
                    return VaultProblem(VaultField.EXTRA, "The passphrase is not valid. Enter it on a single line.")
                }
            }
        }
        return null
    }
}
