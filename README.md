# Arabic Live TV for CloudStream

A CloudStream plugin with Arabic-language live TV channels, five home rows by category, named in Arabic: أخبار, عام, ترفيه, رياضة, دين.

Add this repository in CloudStream (Settings → Extensions → Add repository), or in the desktop app:

```
https://raw.githubusercontent.com/ashtar300/cloudstream-arabic-live/master/repo.json
```

## Where the channels come from

The plugin combines [iptv-org](https://github.com/iptv-org/iptv)'s public Arabic-language playlists
(`languages/ara.m3u`, `arb.m3u`, `arz.m3u`, `pga.m3u`) and `api/streams.json` with
[Free-TV/IPTV](https://github.com/Free-TV/IPTV)'s curated Arabic playlists at run time, at most every
30 minutes, to include all available channels, feeds, and backup mirrors without repeating channels
across home rows or duplicating stream URLs. Nothing is hosted here; both repositories list public
streams, and some are third-party relays, geo-blocked, or not on 24/7.

## Building

GitHub Actions builds the plugin on every push to `master` and publishes `ArabicLiveTV.cs3` and
`plugins.json` to the `builds` branch. Locally: `./gradlew make makePluginsJson` (needs the Android SDK).

Based on [recloudstream/TestPlugins](https://github.com/recloudstream/TestPlugins).
