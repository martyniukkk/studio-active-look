# Studio Active Look

Visual-only macOS plugin for **Android Studio Quail 4 | 2026.1.4** (`AI-261.26222.65`). It keeps Islands surfaces, selected editor tabs, Project tree selection, and active tool window stripe buttons from switching to their inactive appearance. It also paints a blinking caret over the last focused editor while the Android Studio window is inactive. It does not request keyboard focus or change event routing.

## Install

In Android Studio, open **Settings → Plugins → ⚙ → Install Plugin from Disk**, choose `build/distributions/StudioActiveLook-1.0.0.zip`, and restart when prompted. The plugin ID is unchanged, so this updates the existing installation.

## Build

Run `./build.sh`. The script compiles against the installed Android Studio and its bundled Java 21 runtime. Set `STUDIO_APP` if the app is elsewhere. The script checks the full product build from `build.txt`, while the plugin descriptor uses the shorter build number reported by the Plugins screen.

## Limits

Only IntelliJ-painted surfaces are adjustable. macOS-owned title bar and traffic-light appearance still follows actual application focus. The caret overlay reproduces common bar, block, box, and underscore caret shapes; it does not duplicate every platform caret animation effect.
