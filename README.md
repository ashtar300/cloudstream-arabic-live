# Arabic Live TV for CloudStream

A CloudStream plugin with Arabic-language live TV channels, five home rows by category, named in Arabic: أخبار, عام, ترفيه, رياضة, دين.

Add this repository in CloudStream (Settings → Extensions → Add repository), or in the desktop app:

```
https://raw.githubusercontent.com/ashtar300/cloudstream-arabic-live/master/repo.json
```

## Disclaimer

**This repository does not host, store, stream, proxy, rebroadcast, or distribute any TV channels, video files, or copyrighted media.**

- No media streams or channel URLs are stored in this repository.
- This project only contains open-source client code for CloudStream that fetches and parses publicly available third-party M3U playlists ([iptv-org/iptv](https://github.com/iptv-org/iptv) and [Free-TV/IPTV](https://github.com/Free-TV/IPTV)) directly on the user's device at runtime.
- The maintainers of this repository have no affiliation with, and no control over, any external stream providers or the availability, legality, or content of third-party streams.
- All trademarks, logos, and channel names belong to their respective owners. Any copyright, DMCA, or content removal requests should be directed to the upstream stream hosts or the respective public playlist maintainers.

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
