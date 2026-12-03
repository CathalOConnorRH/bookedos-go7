# BookedOS 1.1.2 for the Boox Go 7

Build 2026120203, LineageOS 24 base (Android 17), no Google. Installer 3.4. Released 2026-12-02.

Kit: `go7-bookedos-1.1.2-installer.zip`, 1,188,665,874 bytes,
sha256 `caec2f4060b076e51ad2d28406572cdf13b43191a0d15c1bd031c05d8b1b35fb`.

## Which tablets

The 3.4 installer installs over **Boox firmware 4.3.1** (the tablet runs from its second system slot). Every Boox build
it accepts is listed in a signed firmware profile inside the kit; a build that is not listed is refused before anything
is written. Tablets still on **Boox firmware 4.2** use the 1.0.1 kit (installer 3.3) until 4.2 is qualified for 3.4.

## New

- **Feeds**, an RSS reader made for e-ink. Lists and articles come in pages, never scrolling; articles are laid out
  like book pages with Reader's fonts. Full article text for feeds that send only a summary, a daily **Edition** at a
  time you choose, Save to Feeds from any app's Share, widgets, read-later sending (Instapaper, Readwise Reader,
  wallabag, Pinboard, Raindrop.io), and sync with Feedbin, FreshRSS, Inoreader, BazQux, The Old Reader, Miniflux and
  NewsBlur.
- **Weather**, redesigned: Now, Hours (chart or table), Days and Places pages, five widgets, honest labels when a
  forecast is older ("Forecast for 2 PM, saved Tue 8:15 AM").
- **A new home wallpaper**: the BookedOS robot as a light grey wireframe. It turns once when the home screen appears
  (switch it off in E-Ink Settings > Wallpaper), and has its own darker version in Dark theme.
- **The dock** of a new install holds Feeds, Reader and Browser.
- **Browser** has a globe icon.

## Better on the screen

- Scrolling: lines move with the finger in the fast mode, then one quick clean when the page stops.
- Maps zoom and pan with one drawing per change.
- Waking from sleep: two cleaning passes, so the sleep picture no longer shows through after a long sleep.
- The launcher's Widgets sheet, its "Item removed" bar and app icons in the home screen's black-and-white style, no
  shadows.
- No "Viewing full screen" notice over BookedOS's own screens.
- Quieter setup pages.

## Installer 3.4

- Install, Back up and Recover through one connection to the tablet, with every read checked.
- Installs over Boox firmware 4.3.1, and reinstalls over BookedOS.
- After the first start, BookedOS shows a 6-digit check code; the installer asks for it, so you know the install
  finished as intended.

## Updates

System update 1.4.2 swaps the running system slot's table for updates and reports the installer's check code on the
first start.
