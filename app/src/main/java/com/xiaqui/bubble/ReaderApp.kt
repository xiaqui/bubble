package com.xiaqui.bubble

internal enum class ReaderApp(val preference: String, val packages: Set<String>) {
    BOOKLIVE("booklive", BOOKLIVE_PACKAGES),
    KOBO("kobo", setOf("jp.co.rakuten.kobo", "com.kobobooks.android"));

    fun <T : Any> findLaunch(resolve: (String) -> T?, packageOf: (T) -> String?): T? =
        packages.firstNotNullOfOrNull { pkg -> resolve(pkg)?.takeIf { packageOf(it) == pkg } }

    fun <T : Any> acceptsLaunch(pkg: String, requested: T, resolve: (String) -> T?): Boolean =
        pkg in packages && resolve(pkg) == requested

    fun supportsCaptureMode(fixed: Boolean, diagnostics: Boolean): Boolean =
        this == BOOKLIVE || !fixed && !diagnostics

    fun allowsPageTurn(api: Int): Boolean = this == BOOKLIVE && api >= 24

    companion object {
        fun fromPreference(value: String?): ReaderApp = parse(value) ?: BOOKLIVE

        fun parse(value: String?): ReaderApp? = entries.firstOrNull { it.preference == value }
    }
}
