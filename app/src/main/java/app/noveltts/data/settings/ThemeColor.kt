package app.noveltts.data.settings

/** A portable appearance preference; system wallpaper colors themselves are never stored. */
enum class ThemeColor(val label: String) {
    TEAL("书墨青"),
    BLUE("霁蓝"),
    INDIGO("紫檀靛"),
    ROSE("绯梅"),
    AMBER("暖陶"),
    SLATE("松烟墨"),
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
