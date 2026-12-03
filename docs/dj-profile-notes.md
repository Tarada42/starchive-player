# DJ profile sheet — where it stands, what's next

Shipped in **1.6.9 / 1.6.10** (`AboutDjScreen.kt`). Data comes from `/api/dj-profile?dj=<id>`
(bio, socials, avatar, display name, live block, followers) plus `/api/tracks?artist=<id>` for
the set count and newest set. Two requests per open, nothing downloaded.

## Done

- Artwork header (blurred), circular avatar, LIVE badge tied to `live.isLive`
- Name from the profile, `twitch.tv/<id>` handle
- Stats row: SETS · LATEST · FOLLOWERS (followers only when the API returns a number)
- LIVE NOW card with viewer count and the stream title
- LATEST SET row with thumbnail, size and relative age
- Bio card, social links (open in browser)
- Reachable from list rows and from grid tiles (added in 1.6.10)

## Known gaps, roughly in value order

1. **Nothing on the sheet is playable.** The latest-set row is inert and there is no "Play live"
   action, so the sheet is read-only. Wiring `onPlayLive` / `onPlaySet` through `AppNav` is the
   biggest missing piece — the mockup had both.
2. **No resume card.** The phone has `resumePointForArtist`; the sheet could show "Resume 12:34"
   for the newest set with a play button.
3. **Bio runs the full window width** on a tablet (reads as very long lines). Cap the text column
   at ~700 dp and centre it; the header can stay full-bleed.
4. **`followers` is null for every DJ today**, so the stat is usually absent. Check whether the
   webapp intends to fill it before designing around it.
5. Nothing in the sheet reflects the user's own state: favourite, downloaded, played-before.
6. No refresh — the data is fetched once per screen open (`remember(artist.id)`).

## Traps found while building it

- `Locale.ROOT` renders months as `M11` (CLDR root has no month names). Use `Locale.ENGLISH`.
- `org.json`'s `optString` turns a JSON null into the string `"null"`; `JSONObject.text()` helper
  in `AboutDjScreen.kt` guards it.
- Live item ids (`live-<dj>`) must resolve from the id alone — resolving against the live roster
  produced Android Auto's "Could not load your selection".
