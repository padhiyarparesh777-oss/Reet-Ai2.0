# Transitions & Effects Cookbook (10 Verified 9:16 Pro Recipes)

All 10 recipes assume `width="1080" height="1920" fps="30"`, 4 overlapping segments (`OV = 650 ms`, `halfOv = 325 ms`), `<bookmark>` beats at `total/4`, `total/2`, `3*total/4`, and `com.alightcreative.effects.tile` (`mirror=true`) enabled so edges never show black gaps.

---

### 1. Zoom Punch + Blur + Exposure Flash (`ZOOM_PUNCH_BLUR`)
- **Outgoing:** `scale` `1.05 → 1.46` (`cubicBezier 0.82 0.0 1.0 0.29`), `gaussianblur` `0 → 0.30`, `exposure` `0 → 0.68`.
- **Incoming:** `scale` `1.42 → 1.06` (`cubicBezier 0.0 0.78 0.17 1.0`), `gaussianblur` `0.30 → 0`, `exposure` `0.58 → 0`.
- **Best with:** `Divine Gold` / `Royal Moody Cinema`.

### 2. Whip Pan + Directional Blur + Shake (`WHIP_SHAKE_SLIDE`)
- **Outgoing:** `location` `540 → -540`, `rotation` `0° → -6.5°`, `dblur` (`angle=0`, `strength: 0 → 0.85`), `shake2` (`mag: 0 → 78`, `freq: 0 → 5`).
- **Incoming:** `location` `1620 → 540`, `rotation` `6.5° → 0°`, `dblur` (`angle=0`, `strength: 0.85 → 0`), `shake2` (`mag: 78 → 0`).
- **Always include:** `tile` (`mirror=true`) + `motionblur4`.

### 3. Golden Wipe + Zoom Blur + God Rays (`GOLDEN_WIPE_ZOOM`)
- **Incoming:** `wipe2` (`start: 1.05 → -0.05`, `end=1.10`, `angle=±45°`, `feather=24`) + `zoomblur3` (`0.50 → 0`) + `rays` (`fillColor=#ffffd27a`, `intensity=1.15`, `threshold=0.62`, animated `centerPoint` `-120,0 → 0,0`).
- **Outgoing:** gentle zoom `1.05 → 1.22` + `exposure` `0 → 0.64`.

### 4. Spin Zoom + RGB Glitch + Streaks (`SPIN_RGB_GLITCH`)
- **Outgoing:** `rotation` `0° → 18°`, `scale` `1.04 → 1.42`, `zoomblur3` `0 → 0.60`, `rgbsep` `0 → 0.24`, `streaks` (`angle=45°`, `strength: 0 → 0.16`).
- **Incoming:** `rotation` `-18° → 0°`, `scale` `1.40 → 1.04`, all peaks settle to `0.0`.

### 5. 3D Layer Flip + Exposure Flash (`FLIP_3D_LIGHT`)
- **Outgoing:** `flip3` (`angle: 0° → -90°`, `axis=384`, `zdist=0.40`, `enableLight=true`), `exposure` `0 → 0.52`.
- **Incoming:** `flip3` (`angle: 90° → 0°`, `axis=384`, `zdist=0.40`, `enableLight=true`), `exposure` `0.45 → 0`.
- **Best with:** `Royal Moody Cinema` or `Vrindavan Sunset`.

### 6. Swirl Vortex + Pinch/Bulge (`SWIRL_VORTEX_BLOOM`)
- **Outgoing:** `swirl4` (`radius=0.35`, `strength: 0 → 0.55`), `pinchbulge2` (`radius=2.2`, `strength: 0 → 0.65`), `scale` `1.04 → 1.26`.
- **Incoming:** `swirl4` (`radius=0.35`, `strength: -0.55 → 0`), `pinchbulge2` (`radius=2.2`, `strength: 0.65 → 0`), `scale` `1.24 → 1.04`.

### 7. Circular Ripple + Wave Warp (`RIPPLE_WAVE_DREAM`)
- **Outgoing:** `circularripple2` (`frequency=10`, `radius=0.30`, `feather=0.12`, `strength: 0 → 0.030`, `phase: 0 → 2.0`), `gaussianblur` `0 → 0.24`.
- **Incoming:** `circularripple2` (`strength: 0.030 → 0`, `phase: 2.0 → 0`), `wavewarp2` (`phase: 0 → 2.5`, `m1=16`, `m2=0.8`).

### 8. Elastic Squeeze + Swing Bounce (`ELASTIC_SQUEEZE_POP`)
- **Outgoing:** `squeeze` (`strength: 0 → -0.45`), `swing2` (`freq=1.55`, `a1: 0 → -2.5`, `a2: 0 → 2.0`), `scale` `1.04 → 1.20`.
- **Incoming:** `squeeze` (`strength: -0.45 → 0.18 → 0`), `swing2` (`a1: -2.5 → 0`, `a2: 2.1 → 0`), `motionblur4` (`tune=2.8`).

### 9. Turbulent Heat + Fractal Glow (`TURBULENT_HEAT_GLOW`)
- **Outgoing:** `turbulentdisplace3` (`direction=2`, `evolution=4.67`, `intensity: 0 → 0.22`, `scale=0.05`, `octaves=1`), `exposure` `0 → 0.62`.
- **Incoming:** `turbulentdisplace3` (`intensity: 0.22 → 0`), `fractalwarp4` (`mag=0.015`, `scale: 1.8 → 1.0`, `screenSpace=true`).

### 10. Pixel Mosaic + RGB + Film Grain (`PIXEL_MOSAIC_GLITCH`)
- **Outgoing:** `pixelate2` (`size: 1.0 → 24.0`, `stretch: 0.01,0.01 → 1.0,1.0`), `rgbsep` (`0 → 0.24`), `shake2` (`mag: 0 → 64`).
- **Incoming:** `pixelate2` (`size: 24.0 → 1.0`, `stretch: 1.0,1.0 → 0.01,0.01`), `rgbsep` (`0.24 → 0`), `shake2` (`mag: 64 → 0`).
- **Atmosphere:** `noise3` (`amount=0.08`, `mono=true`, `freeze=false`).

## Color Grading Stacks (7 Verified)
1. **Divine Gold** (`colortemperature +12`, `brightcont2`, `satvib`, `softglow #ffffdf9a`, `sharpen`, `vignette`)
2. **Peacock Teal** (`colortemperature -8.5`, `brightcont2`, `satvib`, `softglow #ff99e5ff`, `sharpen`, `vignette`)
3. **Vrindavan Sunset** (`colortemperature +18`, `brightcont2`, `satvib`, `softglow #ffffb866`, `sharpen`, `vignette`)
4. **Royal Moody Cinema** (`exposure -0.12`, `colortune2`, `brightcont2`, `satvib`, `softglow #ffffcf86`, `sharpen`, `vignette`)
5. **Dreamy Pastel Glow** (`colortemperature +6.5`, `brightcont2`, `satvib`, `softglow #fffff0c8`, `sharpen`, `vignette`)
6. **Bhakti God Rays** (`colortemperature +14`, `rays #ffffd27a`, `brightcont2`, `satvib`, `softglow`, `vignette`)
7. **Vintage Film Grain** (`exposure -0.05`, `colortune2`, `brightcont2`, `satvib`, `noise3 0.09`, `vignette`)
