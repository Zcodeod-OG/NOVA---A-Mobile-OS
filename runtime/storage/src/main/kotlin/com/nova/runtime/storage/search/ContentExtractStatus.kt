package com.nova.runtime.storage.search

/** Tracks on-device body extraction lifecycle for indexed documents. */
object ContentExtractStatus {
    const val NOT_TRIED = "NOT_TRIED"
    const val SUCCESS = "SUCCESS"
    const val EMPTY = "EMPTY"
    const val FAILED = "FAILED"

    fun resolve(content: String?, extractionFailed: Boolean): String =
        when {
            extractionFailed -> FAILED
            content.isNullOrBlank() -> EMPTY
            else -> SUCCESS
        }

    fun needsBackgroundExtraction(status: String): Boolean =
        status == NOT_TRIED || status == FAILED || status == EMPTY

    fun needsForceExtraction(status: String, contentText: String?): Boolean =
        status != SUCCESS ||
            contentText.isNullOrBlank() ||
            (contentText.contains('<') && contentText.contains("</"))

    /**
     * True while a retry would only repeat a full OCR pass that already found no text.
     * FAILED is never held back: opening the file can start working as soon as the user
     * grants access.
     */
    fun isEmptyRetryCoolingDown(
        status: String,
        extractedAt: Long?,
        now: Long = System.currentTimeMillis(),
    ): Boolean =
        status == EMPTY && extractedAt != null && now - extractedAt in 0 until EMPTY_RETRY_COOLDOWN_MS

    const val EMPTY_RETRY_COOLDOWN_MS = 6L * 60 * 60 * 1000

    /** Compact debug label: "123 chars extracted" / "0 chars extracted" / "extract failed". */
    fun debugLabel(status: String?, contentCharCount: Int): String? =
        when (status) {
            SUCCESS -> "$contentCharCount chars extracted"
            EMPTY -> "0 chars extracted"
            FAILED -> "extract failed — will retry"
            NOT_TRIED -> if (contentCharCount > 0) {
                "$contentCharCount chars extracted"
            } else {
                "extract pending"
            }
            else -> if (contentCharCount > 0) "$contentCharCount chars extracted" else null
        }
}
