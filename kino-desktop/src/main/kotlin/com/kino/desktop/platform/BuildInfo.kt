package com.kino.desktop.platform

import java.util.Properties

object BuildInfo {
    private val props: Properties = Properties().apply {
        runCatching {
            BuildInfo::class.java.classLoader
                ?.getResourceAsStream("kino-build-info.properties")
                ?.use { load(it) }
        }
    }

    val VERSION_NAME: String = props.getProperty("version", "1.1.2")
    val GIT_SHA: String = props.getProperty("gitSha", "dev")
    val BUILD_DATE: String = props.getProperty("buildDate", "unknown")
    val BUILD_ID: String = "$VERSION_NAME-$GIT_SHA-$BUILD_DATE"
    val DISPLAY_VERSION: String = "Version $VERSION_NAME (build $GIT_SHA, $BUILD_DATE)"
}
