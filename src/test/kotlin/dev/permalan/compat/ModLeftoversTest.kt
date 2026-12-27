// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.compat

import kotlin.test.Test
import kotlin.test.assertSame

class ModLeftoversTest {

    class Index {
        companion object {
            @JvmField
            val EMPTY = Index()
        }
    }

    object Holder {
        var current = Index()

        @JvmStatic
        fun set(index: Index) {
            current = index
        }
    }

    @Test
    fun `what the host sent is replaced by the empty value`() {
        ModLeftovers.emptyHolder(Holder::class.java.name, Index::class.java.name)
        assertSame(Index.EMPTY, Holder.current)
    }

    @Test
    fun `nothing happens without the mod or with another version of it`() {
        ModLeftovers.clear()
        ModLeftovers.emptyHolder(Index::class.java.name, Index::class.java.name)
    }
}
