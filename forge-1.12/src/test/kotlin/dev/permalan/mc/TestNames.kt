// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mc

import net.minecraft.nbt.NBTTagCompound
import net.minecraft.util.text.Style
import net.minecraft.util.text.TextComponentTranslation
import net.minecraft.util.text.TextFormatting

// Modern names that only the tests use.

/** A style of 1.12.2 has one of the 16 colours itself. */
object TextColor {
    fun fromLegacyFormat(format: TextFormatting): TextFormatting = format
}

val TextComponentTranslation.args: Array<Any?> get() = formatArgs
fun NBTTagCompound.putInt(key: String, value: Int) = setInteger(key, value)

/** The texts of 1.12.2 tell their siblings themselves. */
@Suppress("UNUSED_PARAMETER")
fun Style.applyTo(parent: Style): Style = createDeepCopy()
val Style.isBold: Boolean get() = bold
val Style.isItalic: Boolean get() = italic
val Style.isUnderlined: Boolean get() = underlined
val Style.isStrikethrough: Boolean get() = strikethrough
val Style.isObfuscated: Boolean get() = obfuscated
