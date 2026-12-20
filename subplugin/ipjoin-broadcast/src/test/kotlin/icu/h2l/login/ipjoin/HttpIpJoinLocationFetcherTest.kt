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

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

class HttpIpJoinLocationFetcherTest {
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val rawQueries = CopyOnWriteArrayList<String>()

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/ok") { exchange ->
            rawQueries += exchange.requestURI.rawQuery ?: ""
            respond(exchange, 200, """{"region":"中国 广东 潮州"}""")
        }
        server.createContext("/fail") { exchange ->
            respond(exchange, 200, """{"status":"fail","message":"bad ip"}""")
        }
        server.createContext("/http500") { exchange ->
            respond(exchange, 500, """{"error":"boom"}""")
        }
        server.createContext("/invalid") { exchange ->
            respond(exchange, 200, "not json")
        }
        server.createContext("/array") { exchange ->
            respond(exchange, 200, "[]")
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @AfterEach
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `fetches json object and encodes ip query parameter`() {
        val fetcher = HttpIpJoinLocationFetcher("$baseUrl/ok?ip={ip}")

        val json = fetcher.fetch("1.2.3.4")
        assertEquals("中国 广东 潮州", json.get("region").asString)

        fetcher.fetch("::1")
        assertTrue(rawQueries.contains("ip=1.2.3.4"), rawQueries.toString())
        assertTrue(rawQueries.contains("ip=%3A%3A1"), rawQueries.toString())
    }

    @Test
    fun `status fail response is reported as io error`() {
        val fetcher = HttpIpJoinLocationFetcher("$baseUrl/fail?ip={ip}")

        val exception = assertThrows(IOException::class.java) { fetcher.fetch("1.2.3.4") }
        assertTrue(exception.message!!.contains("API lookup failed: bad ip"))
    }

    @Test
    fun `non 2xx response is reported as io error`() {
        val fetcher = HttpIpJoinLocationFetcher("$baseUrl/http500?ip={ip}")

        val exception = assertThrows(IOException::class.java) { fetcher.fetch("1.2.3.4") }
        assertEquals("API returned HTTP 500", exception.message)
    }

    @Test
    fun `invalid json response is reported as io error`() {
        val fetcher = HttpIpJoinLocationFetcher("$baseUrl/invalid?ip={ip}")

        val exception = assertThrows(IOException::class.java) { fetcher.fetch("1.2.3.4") }
        assertTrue(exception.message!!.contains("invalid JSON"))
    }

    @Test
    fun `non object json response is rejected`() {
        val fetcher = HttpIpJoinLocationFetcher("$baseUrl/array?ip={ip}")

        val exception = assertThrows(IOException::class.java) { fetcher.fetch("1.2.3.4") }
        assertTrue(exception.message!!.contains("must be a JSON object"))
    }

    @Test
    fun `default endpoint and timeouts match standalone plugin contract`() {
        assertEquals(
            "https://uapis.cn/api/v1/network/ipinfo?ip={ip}",
            HttpIpJoinLocationFetcher.DEFAULT_API_URL_TEMPLATE,
        )
        assertEquals(3_000, HttpIpJoinLocationFetcher.DEFAULT_TIMEOUT_MILLIS)
    }

    private fun respond(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
