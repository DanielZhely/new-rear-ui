package com.newrearui.launcher.data

/**
 * "Match the front notifications": which of the back's cards stay, given the keys of the
 * notifications on the front now. A card stays while its notification is there.
 *
 * A CARD WITH NO KEY GOES TOO. They used to be left alone ("saved before cards carried a key"),
 * but every real card has carried one since, and the ones without were copies the settings'
 * preview had written into the panel's list (RearDialView.saveHistory): left alone, nothing
 * could ever clear them. Matching the front means the list is the front's.
 */
object NoticeMatch {
    fun matches(itemKey: String, activeKey: String): Boolean =
        itemKey.isNotEmpty() && activeKey.isNotEmpty() &&
            (itemKey == activeKey || itemKey.startsWith("$activeKey\u0000"))

    fun keep(keys: List<String>, active: Set<String>): List<Boolean> =
        keys.map { key -> active.any { matches(key, it) } }
}
