# MG4Control Hosted Site (GitHub Pages)

Static landing page & interactive simulator for [MG4Control (Spatial Cockpit Fork)](https://github.com/tuckj3569/MG4Control) — forked from [`SliDeeN/MG4Control`](https://github.com/SliDeeN/MG4Control) (GPL v3). Built around an interactive `1920 × 720` / `1280 × 480 dp` head-unit mockup and a 1:1 Spatial Cockpit virtual vehicle.

**English is the default language** (`https://tuckj3569.github.io/MG4Control/`), with a full French edition at `https://tuckj3569.github.io/MG4Control/fr/`. Both are generated from the bilingual source `site-src/index.src.html` by `site-src/build.ps1`.

> **Do not edit `index.html` or `fr/index.html` manually:** they are overwritten on every build. Edit `site-src/index.src.html` instead. (`docs/en/index.html` holds a lightweight redirect stub to `../` for legacy `/en/` links.)

## Structure

```text
../site-src/index.src.html  Bilingual source (sibling data-l="fr" and data-l="en" blocks)
../site-src/build.ps1       Generates index.html (EN), fr/index.html (FR), sitemap.xml (and OG cards)
../site-src/og-card.html    Shared social preview template (1200 × 630)

index.html                  English page (default, generated)
fr/index.html               French page (generated)
en/index.html               Redirect stub to ../ for legacy /en/ bookmarks
sitemap.xml                 Sitemap for search engines (generated)
assets/css/site.css         Shared site layout (light/dark themes, cards, widgets)
assets/css/explorer.css     Explorer layout: pinned simulator, theme bar, feature navigation
assets/css/sim.css          App mockup palette & dimensions matching res/values*/colors.xml
assets/css/spatial-twin.css Fullscreen Spatial Cockpit styles (frosted glass, 4 lenses, hotspots, wheel)
assets/js/strings.js        App strings across 10 languages generated from res/values*/strings.xml
assets/js/sim.js            App simulator: screens, firmware rules, shortcuts, automations, API
assets/js/spatial-twin.js   Spatial Cockpit controller: Exterior, Cabin, Wheel, Keeper
assets/js/site.js           Language switcher, theme toggle, feature-to-simulator links
assets/js/explorer.js       Pinned simulator bar, theme controls, whats-new filter
assets/img/                 App icons, Open Graph preview cards, and verified Spatial Cockpit screenshots
tools/strings2js.ps1        Regenerates strings.js from Android XML string resources
.nojekyll                   Disables Jekyll processing on GitHub Pages
```

## Generating the Pages

Run from the repository root:

```powershell
powershell -ExecutionPolicy Bypass -File site-src/build.ps1
```

Re-run this command after **any** change to `site-src/index.src.html`, CSS, or JS assets. To also refresh `assets/img/og-en.png` and `og-fr.png` (requires Edge or Chrome locally):

```powershell
powershell -ExecutionPolicy Bypass -File site-src/build.ps1 -Cards
```

### Source Authoring Rules

- Localized copy uses adjacent sibling tags with `data-l="fr"` and `data-l="en"` on `span`, `p`, `td`, `ul`, or `ol` only. Never nest an element of the same tag name inside a `data-l` element (e.g., never put `<span>` inside `<span data-l="en">`).
- Asset references inside `site-src/index.src.html` always use `assets/...`: `build.ps1` automatically adds `../` for sub-directory pages (`fr/`) and appends `?v=<md5>` cache-busters.
- `site-src/build.ps1` must stay pure ASCII (Windows PowerShell 5.1 reads scripts without BOM as ANSI).
