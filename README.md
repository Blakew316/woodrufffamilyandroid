# Woodruff Watch for Android tablets

The Watch page of Woodruff's iPad app, for Android tablets: the banner, Movies | TV Shows, Continue Watching,
Recently Added, Top Rated and the genres, each title's page, and films playing on the tablet (DTS and TrueHD sound
through FFmpeg's decoders). The library is the family's Google Drive (Movies, TV Shows), with posters from TMDB.

**Install:** on the tablet, open
<https://github.com/Blakew316/woodrufffamilyandroid/releases/latest/download/WoodruffWatch.apk> and allow the browser
to install apps. A newer build shows an Update button in the app.

**Builds:** each push to `main` builds on GitHub (`.github/workflows/build.yml`) and publishes the release `build-N`.
The Google and TMDB keys and the signing key are the repository's secrets, never in the code.
