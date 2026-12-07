# MG4Control — Goals & Roadmap

> **Spatial Cockpit UI Fork** of [`SliDeeN/MG4Control`](https://github.com/SliDeeN/MG4Control) (GNU GPL v3)
> **Default Language:** English (`en`) · **Same core vehicle functionality (so far)** paired with an **optimised Spatial Cockpit UI**.

---

## Mission

Deliver a cleaner, faster, head-unit-first interface for **MG4Control** on the MG4 Electric (`1280×480 dp` / `1920×720` Android Automotive OS), while preserving **100% functional parity** with upstream `MG4Control` (driving modes, regeneration, ADAS/safety, climate, profiles, physical button shortcuts, automations, external API, and multi-firmware support).

---

## Completed Milestones

- [x] **Spatial Cockpit 4-Lens Architecture** — Exterior (3 camera angles + auto-reveal HUD pills), Cabin (5 interactive frosted-glass climate/comfort hotspots), Wheel (2-level steering mapping + live signed kW power gauge), and Keeper (charge/security quick view).
- [x] **1:1 Web Simulator Parity** — Interactive browser simulator ([`tuckj3569.github.io/MG4Control/`](https://tuckj3569.github.io/MG4Control/)) matching the head-unit Spatial Cockpit pixel-for-pixel across day/night themes.
- [x] **Auto-Reveal HUD Pill Bar** — Configurable `4–8 s` (`4 s` default) reveal on initial launch and lens switches so controls are always glanceable on entry.
- [x] **Steering Wheel Lens Upgrades** — Live signed kW power bar gauge, 6 aligned physical-button status boxes, and top-corner `Button Mapping` pop-up menu one level below the display.
- [x] **In-App Power & Charge Management Modal** — Accessible directly from the Keeper lens with live charging curve chart, 40–100% target limit slider, AC current selector, charge port lock, Battery Heating toggle, and `Pre-Climate Schedule ›`.
- [x] **Cabin Frosted-Glass Hotspots** — Proportional positioning with automatic RHD/LHD mirroring for Defrost, HVAC Screen, Heated Wheel, Left Seat, and Right Seat.
- [x] **10-Language Localization Parity** — Synced all 2,349 string keys across all 10 supported locales (`en`, `fr`, `cs`, `de`, `es`, `it`, `nb`, `pl`, `pt`, `tr`).
- [x] **Automated CI & Signed Builds** — Passing `Tests`, `Security` (gitleaks + static analysis), and `Test build` (APK signed with AOSP public platform test keys) workflows.
- [x] **Real-Vehicle Install Verified** — Installed and running on MG4 head unit.

---

## Active Goals & Next Up

### 1. Artwork & Visual Asset Polish *(Priority)*
- **Status:** Current studio car/cabin/wheel artwork origin is **untracked** and several assets **need visual polish**.
- **Goals:**
  - Audit every raster/vector asset in the Spatial Cockpit and launcher/banner branding to establish clean provenance and licensing.
  - Polish or replace low-contrast/inconsistent renders so Day and Night themes look cohesive, crisp, and studio-grade on the MG4 head unit.
  - Document exact artist/source credits in `README.md` once complete.

### 2. In-Car Validation Across Firmwares
- Expand real-world head-unit verification across all 7 supported SAIC firmware families (`SWI133`, `SWI132`, `SWI68`, `SWI69`, `SWI131`, `SWI165`, `SWI173`), including RHD/LHD layouts and `1280×480` / `1920×720` scaling checks.

### 3. Upstream Feature Sync & Functional Parity
- Track upstream [`SliDeeN/MG4Control`](https://github.com/SliDeeN/MG4Control) updates and pull in new vehicle signals/fixes cleanly without breaking the Spatial Cockpit experience.
- Maintain full GNU GPL v3 source compliance and dual Online / Offline build variants.

### 4. Documentation & Hosted Web Experience
- Keep **English** as the primary default across `README.md`, `ROADMAP.md`, and the GitHub Pages interactive web simulator (with French cleanly maintained alongside at `/fr/`).

---

## Team & Attribution

| Role | Contributor |
|---|---|
| **Creator & Maintainer** | [`tuckj3569`](https://github.com/tuckj3569) |
| **Planner / Architecture** | **Gemini Carbon** |
| **Coding & Testing** | **Gemini Neon** |
| **Documentation & Testing** | **Gemini Hydrogen** |
| **Artwork / Renders** | *Origin currently untracked — artwork audit & polish planned* |
| **Upstream Base** | [`SliDeeN/MG4Control`](https://github.com/SliDeeN/MG4Control) (`v2.7.1`, GNU GPL v3) |
