package com.yuguang.lumo.ui.list

/** 保证小屏和放大字号下每个入口能换行，不把五个图标硬挤进一排。 */
internal fun featureHubColumns(widthDp: Float, fontScale: Float): Int {
    val effectiveWidth = widthDp / fontScale.coerceAtLeast(1f)
    return when {
        effectiveWidth >= 480f -> 3
        effectiveWidth >= 248f -> 2
        else -> 1
    }
}
