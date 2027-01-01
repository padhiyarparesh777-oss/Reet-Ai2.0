---
name: alight-motion-editing
description: >-
  Expert Alight Motion 5.0.x vertical (9:16) video editing & XML generator skill for
  Tittu / Reet2.0. Backed by 79 verified com.alightcreative.* effects extracted from
  real device XML exports, 10 tested pro transition+effect recipes, 7 color grading
  filters, real pro cubicBezier easing graphs, beat bookmarks, Devanagari/English
  text overlays, and direct sharing to Alight Motion (Reet2.0 Settings -> Device tools -> Alight Motion XML Studio).
---

# Alight Motion Editing & XML Studio Skill (v2 — 79 Verified Effects)

## Non-Negotiable Defaults (Tittu's Preferences)
1. **Always 9:16 vertical (`1080×1920`, `30 fps`)** unless explicitly asked otherwise.
2. **Never ship plain/simple transitions only.** Every XML edit MUST combine:
   - Smooth **keyframed transitions** using real pro `cubicBezier` easing curves
   - **Color grading filter stack** (temperature, lift/gain color tune, brightness/contrast, saturation/vibrance, soft glow, god rays/streaks/film grain, sharpen, vignette)
   - **Real visual effects** (`tile` mirror, `motionblur4`, `dblur`, `gaussianblur`, `zoomblur3`, `shake2`, `rgbsep`, `flip3`, `swirl4`, `pinchbulge2`, `circularripple2`, `squeeze`, `swing2`, `wipe2`, `radialwipe`, `wavewarp2`, `turbulentdisplace3`, `pixelate2`, `rays`, `streaks`, `noise3`, `oscillate3`, `exposure`, `simplestars2`)
3. **Never guess effect IDs or property names.** Use only IDs verified in [effects-catalog.md](references/effects-catalog.md) (79 real effects extracted from 28 real AM 5.0.x device exports).
4. **Never bypass Alight Motion tamper checks or premium locks.**

## Exact Alight Motion 5.0.x XML Schema Rules
- Root tag:
  ```xml
  <scene title="..." width="1080" height="1920" exportWidth="1080" exportHeight="1920"
         precompose="dynamicResolution" bgcolor="#ff000000" totalTime="15000" fps="30"
         modifiedTime="..." amver="1028414" ffver="106"
         am="com.alightcreative.motion/5.0.273.1028414" amplatform="android"
         retime="freeze" retimeAdaptFPS="false">
  ```
- **Beat markers:** `<bookmark t="3750" />` (ms from start).
- **Transform children take NO `type` attribute** inside `<transform>`:
  - `<location>` = **3 components**: `x,y,0.000000`
  - `<scale>` = **2 components**: `sx,sy`
  - `<rotation>` = **1 float** (degrees)
  - `<opacity>` = **1 float** (`0.0` to `1.0`)
- **Keyframe `t` values are normalized `[0.000000, 1.000000]`** relative to that layer's own `startTime..endTime`, strictly increasing!
- **Media layers (`<shape fillType="media">`)**: use no-space `file:///storage/emulated/0/...` URIs, `mediaFillMode="fill"`, and `<property name="size" type="vec2" value="1080.000000,1920.000000" />`.
- **Blend modes verified in real AM exports:** `screen`, `overlay`, `subtract`, `mask`.
- **Colors:** 8-digit lowercase ARGB hex (`#ffRRGGBB`).
- **Fonts:** Use `googlefonts?name=Roboto&amp;weight=700` to avoid missing-font popups; Devanagari renders cleanly via fallback.
- **Text overlays:** Include `<shadow direction="outside"><size value="18.000000" /></shadow>`, `textspacing`, `fade`, and subtle `com.alightcreative.glow`.

## Real Pro Easing Curves (Counted Across 2,411 Keyframes)
| Feel | Curve (`e="..."`) | Best Use |
| --- | --- | --- |
| Fast Snap Out (most used!) | `cubicBezier 0.0 0.78 0.17 1.0` | Incoming zoom settle, wipe reveal, flip land |
| Punchy Ease Out | `cubicBezier 0.0 0.71 0.18 1.0` | Text slide-up, shake decay, blur clear |
| Smooth Decel | `cubicBezier 0.0 0.62 0.2 1.0` | Gentle entrance, swirl settle |
| Whip Exit (accel in) | `cubicBezier 0.82 0.0 1.0 0.29` | Outgoing zoom punch, whip pan exit, blur spike |
| Hard Pop | `cubicBezier 0.0 1.0 0.18 1.0` | Beat punch, RGB kick, pixel snap |
| Smooth Cinema | `cubicBezier 0.42 0.0 0.58 1.0` | Slow drift, opacity crossfades, camera float |

## 10 Tested Transition + Effect Presets
See full recipes and keyframe timings in [transitions-cookbook.md](references/transitions-cookbook.md):
1. **Zoom Punch + Blur + Flash** (`gaussianblur`, `exposure`, `motionblur4`)
2. **Whip Pan + Directional Blur + Shake** (`dblur`, `shake2`, `rotation`, `tile`)
3. **Golden Wipe + Zoom Blur + God Rays** (`wipe2`, `zoomblur3`, `rays`, `exposure`)
4. **Spin Zoom + RGB Glitch + Streaks** (`zoomblur3`, `rgbsep`, `streaks`, `rotation`)
5. **3D Flip + Exposure Flash** (`flip3`, `exposure`, `motionblur4`)
6. **Swirl Vortex + Pinch/Bulge** (`swirl4`, `pinchbulge2`, `softglow`)
7. **Circular Ripple + Wave Warp** (`circularripple2`, `wavewarp2`, `gaussianblur`)
8. **Elastic Squeeze + Swing Bounce** (`squeeze`, `swing2`, `motionblur4`)
9. **Turbulent Heat + Fractal Glow** (`turbulentdisplace3`, `fractalwarp4`, `exposure`)
10. **Pixel Mosaic + RGB + Film Grain** (`pixelate2`, `rgbsep`, `shake2`, `noise3`)

## Validation Rule (Use Real XML DOM Parser — Never Regex!)
- Always validate with a **real XML parser** (`xml.etree.ElementTree` / `DocumentBuilderFactory`), NEVER regex across self-closing `<location .../>` or `<property .../>` tags!
- Check: root `<scene>`, `width="1080"`, `height="1920"`, `fps="30"`, exact `totalTime`, unique layer IDs, direct `<kf>` timestamps strictly increasing in `[0.0, 1.0]`, every `fillImage` exists, and every `<effect id="...">` exists in [effects-catalog.md](references/effects-catalog.md).
- Test all 10 presets before shipping changes to `AlightMotionXmlStudio.kt`.
