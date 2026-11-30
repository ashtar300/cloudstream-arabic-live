// Use an integer for version numbers
version = 4

cloudstream {
    description = "Arabic-language live TV channels from the public iptv-org lists, grouped by category: news, general, entertainment, sports, religious."
    authors = listOf("ashtar300")

    /**
     * Status int as one of the following:
     * 0: Down
     * 1: Ok
     * 2: Slow
     * 3: Beta-only
     **/
    status = 1

    tvTypes = listOf("Live")

    requiresResources = false
    language = "ar"

    iconUrl = "https://github.com/iptv-org.png"
}

android {
    namespace = "com.ashtar300.arabiclive"
}
