package com.example.aicontrol.ui.theme

/*
 * 颜色字符串工具：刻意不依赖 Compose / android.graphics，
 * 这样它能被纯 JVM 单测覆盖（见 TextModeTest）。
 */

/** 把 `#RRGGBB` / `#AARRGGBB` / `RRGGBB` 解析成 ARGB Long；非法返回 null。 */
fun parseColorHex(raw: String?): Long? {
    val s = raw?.trim()?.removePrefix("#") ?: return null
    if (s.length != 6 && s.length != 8) return null
    if (s.any { it !in "0123456789abcdefABCDEF" }) return null
    val rgba = s.toLong(16)
    return if (s.length == 6) 0xFF000000L or rgba else rgba
}

/** 把 ARGB Long 渲染成 `#RRGGBB`，供输入框回显。 */
fun formatColorHex(argb: Long): String =
    "#" + (argb and 0xFFFFFFL).toString(16).padStart(6, '0').uppercase()
