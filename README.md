# Studio Active Look

Visual-only macOS plugin for **Android Studio 2026.1 and 2026.2** (builds `261.*` and `262.*`, built against `AI-262.10968.63`). It keeps Islands surfaces, selected editor tabs, Project tree selection, and active tool window stripe buttons from switching to their inactive appearance. It also paints a blinking caret over the last focused editor while the Android Studio window is inactive. It does not request keyboard focus or change event routing.

## Install

In Android Studio, open **Settings → Plugins → ⚙ → Install Plugin from Disk**, choose `build/distributions/StudioActiveLook-1.0.0.zip`, and restart when prompted. The plugin ID is unchanged, so this updates the existing installation.

## Build

Run `./build.sh`. The script compiles against the installed Android Studio and its bundled Java 21 runtime. Set `STUDIO_APP` if the app is elsewhere. The script refuses to build against Android Studio versions outside `261.*`–`262.*` (read from `build.txt`). The supported range is declared in `plugin.xml` as `since-build="261" until-build="262.*"`. The plugin relies on internal IDE UI APIs, so the upper bound is kept explicit: after a major Android Studio update (e.g. `263`), raise it in both `plugin.xml` and `build.sh`, rebuild, and check that the plugin still works.

## Limits

Only IntelliJ-painted surfaces are adjustable. macOS-owned title bar and traffic-light appearance still follows actual application focus. The caret overlay reproduces common bar, block, box, and underscore caret shapes; it does not duplicate every platform caret animation effect.
