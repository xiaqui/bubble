package com.xiaqui.bubble

internal const val READING_MODE = "reading_mode"

internal enum class ReadingMode(val preference: String, val expandsOnRecognition: Boolean) {
    FULL_AUTO("full_auto", true),
    SELECT_BUBBLE("select_bubble", false);

    val closesOnImageTap: Boolean get() = this == SELECT_BUBBLE
    val allowsPageTurn: Boolean get() = this == FULL_AUTO

    fun allowsImageSwipe(normalReading: Boolean): Boolean = normalReading && this == FULL_AUTO

    fun nextEnabled(hasNext: Boolean): Boolean = hasNext || allowsPageTurn

    companion object {
        fun fromPreference(value: String?): ReadingMode =
            entries.firstOrNull { it.preference == value } ?: FULL_AUTO
    }
}
