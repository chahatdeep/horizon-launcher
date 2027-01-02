# Horizon

An Android home-screen launcher (`com.praiselab.horizon`): clock and agenda, live tiles, folders, widget stacks that show what fits the moment, live cards for rides, timers and downloads, app suggestions, small cards (day ring, deadlines, drone weather, sky, battery, screen time, waiting messages), an edit mode with undo, an app drawer with search, and optional Microsoft To Do / calendar sign-in (you enter your own client ID; no secret ships in the app).

<p>
  <img src="docs/home.jpg" alt="Home screen with weather, music controls and app folders" width="200">
  <img src="docs/drawer.jpg" alt="App library with apps sorted into groups such as Social, Work, Shopping and Travel" width="200">
  <img src="docs/customize.jpg" alt="Customize sheet: a slider from clear to frosted glass, motion, and shortcuts to widgets, wallpaper and settings" width="200">
</p>

Home screen, app library, and the Customize sheet. Some apps, the city and the song are hidden or replaced with samples.

## Download

Get **Horizon 3.1.3** from the [my-apps releases](https://github.com/chahatdeep/my-apps/releases/tag/horizon-v3.1.3) ([Horizon-3.1.3.apk](https://github.com/chahatdeep/my-apps/releases/download/horizon-v3.1.3/Horizon-3.1.3.apk)). Open it on the phone, allow installs from your browser if Android asks, then press Home and pick Horizon as the default home app. More of my apps: [chahatdeep.github.io/my-apps](https://chahatdeep.github.io/my-apps).

## Build

No Gradle. From PowerShell:

```powershell
.\android\build.ps1
```

It copies `web/index.html` into the app's assets, compiles, and signs `Horizon.apk`. Signing uses a local keystore that is not in this repo; updates must be signed with the same key to install over an existing copy.

Requires Android 11 (API 30) or later.

## License

[MIT](LICENSE)

The interface uses [Inter](https://github.com/rsms/inter) by The Inter Project Authors, under the [SIL Open Font License](android/assets/fonts/OFL.txt).

Weather comes from [Open-Meteo](https://open-meteo.com/). Its place names, and the list in `android/assets/cities.txt`, come from [GeoNames](https://www.geonames.org/) ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)).
