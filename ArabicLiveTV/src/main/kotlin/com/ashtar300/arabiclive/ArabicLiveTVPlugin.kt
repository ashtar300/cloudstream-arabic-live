package com.ashtar300.arabiclive

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class ArabicLiveTVPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(ArabicLiveTVProvider())
    }
}
