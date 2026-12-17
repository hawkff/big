# Launcher artwork

![Four white marks on black: solid big, LED big, the kanji for light, and ASCII big](launcher-preview.png)

| Layer | Launcher label |
| --- | --- |
| [`launcher_type.png`](../app/src/main/res/drawable-xxxhdpi/launcher_type.png) | Big (default) |
| [`platform_icon_led.png`](../app/src/main/res/drawable-xxxhdpi/platform_icon_led.png) | LED |
| [`platform_icon_hikari.png`](../app/src/main/res/drawable-xxxhdpi/platform_icon_hikari.png) | 光 · Light |
| [`platform_icon_ascii.png`](../app/src/main/res/drawable-xxxhdpi/platform_icon_ascii.png) | ASCII |

Each 432 × 432 PNG has white ink on a transparent background. Use it as a 108 dp adaptive foreground at xxxhdpi, with a separate black background. Tint the same layer black on white for the inverse choice. Supply its alpha mask as the themed monochrome layer on supported launchers. The preview crops the outer padding to approximate a launcher viewport; do not use it as a launcher resource.
