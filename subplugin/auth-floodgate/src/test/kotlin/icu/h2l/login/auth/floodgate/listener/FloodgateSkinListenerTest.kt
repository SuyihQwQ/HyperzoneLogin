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

package icu.h2l.login.auth.floodgate.listener

import com.velocitypowered.api.event.EventManager
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.util.GameProfile
import icu.h2l.api.HyperZoneApi
import icu.h2l.api.event.area.GameAreaEnterEvent
import icu.h2l.api.event.area.PlayerAreaTransitionReason
import icu.h2l.api.event.profile.ProfileAuthenticatedEvent
import icu.h2l.api.player.ClientLoginIdentity
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.HyperZonePlayerAccessor
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.geysermc.floodgate.api.FloodgateApi
import org.geysermc.floodgate.api.event.skin.SkinApplyEvent
import org.geysermc.floodgate.api.player.FloodgatePlayer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.CompletableFuture

class FloodgateSkinListenerTest {
    private lateinit var api: HyperZoneApi
    private lateinit var proxy: ProxyServer
    private lateinit var eventManager: EventManager
    private lateinit var playerAccessor: HyperZonePlayerAccessor
    private lateinit var floodgateApi: FloodgateApi
    private lateinit var floodgatePlayer: FloodgatePlayer
    private lateinit var proxyPlayer: Player
    private lateinit var hyperPlayer: HyperZonePlayer
    private lateinit var listener: FloodgateSkinListener
    private val loginUuid = UUID.fromString("11111111-1111-1111-1111-111111111111")

    @BeforeEach
    fun setUp() {
        eventManager = mockk()
        every { eventManager.fire(any<Any>()) } answers {
            CompletableFuture.completedFuture(firstArg<Any>())
        }
        proxyPlayer = proxyPlayer()
        hyperPlayer = hyperPlayer()

        proxy = mockk(relaxed = true)
        every { proxy.eventManager } returns eventManager
        every { proxy.allPlayers } returns listOf(proxyPlayer)
        every { proxy.getPlayer(loginUuid) } returns java.util.Optional.of(proxyPlayer)

        playerAccessor = mockk(relaxed = true)
        every { playerAccessor.getByPlayerOrNull(proxyPlayer) } returns hyperPlayer
        every { playerAccessor.getByPlayer(proxyPlayer) } returns hyperPlayer

        api = mockk(relaxed = true)
        every { api.proxy } returns proxy
        every { api.hyperZonePlayers } returns playerAccessor

        floodgatePlayer = mockk(relaxed = true)
        every { floodgatePlayer.correctUniqueId } returns loginUuid
        every { floodgatePlayer.isLinked } returns false
        floodgateApi = mockk(relaxed = true)
        every { floodgateApi.getPlayer(loginUuid) } returns floodgatePlayer
        every { floodgateApi.players } returns listOf(floodgatePlayer)

        listener = FloodgateSkinListener(api, floodgateApi, java.util.logging.Logger.getLogger("test"))
    }

    @Test
    fun `skin apply event writes proxy properties and fires profile authenticated event`() {
        val skin = skinData("value-1", "signature-1")
        val event = mockk<SkinApplyEvent>(relaxed = true)
        every { event.isCancelled } returns false
        every { event.player() } returns floodgatePlayer
        every { event.newSkin() } returns skin

        listener.handleSkinApply(event)

        val properties = slot<List<GameProfile.Property>>()
        verify(exactly = 1) { proxyPlayer.setGameProfileProperties(capture(properties)) }
        val textures = properties.captured.single { it.name == "textures" }
        assertEquals("value-1", textures.value)
        assertEquals("signature-1", textures.signature)

        val profileEvent = slot<ProfileAuthenticatedEvent>()
        verify(exactly = 1) { eventManager.fire(capture(profileEvent)) }
        assertEquals("floodgate", profileEvent.captured.entryId)
        assertEquals(hyperPlayer, profileEvent.captured.hyperZonePlayer)
        val eventTextures = profileEvent.captured.authenticatedProfile.properties.single { it.name == "textures" }
        assertEquals("value-1", eventTextures.value)
    }

    @Test
    fun `cancelled skin apply event is ignored`() {
        val event = mockk<SkinApplyEvent>(relaxed = true)
        every { event.isCancelled } returns true

        listener.handleSkinApply(event)

        verify(exactly = 0) { eventManager.fire(any<Any>()) }
        verify(exactly = 0) { proxyPlayer.setGameProfileProperties(any()) }
    }

    @Test
    fun `game area enter uses uploaded skin property fallback`() {
        val skin = skinData("value-2", "signature-2")
        every { floodgatePlayer.getProperty<Any?>("skin_uploaded") } returns skin

        listener.onGameAreaEnter(GameAreaEnterEvent(proxyPlayer, hyperPlayer, PlayerAreaTransitionReason.VERIFIED))

        verify(exactly = 1) { proxyPlayer.setGameProfileProperties(any()) }
        verify(exactly = 1) { eventManager.fire(any<ProfileAuthenticatedEvent>()) }
    }

    @Test
    fun `linked floodgate player keeps java skin`() {
        every { floodgatePlayer.isLinked } returns true
        val skin = skinData("value-3", "signature-3")
        every { floodgatePlayer.getProperty<Any?>("skin_uploaded") } returns skin

        listener.onGameAreaEnter(GameAreaEnterEvent(proxyPlayer, hyperPlayer, PlayerAreaTransitionReason.VERIFIED))

        verify(exactly = 0) { proxyPlayer.setGameProfileProperties(any()) }
        verify(exactly = 0) { eventManager.fire(any<Any>()) }
    }

    @Test
    fun `duplicate skin data is only applied once`() {
        val skin = skinData("same-value", "same-signature")
        val event = mockk<SkinApplyEvent>(relaxed = true)
        every { event.isCancelled } returns false
        every { event.player() } returns floodgatePlayer
        every { event.newSkin() } returns skin

        listener.handleSkinApply(event)
        listener.handleSkinApply(event)

        verify(exactly = 1) { eventManager.fire(any<ProfileAuthenticatedEvent>()) }
    }

    private fun skinData(value: String, signature: String): SkinApplyEvent.SkinData {
        val skin = mockk<SkinApplyEvent.SkinData>()
        every { skin.value() } returns value
        every { skin.signature() } returns signature
        return skin
    }

    private fun proxyPlayer(): Player {
        val player = mockk<Player>(relaxed = true)
        every { player.uniqueId } returns loginUuid
        every { player.username } returns "BedrockPlayer"
        every { player.isActive } returns true
        every { player.gameProfile } returns GameProfile(loginUuid, "BedrockPlayer", emptyList())
        return player
    }

    private fun hyperPlayer(): HyperZonePlayer {
        val player = mockk<HyperZonePlayer>(relaxed = true)
        every { player.loginIdentity } returns ClientLoginIdentity("BedrockPlayer", loginUuid)
        every { player.activeInGameProfile } returns null
        every { player.getProxyPlayerOrNull() } returns proxyPlayer
        every { player.logLabel } returns "BedrockPlayer"
        return player
    }
}
