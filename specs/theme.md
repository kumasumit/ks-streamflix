---
type: Specification
title: Theme choice
description: How every KS StreamFlix interface with settings offers System default, Light and Dark under Settings, then Appearance, then Theme.
tags: [theme, settings, dark-mode]
---

# Theme choice

The suite rule (owner, 2026-12-04; ks-utility's `specs/plan-theme.md`): **Settings, then Appearance, then Theme**, three choices, never a two-way toggle. The logic is ks-utility's (`utility-theme`: `ThemeMode`, `ThemePreference`, `isDark`); the labels come from its catalogue (`common.theme.*`, English and Hindi); the control and the colours are this app's. "Appearance" (दिखावट) is this app's own key, `client.settings.appearance` and `web.appearance`.

## Where it is
| Interface | Control | Saved |
|---|---|---|
| Phone app, Google TV app, macOS and Windows apps (client and server window) | Three buttons in Settings, Appearance, Theme; on TV they are focusable with the D-pad | The app's settings store (`theme`: `system`, `light`, `dark`), per OS user |
| Server's browser pages (home page, under Settings) | Three radio buttons | The browser's `localStorage` (`theme`), per browser and so per server address: DEV and PROD keep their own |

- **System default** is the starting value and follows the OS while the app runs (Compose's `isSystemInDarkTheme()`). A choice applies at once, without a restart.
- **Google TV** used to be always dark. It now follows the same three choices; on a TV the system is dark, so the picture is unchanged until someone chooses Light.
- **Browser:** the server does not serve ks-utility's TypeScript, so the page follows `prefers-color-scheme` itself with the same three stored values. A small script in `<head>` applies a stored Light or Dark before the page is drawn; System removes the attribute and the media query decides.
- The other server pages (users, TMDB, backup, network, remote access, photos and marks dashboards, QR pairing) keep their own small styles, carry no script (their content security policy forbids it) and follow the browser's own light or dark setting.

## Colours
Two schemes in `Theme.kt` (zinc, shadcn/ui style): light and dark. The full-screen photo viewer is black on purpose in both; its text is white. The player screen is ks-utility's `playback-ui`, always dark, like a video player.

## Not covered
The Windows and macOS title bar follows the OS, not the choice (known gap, `plan-per-platform.md`).

## Tests
`ThemeChoiceTest` (start on System, a choice is applied and saved, comes back after a restart, an unknown saved value counts as System, `isDark` for the modes) and `WebPluginTest` (the section's order, three choices, Hindi).
