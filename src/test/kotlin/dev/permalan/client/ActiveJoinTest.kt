// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.client

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ActiveJoinTest {
    private fun join(cloud: String = "w", role: String = ActiveJoin.ROLE_GUEST) =
        ActiveJoin.set(cloudId = cloud, accountId = "a", worldName = "World", selfName = "me", role = role)

    private val rejoins get() = ActiveJoin.current()?.rejoins

    @AfterTest
    fun clear() = ActiveJoin.clear()

    @Test
    fun `counts the attempts to get back in until one works`() {
        join()
        assertEquals(0, rejoins)
        ActiveJoin.markInWorld()
        ActiveJoin.markPrompting()
        join()
        assertEquals(1, rejoins)
        ActiveJoin.markPrompting()
        join()
        assertEquals(2, rejoins)
        ActiveJoin.markInWorld()
        assertEquals(0, rejoins)
    }

    @Test
    fun `another world or hosting it starts from nothing`() {
        join()
        ActiveJoin.markPrompting()
        join("other")
        assertEquals(0, rejoins)
        ActiveJoin.markPrompting()
        join("other", ActiveJoin.ROLE_HOST)
        assertEquals(0, rejoins)
    }
}
