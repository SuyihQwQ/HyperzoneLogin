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

import icu.h2l.gradle.needPackageCompileOnly

plugins {
    alias(libs.plugins.kotlin)
    id("icu.h2l.runtime-dependencies")
}

dependencies {
    // Build as a standalone Velocity plugin; reference API at compile time only.
    // 不依赖其他认证模块的类：目标模块表结构由本模块 api/db 下的镜像 Table 定义。
    compileOnly(project(":api"))

    compileOnly(libs.velocityApi)
    compileOnly(libs.brigadier)

    // 源库 JDBC 驱动与 H2 由运行库清单在启动时下载注入，保证独立部署时可用。
    needPackageCompileOnly(libs.h2)
    needPackageCompileOnly(libs.sqliteJdbc)
    needPackageCompileOnly(libs.mysql)

    compileOnly(libs.exposedCore)
    compileOnly(libs.exposedJdbc)

    compileOnly(libs.configurateHocon)
    compileOnly(libs.configurateExtraKotlin)

    testImplementation(platform(libs.junitBom))
    testImplementation(libs.junitJupiter)
    testImplementation(project(":api"))
    testImplementation(libs.velocityApi)
    testImplementation(libs.configurateHocon)
    testImplementation(libs.tomlj)
    testImplementation(libs.configurateExtraKotlin)
    testImplementation(libs.exposedCore)
    testImplementation(libs.exposedJdbc)
    testImplementation("io.mockk:mockk:1.13.17")
    testRuntimeOnly(libs.junitPlatformLauncher)
}

tasks.test {
    useJUnitPlatform()
}

