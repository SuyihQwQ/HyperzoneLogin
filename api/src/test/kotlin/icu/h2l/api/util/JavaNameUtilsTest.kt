/*
 * This file is part of HyperZoneLogin, licensed under the GNU Affero General Public License v3.0 or later.
 */

package icu.h2l.api.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class JavaNameUtilsTest {
    @Test
    fun `sanitizes Chinese name to valid ASCII with stable UUID suffix`() {
        val uuid = UUID.fromString("00000000-0000-0000-0000-0000a7783ed2")
        val name = JavaNameUtils.sanitize("投93", uuid)
        assertEquals("93_783ed2", name)
        assertTrue(JavaNameUtils.isValid(name))
        assertEquals(name, JavaNameUtils.sanitize("投93", uuid))
    }

    @Test
    fun `valid names are unchanged`() {
        assertEquals("Steve", JavaNameUtils.sanitize("Steve", UUID.randomUUID()))
        assertTrue(JavaNameUtils.isValid("A_1"))
        assertFalse(JavaNameUtils.isValid("投93"))
    }

    @Test
    fun `all non ascii and long names stay within sixteen valid chars`() {
        val uuid = UUID.fromString("00000000-0000-0000-0000-0000abfd494b")
        val n = JavaNameUtils.sanitize("臭果冻香果冻大号", uuid)
        assertTrue(JavaNameUtils.isValid(n), n)
        val long = JavaNameUtils.sanitize("a_very_long_netease_name_123", uuid)
        assertTrue(JavaNameUtils.isValid(long), long)
        assertTrue(long.length <= 16)
    }
}
