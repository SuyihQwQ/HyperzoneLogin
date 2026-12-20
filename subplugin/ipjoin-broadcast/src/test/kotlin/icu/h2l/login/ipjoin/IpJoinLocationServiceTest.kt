/*
 * This file is part of HyperZoneLogin, licensed under the GNU Affero General Public License v3.0 or later.
 *
 * Copyright (C) ksqeib (庆灵) <ksqeib@qq.com>
 * Copyright (C) contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 */

package icu.h2l.login.ipjoin

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import icu.h2l.login.ipjoin.config.IpJoinBroadcastConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class IpJoinLocationServiceTest {
    @Test
    fun `looks up and caches success per ip until ttl expires`() {
        var now = 1_000L
        val fetchedIps = mutableListOf<String>()
        val service = IpJoinLocationService(
            configProvider = { config(ttlSeconds = 60) },
            fetcher = IpJoinLocationFetcher { ip ->
                fetchedIps += ip
                json("""{"region":"中国 广东 潮州"}""")
            },
            clock = { now },
        )

        val first = service.lookup("1.2.3.4")
        assertEquals(IpJoinLocationResult.Found("中国 广东 潮州"), first)
        val second = service.lookup("1.2.3.4")
        assertEquals(IpJoinLocationResult.Found("中国 广东 潮州"), second)
        assertEquals(listOf("1.2.3.4"), fetchedIps, "cached lookup must not call fetch again")

        now += 60_000L
        val third = service.lookup("1.2.3.4")
        assertEquals(IpJoinLocationResult.Found("中国 广东 潮州"), third)
        assertEquals(listOf("1.2.3.4", "1.2.3.4"), fetchedIps, "expired cache entry must be refreshed")
    }

    @Test
    fun `ttl zero disables caching`() {
        var calls = 0
        val service = IpJoinLocationService(
            configProvider = { config(ttlSeconds = 0) },
            fetcher = IpJoinLocationFetcher {
                calls++
                json("""{"region":"广东"}""")
            },
        )

        assertEquals(IpJoinLocationResult.Found("广东"), service.lookup("1.2.3.4"))
        assertEquals(IpJoinLocationResult.Found("广东"), service.lookup("1.2.3.4"))
        assertEquals(2, calls)
    }

    @Test
    fun `formats nested fields and collapses whitespace`() {
        val service = IpJoinLocationService(
            configProvider = {
                config(
                    format = "{country} / {province} / {city}",
                    fields = linkedMapOf(
                        "country" to "data.country",
                        "province" to "data.province",
                        "city" to "data.city",
                    ),
                )
            },
            fetcher = IpJoinLocationFetcher {
                json("""{"data":{"country":"中国","province":"广东","city":"  潮州  "}}""")
            },
        )

        assertEquals(
            IpJoinLocationResult.Found("中国 / 广东 / 潮州"),
            service.lookup("1.2.3.4"),
        )
    }

    @Test
    fun `missing or null fields are replaced with empty text`() {
        val service = IpJoinLocationService(
            configProvider = {
                config(
                    format = "{a}-{b}-{c}",
                    fields = linkedMapOf("a" to "a", "b" to "b", "c" to "c"),
                )
            },
            fetcher = IpJoinLocationFetcher {
                json("""{"a":"X","b":null}""")
            },
        )

        val result = service.lookup("1.2.3.4")
        assertTrue(result is IpJoinLocationResult.Found)
        assertEquals("X--", (result as IpJoinLocationResult.Found).location)
    }

    @Test
    fun `blank formatted location fails`() {
        val service = IpJoinLocationService(
            configProvider = { config(format = "{region}") },
            fetcher = IpJoinLocationFetcher { json("""{"other":"x"}""") },
        )

        val result = service.lookup("1.2.3.4")
        assertTrue(result is IpJoinLocationResult.Failed)
        assertTrue((result as IpJoinLocationResult.Failed).reason.contains("did not contain"))
    }

    @Test
    fun `non primitive field fails`() {
        val service = IpJoinLocationService(
            configProvider = { config(fields = linkedMapOf("region" to "region")) },
            fetcher = IpJoinLocationFetcher { json("""{"region":{"name":"广东"}}""") },
        )

        val result = service.lookup("1.2.3.4")
        assertTrue(result is IpJoinLocationResult.Failed)
        assertTrue((result as IpJoinLocationResult.Failed).reason.contains("not a JSON primitive"))
    }

    @Test
    fun `fetch failure is reported and not cached`() {
        var calls = 0
        val service = IpJoinLocationService(
            configProvider = { config(ttlSeconds = 60) },
            fetcher = IpJoinLocationFetcher {
                calls++
                if (calls == 1) throw IOException("boom") else json("""{"region":"广东"}""")
            },
        )

        val first = service.lookup("1.2.3.4")
        assertTrue(first is IpJoinLocationResult.Failed)
        assertEquals("boom", (first as IpJoinLocationResult.Failed).reason)

        assertEquals(IpJoinLocationResult.Found("广东"), service.lookup("1.2.3.4"))
        assertEquals(2, calls, "failed lookups must not be cached")
    }

    @Test
    fun `invalid config fails without fetching`() {
        var calls = 0
        val invalidConfigs = listOf(
            config(format = " "),
            config(fields = emptyMap()),
            config(fields = linkedMapOf("region" to " ")),
            config(ttlSeconds = -1),
        )
        invalidConfigs.forEach { config ->
            val service = IpJoinLocationService(
                configProvider = { config },
                fetcher = IpJoinLocationFetcher {
                    calls++
                    json("""{"region":"广东"}""")
                },
            )
            val result = service.lookup("1.2.3.4")
            assertTrue(result is IpJoinLocationResult.Failed, "expected failure for $config")
            assertTrue((result as IpJoinLocationResult.Failed).reason.contains("invalid config"))
        }
        assertEquals(0, calls)
    }

    @Test
    fun `clearCache forces new lookup`() {
        var calls = 0
        val service = IpJoinLocationService(
            configProvider = { config(ttlSeconds = 60) },
            fetcher = IpJoinLocationFetcher {
                calls++
                json("""{"region":"广东"}""")
            },
        )

        service.lookup("1.2.3.4")
        service.lookup("1.2.3.4")
        assertEquals(1, calls)

        service.clearCache()
        service.lookup("1.2.3.4")
        assertEquals(2, calls)
    }

    private fun config(
        ttlSeconds: Long = 86_400,
        format: String = "{region}",
        fields: Map<String, String> = mapOf("region" to "region"),
    ): IpJoinBroadcastConfig {
        return IpJoinBroadcastConfig(
            cache = IpJoinBroadcastConfig.CacheConfig(ttlSeconds = ttlSeconds),
            location = IpJoinBroadcastConfig.LocationConfig(format = format, fields = fields),
        )
    }

    private fun json(raw: String): JsonObject {
        return JsonParser.parseString(raw).asJsonObject
    }
}
