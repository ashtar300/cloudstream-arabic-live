# Arabic Live TV for CloudStream

A CloudStream plugin with Arabic-language live TV channels, five home rows by category, named in Arabic: أخبار, عام, ترفيه, رياضة, دين.

Add this repository in CloudStream (Settings → Extensions → Add repository), or in the desktop app:

```
https://raw.githubusercontent.com/ashtar300/cloudstream-arabic-live/master/repo.json
```

## Where the channels come from

The plugin reads [iptv-org](https://github.com/iptv-org/iptv)'s public Arabic-language playlists
(`languages/ara.m3u`, `arb.m3u`, `arz.m3u`, `pga.m3u`) together with `api/streams.json` at run time,
at most every 30 minutes, to include all available feeds and backup mirrors for each Arabic channel
without duplicating channels across home rows or repeating stream URLs. Nothing is hosted here;
iptv-org lists links to streams made public by their owners, and some are third-party mirrors,
geo-blocked or not on 24/7.

## Building

GitHub Actions builds the plugin on every push to `master` and publishes `ArabicLiveTV.cs3` and
`plugins.json` to the `builds` branch. Locally: `./gradlew make makePluginsJson` (needs the Android SDK).

Based on [recloudstream/TestPlugins](https://github.com/recloudstream/TestPlugins).
