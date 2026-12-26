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

import com.google.gson.JsonParser
import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.HyperZoneApi
import icu.h2l.api.db.User
import icu.h2l.api.event.area.GameAreaEnterEvent
import icu.h2l.api.event.area.PlayerAreaTransitionReason
import icu.h2l.api.message.HyperZoneMessagePlaceholder
import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.login.ipjoin.config.IpJoinBroadcastConfig
import io.mockk.every
import io.mockk.mockk
import io.netty.channel.Channel
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.logging.Logger

class IpJoinBroadcastListenerTest {
    private lateinit var messages: RecordingMessageService
    private lateinit var api: HyperZoneApi
    private lateinit var proxy: ProxyServer
    private val hyperPlayersByPlayer = ConcurrentHashMap<Player, HyperZonePlayer>()
    private val logger = Logger.getLogger("ipjoin-test")

    @BeforeEach
    fun setUp() {
        messages = RecordingMessageService()
        messages.bind()
        proxy = mockk(relaxed = true)
        api = mockk(relaxed = true)
        every { api.proxy } returns proxy
        every { api.hyperZonePlayers } returns fakeAccessor()
    }

    @Test
    fun `broadcasts to attached game area players after lookup`() {
        val joining = player(
            "Steve",
            "1.2.3.4",
            attached = true,
            loginMethod = HyperZoneLoginMethod(HyperZoneLoginMethodKind.YGGDRASIL_SKIN_SITE, "Little Skin"),
        )
        val other = player("Alex", "5.6.7.8", attached = true)
        val waiting = player("Waiting", "9.9.9.9", attached = false)
        every { proxy.allPlayers } returns listOf(joining, other, waiting)
        val sent = mutableListOf<Pair<Player, Component>>()
        captureMessages(listOf(joining, other, waiting), sent)

        val lookupIps = mutableListOf<String>()
        val listener = listener { ip ->
            lookupIps += ip
            JsonParser.parseString("""{"region":"中国 广东 潮州"}""").asJsonObject
        }

        listener.onGameAreaEnter(event(joining))

        assertEquals(listOf("1.2.3.4"), lookupIps)
        assertEquals(listOf(joining, other), sent.map { it.first })
        assertEquals(listOf("ipjoin-broadcast.broadcast", "ipjoin-broadcast.broadcast"), sent.map { it.second.plainText() })

        val broadcastCall = messages.calls.last()
        assertEquals("ipjoin-broadcast.broadcast", broadcastCall.key)
        assertEquals(
            listOf(
                HyperZoneMessagePlaceholder.text("player", "Steve"),
                HyperZoneMessagePlaceholder.text("ip", "1.2.3.4"),
                HyperZoneMessagePlaceholder.text("location", "中国 广东 潮州"),
                HyperZoneMessagePlaceholder.component(
                    "login-method",
                    Component.text("ipjoin-broadcast.login-method-yggdrasil-skin-site"),
                ),
                HyperZoneMessagePlaceholder.component("bound-registration", Component.empty()),
            ),
            broadcastCall.placeholders,
        )
        val labelCall = messages.calls.first { it.key == "ipjoin-broadcast.login-method-yggdrasil-skin-site" }
        assertEquals(
            listOf(HyperZoneMessagePlaceholder.text("name", "Little Skin")),
            labelCall.placeholders,
        )
    }

    @Test
    fun `bound login appends profile registration method after login method`() {
        val joining = player(
            "Steve",
            "1.2.3.4",
            attached = true,
            loginMethod = HyperZoneLoginMethod(HyperZoneLoginMethodKind.YGGDRASIL_SKIN_SITE, "Little Skin"),
            registrationMethod = HyperZoneLoginMethod(HyperZoneLoginMethodKind.YGGDRASIL_OFFICIAL, "Mojang Official"),
            registrationKey = "yggdrasil:mojang",
        )
        every { proxy.allPlayers } returns listOf(joining)
        val sent = mutableListOf<Pair<Player, Component>>()
        captureMessages(listOf(joining), sent)

        val listener = listener {
            JsonParser.parseString("""{"region":"广东"}""").asJsonObject
        }
        listener.onGameAreaEnter(event(joining))

        val broadcastCall = messages.calls.last()
        assertEquals("ipjoin-broadcast.broadcast", broadcastCall.key)
        val bound = broadcastCall.placeholders.single { it.name == "bound-registration" }
        assertTrue(bound is HyperZoneMessagePlaceholder.ComponentValue)
        assertEquals(
            "ipjoin-broadcast.bound-registration",
            PlainTextComponentSerializer.plainText().serialize((bound as HyperZoneMessagePlaceholder.ComponentValue).value),
        )
        val boundCall = messages.calls.first { it.key == "ipjoin-broadcast.bound-registration" }
        val registrationPlaceholder = boundCall.placeholders.single { it.name == "profile-registration-method" }
        assertTrue(registrationPlaceholder is HyperZoneMessagePlaceholder.ComponentValue)
        assertTrue(messages.calls.any { it.key == "ipjoin-broadcast.login-method-yggdrasil-official" })
    }

    @Test
    fun `login method labels map to expected message keys`() {
        val recipient = mockk<Player>(relaxed = true)
        val cases = listOf(
            HyperZoneLoginMethod(HyperZoneLoginMethodKind.YGGDRASIL_OFFICIAL) to
                "ipjoin-broadcast.login-method-yggdrasil-official",
            HyperZoneLoginMethod(HyperZoneLoginMethodKind.YGGDRASIL_SKIN_SITE, "Kasini Skin") to
                "ipjoin-broadcast.login-method-yggdrasil-skin-site",
            HyperZoneLoginMethod(HyperZoneLoginMethodKind.FLOODGATE_INTERNATIONAL) to
                "ipjoin-broadcast.login-method-floodgate-international",
            HyperZoneLoginMethod(HyperZoneLoginMethodKind.FLOODGATE_NETEASE) to
                "ipjoin-broadcast.login-method-floodgate-netease",
            HyperZoneLoginMethod(HyperZoneLoginMethodKind.OFFLINE) to
                "ipjoin-broadcast.login-method-offline",
            null to "ipjoin-broadcast.login-method-unknown",
        )

        cases.forEach { (method, expectedKey) ->
            messages.reset()
            IpJoinBroadcastMessages.loginMethodLabel(recipient, method)
            val call = messages.calls.single()
            assertEquals(expectedKey, call.key, "unexpected label key for $method")
            if (method?.kind == HyperZoneLoginMethodKind.YGGDRASIL_SKIN_SITE) {
                assertEquals(
                    listOf(HyperZoneMessagePlaceholder.text("name", "Kasini Skin")),
                    call.placeholders,
                )
            }
        }
    }

    @Test
    fun `login method falls back to channel when credential method is absent`() {
        val joining = player("Steve", "1.2.3.4", attached = true)
        hyperPlayersByPlayer[joining]?.let { hp ->
            every { hp.loginMethod } returns null
            every { hp.authChannelId } returns "offline"
        }
        every { proxy.allPlayers } returns listOf(joining)
        val sent = mutableListOf<Pair<Player, Component>>()
        captureMessages(listOf(joining), sent)

        val listener = listener {
            JsonParser.parseString("""{"region":"广东"}""").asJsonObject
        }
        listener.onGameAreaEnter(event(joining))

        assertTrue(messages.calls.any { it.key == "ipjoin-broadcast.login-method-offline" })
    }

    @Test
    fun `broadcasts once per connection and reuses cache after reconnect`() {
        val joining = player("Steve", "1.2.3.4", attached = true)
        every { proxy.allPlayers } returns listOf(joining)
        val sent = mutableListOf<Pair<Player, Component>>()
        captureMessages(listOf(joining), sent)

        var fetchCount = 0
        val listener = listener {
            fetchCount++
            JsonParser.parseString("""{"region":"广东"}""").asJsonObject
        }

        listener.onGameAreaEnter(event(joining))
        listener.onGameAreaEnter(event(joining))
        assertEquals(1, fetchCount)
        assertEquals(1, sent.size)

        listener.onDisconnect(DisconnectEvent(joining, DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN))
        listener.onGameAreaEnter(event(joining))
        assertEquals(1, fetchCount, "reconnect should reuse the cached location")
        assertEquals(2, sent.size, "reconnect should broadcast again")
    }

    @Test
    fun `lookup failure broadcasts localized unknown placeholder`() {
        val joining = player("Steve", "1.2.3.4", attached = true)
        every { proxy.allPlayers } returns listOf(joining)
        val sent = mutableListOf<Pair<Player, Component>>()
        captureMessages(listOf(joining), sent)

        val listener = listener { throw IOException("boom") }
        listener.onGameAreaEnter(event(joining))

        assertEquals(1, sent.size)
        val unknownCall = messages.calls.first { it.key == "ipjoin-broadcast.unknown" }
        assertEquals(joining, unknownCall.source)
        val broadcastCall = messages.calls.last()
        assertEquals("ipjoin-broadcast.broadcast", broadcastCall.key)
        val location = broadcastCall.placeholders.single { it.name == "location" }
        assertTrue(location is HyperZoneMessagePlaceholder.ComponentValue)
        assertEquals(
            "ipjoin-broadcast.unknown",
            PlainTextComponentSerializer.plainText().serialize((location as HyperZoneMessagePlaceholder.ComponentValue).value),
        )
        val ip = broadcastCall.placeholders.single { it.name == "ip" }
        assertEquals(HyperZoneMessagePlaceholder.text("ip", "1.2.3.4"), ip)
    }

    @Test
    fun `missing ip broadcasts unknown without lookup`() {
        val joining = player("Steve", ip = null, attached = true)
        every { proxy.allPlayers } returns listOf(joining)
        val sent = mutableListOf<Pair<Player, Component>>()
        captureMessages(listOf(joining), sent)

        var fetchCount = 0
        val listener = listener {
            fetchCount++
            JsonParser.parseString("""{"region":"广东"}""").asJsonObject
        }
        listener.onGameAreaEnter(event(joining))

        assertEquals(0, fetchCount)
        assertEquals(1, sent.size)
        val broadcastCall = messages.calls.last()
        val ip = broadcastCall.placeholders.single { it.name == "ip" }
        val location = broadcastCall.placeholders.single { it.name == "location" }
        assertTrue(ip is HyperZoneMessagePlaceholder.ComponentValue)
        assertTrue(location is HyperZoneMessagePlaceholder.ComponentValue)
    }

    @Test
    fun `invalid config skips lookup and broadcast`() {
        val joining = player("Steve", "1.2.3.4", attached = true)
        every { proxy.allPlayers } returns listOf(joining)
        val sent = mutableListOf<Pair<Player, Component>>()
        captureMessages(listOf(joining), sent)

        var fetchCount = 0
        val service = IpJoinLocationService(
            configProvider = { config(format = " ") },
            fetcher = IpJoinLocationFetcher {
                fetchCount++
                JsonParser.parseString("""{"region":"广东"}""").asJsonObject
            },
        )
        val listener = IpJoinBroadcastListener(
            api = api,
            locationService = service,
            configProvider = { config(format = " ") },
            executor = Executor { it.run() },
            logger = logger,
        )

        listener.onGameAreaEnter(event(joining))

        assertEquals(0, fetchCount)
        assertTrue(sent.isEmpty())
    }

    private fun listener(fetcher: IpJoinLocationFetcher): IpJoinBroadcastListener {
        val service = IpJoinLocationService(
            configProvider = { config() },
            fetcher = fetcher,
        )
        return IpJoinBroadcastListener(
            api = api,
            locationService = service,
            configProvider = { config() },
            executor = Executor { it.run() },
            logger = logger,
        )
    }

    private fun event(player: Player): GameAreaEnterEvent {
        return GameAreaEnterEvent(
            proxyPlayer = player,
            hyperZonePlayer = hyperPlayersByPlayer[player] ?: mockk(relaxed = true),
            reason = PlayerAreaTransitionReason.VERIFIED,
        )
    }

    private fun config(
        format: String = "{region}",
        fields: Map<String, String> = mapOf("region" to "region"),
    ): IpJoinBroadcastConfig {
        return IpJoinBroadcastConfig(
            cache = IpJoinBroadcastConfig.CacheConfig(ttlSeconds = 86_400),
            location = IpJoinBroadcastConfig.LocationConfig(format = format, fields = fields),
        )
    }

    private fun player(
        name: String,
        ip: String?,
        attached: Boolean,
        loginMethod: HyperZoneLoginMethod? = null,
        registrationMethod: HyperZoneLoginMethod? = null,
        registrationKey: String? = null,
    ): Player {
        val player = mockk<Player>(relaxed = true)
        every { player.uniqueId } returns UUID.randomUUID()
        every { player.username } returns name
        every { player.remoteAddress } returns if (ip == null) {
            InetSocketAddress.createUnresolved("unknown.invalid", 0)
        } else {
            InetSocketAddress(ip, 12345)
        }
        val hyperPlayer = mockk<HyperZonePlayer>(relaxed = true)
        every { hyperPlayer.hasAttachedUser() } returns attached
        every { hyperPlayer.loginMethod } returns loginMethod
        if (registrationMethod != null) {
            every { hyperPlayer.attachedUser } returns User(
                id = UUID.randomUUID(),
                registrationLoginMethod = registrationMethod,
                registrationLoginMethodKey = registrationKey,
            )
        } else {
            every { hyperPlayer.attachedUser } returns null
        }
        hyperPlayersByPlayer[player] = hyperPlayer
        return player
    }

    private fun captureMessages(
        players: List<Player>,
        sent: MutableList<Pair<Player, Component>>,
    ) {
        players.forEach { player ->
            every { player.sendMessage(any<Component>()) } answers {
                sent += player to firstArg<Component>()
            }
        }
    }

    private fun fakeAccessor(): HyperZonePlayerAccessor {
        return object : HyperZonePlayerAccessor {
            override fun create(
                channel: Channel,
                loginName: String,
                loginUuid: UUID?,
                isOnline: Boolean,
            ): HyperZonePlayer = error("unused")

            override fun getByPlayer(player: Player): HyperZonePlayer {
                return hyperPlayersByPlayer[player] ?: error("missing hyper player")
            }

            override fun getByPlayerOrNull(player: Player): HyperZonePlayer? {
                return hyperPlayersByPlayer[player]
            }

            override fun getByChannel(channel: Channel): HyperZonePlayer = error("unused")

            override fun getByChannelOrNull(channel: Channel): HyperZonePlayer? = null
        }
    }

    private fun Component.plainText(): String {
        return PlainTextComponentSerializer.plainText().serialize(this)
    }
}
