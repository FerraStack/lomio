# Lomio launcher icon — Ember Glow

A chat bubble with three dots, filled with a light-violet to violet gradient (`#E2C8FF` → `#9054FF`)
on a deep violet tile (`#27144A` → `#10091F` with a soft glow at the top left). It is an Android
adaptive icon on a 108 × 108 dp canvas, with the artwork inside the 66 dp safe circle.

## Files

| File | What it is |
| --- | --- |
| `icon.svg` | The composed icon (background + foreground), full 108 dp canvas |
| `ic_launcher_background.svg` | Background layer |
| `ic_launcher_foreground.svg` | Foreground layer |
| `ic_launcher_monochrome.svg` | Single-colour layer for Android 13+ themed icons |
| `icon-512.png` | Store icon: the 72 dp visible window of `icon.svg` at 512 px |
| `preview.png` | Circle, squircle and rounded-square masks |

## Provenance

The SVGs, `icon-512.png` and `preview.png` are the approved "Ember Glow" artwork from the
December 2026 FerraStack logo proposal (direction 2), taken as-is. They are not generated from
code in this repository; edit the SVGs by hand if the mark ever changes.

## What is derived from them

`tools/build.sh` (needs `python3` and `rsvg-convert`) rebuilds everything downstream:

- `android/app/src/main/res/drawable/ic_launcher_{background,foreground,monochrome}.xml`, through
  `tools/svg2vd.py` (bounding-box gradients are resolved to the 108 dp viewport, stop opacity
  becomes the alpha channel of the item colour);
- `icon-512.png`, rendered from `icon.svg`, byte-identical to the proposal's render;
- `fastlane/metadata/android/en-US/images/icon.png`, a copy of `icon-512.png`.

`tools/verify.sh` (also needs ImageMagick) renders the committed VectorDrawables back to images
through `tools/vd2svg.py`, a separate reader of the XML. It compares the background + foreground
render with `icon-512.png` and the monochrome layer with `ic_launcher_monochrome.svg`, and fails on
a visible mismatch in either. `vd2svg.py` also rejects any drawable element or attribute it cannot
render (for example `fillAlpha` or a `<group>`), so such a change cannot pass unnoticed.

The adaptive-icon wiring (`mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml`)
points at the three drawables and includes the `monochrome` layer.
