# Desktop app icons

Settings → Appearance → App icon offers **Dark**, **Light** and **Red**. The choice is saved
per installation, independently of the UI theme, and updates the running window
and system tray without restarting playback. Dark is the default.

The source SVGs live in `desktopApp/src/main/composeResources/drawable/`:
`app_icon_dark.svg`, `app_icon_light_source.svg` and `app_icon_red_source.svg`.
All three use the same 1024 × 1024 canvas, rounded-square geometry and mark placement,
so only the palette differs. The tray renders these vectors at its requested sizes.
Their 256 × 256 transparent PNG exports (`app_icon.png`, `app_icon_light.png` and
`app_icon_red.png`) provide the window icons and Settings previews.

`AppIcon.icns` is generated from the Dark SVG at 16, 32, 64, 128, 256, 512 and 1024
pixels with a transparent background (no white border). `AppIcon.png` matches the Dark
PNG. Installed launcher icons are managed by the OS and may retain the packaged icon
after changing the running app icon.

To refresh the assets, render each source SVG with Skia (`renderTraySvg`) at the target
sizes with a transparent background, then build the `.icns` with `iconutil`. No SVG
renderer is needed at build time.
