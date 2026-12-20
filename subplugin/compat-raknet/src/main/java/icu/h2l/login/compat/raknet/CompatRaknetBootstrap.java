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

package icu.h2l.login.compat.raknet;

import com.google.inject.Inject;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.proxy.ProxyServer;

public final class CompatRaknetBootstrap {
    private final CompatRaknetPlugin delegate;

    @Inject
    public CompatRaknetBootstrap(ProxyServer server) {
        this.delegate = new CompatRaknetPlugin(server);
    }

    /**
     * Runs after the main plugin's normal-order onEnable so the API and client channel handler
     * registry are ready before this module requests deferred login-handler placement.
     */
    @Subscribe(order = PostOrder.LAST)
    public void onEnable(ProxyInitializeEvent event) {
        this.delegate.onEnable(event);
    }
}
