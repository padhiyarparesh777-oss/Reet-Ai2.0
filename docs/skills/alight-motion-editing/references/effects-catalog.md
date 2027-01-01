# Verified Alight Motion 5.0.x Effects Catalog

All IDs, property names, and value types below were extracted and verified directly from real Alight Motion 5.0.x XML files on this device.

## Distortion, Motion & Border Protection
- **`com.alightcreative.effects.tile`** *(NOT `.tiles`!)*
  - `scale` (`float`, default `1.0`), `phase` (`float`, `0.0`), `mirror` (`bool`, `true`), `vertoffs` (`bool`, `false`), `angle` (`float`, `0.0`)
- **`com.alightcreative.effects.motionblur4`** (also `motionblur`, `motionblur3`)
  - `tune` (`float`, `2.4–4.0`), `usePos` (`bool`, `true`), `useScale` (`bool`, `true`), `useAngle` (`bool`, `true`)
- **`com.alightcreative.effects.shake2`**
  - `mag` (`float`, `0–200`, typical beat kick `46–80`), `freq` (`float`, `0–5`), `evolution` (`float`, `0.0`), `seed` (`float`, `0.05`), `angle` (`float`, `0.0`), `slack` (`float`, `1.0`), `zshake` (`float`, `0.0`), `speed` (`float`, `4.0`)
- **`com.alightcreative.effects.oscillate3`**
  - `angle` (`float`, `45.0`), `freq` (`float`, `0.42–0.60`), `mag` (`float`, `14.0`), `type` (`int`, `0`), `phase` (`float`, `0.0`), `direction` (`int`, `0`)
- **`com.alightcreative.effects.swing2`**
  - `freq` (`float`, `1.55`), `a1` (`float`), `a2` (`float`), `phase` (`float`, `0.0`), `type` (`int`, `0`)
- **`com.alightcreative.effects.wavewarp2`**
  - `phase` (`float`, animate `0.0 → 2.5`), `a1d` (`float`, `0.0`), `m1` (`float`, `16.0`), `m2` (`float`, `0.5–0.9`), `a2d` (`float`, `90.0`), `damping` (`float`, `0.0`), `dampingSpace` (`float`, `0.0`), `dampingOrigin` (`float`, `0.5`), `screenSpace` (`bool`, `false`)
- **`com.alightcreative.effects.turbulentdisplace3`**
  - `direction` (`int`, `2`), `evolution` (`float`), `intensity` (`float`), `octaves` (`float`, `1.0`), `parr` (`vec2`), `position` (`vec2`), `scale` (`float`), `stretch` (`vec2`), `seed` (`float`, `0.0`), `singleAxis` (`bool`, `true`), `screenSpace` (`bool`, `false`), `offs` (`float`, `0.0`)

## Blur & Transitions
- **`com.alightcreative.effects.gaussianblur`**
  - `strength` (`float`, `0.0` sharp → `0.25–0.35` smooth transition blur)
- **`com.alightcreative.effects.zoomblur3`**
  - `centerPoint` (`vec2`, `0.0,0.0`), `strength` (`float`, `0.0–0.65`), `adaptive` (`bool`, `true`)
- **`com.alightcreative.effects.dblur`** (directional blur)
  - `strength` (`float`), `angle` (`float`, `90.0`)
- **`com.alightcreative.effects.wipe2`**
  - `start` (`float`, reveal `1.05 → -0.05`), `end` (`float`, `1.10`), `angle` (`float`, `0–90`), `feather` (`float`, `20–30`)
- **`com.alightcreative.effects.radialwipe`**
  - `progress` (`float`), `offset` (`float`), `feather` (`float`), `direction` (`int`, `2`), `repeatCount` (`float`, `16.0`)
- **`com.alightcreative.effects.rgbsep`**
  - `strength` (`float`, `0.0 → 0.24`), `angle` (`float`, `0.0`), `centerChannel` (`int`, `1`), `mode` (`int`, `2`)
- **`com.alightcreative.effects.fade`**
  - `inTime` (`float`, seconds `0.35–0.75`), `outTime` (`float`, seconds `0.35–0.75`)

## Color Grading & Glow Filters
- **`com.alightcreative.effects.colortemperature`**
  - `temperature` (`float`, warm `+7..+18`, cool `-8..-14`), `strength` (`float`, `0.35–1.0`)
- **`com.alightcreative.effects.brightcont2`**
  - `brightness` (`float`, `0.0–0.08` subtle, `1.0` flash), `contrast` (`float`, `0.06–0.24`)
- **`com.alightcreative.effects.exposure`**
  - `exposure` (`float`, grade `-0.12..+0.20`, flash peak `+0.65..+0.85`), `gamma` (`float`, `1.0`), `offset` (`float`, `0.0`)
- **`com.alightcreative.effects.satvib`**
  - `saturation` (`float`, `-1.0` B&W, `0.0` neutral, `+0.15..+0.25` rich), `vib` (`float`, `1.15–1.30`)
- **`com.alightcreative.effects.colortune2`**
  - `lift` (`vec3`, e.g., `0.0,0.0,-0.045`), `gain` (`vec3`, e.g., `0.02,0.0,-0.065`)
- **`com.alightcreative.effects.hueshift`**
  - `hue` (`float`, degrees)
- **`com.alightcreative.effects.sharpen`**
  - `strength` (`float`, `0.25–0.50` crisp HD; `1.0` strong), `radius` (`float`, `1.0`)
- **`com.alightcreative.effects.softglow`**
  - `strength` (`float`, `0.08–0.14`), `brightness` (`float`, `1.7–1.95`), `contrast` (`float`, `0.05`), `highlights` (`float`, `1.0`), `color` (`color`, e.g., `#ffffdf9a`), `blend` (`float`, `0.25`), `alpha` (`float`, `0.55–0.72`), `outsideAlpha` (`float`, `0.35`)
- **`com.alightcreative.glow`** *(NOT `.effects.glow`!)*
  - `radius` (`float`, `24–50`), `alpha` (`float`, `0.22–0.45`), `hardness` (`float`, `0.50–0.65`), `color` (`color`), `blendMode` (`int`, `2`)
- **`com.alightcreative.effects.vignette`**
  - `scale` (`float`, `0.76–0.84`), `roundness` (`float`, `1.4–1.5`), `feather` (`float`, `0.55–0.62`), `strength` (`float`, `0.42–0.72`), `tint` (`float`, `0.15`), `overlaycolor` (`color`, e.g., `#ff140900`), `punchout` (`bool`, `false`)
- **`com.alightcreative.effects.simplestars2`**
  - `starParallax` (`vec3`), `scale` (`float`, `1.0`), `starSize` (`float`, `0.08`), `starFeather` (`float`, `1.0`), `color` (`color`, `#ffffebb3`), `alpha` (`float`, `0.75`), `starCount` (`float`, `24.0`), `brightness` (`float`, `1.2`), `blendMode` (`int`, `2`)

## Text Effects
- **`com.alightcreative.effects.textspacing`**
  - `letterspacing` (`float`, `0.06–0.24`), `linespacing` (`float`, `1.15`)
- **`com.alightcreative.effects.texttransform`**
  - `start` (`float`), `end` (`float`, `1.0`), `phase` (`float`, `0.0`), `component` (`int`, `1`), `anchor` (`int`, `0`), `offset` (`vec2`), `angle` (`float`, `0.0`), `scale` (`float`, `2.0`), `stretch` (`float`, `0.0`), `alpha` (`float`, `-1.0`), `easeIn` (`float`, `1.0`), `easeOut` (`float`, `-1.0`), `overlap` (`float`, `3.0`)

## Color Grading Recipes (9:16 Ready)
- **Divine Gold:** `colortemperature(12, 0.50)` + `brightcont2(0.04, 0.14)` + `satvib(0.18, 1.22)` + `softglow(#ffffdf9a, 0.09)` + `sharpen(0.40)` + `vignette(0.80, 0.56, #ff140900)`
- **Peacock Teal:** `colortemperature(-8.5, 0.42)` + `brightcont2(0.02, 0.18)` + `satvib(0.22, 1.28)` + `softglow(#ff99e5ff, 0.10)` + `sharpen(0.45)` + `vignette(0.79, 0.62, #ff000e18)`
- **Vrindavan Sunset:** `colortemperature(18, 0.58)` + `brightcont2(0.03, 0.16)` + `satvib(0.24, 1.18)` + `softglow(#ffffb866, 0.11)` + `sharpen(0.32)` + `vignette(0.82, 0.54, #ff1f0900)`
- **Royal Moody Cinema:** `exposure(-0.12)` + `colortune2(lift=0,0,-0.045, gain=0.02,0,-0.065)` + `brightcont2(0, 0.24)` + `satvib(0.12, 1.20)` + `softglow(#ffffcf86, 0.08)` + `sharpen(0.50)` + `vignette(0.76, 0.72, #ff0b0600)`
- **Dreamy Pastel Glow:** `colortemperature(6.5, 0.35)` + `brightcont2(0.06, 0.06)` + `satvib(0.10, 1.15)` + `softglow(#fffff0c8, 0.14)` + `sharpen(0.25)` + `vignette(0.84, 0.42, #ff1a1106)`
