# Woodruff Watch for Android tablets

The Watch page of the family's iPad app, for Android tablets (`README.md`). A push to `main` tests, builds and
publishes `build-N`; the tablet shows an Update button for a newer one.

## Google Drive: the rule

The family's devices share one daily download allowance from Google Drive, and as far as anyone can tell Google
counts what a request asks for, not what is taken. A player that asks for a film "from here to the end" (every stock
player does: Media3, AVPlayer, a `<video>`, ffmpeg) uses the allowance up in a few starts and skips, and then no
device in the house plays anything for up to a day ("downloadQuotaExceeded"). The Google TVs and the LG were fixed on
17 November 2026. This app and the Mac Pro's were written on 28 November straight at Drive with stock players, and
brought it back for everyone.

- Nothing asks Drive for a file's bytes except through `boundedDrive(signedDrive(…))` (`DrivePieces.kt`): every
  request names its end, 64 MB at most, and carries the sign-in of the moment (one kept from when the film opened
  runs out within the hour).
- `DrivePiecesTest` counts every request against a stand-in for Google and holds the release. Its last test fails
  when another file names Drive's address for a file's bytes: a new reader gets its own count of what it asks of
  Google first, then goes on that test's list.
- A new app, tool or script anywhere in the family that reads films from Drive follows the same rule before its
  first release, with its own test that counts what it asks.
- Tests on a stand-in show the code does what it should. Only the device shows it's fixed: say which of the two has
  been seen, and don't call a fix confirmed that hasn't run on the tablet.
