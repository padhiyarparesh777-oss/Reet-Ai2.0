---
name: alight-motion-editing
description: >-
  Expert Alight Motion 5.0.x vertical (9:16) video editing & XML generator skill for
  Tittu / Reet2.0. Always builds 1080×1920, 30 fps project XMLs with verified
  com.alightcreative.* effect IDs, rich color grading filters, stackable visual effects,
  smooth cubicBezier easing graphs, beat bookmarks, Devanagari/English text overlays,
  and direct sharing to Alight Motion (Reet2.0 Settings -> Device tools -> Alight Motion XML Studio).
---

# Alight Motion Editing & XML Studio Skill

## Non-Negotiable Defaults (Tittu's Preferences)
1. **Always 9:16 vertical (`1080×1920`, `30 fps`)** unless explicitly asked otherwise.
2. **Never ship plain/simple transitions only.** Every XML edit MUST combine:
   - Smooth **keyframed transitions** with real `cubicBezier` easing graphs
   - **Color grading filter stack** (temperature, brightness/contrast, saturation/vibrance, soft glow, sharpen, vignette)
   - **Visual effects** (e.g., `tile` mirror, `motionblur4`, `gaussianblur`, `zoomblur3`, `shake2`, `rgbsep`, `wipe2`, `wavewarp2`, `oscillate3`, `exposure`, `simplestars2`)
3. **Never guess effect IDs or property names.** Use only verified IDs from [effects-catalog.md](references/effects-catalog.md) (checked against real Alight Motion 5.0.x exports on this phone).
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
  - `<location>` uses **3 components**: `x,y,0.000000`
  - `<scale>` uses **2 components**: `sx,sy`
  - `<rotation>` uses **1 float** (degrees)
  - `<opacity>` uses **1 float** (`0.0` to `1.0`)
- **Keyframe timestamps `t` are normalized `[0.000000, 1.000000]`** relative to that layer's own `startTime..endTime`, and MUST be strictly increasing!
- **Media layers (`<shape fillType="media">`)**: use no-space `file:///storage/emulated/0/...` URIs (e.g., copy photos to `/sdcard/Pictures/Rea/krishna/` or `/sdcard/Pictures/Rea/am-export/`). Always add `mediaFillMode="fill"` and `<property name="size" type="vec2" value="1080.000000,1920.000000" />`.
- **Colors:** 8-digit lowercase ARGB hex (`#ffRRGGBB`, e.g., `#fffff3d1`).
- **Fonts:** Prefer built-in Google Fonts (`googlefonts?name=Roboto&amp;weight=700`) so there is no missing-font warning on import. Devanagari text renders cleanly via fallback!
- **Text readability:** Always include `<shadow direction="outside"><size value="18.000000" /></shadow>`, `textspacing`, `fade`, and optional subtle `com.alightcreative.glow`.

## Essential Editing Graph Curves (`cubicBezier`)
| Feel | Curve (`e="..."`) | Best Use |
| --- | --- | --- |
| Smooth settle | `cubicBezier 0.42 0.0 0.58 1.0` | Slow zoom, opacity fades, gentle drifts |
| Fast ease-out / Snap | `cubicBezier 0.16 1.0 0.3 1.0` | Incoming photo punch, text slide-up, wipe reveal |
| Whip acceleration (in) | `cubicBezier 0.7 0.0 1.0 0.4` | Outgoing zoom punch, whip pan exit, blur spike |
| Soft entrance | `cubicBezier 0.0 0.0 0.2 1.0` | Fade up, shake decay, blur settle |

## Pro Editing Recipes (Layer + Effect Combos)
1. **Clean Whip Pan / Shake Transition (Zero Black Borders):**
   - Always place `com.alightcreative.effects.tile` (`mirror=true`) **before** transform/shake effects.
   - Add `com.alightcreative.effects.motionblur4` (`tune=2.5–3.0`).
   - Animate `location` (`540 → -540` out / `1620 → 540` in) + slight `rotation` (`±6.5°`) + `shake2` (`mag: 0 → 78` out / `78 → 0` in).
2. **Zoom Punch + Blur + Exposure Flash:**
   - Outgoing layer scales `1.05 → 1.46` with `EASE_IN`, `gaussianblur` `0 → 0.30`, `exposure` `0 → 0.68`.
   - Incoming layer scales `1.42 → 1.06` with `EASE_SNAP`, `gaussianblur` `0.30 → 0`, `exposure` `0.58 → 0`.
3. **Golden Diagonal Wipe + Zoom Blur:**
   - Incoming layer uses `wipe2` (`start: 1.05 → -0.05`, `angle=45`, `feather=24`) + `zoomblur3` (`strength: 0.50 → 0`).
4. **Spin Zoom + RGB Glitch Kick:**
   - Outgoing `rotation: 0 → 18°`, incoming `-18° → 0°`, paired with `zoomblur3` (`0.60`) + `rgbsep` (`0.24`).
5. **Beat-Synced Devotional Floating Look:**
   - Add subtle `oscillate3` (`freq=0.42`, `mag=14`) or `wavewarp2` (`m1=16`, `m2=0.9`, animated `phase`).
   - Pair with `softglow` (`#ffffdf9a`, `strength=0.09`) and `vignette` (`scale=0.80`, `strength=0.56`).

## Workflows on This Phone
1. **Reet2.0 In-App Studio (Android):**
   - Open **Settings → Device tools → Alight Motion XML Studio**
   - Source: `app/src/main/java/ai/antigem/data/alightmotion/AlightMotionXmlStudio.kt` & `app/src/main/java/ai/antigem/ui/settings/AlightMotionStudioScreen.kt`
   - Directly shares 9:16 XML into `com.alightcreative.motion` via `FileProvider`.
2. **Daily Krishna CLI Generator:**
   - `node ~/projects/rea-control/krishna-daily-xml.mjs --day <N>` (outputs to `/sdcard/Download/Krishna-15s-<slug>.xml`).
   - Rotate transitions, color grading packs, and captions every day!
3. **Validation Before Handing Over Any XML:**
   - Parse with `xml.etree.ElementTree.parse()`
   - Confirm `width="1080"`, `height="1920"`, `fps="30"`, exact `totalTime`
   - Confirm every `<kf t="...">` is in `[0.0, 1.0]` and strictly increasing
   - Confirm every `fillImage` URI resolves to an existing readable file on disk
   - Confirm every `<effect id="...">` exists in `references/effects-catalog.md`
