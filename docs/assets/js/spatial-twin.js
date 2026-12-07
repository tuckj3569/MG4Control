/* ==========================================================================
   MG4Control : Edge-to-Edge Full-Screen Spatial Cockpit, Tap/Hold Pills & Pop-Ups
   Pure vanilla JS plugged into sim.js. Clean static OEM visuals + Joystick Nav.
   ========================================================================== */
(function () {
  'use strict';

  const LS_COLOR = 'mg4sim.carColor.v1';
  const HOLD_MS = 500;
  const DRIVE_ORDER = ['ECO', 'NORMAL', 'SPORT', 'SNOW', 'CUSTOM'];

  const CAR_COLORS = [
    { id: 'black',  hex: '#1D2026', tint: null,      name: ['Noir Perle', 'Black Pearl'] },
    { id: 'white',  hex: '#EEF2F7', tint: '#DCE6F2', name: ['Blanc Douvres', 'Dover White'] },
    { id: 'silver', hex: '#B8C0C8', tint: '#B8C4D4', name: ['Argent Sterling', 'Sterling Silver'] },
    { id: 'grey',   hex: '#5E6670', tint: '#7B8796', name: ['Gris Camden', 'Camden Grey'] },
    { id: 'blue',   hex: '#1E64B7', tint: '#2574D4', name: ['Bleu Brixton', 'Brixton Blue'] },
    { id: 'orange', hex: '#F55800', tint: '#F55800', name: ['Orange Volcan', 'Volcano Orange'] },
    { id: 'red',    hex: '#B81D2A', tint: '#D92638', name: ['Rouge Diamant', 'Diamond Red'] }
  ];

  // Physical button coordinates aligned to mg4_wheel_dark.jpg (1600 x 900 viewBox)
  const WHEEL_KEYS = [
    { code: 17,  short: ['★ Gauche', 'Left ★'],    x: 608,  y: 482 },
    { code: 286, short: ['★ Droite', 'Right ★'],   x: 992,  y: 482 },
    { code: 301, short: ['Joy OK', 'Joy OK'],      x: 1058, y: 460 },
    { code: 297, short: ['Joy ↑', 'Joy Up'],       x: 1058, y: 434 },
    { code: 298, short: ['Joy ↓', 'Joy Down'],     x: 1058, y: 486 },
    { code: 299, short: ['Joy ←', 'Joy Left'],     x: 1034, y: 460 },
    { code: 300, short: ['Joy →', 'Joy Right'],    x: 1082, y: 460 }
  ];

  const joy = {
    active: false,
    api: null,
    focusKey: null,
    triggerKey: null
  };

  function ensureSp(sim) {
    if (!sim.ui.sp) {
      let color = 'black';
      try {
        const c = localStorage.getItem(LS_COLOR);
        if (CAR_COLORS.some((x) => x.id === c)) color = c;
      } catch (e) { /* storage unavailable */ }
      sim.ui.sp = {
        lens: 'exterior',   // exterior | cabin | wheel | keeper
        angle: 1,           // 1 (Front 3/4) | 2 (Side Profile) | 3 (Rear 3/4)
        modal: null,        // null | drive | safety | windows | battery | climate | wheelMapMenu | wheelClusterLeft | wheelClusterRight | wheelShortcuts | powerMgmt | keeperSettings | auto | color
        wheelTab: 'setup',  // setup | cycles | quick | bubbles | custom
        wheelKey: 286,
        wheelCluster: 'right',
        carColor: color,
        hudVisible: true,
        hudFading: false,
        cabinDockVisible: false,
        cabinDockFading: false,
        keeperDockVisible: false,
        keeperDockFading: false,
        wheelBarReveal: false,
        _scheduleReveal: true,
        powerEditor: null,
        powerHint: null,
        powerHintPct: null,
        profileEditor: false,
        ventOn: false
      };
    }
    return sim.ui.sp;
  }

  function T(S, key, fb) {
    const v = S && S(key);
    return (v && v !== key) ? v : fb;
  }

  function winStatusText(pct, L) {
    if (pct <= 2) return L('Fermée', 'Closed');
    if (pct >= 95) return L('Ouverte', 'Open');
    return L('Entrouverte', 'Partly Open');
  }

  function regenShort(r) {
    return { OFF: 'Off', LOW: 'Low', MEDIUM: 'Medium', HIGH: 'High', ADAPTIVE: 'Adaptive', ONE_PEDAL: 'One Pedal' }[r] || r;
  }

  function driveShort(m) {
    return { ECO: 'Eco', NORMAL: 'Normal', SPORT: 'Sport', SNOW: 'Snow', CUSTOM: 'Custom' }[m] || m;
  }

  function estRangeKm(c) {
    const km = Math.round(c.soc * 4.35);
    return c.distUnit === 'mi' ? Math.round(km * 0.621371) + ' mi' : km + ' km';
  }

  function fadeTimeoutMs(api) {
    return Math.max(4, Math.min(8, +(api.state.settings.hudFadeSec || 4))) * 1000;
  }

  function clearAllRevealTimers(sim) {
    clearTimeout(sim._spHudFadeT);
    clearTimeout(sim._spHudHideT);
    clearTimeout(sim._spCabinFadeT);
    clearTimeout(sim._spCabinHideT);
    clearTimeout(sim._spKeeperFadeT);
    clearTimeout(sim._spKeeperHideT);
    clearTimeout(sim._spWheelRevealT);
  }

  function scheduleRevealForLens(sim, api, sp) {
    if (!sim || !api || !sp || sp.modal) return;
    if (sp.lens === 'exterior' && sp.hudVisible) {
      scheduleExteriorFade(sim, api, sp);
    } else if (sp.lens === 'cabin' && sp.cabinDockVisible) {
      scheduleCabinFade(sim, api, sp);
    } else if (sp.lens === 'keeper' && sp.keeperDockVisible) {
      scheduleKeeperFade(sim, api, sp);
    } else if (sp.lens === 'wheel' && sp.wheelBarReveal) {
      clearTimeout(sim._spWheelRevealT);
      sim._spWheelRevealT = setTimeout(() => {
        sp.wheelBarReveal = false;
        const bar = sim.app && sim.app.querySelector('.sp-wheel-gauge-bar');
        if (bar) bar.classList.remove('sp-wheel-reveal');
      }, fadeTimeoutMs(api));
    }
  }

  function scheduleExteriorFade(sim, api, sp) {
    const totalMs = fadeTimeoutMs(api);
    clearTimeout(sim._spHudFadeT);
    clearTimeout(sim._spHudHideT);
    if (sp.modal) return;
    sim._spHudFadeT = setTimeout(() => {
      if (sp.modal) return;
      sp.hudFading = true;
      const hud = sim.app.querySelector('.sp-car-hud');
      const dock = sim.app.querySelector('.sp-hover-bottom.ext-reveal');
      if (hud) hud.classList.add('fading');
      if (dock) dock.classList.add('fading');
    }, Math.max(1200, totalMs - 1100));
    sim._spHudHideT = setTimeout(() => {
      if (sp.modal) return;
      sp.hudVisible = false;
      sp.hudFading = false;
      const hud = sim.app.querySelector('.sp-car-hud');
      const dock = sim.app.querySelector('.sp-hover-bottom.ext-reveal');
      if (hud) { hud.classList.remove('visible'); hud.classList.remove('fading'); }
      if (dock) { dock.classList.remove('visible'); dock.classList.remove('fading'); }
    }, totalMs);
  }

  function triggerCarHud(sim, api, keepAliveOnly) {
    const sp = ensureSp(sim);
    if (!keepAliveOnly && sp.hudVisible && !sp.hudFading) {
      clearTimeout(sim._spHudFadeT);
      clearTimeout(sim._spHudHideT);
      sp.hudVisible = false;
      sp.hudFading = false;
      sim.render();
      return;
    }
    sp.hudVisible = true;
    sp.hudFading = false;
    sim.render();
    scheduleExteriorFade(sim, api, sp);
  }

  function scheduleCabinFade(sim, api, sp) {
    const totalMs = fadeTimeoutMs(api);
    clearTimeout(sim._spCabinFadeT);
    clearTimeout(sim._spCabinHideT);
    if (sp.modal) return;
    sim._spCabinFadeT = setTimeout(() => {
      if (sp.modal) return;
      sp.cabinDockFading = true;
      const dock = sim.app.querySelector('.sp-hover-bottom.cabin-reveal');
      const hud = sim.app.querySelector('.sp-cabin-hud');
      if (dock) dock.classList.add('fading');
      if (hud) hud.classList.add('fading');
    }, Math.max(1200, totalMs - 1100));
    sim._spCabinHideT = setTimeout(() => {
      if (sp.modal) return;
      sp.cabinDockVisible = false;
      sp.cabinDockFading = false;
      const dock = sim.app.querySelector('.sp-hover-bottom.cabin-reveal');
      const hud = sim.app.querySelector('.sp-cabin-hud');
      if (dock) { dock.classList.remove('visible'); dock.classList.remove('fading'); }
      if (hud) { hud.classList.remove('visible'); hud.classList.remove('fading'); }
    }, totalMs);
  }

  function triggerCabinDock(sim, api, keepAliveOnly) {
    const sp = ensureSp(sim);
    if (!keepAliveOnly && sp.cabinDockVisible && !sp.cabinDockFading) {
      clearTimeout(sim._spCabinFadeT);
      clearTimeout(sim._spCabinHideT);
      sp.cabinDockVisible = false;
      sp.cabinDockFading = false;
      sim.render();
      return;
    }
    sp.cabinDockVisible = true;
    sp.cabinDockFading = false;
    sim.render();
    scheduleCabinFade(sim, api, sp);
  }

  function scheduleKeeperFade(sim, api, sp) {
    const totalMs = fadeTimeoutMs(api);
    clearTimeout(sim._spKeeperFadeT);
    clearTimeout(sim._spKeeperHideT);
    if (sp.modal) return;
    sim._spKeeperFadeT = setTimeout(() => {
      if (sp.modal) return;
      sp.keeperDockFading = true;
      const dock = sim.app.querySelector('.sp-hover-bottom.keeper-reveal');
      if (dock) dock.classList.add('fading');
    }, Math.max(1200, totalMs - 1100));
    sim._spKeeperHideT = setTimeout(() => {
      if (sp.modal) return;
      sp.keeperDockVisible = false;
      sp.keeperDockFading = false;
      const dock = sim.app.querySelector('.sp-hover-bottom.keeper-reveal');
      if (dock) { dock.classList.remove('visible'); dock.classList.remove('fading'); }
    }, totalMs);
  }

  function triggerKeeperDock(sim, api, keepAliveOnly) {
    const sp = ensureSp(sim);
    if (!keepAliveOnly && sp.keeperDockVisible && !sp.keeperDockFading) {
      clearTimeout(sim._spKeeperFadeT);
      clearTimeout(sim._spKeeperHideT);
      sp.keeperDockVisible = false;
      sp.keeperDockFading = false;
      sim.render();
      return;
    }
    sp.keeperDockVisible = true;
    sp.keeperDockFading = false;
    sim.render();
    scheduleKeeperFade(sim, api, sp);
  }

  function keepRevealAlive(sim, api) {
    const sp = ensureSp(sim);
    if (sp.lens === 'exterior' && sp.hudVisible) {
      sp.hudFading = false;
      scheduleExteriorFade(sim, api, sp);
    } else if (sp.lens === 'cabin' && sp.cabinDockVisible) {
      sp.cabinDockFading = false;
      scheduleCabinFade(sim, api, sp);
    } else if (sp.lens === 'keeper' && sp.keeperDockVisible) {
      sp.keeperDockFading = false;
      scheduleKeeperFade(sim, api, sp);
    }
  }

  function isLightTheme(api) {
    return !!(api.appTheme && api.appTheme() === 'light');
  }

  const _preloadedUrls = new Set();
  function preloadStudioSet(assetsUrl, colorId, light) {
    const suf = light ? '_light.jpg' : '.jpg';
    ['mg4_car_', 'mg4_side_', 'mg4_rear_', 'mg4_keeper_'].forEach((prefix) => {
      const url = assetsUrl + prefix + colorId + suf;
      if (!_preloadedUrls.has(url)) {
        _preloadedUrls.add(url);
        const im = new Image();
        im.src = url;
      }
    });
  }

  // ── 1. Exterior View (Full-Screen 3 Angles + Tap/Hold Bottom Pills) ───────
  function renderExterior(sim, api, sp, colorObj) {
    const { car, L, esc, tyreAlert, tyreFmt, tyreUnit, TYRE_UNITS } = api;
    const c = car();
    const elkOn = c.elkMode !== 1;
    const openCount = ['FL', 'FR', 'RL', 'RR'].filter((w) => c.windows[w] > 2).length;
    const unit = tyreUnit(), unitLbl = TYRE_UNITS[unit] || 'bar';

    const light = isLightTheme(api);
    const prefix = sp.angle === 2 ? 'mg4_side_' : sp.angle === 3 ? 'mg4_rear_' : 'mg4_car_';
    const imgSrc = api.assetsUrl + prefix + colorObj.id + (light ? '_light.jpg' : '.jpg');
    preloadStudioSet(api.assetsUrl, colorObj.id, light);

    const tyreChip = (w, cls) => {
      const [p, t] = c.tyres[w] || [null, null, 0];
      const warn = tyreAlert(w) === 'alert';
      return '<button type="button" class="sp-hud-chip ' + cls + (warn ? ' warn' : '') + '" data-a="spOpenTyre">' +
        '<small>' + w + ' · ' + (t != null ? t + '°C' : '–') + '</small>' +
        '<strong>' + esc(tyreFmt(p, unit)) + ' ' + esc(unitLbl) + '</strong></button>';
    };

    const hudCls = 'sp-car-hud' + (sp.hudVisible ? ' visible' : '') + (sp.hudFading ? ' fading' : '');
    const extDockCls = 'sp-hover-bottom auto-reveal ext-reveal' + (sp.hudVisible ? ' visible' : '') + (sp.hudFading ? ' fading' : '');

    return '<div class="sp-bg-layer">' +
        '<img class="sp-bg-img" src="' + esc(imgSrc) + '" alt="MG4 Essence 64">' +
        '<div class="sp-bg-vignette"></div>' +
      '</div>' +
      '<button type="button" class="sp-stage-tap" data-a="spCarHudTap" aria-label="Show Exterior Quick Controls and HUD"></button>' +
      '<div class="' + hudCls + '">' +
        tyreChip('FL', 'sp-hud-fl') +
        tyreChip('FR', 'sp-hud-fr') +
        tyreChip('RL', 'sp-hud-rl') +
        tyreChip('RR', 'sp-hud-rr') +
        '<button type="button" class="sp-hud-chip sp-hud-charge' + (c.charge ? ' eco' : '') + '" data-a="spOpenCharge">' +
          '<div><small>' + esc(c.charge ? L('En charge', 'Charging') : L('Batterie', 'Battery')) + '</small><strong>' + c.soc + '% · ' + esc(estRangeKm(c)) + '</strong></div>' +
          '<div><small>' + esc(L('Limite', 'Limit')) + '</small><strong>' + c.chargeLimit + '%</strong></div>' +
          '<div><small>' + esc(L('Extérieur', 'Outside')) + '</small><strong>' + c.outside + '°C</strong></div>' +
        '</button>' +
      '</div>' +
      '<div class="' + extDockCls + '"><div class="sp-bottom-bar ext4">' +
        '<button type="button" class="sp-dock-btn' + (sp.modal === 'drive' ? ' on' : '') + '" data-a="spDriveCycle" data-hold-a="spModal" data-hold-v="drive">' +
          '<small>' + esc(L('Conduite', 'Driving')) + '</small>' +
          '<strong>' + esc(driveShort(c.driveMode) + ' · ' + regenShort(c.regen)) + '</strong>' +
          '<span class="sp-dock-hint">' + esc(L('Appui : cycle · Tenir : menu', 'Tap: cycle · Hold: menu')) + '</span>' +
        '</button>' +
        '<button type="button" class="sp-dock-btn' + (elkOn ? ' on' : ' off-state') + '" data-a="spToggleElk" data-hold-a="spModal" data-hold-v="safety">' +
          '<small>' + esc(L('Sécurité · Voie', 'Safety · Lane Assist')) + '</small>' +
          '<strong>' + esc(elkOn ? L('Maintien voie : ON', 'Lane Assist: ON') : L('Maintien voie : OFF', 'Lane Assist: OFF')) + '</strong>' +
          '<span class="sp-dock-hint">' + esc(L('Appui : ELK · Tenir : menu', 'Tap: toggle · Hold: menu')) + '</span>' +
        '</button>' +
        '<button type="button" class="sp-dock-btn' + (sp.ventOn ? ' eco' : '') + '" data-a="spToggleVent" data-hold-a="spModal" data-hold-v="windows">' +
          '<small>' + esc(L('Aération & Vitres', 'Vents & Windows')) + '</small>' +
          '<strong>' + esc(sp.ventOn ? L('Aération : ON', 'Venting: ON') : openCount === 0 ? L('Fermées', 'All Closed') : openCount + L(' ouverte(s)', ' open')) + '</strong>' +
          '<span class="sp-dock-hint">' + esc(L('Appui : aérer · Tenir : menu', 'Tap: vent · Hold: menu')) + '</span>' +
        '</button>' +
        '<button type="button" class="sp-dock-btn' + (sp.modal === 'battery' ? ' on' : '') + '" data-a="spModal" data-v="battery">' +
          '<small>' + esc(L('Batterie, Stats & Arrêt', 'Battery, Stats & Power')) + '</small>' +
          '<strong>' + c.soc + '% · ' + esc(estRangeKm(c)) + '</strong>' +
          '<span class="sp-dock-hint">' + esc(c.on ? L('Charge, stats & éteindre', 'Charge, stats & power off') : L('Véhicule éteint', 'Powered Off')) + '</span>' +
        '</button>' +
      '</div></div>';
  }

  // ── 2. Cabin View (Full-Screen RHD/LHD Dash + 5 Interactive Hotspots + Dock) ──
  function renderCabin(sim, api, sp) {
    const { car, caps, S, L, esc } = api;
    const c = car(), cl = c.clim, k = caps();
    const rhd = !!c.rhd;
    const drvSide = rhd ? 'R' : 'L', pasSide = rhd ? 'L' : 'R';
    const drvSeatLvl = rhd ? c.seatR : c.seatL, pasSeatLvl = rhd ? c.seatL : c.seatR;
    const isCool = cl.temp <= 21;
    const flowFade = isCool ? 'rgba(0,229,255,0.08)' : 'rgba(255,179,0,0.08)';
    const flowSolid = isCool ? 'rgba(0,229,255,0.78)' : 'rgba(255,179,0,0.78)';

    const wsArrows = (cl.power && (cl.air.ws || cl.defF)) ? (
      '<path d="M555,296 Q545,220 515,162" fill="none" stroke="url(#spAirUp)" stroke-width="24" stroke-linecap="round"/>' +
      '<polygon points="492,182 508,136 542,168" fill="' + flowSolid + '"/>' +
      '<path d="M800,290 Q800,215 800,152" fill="none" stroke="url(#spAirUp)" stroke-width="24" stroke-linecap="round"/>' +
      '<polygon points="774,174 800,126 826,174" fill="' + flowSolid + '"/>' +
      '<path d="M1045,296 Q1055,220 1085,162" fill="none" stroke="url(#spAirUp)" stroke-width="24" stroke-linecap="round"/>' +
      '<polygon points="1058,168 1092,136 1108,182" fill="' + flowSolid + '"/>'
    ) : '';
    const faceArrows = (cl.power && cl.air.face) ? (
      '<path d="M355,446 Q295,480 235,518" fill="none" stroke="url(#spAirDown)" stroke-width="26" stroke-linecap="round"/>' +
      '<polygon points="228,490 202,534 256,536" fill="' + flowSolid + '"/>' +
      '<path d="M720,446 Q675,495 628,540" fill="none" stroke="url(#spAirDown)" stroke-width="26" stroke-linecap="round"/>' +
      '<polygon points="614,514 598,562 650,552" fill="' + flowSolid + '"/>' +
      '<path d="M880,446 Q925,495 968,540" fill="none" stroke="url(#spAirDown)" stroke-width="26" stroke-linecap="round"/>' +
      '<polygon points="948,552 1000,562 982,514" fill="' + flowSolid + '"/>' +
      '<path d="M1320,446 Q1375,478 1428,512" fill="none" stroke="url(#spAirDown)" stroke-width="26" stroke-linecap="round"/>' +
      '<polygon points="1408,530 1460,530 1436,486" fill="' + flowSolid + '"/>'
    ) : '';
    const feetArrows = (cl.power && cl.air.feet) ? (
      '<path d="M510,595 Q490,665 468,722" fill="none" stroke="url(#spAirDown)" stroke-width="24" stroke-linecap="round"/>' +
      '<polygon points="444,704 456,752 494,724" fill="' + flowSolid + '"/>' +
      '<path d="M625,595 Q642,665 660,722" fill="none" stroke="url(#spAirDown)" stroke-width="24" stroke-linecap="round"/>' +
      '<polygon points="634,724 672,752 684,704" fill="' + flowSolid + '"/>' +
      '<path d="M985,595 Q968,665 950,722" fill="none" stroke="url(#spAirDown)" stroke-width="24" stroke-linecap="round"/>' +
      '<polygon points="926,704 938,752 976,724" fill="' + flowSolid + '"/>' +
      '<path d="M1115,595 Q1132,665 1150,722" fill="none" stroke="url(#spAirDown)" stroke-width="24" stroke-linecap="round"/>' +
      '<polygon points="1124,724 1162,752 1174,704" fill="' + flowSolid + '"/>'
    ) : '';
    const wheelHeatRing = c.steering
      ? '<ellipse cx="1146" cy="428" rx="154" ry="138" fill="none" stroke="#FFB300" stroke-width="10" stroke-opacity="0.72"/>'
      : '';

    const svg = '<svg class="sp-visual-svg" viewBox="0 0 1600 900" preserveAspectRatio="xMidYMid slice" aria-hidden="true">' +
      '<defs>' +
        '<linearGradient id="spAirUp" x1="0" y1="1" x2="0" y2="0"><stop offset="0%" stop-color="' + flowFade + '"/><stop offset="100%" stop-color="' + flowSolid + '"/></linearGradient>' +
        '<linearGradient id="spAirDown" x1="0" y1="0" x2="0" y2="1"><stop offset="0%" stop-color="' + flowFade + '"/><stop offset="100%" stop-color="' + flowSolid + '"/></linearGradient>' +
      '</defs>' +
      wheelHeatRing + wsArrows + faceArrows + feetArrows +
    '</svg>';

    const cabDockCls = 'sp-hover-bottom auto-reveal cabin-reveal' + (sp.cabinDockVisible ? ' visible' : '') + (sp.cabinDockFading ? ' fading' : '');
    const cabHudCls = 'sp-cabin-hud' + (sp.cabinDockVisible ? ' visible' : '') + (sp.cabinDockFading ? ' fading' : '');
    const cabImg = isLightTheme(api) ? 'mg4_cabin_rhd_light.jpg' : 'mg4_cabin_rhd_dark.jpg';
    const wheelLeft = rhd ? '71.5%' : '28.5%';
    const leftSeatLbl = rhd ? T(S, 'spatial_cabin_dock_seat_pas', 'Pass. Seat') : T(S, 'spatial_cabin_dock_seat_drv', 'Driver Seat');
    const rightSeatLbl = rhd ? T(S, 'spatial_cabin_dock_seat_drv', 'Driver Seat') : T(S, 'spatial_cabin_dock_seat_pas', 'Pass. Seat');
    const climSummary = cl.power ? (cl.auto ? 'AUTO' : 'Fan ' + cl.fan) : 'OFF';

    const cabinHotspots = '<div class="' + cabHudCls + '">' +
      '<button type="button" class="sp-cabin-hs' + (cl.defF ? ' on' : '') + '" style="left:50%;top:22%" data-a="spToggleDefrost">' +
        '<span class="sp-hs-dot"></span>' +
        '<span><small>' + esc(T(S, 'spatial_cabin_defrost', 'Defrost')) + '</small><strong>' + (cl.defF ? 'ON' : 'OFF') + '</strong></span>' +
      '</button>' +
      '<button type="button" class="sp-cabin-hs screen' + (cl.power ? ' on' : '') + '" style="left:50.5%;top:39.5%" data-a="spOpenHvac">' +
        '<small>' + esc(T(S, 'spatial_cabin_hvac_screen', 'HVAC Screen')) + '</small>' +
        '<strong>' + cl.temp + '°C · ' + esc(climSummary) + '</strong>' +
      '</button>' +
      '<button type="button" class="sp-cabin-hs' + (c.steering ? ' warm' : '') + (k.heat ? '' : ' dis') + '" style="left:' + wheelLeft + ';top:48.5%" data-a="steer"' + (k.heat ? '' : ' disabled') + '>' +
        '<span class="sp-hs-dot"></span>' +
        '<span><small>' + esc(T(S, 'spatial_cabin_dock_wheel', 'Heated Wheel')) + '</small><strong>' + (c.steering ? 'ON' : 'OFF') + '</strong></span>' +
      '</button>' +
      '<button type="button" class="sp-cabin-hs' + (c.seatL > 0 ? ' warm' : '') + (k.heat ? '' : ' dis') + '" style="left:27%;top:71%" data-a="spSeatCycle" data-v="L"' + (k.heat ? '' : ' disabled') + '>' +
        '<span class="sp-hs-dot"></span>' +
        '<span><small>' + esc(leftSeatLbl) + '</small><strong>' + (c.seatL > 0 ? esc(L('Niv. ', 'Lv ')) + c.seatL : 'OFF') + '</strong></span>' +
      '</button>' +
      '<button type="button" class="sp-cabin-hs' + (c.seatR > 0 ? ' warm' : '') + (k.heat ? '' : ' dis') + '" style="left:73%;top:71%" data-a="spSeatCycle" data-v="R"' + (k.heat ? '' : ' disabled') + '>' +
        '<span class="sp-hs-dot"></span>' +
        '<span><small>' + esc(rightSeatLbl) + '</small><strong>' + (c.seatR > 0 ? esc(L('Niv. ', 'Lv ')) + c.seatR : 'OFF') + '</strong></span>' +
      '</button>' +
    '</div>';

    return '<div class="sp-bg-layer">' +
        '<div class="sp-cabin-stage' + (rhd ? '' : ' sp-lhd-flip') + '">' +
          '<img class="sp-cabin-img" src="' + esc(api.assetsUrl + cabImg) + '" alt="MG4 Cabin">' +
          svg +
        '</div>' +
        '<div class="sp-bg-vignette"></div>' +
      '</div>' +
      '<button type="button" class="sp-stage-tap" data-a="spCabinDockTap" data-hold-a="spOpenHvac" aria-label="Show Cabin Climate Controls (Hold for full HVAC)"></button>' +
      cabinHotspots +
      '<div class="' + cabDockCls + '"><div class="sp-bottom-bar cabin7">' +
        '<div class="sp-temp-stepper">' +
          '<button type="button" class="sp-temp-step-btn" data-a="spTempStep" data-v="-1" aria-label="Temp down">−</button>' +
          '<span class="sp-temp-step-val">' + cl.temp + '°</span>' +
          '<button type="button" class="sp-temp-step-btn" data-a="spTempStep" data-v="1" aria-label="Temp up">+</button>' +
        '</div>' +
        '<button type="button" class="sp-dock-btn' + (drvSeatLvl > 0 ? ' warm' : '') + (k.heat ? '' : ' dis') + '" data-a="spSeatCycle" data-v="' + drvSide + '"' + (k.heat ? '' : ' disabled') + '>' +
          '<small>' + esc(T(S, 'spatial_cabin_dock_seat_drv', 'Driver Seat')) + '</small><strong>' + (drvSeatLvl > 0 ? esc(L('Niv. ', 'Lv ')) + drvSeatLvl : 'OFF') + '</strong>' +
        '</button>' +
        '<button type="button" class="sp-dock-btn' + (pasSeatLvl > 0 ? ' warm' : '') + (k.heat ? '' : ' dis') + '" data-a="spSeatCycle" data-v="' + pasSide + '"' + (k.heat ? '' : ' disabled') + '>' +
          '<small>' + esc(T(S, 'spatial_cabin_dock_seat_pas', 'Pass. Seat')) + '</small><strong>' + (pasSeatLvl > 0 ? esc(L('Niv. ', 'Lv ')) + pasSeatLvl : 'OFF') + '</strong>' +
        '</button>' +
        '<button type="button" class="sp-dock-btn' + (c.steering ? ' warm' : '') + (k.heat ? '' : ' dis') + '" data-a="steer"' + (k.heat ? '' : ' disabled') + '>' +
          '<small>' + esc(T(S, 'spatial_cabin_dock_wheel', 'Wheel')) + '</small><strong>' + (c.steering ? 'ON' : 'OFF') + '</strong>' +
        '</button>' +
        '<button type="button" class="sp-dock-btn' + (sp.ventOn ? ' eco' : '') + '" data-a="spToggleVent" data-hold-a="spModal" data-hold-v="windows">' +
          '<small>' + esc(T(S, 'spatial_dock_vents', 'Vent')) + '</small><strong>' + (sp.ventOn ? 'ON' : 'OFF') + '</strong>' +
          '<span class="sp-dock-hint">' + esc(T(S, 'spatial_dock_vents_hint', 'Hold: windows')) + '</span>' +
        '</button>' +
        '<button type="button" class="sp-dock-btn' + (cl.power ? ' on' : '') + '" data-a="climPower">' +
          '<small>' + esc(T(S, 'spatial_cabin_dock_clim', 'Climate')) + '</small><strong>' + esc(climSummary) + '</strong>' +
        '</button>' +
        '<button type="button" class="sp-dock-btn' + (sp.modal === 'climate' ? ' on' : '') + '" data-a="spModal" data-v="climate">' +
          '<small>' + esc(T(S, 'nav_settings', 'Settings')) + '</small><strong>' + esc(T(S, 'spatial_cabin_dock_menu', 'Climate Menu')) + '</strong>' +
        '</button>' +
      '</div></div>';
  }

  // ── 3. Steering Wheel View (Uncluttered Wheel + Left & Right Cluster Triggers) ──
  function wheelOemInfo(code, L) {
    switch (code) {
      case 17:  return L('Défaut OEM : Étoile gauche (changement de mode / caméra 360°)', 'OEM default: Left Star (Drive Mode / 360° camera)');
      case 286: return L('Défaut OEM : Étoile droite (clim / raccourci voiture)', 'OEM default: Right Star (A/C / car shortcut)');
      case 297: return L('Défaut OEM : Volume + · Pop-up ↑', 'OEM default: Volume + · Pop-up ↑');
      case 298: return L('Défaut OEM : Volume − · Pop-up ↓', 'OEM default: Volume − · Pop-up ↓');
      case 299: return L('Défaut OEM : Piste préc. · Pop-up ←', 'OEM default: Prev Track · Pop-up ←');
      case 300: return L('Défaut OEM : Piste suiv. · Pop-up →', 'OEM default: Next Track · Pop-up →');
      case 301: return L('Défaut OEM : Muet · Pop-up OK · Secours 5 s', 'OEM default: Mute · Pop-up OK · 5 s Rescue');
      default:  return L('Touche personnalisée capturée (KeyCode ' + code + ')', 'Captured firmware key (KeyCode ' + code + ')');
    }
  }

  function livePowerKw(c) {
    if (c.charge && !c.charge.done && !c.charge.stopped) return -Math.max(0, +(c.charge.kw || 0));
    if (!c.on || !c.ready) return 0;
    const base = c.speed < 2
      ? ((c.clim.power ? 1.4 : 0.3) + (c.batHeat ? 4.5 : 0) + (c.steering ? 0.15 : 0))
      : (((125 + 0.0075 * c.speed * c.speed) * c.speed / 1000) + (c.clim.power ? 1.2 : 0));
    return Math.round(base * 10) / 10;
  }

  function renderWheel(sim, api, sp) {
    const { car, S, L, esc, state, caps, clDef } = api;
    const scope = sim.ui.wkScope || '';
    const light = isLightTheme(api);
    const s = state.settings;
    const c = car(), k = caps();

    const pressText = (code, press) => {
      const sl = sim.wheelSlot(code, press, scope);
      return sl.action && sl.action !== 'NONE' ? sim.actionLabel(sl.action, sl.extra) : '—';
    };
    const sldPills = (code, oemFallback) => {
      const sTxt = pressText(code, 'single');
      const lTxt = pressText(code, 'long');
      const dTxt = pressText(code, 'double');
      if (sTxt === '—' && lTxt === '—' && dTxt === '—' && oemFallback) {
        return '<div class="sp-wk-oem-line">' + esc(oemFallback) + '</div>';
      }
      return '<div class="sp-wk-sld">' +
        '<span class="sp-wk-pill' + (sTxt !== '—' ? ' set' : '') + '"><b>S</b> ' + esc(sTxt) + '</span>' +
        '<span class="sp-wk-pill' + (lTxt !== '—' ? ' set' : '') + '"><b>L</b> ' + esc(lTxt) + '</span>' +
        '<span class="sp-wk-pill' + (dTxt !== '—' ? ' set' : '') + '"><b>D</b> ' + esc(dTxt) + '</span>' +
      '</div>';
    };
    const joyChips = () => [297, 298, 299, 300, 301].map((code, idx) => {
      const sym = ['↑', '↓', '←', '→', 'OK'][idx];
      const sTxt = pressText(code, 'single');
      const lTxt = pressText(code, 'long');
      const dTxt = pressText(code, 'double');
      const act = sTxt !== '—' ? sTxt : (lTxt !== '—' ? ('L: ' + lTxt) : (dTxt !== '—' ? ('D: ' + dTxt) : L('Défaut OEM', 'OEM')));
      const any = sTxt !== '—' || lTxt !== '—' || dTxt !== '—';
      return '<div class="sp-wk-joy-chip' + (any ? ' set' : '') + '"><span>' + esc(sym) + '</span><b>' + esc(act) + '</b></div>';
    }).join('');

    const kw = livePowerKw(c);
    const kwSign = kw > 0.05 ? '+' : '';
    const kwCls = kw < -0.05 ? ' regen' : (kw > 0.05 ? ' drive' : '');
    const regenPct = kw < 0 ? Math.min(50, Math.abs(kw) / 60 * 50) : 0;
    const drivePct = kw > 0 ? Math.min(50, kw / 150 * 50) : 0;
    const powerWidget = '<div class="sp-wheel-pwr' + kwCls + '">' +
      '<div class="sp-wheel-pwr-head"><small>' + esc(T(S, 'spatial_wheel_power_label', 'Power')) + '</small><strong>' + kwSign + kw.toFixed(1) + ' kW</strong></div>' +
      '<div class="sp-wheel-pwr-bar" aria-hidden="true">' +
        '<span class="sp-pwr-regen" style="width:' + regenPct.toFixed(1) + '%"></span>' +
        '<i class="sp-pwr-zero"></i>' +
        '<span class="sp-pwr-drive" style="width:' + drivePct.toFixed(1) + '%"></span>' +
      '</div>' +
    '</div>';

    const curMod = clDef ? clDef(s.clusterShown) : null;
    const clusterControls = k.cluster ? (
      '<span class="sp-gauge-sep"></span>' +
      '<button type="button" class="sp-gauge-toggle' + (s.cluster ? ' on' : '') + '" data-a="spClusterToggle">' +
        '<span class="sp-gauge-dot"></span>' +
        '<span>' + esc(T(S, 'spatial_wheel_gauge_label', '7″ Gauge')) + ' · ' + (s.cluster ? 'ON' : 'OFF') + '</span>' +
      '</button>' +
      '<span class="sp-gauge-mod">' + esc(s.cluster ? (curMod ? curMod.name : L('Module actif', 'Active Module')) : L('Affichage OEM', 'OEM Cluster')) + '</span>' +
      '<button type="button" class="sp-gauge-btn" data-a="spClusterNext"' + (s.cluster ? '' : ' disabled') + '>' + esc(T(S, 'spatial_wheel_gauge_next', 'Next ↻')) + '</button>' +
      '<button type="button" class="sp-gauge-btn primary" data-a="spModal" data-v="wheelGauge">' + esc(T(S, 'spatial_wheel_gauge_config', 'Configure ›')) + '</button>'
    ) : '';

    const gaugeBar = '<div class="sp-wheel-gauge-bar' + (sp.wheelBarReveal ? ' sp-wheel-reveal' : '') + '">' +
      powerWidget + clusterControls + '</div>';

    const accent = light ? '#1F5FC4' : '#00E5FF';
    const mutedLine = light ? '#64748B' : '#94A3B8';
    const svg = '<svg class="sp-visual-svg" viewBox="0 0 1600 900" preserveAspectRatio="xMidYMid meet" style="pointer-events:none">' +
      // Left Spoke boxes (Voice, Lane Assist, Left ★) + straight leader lines pointing LEFT
      '<g>' +
        '<rect x="584" y="402" width="48" height="28" rx="6" fill="rgba(148,163,184,0.12)" stroke="' + mutedLine + '" stroke-width="2.2"/>' +
        '<polyline points="584,416 468,248 120,248" fill="none" stroke="' + mutedLine + '" stroke-width="2" stroke-opacity="0.85"/>' +
        '<circle cx="120" cy="248" r="4" fill="' + mutedLine + '"/>' +
        '<rect x="584" y="434" width="48" height="30" rx="6" fill="rgba(148,163,184,0.12)" stroke="' + mutedLine + '" stroke-width="2.2"/>' +
        '<line x1="584" y1="449" x2="120" y2="449" stroke="' + mutedLine + '" stroke-width="2" stroke-opacity="0.85"/>' +
        '<circle cx="120" cy="449" r="4" fill="' + mutedLine + '"/>' +
        '<rect x="584" y="468" width="48" height="28" rx="6" fill="rgba(0,229,255,0.14)" stroke="' + accent + '" stroke-width="2.4"/>' +
        '<polyline points="584,482 468,650 120,650" fill="none" stroke="' + accent + '" stroke-width="2.2" stroke-opacity="0.9"/>' +
        '<circle cx="120" cy="650" r="4.5" fill="' + accent + '"/>' +
      '</g>' +
      // Right Spoke boxes (Phone, Instrument Cluster + Joystick, Right ★) + straight leader lines pointing RIGHT
      '<g>' +
        '<rect x="968" y="402" width="48" height="28" rx="6" fill="rgba(148,163,184,0.12)" stroke="' + mutedLine + '" stroke-width="2.2"/>' +
        '<polyline points="1016,416 1132,248 1480,248" fill="none" stroke="' + mutedLine + '" stroke-width="2" stroke-opacity="0.85"/>' +
        '<circle cx="1480" cy="248" r="4" fill="' + mutedLine + '"/>' +
        '<rect x="968" y="434" width="48" height="30" rx="6" fill="rgba(0,229,255,0.10)" stroke="' + accent + '" stroke-width="2.2"/>' +
        '<rect x="1020" y="415" width="88" height="80" rx="10" fill="none" stroke="' + accent + '" stroke-opacity="0.45" stroke-width="1.8" stroke-dasharray="5 4"/>' +
        '<line x1="1016" y1="449" x2="1480" y2="449" stroke="' + accent + '" stroke-width="2.2" stroke-opacity="0.9"/>' +
        '<circle cx="1480" cy="449" r="4.5" fill="' + accent + '"/>' +
        '<rect x="968" y="468" width="48" height="28" rx="6" fill="rgba(0,229,255,0.14)" stroke="' + accent + '" stroke-width="2.4"/>' +
        '<polyline points="1016,482 1132,650 1480,650" fill="none" stroke="' + accent + '" stroke-width="2.2" stroke-opacity="0.9"/>' +
        '<circle cx="1480" cy="650" r="4.5" fill="' + accent + '"/>' +
      '</g>' +
    '</svg>';

    return '<div class="sp-bg-layer">' +
        '<div class="sp-visual-box">' +
          '<img class="sp-visual-img" src="' + esc(api.assetsUrl + (light ? 'mg4_wheel_light.jpg' : 'mg4_wheel_dark.jpg')) + '" alt="MG4 Steering Wheel">' +
          svg +
        '</div>' +
      '</div>' +
      gaugeBar +
      '<div class="sp-wheel-flank left">' +
        '<div class="sp-wk-card readonly muted">' +
          '<div class="sp-wk-head"><strong>' + esc(T(S, 'spatial_wheel_lbl_voice', 'Voice')) + '</strong><span>OEM</span></div>' +
          '<div class="sp-wk-oem-line">' + esc(T(S, 'spatial_wheel_oem_voice_short', 'Voice Assistant (Default)')) + '</div>' +
        '</div>' +
        '<div class="sp-wk-card readonly muted">' +
          '<div class="sp-wk-head"><strong>' + esc(T(S, 'spatial_wheel_lbl_lane', 'Lane Assist')) + '</strong><span>OEM</span></div>' +
          '<div class="sp-wk-oem-line">' + esc(T(S, 'spatial_wheel_oem_lane_short', 'MG Pilot / ACC (Default)')) + '</div>' +
        '</div>' +
        '<div class="sp-wk-card readonly">' +
          '<div class="sp-wk-head"><strong>' + esc(T(S, 'spatial_wheel_left_star', 'Left ★ (17)')) + '</strong><span>' + esc(L('Actif', 'Live')) + '</span></div>' +
          sldPills(17, L('Défaut OEM : Mode / Caméra 360°', 'Default: Drive Mode / 360° Camera')) +
        '</div>' +
      '</div>' +
      '<div class="sp-wheel-flank right">' +
        '<div class="sp-wk-card readonly muted">' +
          '<div class="sp-wk-head"><strong>' + esc(T(S, 'spatial_wheel_lbl_phone', 'Phone')) + '</strong><span>OEM</span></div>' +
          '<div class="sp-wk-oem-line">' + esc(T(S, 'spatial_wheel_oem_phone_short', 'Hands-free Phone (Default)')) + '</div>' +
        '</div>' +
        '<div class="sp-wk-card readonly">' +
          '<div class="sp-wk-head"><strong>' + esc(T(S, 'spatial_wheel_lbl_cluster', 'Instrument Cluster')) + '</strong><span>297–301</span></div>' +
          '<div class="sp-wk-joy-chips">' + joyChips() + '</div>' +
        '</div>' +
        '<div class="sp-wk-card readonly">' +
          '<div class="sp-wk-head"><strong>' + esc(T(S, 'spatial_wheel_right_star', 'Right ★ (286)')) + '</strong><span>' + esc(L('Actif', 'Live')) + '</span></div>' +
          sldPills(286, L('Défaut OEM : Clim / Raccourci', 'Default: Climate / Car Shortcut')) +
        '</div>' +
      '</div>';
  }

  // ── 4. Keeper View (Unobstructed Car + Tap-to-Reveal Bottom Dock + Power & Charge & Turn Off) ─
  function renderKeeper(sim, api, sp, colorObj) {
    const { state, car, S, L, esc } = api;
    const c = car(), pc = state.preclim;
    const light = isLightTheme(api);
    const activePc = !!(state.pc && state.pc.running);
    const curMode = activePc ? (pc.dog ? 'dog' : pc.camping ? 'camp' : pc.surv ? 'surv' : 'now') : '';

    const modePill = (id, icoChar, title, sub, accentCls) =>
      '<button type="button" class="sp-kmode-pill ' + accentCls + (curMode === id ? ' on' : '') + '" data-a="spKeeperStart" data-v="' + id + '" data-hold-a="spKeeperEdit" data-hold-v="' + id + '">' +
        '<span class="sp-kmode-ico">' + icoChar + '</span>' +
        '<span class="sp-kmode-txt"><strong>' + esc(title) + '</strong><small>' + esc(sub) + '</small></span>' +
      '</button>';

    const dockCls = 'sp-hover-bottom auto-reveal keeper-reveal' + (sp.keeperDockVisible ? ' visible' : '') + (sp.keeperDockFading ? ' fading' : '');
    preloadStudioSet(api.assetsUrl, colorObj.id, light);

    return '<div class="sp-bg-layer">' +
        '<img class="sp-bg-img" src="' + esc(api.assetsUrl + 'mg4_keeper_' + colorObj.id + (light ? '_light.jpg' : '.jpg')) + '" alt="MG4 Car Keeper">' +
        '<div class="sp-bg-vignette"></div>' +
      '</div>' +
      '<button type="button" class="sp-stage-tap" data-a="spKeeperTap" aria-label="Show Car Keeper Controls"></button>' +
      '<div class="' + dockCls + '">' +
        '<div class="sp-keeper-dock">' +
          '<div class="sp-keeper-modes">' +
            modePill('now',  '❄', T(S, 'spatial_keeper_precond', 'Keep'),      (pc.temp ?? c.clim.temp) + '°C · ' + pc.dur + ' min', 'k-cool') +
            modePill('dog',  '🐾', T(S, 'spatial_keeper_dog', 'Dog'),          (pc.temp ?? c.clim.temp) + '°C · 2 h · ≥' + pc.soc + '%', 'k-warm') +
            modePill('camp', '⛺', T(S, 'spatial_keeper_camping', 'Camp'),       '∞ · ≥' + pc.camp.soc + '%', 'k-eco') +
            modePill('surv', '🛡', T(S, 'spatial_keeper_surv', 'Sentry'),  pc.cam === 'ok' ? L('Caméra 360°', 'Dashcam Ready') : L('Verrouillé', 'Locked'), 'k-slate') +
          '</div>' +
          '<div class="sp-keeper-sep"></div>' +
          '<div class="sp-keeper-actions">' +
            '<button type="button" class="sp-kact-btn" data-a="spKeeperSchedule">' +
              '<span>⚡</span><span>' + esc(T(S, 'spatial_keeper_power_mgmt', 'Power & Charge')) + '</span>' +
            '</button>' +
            '<button type="button" class="sp-kact-btn ' + (activePc ? 'danger' : 'power') + '" data-a="spKeeperTurnOff">' +
              '<span>⏻</span><span>' + esc(activePc ? T(S, 'spatial_keeper_stop', 'Stop Keeper') : T(S, 'spatial_keeper_turn_off', 'Turn Off')) + '</span>' +
            '</button>' +
          '</div>' +
        '</div>' +
      '</div>';
  }

  // ── Unified Centered Pop-Up Menus ─────────────────────────────────────────
  function renderModal(sim, api, sp) {
    if (!sp.modal) return '';
    const { state, car, caps, S, L, esc } = api;
    const c = car(), k = caps();
    const p = api.activeProfile();
    const pName = p ? p.name : L('Profil actif', 'Active Profile');
    let title = '', tabs = '', body = '';

    if (sp.modal === 'drive') {
      title = L('Conduite & Régénération', 'Driving & Regeneration');
      const snow = c.driveMode === 'SNOW', regenOk = !snow && !c.energy;
      const dm = (m) => '<button type="button" class="b mode' + (c.driveMode === m ? ' on' : '') + (m === 'ECO' && c.driveMode === m ? ' eco' : m === 'SPORT' && c.driveMode === m ? ' warn' : '') + '" data-a="drive" data-v="' + m + '">' + api.ico('mode_' + m.toLowerCase()) + '<span>' + esc(S('drive_' + m.toLowerCase())) + '</span></button>';
      const rg = (l, key) => {
        const en = regenOk || (l === 'ONE_PEDAL' && !snow);
        return '<button type="button" class="b' + (c.regen === l ? ' on' : '') + (en ? '' : ' dis') + '" data-a="regen" data-v="' + l + '"' + (en ? '' : ' disabled') + '>' + esc(S(key)) + '</button>';
      };
      body = '<div class="sp-guide-note"><div class="sp-guide-text">' + esc(L('Le mode Custom débloque Puissance, Direction et Pédale. SNOW désactive la régénération.', 'Custom unlocks Power, Steering & Pedal tuning. SNOW disables Regen & Energy Saving.')) + '</div>' +
        '<button type="button" class="sp-cta-btn eco" data-a="spSaveProfile" data-v="drive">' + esc(L('Enregistrer dans « ', 'Save Driving to “') + pName + L(' »', '”')) + '</button></div>' +
        '<div class="a-sec"><div class="a-h">' + esc(S('drive_section_mode')) + '</div><div class="a-grid g5 dash-modes">' + DRIVE_ORDER.map(dm).join('') + '</div>' +
        (k.known ? '<button type="button" class="b full dash-energy' + (c.energy ? ' on' : '') + (snow ? ' dis' : '') + '" style="margin-top:8px" data-a="energy"' + (snow ? ' disabled' : '') + '>' + esc(S('drive_energy_saving')) + '</button>' : '') + '</div>' +
        (c.driveMode === 'CUSTOM' ? sim.customCard(c.custom, 'custom', 'custom') : '') +
        '<div class="a-sec"><div class="a-h">' + esc(S('drive_section_regen')) + '</div><div class="a-grid g3">' +
          rg('OFF', 'regen_off') + rg('LOW', 'regen_low') + rg('MEDIUM', 'regen_medium') + rg('HIGH', 'regen_high') + rg('ADAPTIVE', 'regen_adaptive_short') + rg('ONE_PEDAL', 'regen_one_pedal_short') +
        '</div></div>';
    } else if (sp.modal === 'safety') {
      title = L('Sécurité, ADAS & Feux', 'Safety, ADAS & Lighting');
      const hb = (on, key) => '<button type="button" class="b' + (c.highBeam === on ? ' on' : '') + '" data-a="highBeam" data-v="' + (on ? 1 : 0) + '">' + esc(S(key)) + '</button>';
      body = '<div class="sp-guide-note warn"><div class="sp-guide-text">' + esc(L('Couper l\'ESC coupe aussi l\'AEB. Les réglages de sécurité reviennent à ON au redémarrage sauf si enregistrés dans votre profil.', 'Turning ESC off also disables Forward Collision (AEB). Both reset to ON at startup unless saved to your Startup Profile.')) + '</div>' +
        '<button type="button" class="sp-cta-btn eco" data-a="spSaveProfile" data-v="safety">' + esc(L('Enregistrer dans « ', 'Save Safety to “') + pName + L(' »', '”')) + '</button></div>' +
        sim.dashSafety() +
        (k.beam ? '<div class="a-sec"><div class="a-h">' + esc(S('lighting_auto_high_beam')) + '</div><div class="a-grid g2">' + hb(true, 'common_on') + hb(false, 'common_off') + '</div></div>' : '');
    } else if (sp.modal === 'windows') {
      title = L('Vitres, Aération & Verrouillage', 'Windows, Vent & Lock');
      const drvWin = c.rhd ? 'FR' : 'FL';
      const labels = { FL: 'Front Left (FL)', FR: 'Front Right (FR)', RL: 'Rear Left (RL)', RR: 'Rear Right (RR)' };
      const cards = ['FL', 'FR', 'RL', 'RR'].map((w) => {
        const pct = c.windows[w] || 0, isDrv = w === drvWin;
        const st = pct <= 2 ? 0 : pct >= 95 ? 100 : 20;
        const btn = (targetPct, lbl) => '<button type="button" class="b' + (st === targetPct ? ' on' : '') + '" data-a="spWinSet" data-v="' + w + ':' + targetPct + '">' + esc(lbl) + '</button>';
        return '<div class="sp-win-card"><div class="sp-win-head"><span class="sp-win-name">' + esc(labels[w]) + '</span>' +
          '<span class="sp-badge' + (isDrv ? ' sensor' : '') + '">' + (isDrv ? 'SENSOR · AUTO' : 'TIMED · EST.') + '</span></div>' +
          '<div style="font-size:14px;color:var(--text-secondary)">' + esc(winStatusText(pct, L)) + (isDrv ? ' (' + Math.round(pct) + '%)' : ' · ' + L('sans anti-pincement', 'no anti-pinch')) + '</div>' +
          '<div class="sp-win-btns">' + btn(0, L('Fermée', 'Closed')) + btn(20, L('Entrouv.', 'Partly')) + btn(100, L('Ouverte', 'Open')) + '</div></div>';
      }).join('');
      const wasOpen = sim.ui.winOpen;
      sim.ui.winOpen = true;
      const autoCard = sim.windowsCard();
      sim.ui.winOpen = wasOpen;
      body = '<div class="sp-cta-row">' +
          '<button type="button" class="sp-cta-btn' + (sp.ventOn ? ' eco' : '') + '" data-a="spToggleVent">' + esc(sp.ventOn ? L('Aération : ACTIVE (20% + Fan 4)', 'Vent: ACTIVE (20% + Fan 4)') : L('Aérer (Vitres 20% + Fan 4)', 'Vent (Partly Open + Fan 4)')) + '</button>' +
          '<button type="button" class="sp-cta-btn' + (c.locked ? ' eco' : ' neutral') + '" data-a="spToggleLock">' + esc(c.locked ? L('🔒 Verrouillé', '🔒 Locked') : L('🔓 Déverrouillé', '🔓 Unlocked')) + '</button>' +
        '</div>' +
        '<div class="a-sec"><div class="a-h">' + esc(L('Actions rapides', 'Quick Window Actions')) + '</div><div class="a-grid g3">' +
          '<button type="button" class="b" data-a="winAll" data-v="-1">' + esc(S('shortcuts_action_windows_close')) + '</button>' +
          '<button type="button" class="b" data-a="winPulseTry" data-v="WINDOWS_PULSE_OPEN">' + esc(L('Impulsion', 'Vent Pulse')) + '</button>' +
          '<button type="button" class="b" data-a="winAll" data-v="1">' + esc(S('shortcuts_action_windows_open')) + '</button>' +
        '</div></div><div class="sp-win-grid">' + cards + '</div>' + autoCard;
    } else if (sp.modal === 'battery') {
      title = L('Batterie, Stats & Arrêt véhicule', 'Battery, Stats & Power Off');
      const sum = sim.statsSummary();
      const limitOpts = [40, 50, 60, 70, 80, 90, 100].map((v) =>
        '<button type="button" class="b' + (c.chargeLimit === v ? ' on' : '') + '" data-a="spChargeLimit" data-v="' + v + '">' + v + '%</button>'
      ).join('');
      const acOpts = [[1, '6 A'], [2, '8 A'], [3, '16 A'], [4, S('charge_current_max')]].map(([v, lbl]) =>
        '<button type="button" class="b' + (c.acCurrent === v ? ' on' : '') + '" data-a="cgCurrent" data-v="' + v + '">' + esc(lbl) + '</button>'
      ).join('');
      body = '<div class="sp-kpi-row">' +
          '<div class="sp-kpi"><small>SoC</small><strong>' + c.soc + '%</strong></div>' +
          '<div class="sp-kpi"><small>' + esc(L('Autonomie', 'Range')) + '</small><strong>' + esc(estRangeKm(c)) + '</strong></div>' +
          '<div class="sp-kpi"><small>' + esc(L('État', 'Power')) + '</small><strong>' + esc(c.on ? (c.ready ? 'READY' : 'ON') : 'OFF') + '</strong></div>' +
        '</div>' +
        '<div class="sp-cta-row">' +
          (c.on
            ? '<button type="button" class="sp-cta-btn danger" data-a="spPowerOff">' + esc(L('⏻ Éteindre la voiture', '⏻ Turn Off Car')) + '</button>'
            : '<button type="button" class="sp-cta-btn eco" data-a="spPowerOn">' + esc(L('⚡ Rallumer la voiture (READY)', '⚡ Power Car On (READY)')) + '</button>') +
          '<button type="button" class="sp-cta-btn" data-a="spOpenCharge">' + esc(L('Pop-up Charge', 'Charging Pop-up')) + '</button>' +
          '<button type="button" class="sp-cta-btn neutral" data-a="spOpenTyre">' + esc(L('Pneus (TPMS)', 'Tyres (TPMS)')) + '</button>' +
        '</div>' +
        '<div class="a-sec"><div class="a-h">' + esc(L('Limite de charge cible', 'Target Charge Limit')) + '</div><div class="a-grid g4">' + limitOpts + '</div></div>' +
        '<div class="a-sec"><div class="a-h">' + esc(L('Courant AC & Verrou prise', 'AC Current & Port Lock')) + '</div><div class="a-grid g4">' + acOpts + '</div>' +
          '<button type="button" class="b full" style="margin-top:6px" data-a="cgLock">' + esc(S(c.portLock === 1 ? 'charge_port_unlock' : 'charge_port_lock')) + '</button></div>' +
        sim.batHeatSection() +
        '<div class="a-sec"><div class="a-h">' + esc(L('Statistiques trajets & charges', 'Trip & Charging Stats')) + '</div>' +
          '<div class="sp-kpi-row" style="margin-bottom:8px">' +
            '<div class="sp-kpi"><small>' + esc(L('Trajets', 'Trips')) + '</small><strong>' + state.stats.trips.length + '</strong></div>' +
            '<div class="sp-kpi"><small>' + esc(L('Charges', 'Charges')) + '</small><strong>' + state.stats.charges.length + '</strong></div>' +
            '<div class="sp-kpi"><small>' + esc(L('Conso moy.', 'Avg Cons.')) + '</small><strong>' + (sum.cons != null ? sum.cons.toFixed(1) + ' kWh' : '—') + '</strong></div>' +
          '</div>' +
          '<button type="button" class="sp-cta-btn" data-a="spOpenFullStats">' + esc(L('Ouvrir les statistiques complètes ›', 'Open Full Trip & Charge Stats ›')) + '</button></div>';
    } else if (sp.modal === 'climate') {
      title = L('Climatisation avancée', 'Full Climate Settings');
      body = '<div class="sp-cta-row">' +
          '<button type="button" class="sp-cta-btn' + (state.settings.keepAcOff ? ' eco' : ' neutral') + '" data-a="keepAc">' + esc(L('Garder A/C coupé : ', 'Keep A/C Off: ') + (state.settings.keepAcOff ? 'ON' : 'OFF')) + '</button>' +
          '<button type="button" class="sp-cta-btn" data-a="spOpenHvac">' + esc(L('Pop-up HVAC', 'HVAC Pop-up')) + '</button>' +
        '</div>' + sim.dashComfort();
    } else if (sp.modal === 'color') {
      title = L('Couleur MG4 Essence', 'MG4 Essence Paint Finish');
      body = '<div class="sp-color-grid">' + CAR_COLORS.map((col) =>
        '<button type="button" class="sp-color-tile' + (sp.carColor === col.id ? ' on' : '') + '" data-a="spColor" data-v="' + col.id + '">' +
          '<span class="sp-color-dot" style="background:' + col.hex + '"></span><span>' + esc(L(col.name[0], col.name[1])) + '</span>' +
        '</button>'
      ).join('') + '</div>';
    } else if (sp.modal === 'wheelMapMenu') {
      title = L('Mappage des touches au volant', 'Steering Wheel Button Mapping');
      body = '<div class="sp-guide-note"><div class="sp-guide-text">' + esc(L(
        'Choisissez le bloc du volant à personnaliser (appui court, long ou double) ou configurez les cycles et bulles flottantes.',
        'Choose which steering wheel cluster to remap (Short, Long, or Double press) or configure cycles & floating bubbles.'
      )) + '</div></div>' +
      '<div class="sp-map-menu-grid">' +
        '<button type="button" class="sp-map-menu-card" data-a="spOpenCluster" data-v="left">' +
          '<strong>' + esc(L('Bloc Gauche · ★ 17 & Voix/ADAS', 'Left Cluster · ★ 17 & Voice/ADAS')) + '</strong>' +
          '<small>' + esc(L('Mapper ★ Gauche et capturer d\'autres touches firmware.', 'Remap Left ★ and learn additional firmware keys.')) + '</small>' +
        '</button>' +
        '<button type="button" class="sp-map-menu-card" data-a="spOpenCluster" data-v="right">' +
          '<strong>' + esc(L('Bloc Droit · ★ 286 & Joystick', 'Right Cluster · ★ 286 & Joystick')) + '</strong>' +
          '<small>' + esc(L('Mapper ★ Droite et les 5 directions du joystick (297–301).', 'Remap Right ★ and all 5 joystick directions (297–301).')) + '</small>' +
        '</button>' +
        '<button type="button" class="sp-map-menu-card" data-a="spModal" data-v="wheelShortcuts">' +
          '<strong>' + esc(L('Cycles, Rapides & Bulles', 'Cycles, Quick & Bubbles')) + '</strong>' +
          '<small>' + esc(L('Configurer les cycles regen/modes, boutons flottants et raccourcis.', 'Configure regen/drive cycles, floating bubbles & quick actions.')) + '</small>' +
        '</button>' +
      '</div>';
    } else if (sp.modal === 'powerMgmt') {
      title = L('Gestion énergie & charge', 'Power & Charge Management');
      body = sim.powerMgmtBodyHtml(sp);
    } else if (sp.modal === 'wheelClusterLeft' || sp.modal === 'wheelClusterRight' || sp.modal === 'wheelKey') {
      const isRight = sp.modal === 'wheelClusterRight' || (sp.modal === 'wheelKey' && sp.wheelKey !== 17);
      const clusterKeys = isRight ? [286, 301, 297, 298, 299, 300] : [17];
      const learnedKeys = (state.sc.keys || []).filter((kc) => !WHEEL_KEYS.some((wk) => wk.code === kc));
      const allClusterKeys = clusterKeys.concat(learnedKeys);
      if (!allClusterKeys.includes(sp.wheelKey)) sp.wheelKey = clusterKeys[0];

      const code = sp.wheelKey;
      const sc = state.sc, capture = sc.advOn && sc.advService;
      if (!capture) sim.ui.wkScope = '';
      const scope = sim.ui.wkScope || '';
      const presses = [['single', 'shortcuts_press_single'], ['long', 'shortcuts_press_long'], ['double', 'wheel_press_double']];
      const hasDouble = sim.wheelSlot(code, 'double', scope).action !== 'NONE';
      const status = !sc.advService ? ['wheel_status_service_off', 'advGrant', 'wheel_open_settings', 'warn']
        : sc.advOn ? ['wheel_status_on', 'advOn', 'wheel_disable', 'ok'] : ['wheel_status_off', 'advOn', 'wheel_enable', ''];

      title = isRight ? L('Bloc Droit du Volant · ★ & Joystick', 'Right Wheel Cluster · ★ & Joystick')
        : L('Bloc Gauche du Volant · ★ & Pad ADAS', 'Left Wheel Cluster · ★ & ADAS Pad');

      // Interactive SVG overlay aligned pixel-for-pixel to our zero-hallucination macro crops
      const dotHotspot = (kc, cx, cy, r, lbl) => {
        const active = code === kc;
        const anySet = ['single', 'long', 'double'].some((pr) => sim.wheelSlot(kc, pr, scope).action !== 'NONE');
        const col = active ? '#00E5FF' : (anySet ? '#00E676' : '#CBD5E1');
        return '<g class="sp-svg-hit" data-a="spSelectClusterKey" data-v="' + kc + '">' +
          '<circle cx="' + cx + '" cy="' + cy + '" r="' + r + '" fill="' + (active ? 'rgba(0,229,255,0.22)' : 'rgba(11,14,20,0.25)') + '" stroke="' + col + '" stroke-width="' + (active ? '9' : '5') + '"/>' +
          '<circle cx="' + cx + '" cy="' + cy + '" r="10" fill="' + col + '"/>' +
          (lbl ? '<text x="' + cx + '" y="' + (cy + r + 32) + '" text-anchor="middle" fill="' + col + '" font-size="34" font-weight="700">' + esc(lbl) + '</text>' : '') +
        '</g>';
      };

      const mutedHotspot = (cx, cy, r, msg) =>
        '<g class="sp-svg-hit" data-a="spClusterOemNote" data-v="' + esc(msg) + '">' +
          '<circle cx="' + cx + '" cy="' + cy + '" r="' + r + '" fill="rgba(11,14,20,0.18)" stroke="#64748B" stroke-width="4" stroke-dasharray="10 8"/>' +
        '</g>';

      let clusterSvg = '';
      if (isRight) {
        clusterSvg = '<svg class="sp-cluster-svg" viewBox="0 0 1000 1000">' +
          mutedHotspot(328, 345, 50, L('Téléphone (OEM)', 'Phone button (OEM / capture if firmware exposes KeyCode)')) +
          mutedHotspot(330, 466, 50, L('Source Média (OEM)', 'Media Source button (OEM / capture if firmware exposes KeyCode)')) +
          dotHotspot(286, 330, 582, 58, '★ 286') +
          dotHotspot(297, 588, 400, 48, '↑') +
          dotHotspot(298, 594, 582, 48, '↓') +
          dotHotspot(299, 488, 492, 48, '←') +
          dotHotspot(300, 695, 492, 48, '→') +
          dotHotspot(301, 592, 495, 52, 'OK') +
        '</svg>';
      } else {
        clusterSvg = '<svg class="sp-cluster-svg" viewBox="0 0 1000 1000">' +
          '<g class="sp-svg-hit" data-a="spClusterOemNote" data-v="adas">' +
            '<rect x="210" y="340" width="375" height="295" rx="40" fill="rgba(15,23,42,0.22)" stroke="#64748B" stroke-width="5" stroke-dasharray="12 10"/>' +
            '<text x="398" y="680" text-anchor="middle" fill="#94A3B8" font-size="32" font-weight="700">' + esc(L('ADAS · Réservé voiture', 'ADAS Pad · Vehicle Reserved')) + '</text>' +
          '</g>' +
          mutedHotspot(672, 345, 50, L('Commande vocale (OEM)', 'Voice button (OEM / capture if firmware exposes KeyCode)')) +
          mutedHotspot(670, 466, 50, 'adas') +
          dotHotspot(17, 670, 582, 58, '★ 17') +
        '</svg>';
      }

      const keyPillsHtml = allClusterKeys.map((kc) => {
        const wkObj = WHEEL_KEYS.find((x) => x.code === kc);
        const label = wkObj ? L(wkObj.short[0], wkObj.short[1]) : ('#' + kc);
        return '<button type="button" class="sp-ckey-pill' + (code === kc ? ' on' : '') + '" data-a="spSelectClusterKey" data-v="' + kc + '">' + esc(label) + '</button>';
      }).join('') +
      '<button type="button" class="sp-ckey-pill muted" data-a="spOpenCluster" data-v="' + (isRight ? 'left' : 'right') + '">' +
        esc(isRight ? L('↔ Bloc Gauche', '↔ Left Cluster') : L('↔ Bloc Droit', '↔ Right Cluster')) +
      '</button>' +
      (capture ? '<button type="button" class="sp-ckey-pill' + (sim.ui.adv.rec ? ' on' : '') + '" data-a="wkAdd">' + esc(sim.ui.adv.rec ? L('Appuyez sur une touche…', 'Press a wheel key…') : L('+ Capturer une touche', '+ Learn Firmware Key')) + '</button>' : '');

      const statusBar = '<div class="wk-status ' + (status[3] || 'warn') + '"><span class="lbl">' + esc(S(status[0])) + '</span>' +
        '<button type="button" class="b sm' + (status[3] === 'ok' ? '' : ' primary') + '" data-a="' + status[1] + '">' + esc(S(status[2])) + '</button></div>';

      const scopeBar = (capture && state.profiles.length)
        ? '<div class="wk-scope"><span class="a-sub">' + esc(S('wheel_scope_label')) + '</span><div class="cl-chips">' +
          [{ id: '', name: S('adv_sc_all_profiles') }].concat(state.profiles).map((pr) =>
            '<button type="button" class="cl-chip' + (scope === pr.id ? ' on' : '') + '" data-a="wkScope" data-v="' + pr.id + '">' + esc(pr.name) + (pr.id && pr.id === state.activeProfileId ? ' ●' : '') + '</button>'
          ).join('') + '</div></div>'
        : '';

      const rows = presses.map(([pr, key]) => {
        const sl = sim.wheelSlot(code, pr, scope);
        const sel = sl.locked
          ? '<span class="wk-locked">🔒 ' + esc(S('wheel_locked')) + '</span>'
          : sim.actionSelect(sl.action, 'wkSel', 'data-key="' + code + '" data-press="' + pr + '"', sl.extra) +
            (sl.inherited ? '<span class="wk-inh">' + esc(S('wheel_inherited_fmt', sim.actionLabel(sl.inherited.action, sl.inherited))) + '</span>' : '');
        return '<div class="wk-row' + (sl.locked ? ' locked' : '') + '"><span class="wk-p">' + esc(S(key)) + '</span><div class="wk-v' + (sl.action !== 'NONE' ? ' assigned' : '') + '">' + sel + '</div></div>';
      }).join('');

      body = '<div class="sp-cluster-split">' +
        '<div class="sp-cluster-visual-col">' +
          '<div class="sp-cluster-photo-wrap">' +
            '<img class="sp-cluster-photo" src="' + esc(api.assetsUrl + (isRight ? (isLightTheme(api) ? 'mg4_wheel_right_cluster_light.jpg' : 'mg4_wheel_right_cluster.jpg') : (isLightTheme(api) ? 'mg4_wheel_left_cluster_light.jpg' : 'mg4_wheel_left_cluster.jpg'))) + '" alt="MG4 Wheel Cluster">' +
            clusterSvg +
          '</div>' +
          '<div class="sp-cluster-key-pills">' + keyPillsHtml + '</div>' +
          '<button type="button" class="sp-cta-btn neutral" data-a="spModal" data-v="wheelShortcuts">' + esc(L('Cycles, Rapides & Bulles ›', 'Open Cycles, Quick & Bubbles ›')) + '</button>' +
        '</div>' +
        '<div class="sp-cluster-editor-col">' +
          '<div class="sp-key-banner">' +
            '<div><h4>' + esc(sim.wheelName(code)) + '</h4><small>' + esc(wheelOemInfo(code, L)) + '</small></div>' +
            '<span class="sp-oem-tag">KeyCode ' + code + '</span>' +
          '</div>' +
          statusBar + scopeBar +
          (!isRight ? '<div class="sp-guide-note"><div class="sp-guide-text">ℹ ' + esc(L('Seule la touche ★ (17) est exposée sur le bloc gauche par défaut ; le pad MG Pilot / ACC reste géré directement par le véhicule.', 'Only Left ★ (17) is exposed by default on the left cluster; the 5-way MG Pilot / ACC pad is routed directly by the car.')) + '</div></div>' : '') +
          (hasDouble ? '<div class="sp-guide-note warn"><div class="sp-guide-text">⚠ ' + esc(L('Le double appui ajoute un délai de 300 ms à l\'appui court.', 'Double press adds a 300 ms delay to Short press while waiting for a second tap.')) + '</div></div>' : '') +
          '<div class="a-card wk-card" style="padding:14px">' + rows + '</div>' +
          '<div class="sp-test-row">' +
            '<button type="button" class="sp-test-btn" data-a="spWheelTest" data-v="' + code + ':single">' + esc(L('Tester Court', 'Test Short')) + '</button>' +
            '<button type="button" class="sp-test-btn" data-a="spWheelTest" data-v="' + code + ':long">' + esc(L('Tester Long', 'Test Long')) + '</button>' +
            '<button type="button" class="sp-test-btn" data-a="spWheelTest" data-v="' + code + ':double">' + esc(L('Tester Double', 'Test Double')) + '</button>' +
          '</div>' +
        '</div>' +
      '</div>';
    } else if (sp.modal === 'wheelShortcuts') {
      title = L('Raccourcis, Bulles & Cycles', 'Shortcuts, Bubbles & Cycles');
      const tab = sp.wheelTab || 'setup';
      const tBtn = (id, lbl) => '<button type="button" class="sp-mtab' + (tab === id ? ' on' : '') + '" data-a="spWheelTab" data-v="' + id + '">' + esc(lbl) + '</button>';
      tabs = '<div class="sp-modal-tabs">' + tBtn('setup', L('Capture', 'Setup')) + tBtn('cycles', L('Cycles', 'Cycles')) + tBtn('quick', L('Rapides', 'Quick')) + tBtn('bubbles', L('Bulles', 'Bubbles')) + tBtn('custom', L('Perso', 'Custom')) + '</div>';
      if (tab === 'cycles') body = sim.scOnePedal() + sim.scRegen() + sim.scDriveCycle() + sim.scAdasCfg();
      else if (tab === 'quick') body = sim.scQuick();
      else if (tab === 'bubbles') body = sim.scFloating();
      else if (tab === 'custom') body = sim.scCustom();
      else body = sim.wheelPage();
    } else if (sp.modal === 'wheelGauge') {
      title = L('Écran conducteur (7″ Gauge)', '7″ Driver Display & Gauge');
      body = sim.setCluster();
    } else if (sp.modal === 'profiles') {
      if (sp.profileEditor && sim.ui.edit) {
        title = sim.ui.edit._new ? L('Nouveau profil', 'New Profile') : L('Modifier le profil', 'Edit Profile');
        body = '<div class="sp-profile-inline-editor">' + sim.editHtml() + '</div>';
      } else {
        title = L('Profils & Luminosité', 'Profiles & Brightness');
        const bMin = api.briMin ? api.briMin() : 5;
        const briChips = [20, 50, 80, 100].map((v) =>
          '<button type="button" class="b sm' + (Math.abs(c.brightness - v) <= 3 ? ' on' : '') + '" data-a="spBriSet" data-v="' + v + '">' + v + '%</button>'
        ).join('');
        const cards = state.profiles.map((pr) => {
          const isAct = pr.id === state.activeProfileId;
          const isDef = pr.id === state.defaultId;
          return '<div class="sp-prof-card' + (isAct ? ' on' : '') + '">' +
            '<button type="button" class="sp-prof-apply" data-a="spProfApply" data-v="' + pr.id + '">' +
              '<div class="sp-prof-name"><strong>' + esc(pr.name) + '</strong>' +
                (isAct ? '<span class="sp-badge sensor">' + esc(L('ACTIF', 'ACTIVE')) + '</span>' : '') +
                (isDef ? '<span class="sp-badge">' + esc(L('★ DÉFAUT', '★ DEFAULT')) + '</span>' : '') +
              '</div>' +
              '<small>' + esc(driveShort(pr.driveMode || 'NORMAL') + ' · ' + regenShort(pr.regen || 'HIGH')) + '</small>' +
            '</button>' +
            '<div class="sp-prof-acts">' +
              '<button type="button" class="b sm' + (isDef ? ' on' : '') + '" data-a="pDefault" data-v="' + pr.id + '" title="' + esc(L('Défaut', 'Set Default')) + '">★</button>' +
              '<button type="button" class="b sm" data-a="pEdit" data-v="' + pr.id + '">' + esc(L('Modifier', 'Edit')) + '</button>' +
            '</div>' +
          '</div>';
        }).join('');
        body = '<div class="a-sec"><div class="a-h">' + esc(L('Luminosité écran', 'Screen Brightness')) + '</div>' +
            '<div class="a-row set-level">' + api.range('bri', bMin, 100, c.brightness) + '<span class="a-val" data-out="bri">' + c.brightness + '%</span></div>' +
            '<div class="a-grid g4" style="margin-top:8px">' + briChips + '</div></div>' +
          '<div class="sp-prof-list">' + cards + '</div>' +
          '<button type="button" class="sp-cta-btn eco" style="width:100%;margin-top:10px" data-a="pNew">' + esc(L('+ Nouveau profil', '+ New Profile')) + '</button>';
      }
    } else if (sp.modal === 'keeperSettings') {
      title = L('Réglages Garde-voiture', 'Car Keeper Settings');
      body = sim.scPreclim();
    } else if (sp.modal === 'auto') {
      title = L('Automatisations rapides', 'Quick Automations');
      const a = state.auto;
      const qToggle = (lbl, sub, on, act) =>
        '<div class="a-sec"><div class="a-row"><span class="lbl">' + esc(lbl) + '<small>' + esc(sub) + '</small></span>' +
        '<button type="button" class="b sm' + (on ? ' on' : '') + '" style="min-width:96px" data-a="' + act + '">' + (on ? 'ON' : 'OFF') + '</button></div></div>';
      body = qToggle(L('Fermeture vitres en quittant', 'Close Windows on Leave'), L('Ferme les 4 vitres au verrouillage / sortie READY', 'Closes all 4 windows after leaving READY'), state.winAuto.on, 'winAutoOn') +
        qToggle(L('Luminosité automatique', 'Auto Screen Brightness'), L('Suit les phares / heure du soleil', 'Follows headlights / sunrise & sunset'), a.bri.on, 'autoBri') +
        qToggle(L('Coupure chauffage batterie', 'Battery Heating Auto-Off'), L('Coupe automatiquement après ', 'Auto-stops after ') + a.bh.minutes + ' min', a.bh.on, 'autoBh') +
        qToggle(L('Baisse volume porte', 'Door Open Volume Drop'), L('Baisse ou met en pause à l\'ouverture', 'Lowers volume or pauses media on door open'), state.door.on, 'doorOn') +
        qToggle(L('Mes automatisations', 'Custom Rules Engine'), state.rules.list.length + L(' règles configurées', ' rules configured'), state.rules.engine, 'rEngine') +
        '<button type="button" class="sp-cta-btn" data-a="spOpenFullAuto">' + esc(L('Ouvrir toutes les automatisations ›', 'Open Full Automations ›')) + '</button>';
    }

    const wideCls = (sp.modal === 'wheelClusterLeft' || sp.modal === 'wheelClusterRight' || sp.modal === 'wheelKey' || sp.modal === 'wheelGauge' || sp.modal === 'powerMgmt' || (sp.modal === 'profiles' && sp.profileEditor)) ? ' wide' : '';
    return '<div class="sp-modal-scrim" data-a="spCloseModal">' +
      '<div class="sp-modal' + wideCls + '" role="dialog" aria-label="' + esc(title) + '">' +
        '<div class="sp-modal-head">' +
          '<span class="sp-modal-title">' + esc(title) + '</span>' +
          '<button type="button" class="sp-close-btn" data-a="spCloseModal" aria-label="Close">×</button>' +
        '</div>' +
        tabs +
        '<div class="sp-modal-scroll" data-sk="sp-modal">' + body + '</div>' +
      '</div></div>';
  }

  // ── Main Dashboard Renderer ───────────────────────────────────────────────
  function renderDashboard(sim, api) {
    joy.api = api;
    bindInteractionsOnce();
    const sp = ensureSp(sim);
    const { car, ico, S, L, esc } = api;
    const c = car();
    const colorObj = CAR_COLORS.find((x) => x.id === sp.carColor) || CAR_COLORS[0];
    const p = api.activeProfile();

    const lensBtn = (id, icon, label, extraHtml) =>
      '<button type="button" class="sp-pill-btn' + (sp.lens === id ? ' on' : '') + '" data-a="spLens" data-v="' + id + '">' +
      ico(icon) + '<span>' + esc(label) + '</span>' + (extraHtml || '') + '</button>';

    let leftCorner = '';
    if (sp.lens === 'exterior') {
      const aBtn = (n, lbl) => '<button type="button" class="sp-angle-pill' + (sp.angle === n ? ' on' : '') + '" data-a="spAngle" data-v="' + n + '">' + esc(lbl) + '</button>';
      leftCorner = '<div class="sp-angle-group">' + aBtn(1, '1·' + T(S, 'spatial_angle_front', 'Front')) + aBtn(2, '2·' + T(S, 'spatial_angle_side', 'Side')) + aBtn(3, '3·' + T(S, 'spatial_angle_rear', 'Rear')) + '</div>';
    } else if (sp.lens === 'cabin') {
      leftCorner = '<span class="sp-corner-pill" style="pointer-events:none">' + (c.rhd ? 'RHD' : 'LHD') + ' · ' + c.outside + '°C</span>';
    } else if (sp.lens === 'wheel') {
      leftCorner = '<button type="button" class="sp-corner-pill' + ((sp.modal === 'wheelMapMenu' || sp.modal === 'wheelClusterLeft' || sp.modal === 'wheelClusterRight' || sp.modal === 'wheelShortcuts') ? ' on' : '') + '" data-a="spModal" data-v="wheelMapMenu">' + esc(T(S, 'spatial_wheel_btn_mapping', 'Button Mapping')) + '</button>';
    } else if (sp.lens === 'keeper') {
      leftCorner = '<button type="button" class="sp-corner-pill" data-a="spModal" data-v="keeperSettings">' + esc(T(S, 'spatial_keeper_defaults', 'Keeper Defaults')) + '</button>';
    }

    let stageHtml = '';
    if (sp.lens === 'cabin') stageHtml = renderCabin(sim, api, sp);
    else if (sp.lens === 'wheel') stageHtml = renderWheel(sim, api, sp);
    else if (sp.lens === 'keeper') stageHtml = renderKeeper(sim, api, sp, colorObj);
    else stageHtml = renderExterior(sim, api, sp, colorObj);

    const readyBadge = '<span class="sp-ready-dot' + (c.ready ? ' live' : '') + '">' + (c.ready ? T(S, 'spatial_keeper_ready', 'READY') : T(S, 'spatial_keeper_off', 'OFF')) + '</span>';
    const isRight = api.navRight();

    return '<div class="a-page dash-page sp-root">' +
      stageHtml +
      '<header class="sp-hover-top' + (isRight ? '' : ' lhd') + '">' +
        '<div class="sp-top-left">' + leftCorner + '</div>' +
        '<nav class="sp-top-center" aria-label="Digital Twin Views">' +
          lensBtn('exterior', 'mode_normal', T(S, 'spatial_lens_exterior', 'MG4 Essence')) +
          lensBtn('cabin', 'armchair', T(S, 'spatial_lens_cabin', 'Cabin')) +
          lensBtn('wheel', 'steering', T(S, 'spatial_lens_wheel', 'Wheel')) +
          lensBtn('keeper', 'shield', T(S, 'spatial_lens_keeper', 'Keeper'), readyBadge) +
        '</nav>' +
        '<div class="sp-top-right">' +
          (!c.on ? '<button type="button" class="sp-corner-pill eco" data-a="spPowerOn">' + esc(T(S, 'spatial_power_on_btn', '⚡ Power On')) + '</button>' : '') +
          ((sp.lens === 'exterior' || sp.lens === 'keeper') ?
            '<button type="button" class="sp-corner-pill' + (sp.modal === 'color' ? ' on' : '') + '" data-a="spModal" data-v="color" aria-label="Paint Color">' +
              '<span class="sp-color-dot" style="background:' + colorObj.hex + '"></span>' +
            '</button>' : '') +
          '<button type="button" class="sp-nav-corner-pill' + (sp.modal === 'profiles' ? ' on' : '') + '" data-a="spModal" data-v="profiles" title="' + esc(p ? p.name : T(S, 'nav_profiles', 'Profiles')) + '">' +
            ico('nav_profiles') + (p ? '<span class="sp-profile-dot"></span>' : '') + '<span>' + esc(p ? p.name : T(S, 'nav_profiles', 'Profiles')) + '</span>' +
          '</button>' +
          '<button type="button" class="sp-nav-corner-pill" data-a="nav" data-v="settings" aria-label="' + esc(T(S, 'nav_settings', 'Settings')) + '">' +
            ico('nav_settings') + '<span>' + esc(T(S, 'nav_settings', 'Settings')) + '</span>' +
          '</button>' +
        '</div>' +
      '</header>' +
      renderModal(sim, api, sp) +
    '</div>';
  }

  // ── Action Handler ────────────────────────────────────────────────────────
  function handleAction(sim, api, a, v, el) {
    if (!a || !a.startsWith('sp')) return false;
    joy.api = api;
    const sp = ensureSp(sim);
    const { car, state, W, L, commit } = api;
    const c = car();

    switch (a) {
      case 'spLens':
        clearAllRevealTimers(sim);
        sp.lens = v; sp.modal = null; sp.powerEditor = null;
        sp.hudVisible = v === 'exterior'; sp.hudFading = false;
        sp.cabinDockVisible = v === 'cabin'; sp.cabinDockFading = false;
        sp.keeperDockVisible = v === 'keeper'; sp.keeperDockFading = false;
        sp.wheelBarReveal = v === 'wheel';
        sp._scheduleReveal = true;
        sim.render();
        return true;

      case 'spAngle':
        sp.angle = +v;
        sim.render();
        return true;

      case 'spModal':
        sp.modal = sp.modal === v ? null : v;
        if (!sp.modal) keepRevealAlive(sim, api);
        sim.render();
        return true;

      case 'spCloseModal':
        if (el && el.classList && el.classList.contains('sp-modal-scrim') && el !== window._spLastClickTarget) return true;
        sp.modal = null;
        sp.profileEditor = false;
        sim.ui.edit = null;
        keepRevealAlive(sim, api);
        sim.render();
        return true;

      case 'spOpenWheelTab':
        sim.ui.screen = 'dashboard';
        sp.lens = 'wheel';
        sp.modal = null;
        sim.render();
        return true;

      case 'spOpenWheelGauge':
        sim.ui.screen = 'dashboard';
        sp.lens = 'wheel';
        sp.modal = 'wheelGauge';
        sim.render();
        return true;

      case 'spClusterToggle':
        state.settings.cluster = !state.settings.cluster;
        commit();
        sim.toast(L('Jauge conducteur : ', 'Driver Gauge: ') + (state.settings.cluster ? 'ON' : 'OFF'));
        return true;

      case 'spClusterNext':
        sim.toast(api.clNext ? api.clNext() : L('Module suivant', 'Next module'));
        commit();
        return true;

      case 'spBriSet':
        c.brightness = Math.max(api.briMin ? api.briMin() : 5, Math.min(100, +v));
        commit();
        return true;

      case 'spProfApply': {
        const pr = state.profiles.find((x) => x.id === v);
        if (pr && api.applyProfile) api.applyProfile(pr, { manual: true, toast: true });
        sp.modal = null;
        sim.render();
        return true;
      }

      case 'spKeeperTap':
        triggerKeeperDock(sim, api);
        return true;

      case 'spKeeperSchedule':
        sp.modal = 'powerMgmt';
        sp.powerEditor = null;
        sim.render();
        return true;

      case 'spKeeperPreclimSchedule': {
        sp.modal = null;
        const pc = state.preclim;
        pc.mode = 'at';
        pc.dog = false; pc.surv = false; pc.camping = false;
        keepRevealAlive(sim, api);
        sim.togglePreclim();
        return true;
      }

      case 'spSimCharge':
        if (api.startCharge) api.startCharge(v === 'DC' ? 'DC' : 'AC', { silent: true });
        return true;

      case 'spSimUnplug':
        if (api.stopCharge) api.stopCharge();
        commit();
        return true;

      case 'spKeeperTurnOff':
        if (state.pc && state.pc.running) {
          api.pcEnd();
          sim.toast(L('Garde-voiture arrêté', 'Car Keeper stopped'));
          keepRevealAlive(sim, api);
          commit();
        } else {
          sim.askPowerOff(false);
        }
        return true;

      case 'spOpenWheelModal': {
        const kc = +v;
        sp.wheelKey = kc; sp.lens = 'wheel';
        sp.wheelCluster = kc === 17 ? 'left' : 'right';
        sp.modal = kc === 17 ? 'wheelClusterLeft' : 'wheelClusterRight';
        sim.render();
        return true;
      }

      case 'spOpenCluster':
        sp.lens = 'wheel';
        sp.wheelCluster = v === 'left' ? 'left' : 'right';
        sp.modal = sp.wheelCluster === 'left' ? 'wheelClusterLeft' : 'wheelClusterRight';
        if (sp.wheelCluster === 'left' && ![17].includes(sp.wheelKey)) sp.wheelKey = 17;
        if (sp.wheelCluster === 'right' && sp.wheelKey === 17) sp.wheelKey = 286;
        sim.render();
        return true;

      case 'spSelectClusterKey':
        sp.wheelKey = +v;
        sim.render();
        return true;

      case 'spClusterOemNote':
        sim.toast(v === 'adas'
          ? L('Pad MG Pilot / ACC géré directement par le véhicule (non mappable).', 'MG Pilot / ACC pad is routed directly by the vehicle (reserved).')
          : v);
        return true;

      case 'spWheelTab':
        sp.wheelTab = v;
        sim.render();
        return true;

      case 'spColor':
        sp.carColor = v; sp.modal = null;
        try { localStorage.setItem(LS_COLOR, v); } catch (e) { /* ignore */ }
        sim.render();
        return true;

      case 'spCarHudTap':
        triggerCarHud(sim, api);
        return true;

      case 'spCabinDockTap':
        triggerCabinDock(sim, api);
        return true;

      case 'spDriveCycle': {
        const idx = DRIVE_ORDER.indexOf(c.driveMode);
        const next = DRIVE_ORDER[(idx + 1) % DRIVE_ORDER.length];
        if (W.drive(next)) {
          keepRevealAlive(sim, api);
          commit();
          sim.toast(L('Mode : ', 'Drive Mode: ') + driveShort(next));
        }
        return true;
      }

      case 'spToggleElk': {
        const nextOn = c.elkMode === 1;
        if (W.elkOn(nextOn)) {
          keepRevealAlive(sim, api);
          commit();
          sim.toast(L('Maintien de voie (ELK) : ', 'Lane Keep Assist (ELK): ') + (nextOn ? 'ON' : 'OFF'));
        }
        return true;
      }

      case 'spToggleVent':
        sp.ventOn = !sp.ventOn;
        if (sp.ventOn) {
          ['FL', 'FR', 'RL', 'RR'].forEach((w) => { c.windows[w] = 20; });
          c.clim.power = true; c.clim.auto = false; c.clim.fan = 4; c.clim.loop = 1;
          sim.toast(L('Aération ON : vitres 20% + Fan 4', 'Vent ON: Windows 20% + Fan 4'));
        } else {
          ['FL', 'FR', 'RL', 'RR'].forEach((w) => { c.windows[w] = 0; });
          c.clim.power = false;
          sim.toast(L('Aération OFF : vitres fermées + Clim OFF', 'Vent OFF: Windows Closed + Climate OFF'));
        }
        keepRevealAlive(sim, api);
        commit();
        return true;

      case 'spPowerOff':
        sp.modal = null;
        sim.askPowerOff(false);
        return true;

      case 'spPowerOn':
        c.on = true; c.ready = true;
        commit();
        sim.toast(L('Véhicule rallumé (READY)', 'Vehicle powered ON (READY)'));
        return true;

      case 'spTempStep': {
        const cl = c.clim;
        cl.temp = Math.max(cl.tMin, Math.min(cl.tMax, cl.temp + (+v)));
        cl.power = true;
        keepRevealAlive(sim, api);
        commit();
        return true;
      }

      case 'spSeatCycle':
        if (v === 'L') c.seatL = (c.seatL + 1) % 4;
        else c.seatR = (c.seatR + 1) % 4;
        keepRevealAlive(sim, api);
        commit();
        return true;

      case 'spToggleDefrost':
        c.clim.defF = !c.clim.defF;
        if (c.clim.defF) c.clim.power = true;
        keepRevealAlive(sim, api);
        commit();
        return true;

      case 'spWheelTest': {
        const [kStr, press] = String(v).split(':');
        const code = +kStr;
        const path = api.claimed(code) ? 'adv' : (api.isStar(code) && state.sc.enabled ? 'classic' : 'adv');
        api.fire(code, press, path);
        sim.render();
        return true;
      }

      case 'spWinSet': {
        const [w, pctStr] = String(v).split(':');
        const pct = +pctStr;
        c.windows[w] = pct;
        if (pct === 0 && ['FL', 'FR', 'RL', 'RR'].every((x) => c.windows[x] === 0)) sp.ventOn = false;
        commit();
        sim.toast(w + ' → ' + winStatusText(pct, L));
        return true;
      }

      case 'spToggleLock':
        c.locked = !c.locked;
        commit();
        return true;

      case 'spChargeLimit':
        c.chargeLimit = +v;
        commit();
        return true;

      case 'spSaveProfile': {
        const p = api.activeProfile();
        if (!p) return true;
        if (v === 'drive') {
          p.driveMode = c.driveMode; p.regen = c.regen; p.energy = c.energy;
          if (c.driveMode === 'CUSTOM') { p.customPower = c.custom.power; p.customSteer = c.custom.steer; p.customPedal = c.custom.pedal; }
        } else if (v === 'safety') {
          p.adas = c.adas; p.tsr = c.tsr; p.overspeed = c.overspeed; p.speedTone = c.speedTone; p.sound = c.sound;
          p.aebOn = c.aebOn; p.aebMode = c.aebMode; p.aebSen = c.aebSen;
          p.elkOn = c.elkMode !== 1; p.elkMode = c.elkLast; p.elkSen = c.elkSen;
          p.esc = c.esc; p.dms = c.dms; p.dmsSen = c.dmsSen;
        }
        commit();
        sim.toast(L('Enregistré dans « ', 'Saved to Startup Profile “') + p.name + L(' »', '”'));
        return true;
      }

      case 'spKeeperStart': {
        const pc = state.preclim;
        pc.mode = 'now';
        pc.dog = v === 'dog';
        pc.surv = v === 'surv';
        pc.camping = v === 'camp';
        sim.pcLaunch();
        return true;
      }

      case 'spKeeperEdit': {
        const pc = state.preclim;
        pc.mode = 'now';
        pc.dog = v === 'dog';
        pc.surv = v === 'surv';
        pc.camping = v === 'camp';
        sim.togglePreclim();
        return true;
      }

      case 'spOpenTyre': sp.modal = null; sim.toggleTyrePopup(); return true;
      case 'spOpenCharge': sp.modal = null; sim.openChargePopup(); return true;
      case 'spOpenHvac': sp.modal = null; sim.toggleHvacPopup(); return true;
      case 'spOpenFullStats': sp.modal = null; sim.go('stats'); return true;
      case 'spOpenFullAuto': sp.modal = null; sim.go('automation'); return true;

      default:
        return false;
    }
  }

  function syncDashTab(sim, tabIdx) {
    const sp = ensureSp(sim);
    const n = +tabIdx;
    if (n === 1) { sp.lens = 'exterior'; sp.modal = 'safety'; }
    else if (n === 2) { sp.lens = 'cabin'; sp.modal = 'climate'; }
    else { sp.lens = 'exterior'; sp.modal = null; }
  }

  // ── Tap vs. 500ms Hold + Arrow-Key / Spacebar Joystick Navigation ─────────
  function elemIdKey(el) {
    return (el.getAttribute('data-a') || '') + '|' + (el.getAttribute('data-v') || '') + '|' + (el.getAttribute('data-hold-v') || '') + '|' + (el.getAttribute('data-key') || '') + '|' + (el.getAttribute('data-press') || '');
  }

  function activeScopeRoot(app) {
    return app.querySelector('.a-scrim') || app.querySelector('.sp-modal') || app;
  }

  function focusablesIn(root) {
    return Array.from(root.querySelectorAll('button:not([disabled]), .sp-svg-hit[data-a], [data-a="logo"], [role="switch"]')).filter((el) => {
      if (el.classList.contains('sp-stage-tap') || el.classList.contains('sp-modal-scrim')) return false;
      const r = el.getBoundingClientRect();
      return r.width > 4 && r.height > 4 && getComputedStyle(el).visibility !== 'hidden';
    });
  }

  function applyJoyVisual(sim) {
    if (!sim || !sim.app) return;
    sim.app.classList.toggle('sp-joy-active', joy.active);
    sim.app.querySelectorAll('.sp-joy-focus').forEach((n) => n.classList.remove('sp-joy-focus'));
    if (!joy.active) return;
    const list = focusablesIn(activeScopeRoot(sim.app));
    if (!list.length) return;
    const target = list.find((el) => elemIdKey(el) === joy.focusKey) || list[0];
    joy.focusKey = elemIdKey(target);
    target.classList.add('sp-joy-focus');
    if (typeof target.scrollIntoView === 'function') target.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  }

  function moveJoyFocus(sim, dir) {
    const list = focusablesIn(activeScopeRoot(sim.app));
    if (!list.length) return;
    const cur = list.find((el) => elemIdKey(el) === joy.focusKey);
    if (!cur) { joy.focusKey = elemIdKey(list[0]); applyJoyVisual(sim); return; }
    const cr = cur.getBoundingClientRect(), cx = cr.left + cr.width / 2, cy = cr.top + cr.height / 2;
    let best = null, bestScore = Infinity;
    for (const el of list) {
      if (el === cur) continue;
      const r = el.getBoundingClientRect(), dx = (r.left + r.width / 2) - cx, dy = (r.top + r.height / 2) - cy;
      if (dir === 'ArrowRight' && dx <= 6) continue;
      if (dir === 'ArrowLeft'  && dx >= -6) continue;
      if (dir === 'ArrowDown'  && dy <= 6) continue;
      if (dir === 'ArrowUp'    && dy >= -6) continue;
      const primary = (dir === 'ArrowLeft' || dir === 'ArrowRight') ? Math.abs(dx) : Math.abs(dy);
      const ortho = (dir === 'ArrowLeft' || dir === 'ArrowRight') ? Math.abs(dy) : Math.abs(dx);
      const score = primary + ortho * 2.2;
      if (score < bestScore) { bestScore = score; best = el; }
    }
    if (best) { joy.focusKey = elemIdKey(best); applyJoyVisual(sim); }
  }

  function bindInteractionsOnce() {
    if (window._mg4SpatialBound) return;
    window._mg4SpatialBound = true;

    let holdTimer = null;
    let holdFired = false;

    const clearHold = () => { if (holdTimer) { clearTimeout(holdTimer); holdTimer = null; } };

    // Capture phase click suppressor so releasing after a 500ms Hold does NOT also trigger Tap
    document.addEventListener('click', (e) => {
      if (holdFired) {
        holdFired = false;
        e.stopImmediatePropagation();
        e.preventDefault();
      }
    }, true);

    document.addEventListener('pointerdown', (e) => {
      window._spLastClickTarget = e.target;
      if (joy.active && e.target.closest && e.target.closest('.app')) {
        joy.active = false;
        const s = joy.api && joy.api.activeSim();
        if (s) applyJoyVisual(s);
      }
      clearHold();
      holdFired = false;
      const btn = e.target.closest && e.target.closest('[data-hold-a]');
      if (!btn || e.button === 2) return;
      const sim = joy.api && joy.api.activeSim();
      if (!sim) return;
      holdTimer = setTimeout(() => {
        holdTimer = null;
        holdFired = true;
        handleAction(sim, joy.api, btn.getAttribute('data-hold-a'), btn.getAttribute('data-hold-v'), btn);
      }, HOLD_MS);
    }, true);

    window.addEventListener('pointerup', clearHold, true);
    window.addEventListener('pointercancel', clearHold, true);

    // Right-click desktop shortcut for Hold buttons
    document.addEventListener('contextmenu', (e) => {
      const btn = e.target.closest && e.target.closest('[data-hold-a]');
      if (!btn) return;
      const sim = joy.api && joy.api.activeSim();
      if (!sim) return;
      e.preventDefault();
      clearHold();
      handleAction(sim, joy.api, btn.getAttribute('data-hold-a'), btn.getAttribute('data-hold-v'), btn);
    });

    // Keyboard Joystick Navigation (Arrows + Spacebar/Enter + Shift+Space for Hold + Escape)
    document.addEventListener('keydown', (e) => {
      const tag = (e.target && e.target.tagName || '').toUpperCase();
      if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || (e.target && e.target.isContentEditable)) return;
      const sim = joy.api && joy.api.activeSim();
      if (!sim || !sim.app) return;

      if (['ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight'].includes(e.key)) {
        e.preventDefault();
        if (!joy.active) { joy.active = true; applyJoyVisual(sim); }
        else moveJoyFocus(sim, e.key);
        return;
      }

      if (joy.active && (e.key === ' ' || e.key === 'Enter')) {
        e.preventDefault();
        const cur = sim.app.querySelector('.sp-joy-focus');
        if (!cur) return;
        joy.triggerKey = joy.focusKey;
        if (e.shiftKey && cur.getAttribute('data-hold-a')) {
          handleAction(sim, joy.api, cur.getAttribute('data-hold-a'), cur.getAttribute('data-hold-v'), cur);
        } else {
          window._spLastClickTarget = cur;
          cur.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
        }
        return;
      }

      if (e.key === 'Escape') {
        const sp = ensureSp(sim);
        if (sim.ui.dialog) { sim.ui.dialog = null; sim.render(); return; }
        if (sim.ui.overlay) { sim.closeOverlay(); return; }
        if (sp.modal) { sp.modal = null; sp.profileEditor = false; sim.ui.edit = null; joy.focusKey = joy.triggerKey; sim.render(); return; }
        if (joy.active) { joy.active = false; applyJoyVisual(sim); }
      }
    });
  }

  function afterRender(sim) {
    const sp = sim.ui && sim.ui.sp;
    if (sp && sp._scheduleReveal && joy.api) {
      sp._scheduleReveal = false;
      scheduleRevealForLens(sim, joy.api, sp);
    }
    if (joy.active && joy.api && joy.api.activeSim() === sim) applyJoyVisual(sim);
  }

  window.MG4Spatial = { renderDashboard, handleAction, syncDashTab, afterRender };
})();
