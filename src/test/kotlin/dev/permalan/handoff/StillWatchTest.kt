package dev.permalan.handoff

import kotlin.test.Test
import kotlin.test.assertEquals

class StillWatchTest {
    private fun stack(vararg at: String) = at.map { StackTraceElement(it.substringBefore('#'), it.substringAfter('#'), null, 1) }.toTypedArray()

    @Test
    fun `the first class that is not the game's own is to blame`() = assertEquals(
        "owmii.powah.lib.client.wiki.Wiki",
        StillWatch.blame(stack("java.util.HashMap#get", "net.minecraft.class_1863#method_30027", "owmii.powah.lib.client.wiki.Wiki$\$Lambda$1/0x1#accept", "net.minecraft.class_310#method_1523")),
    )

    @Test
    fun `what a mod adds to the game carries its name`() = assertEquals(
        "mod patchouli",
        StillWatch.blame(stack("java.util.HashMap#get", "net.minecraft.class_632#handler\$lgn000\$patchouli\$onSync", "net.minecraft.class_310#method_1523")),
    )

    @Test
    fun `without a mod it is the game`() = assertEquals(
        "the game",
        StillWatch.blame(stack("java.lang.Object#wait", "net.minecraft.class_310#handler\$abc000\$permalan\$here")),
    )
}
