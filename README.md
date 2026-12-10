# Woodruff Watch for Android tablets

The Watch page of Woodruff's iPad app, for Android tablets: the banner, Movies | TV Shows, Continue Watching,
Recently Added, Top Rated and the genres, each title's page, and films playing on the tablet (DTS and TrueHD sound
through FFmpeg's decoders). The library is the family's Google Drive (Movies, TV Shows), with posters from TMDB.

**Install:** on the tablet, open
<https://github.com/Blakew316/woodrufffamilyandroid/releases/latest/download/WoodruffWatch.apk> and allow the browser
to install apps. A newer build shows an Update button in the app.

**How a film is asked of Google Drive:** in pieces that each name their end (8 MB at a start or a skip, doubling to
64 MB while it plays on), each with the sign-in of the moment (`DrivePieces.kt`, the Google TVs' reader). Never "from
here to the end of the file": Google counts that against the family's daily allowance, and when it is used up no
device in the house plays anything for up to a day. When Google says the allowance is used up, the film says so and
closes. `DrivePiecesTest` counts every request against a stand-in for Google.

**Builds:** each push to `main` runs the tests and builds on GitHub (`.github/workflows/build.yml`), then publishes the
release `build-N`. A failing test publishes nothing.
The Google and TMDB keys and the signing key are the repository's secrets, never in the code.
