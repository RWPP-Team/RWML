/*
 * Copyright (c) 2026 RWPP-Team. All rights reserved.
 *
 * Licensed under the Apache 2.0 license.
 * Full license text: https://github.com/RWPP-Team/RWML/blob/master/LICENSE
 */

plugins {
    `java-library`
}

description = "Shared game-backed UI services; core and UI frameworks do not depend on game classes."

dependencies {
    api(project(":core"))
    compileOnly(files(rootProject.extra["rwmlMappedGameJar"]))
    compileOnly(libs.asm.framework)
}

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(25)) }
}
