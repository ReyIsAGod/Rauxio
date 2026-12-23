# Discover

Spotify metadata with audio matched through NewPipeExtractor.

## Setup
No API keys. Open the Discover tab and sign in on Spotify's page.

## Use
- The tab shows your playlists and the Spotify home feed. The top search button searches Spotify
  tracks while this tab is open.
- Long press a playlist to add it to the Playlists tab. Long press it there to remove it.
- A saved playlist is a snapshot. Save it again to update it.
- Tracks matching a file in your music folders play from that file.

## Player
Discover uses the app's player bar and full player, with its own queue, shuffle and repeat. The
sheet follows whichever source you started last. The queue sheet is local-only, so it is hidden
while Discover is shown.

## Song recognition
Choose "Recognize song" in the home overflow menu. It listens for up to 30 seconds, in 10 second
samples, and stops once two agree. It needs no account or key. Audio fingerprints are made on the
device with a method ported from SongRec (GPL-3.0) and sent to Shazam's unofficial endpoint, which
is against Shazam's terms and can change at any time.

## External services
- Spotify web player endpoints (unofficial, using your `sp_dc` session cookie, stored encrypted).
- A third-party GitHub gist that supplies the sign-in secret.
- YouTube Music, through NewPipeExtractor.

## Limitations
- No downloads. Add files you own to your music folders for offline playback.
- Matching uses title, artist and duration, so it can miss or mismatch a track.
- Unofficial endpoints can change at any time, and using them is against Spotify's and YouTube's terms.

## License
`discover/spotify` contains code ported from spotube-plugin-spotify (AGPL-3.0).
