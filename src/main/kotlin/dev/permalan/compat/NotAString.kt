// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

/** What `JsonElement.getAsString` throws, without the place it happened at: see `RctTextMixin`. */
object NotAString : UnsupportedOperationException("not a string") {
    private fun readResolve(): Any = NotAString

    override fun fillInStackTrace(): Throwable = this
}
