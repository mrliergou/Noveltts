package app.noveltts.data.settings

/** A portable appearance preference; system wallpaper colors themselves are never stored. */
enum class ThemeColor(val label: String) {
    TEAL("青绿"),
    BLUE("海蓝"),
    INDIGO("靛蓝"),
    ROSE("玫瑰"),
    AMBER("琥珀"),
    SLATE("石墨"),
    SYSTEM("系统壁纸"),
    ;

    fun effective(dynamicSupported: Boolean): ThemeColor =
        if (this == SYSTEM && !dynamicSupported) DEFAULT else this

    companion object {
        val DEFAULT = TEAL
        fun fromStorage(value: String?): ThemeColor =
            entries.firstOrNull { it.name.equals(value?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}
