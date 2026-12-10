# Lomio launcher icon

The operator's logo, carried over as it is: a faceted orange origami "L" whose foot crosses
over a faceted violet aperture ring. The ring holds an orange keyhole with a dark four-point
star. The artwork keeps its glow and highlights, on the source background `#050407`.
Adaptive icon, 108 dp canvas, artwork inside the 66 dp safe circle.

## Files

| File | What it is |
| --- | --- |
| `ic_launcher_foreground.png` | The colour foreground: the source cropped and resized only, 432 x 432 px (4 px per dp). Copied to `android/app/src/main/res/drawable-nodpi/`. |
| `ic_launcher_background.svg` | The background layer, `#050407`. Converted to a VectorDrawable. |
| `ic_launcher_monochrome.svg` | The themed (monochrome) layer: a vector outline traced from the source mask. Converted to a VectorDrawable. |
| `icon.svg` | Background plus foreground PNG, 108 x 108, for reference. |
| `icon-512.png` | The 72 dp window cropped from the source, 512 px: store and listing icon. |
| `preview.png` | The 512 px icon under circle, squircle and rounded-square masks, plus 48 px light/dark/themed checks. |

## Provenance and rendering

The source is the operator's 2048 x 2048 PNG, which is not in the repository.
`tools/render_from_source.sh SOURCE.png` renders the foreground PNG, the 512 px icon, the
monochrome outline (`tools/trace_monochrome.py`) and `icon.svg`:

- The foreground places the source at 356 px on the 432 px canvas, at (38,29); the rest is
  transparent. The background layer shows through, and the 90 dp artwork square sits outside
  the 72 dp visible window, so no edge of the bitmap is visible.
- The store icon is the 72 dp window cropped from the source and resized to 512 px.
- The monochrome outline is the set of source pixels whose colour lies more than 126 units
  (distance in RGB) away from `#050407`. The glow stays below that (its brightest part is
  about 116); the dark facets of the ring stay above it (about 134). Dark facet seams are
  filled, and the star is cut inside the keyhole at its own level (200), because its arms are
  lighter than its core. The mask is traced with marching squares (sub-pixel crossings),
  simplified to 0.5 source px, and written as one even-odd path. One mask gives one path, so
  there are no seams between shapes.

`preview.png` is built from `icon-512.png` and the monochrome outline (ImageMagick).

## Store listing

`fastlane/metadata/android/en-US/images/icon.png` is a byte-for-byte copy of `icon-512.png`.
`tools/build.sh` does not write it: after rendering, run this from the repository root (the
CI icon job fails while the two differ):

```
cp branding/icon/icon-512.png fastlane/metadata/android/en-US/images/icon.png
```

## Android resources

`tools/build.sh` writes:

- `android/app/src/main/res/drawable/ic_launcher_background.xml` and
  `ic_launcher_monochrome.xml`, generated from the SVG masters by `tools/svg2vd.py`;
- `android/app/src/main/res/drawable-nodpi/ic_launcher_foreground.png`, a copy of the
  bitmap foreground.

`mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml` wire them as the adaptive
icon and the monochrome (themed icon) layer. minSdk is 28, so there are no bitmap launcher
icons for older Android versions.

## Checks

```
branding/icon/tools/build.sh            # SVG masters -> VectorDrawables, foreground PNG copied (python3)
branding/icon/tools/verify.sh           # (no arguments) the shipped resources, four checks
python3 -I branding/icon/tools/test_verify.py   # probes: hostile variants must be rejected
```

`verify.sh` checks the shipped resources, not the masters:

1. The background VectorDrawable, rendered through `tools/vd2svg.py`, is the solid colour
   `#050407`, pixel for pixel.
2. The foreground PNG, composited over that background at the 72 dp window (288 px), is
   compared with `icon-512.png` resized to 288 px. Limit: RMSE 0.01. Measured: 0.0065.
3. The monochrome VectorDrawable, rendered at 432 px, is compared with the soft mark mask of
   the foreground PNG (`tools/bitmap_checks.py mask`). Limit: RMSE 0.05. The outline was traced
   from the source and the bitmap is a resampled copy of it, so their edges differ by a
   fraction of a pixel, which sets a floor. Measured: 0.034. A 10 dp shape out of place, for
   example, gives about 0.09 and fails.
4. The mark (pixels above the threshold) and every vertex of the monochrome outline lie within
   33 dp of the centre (`tools/bitmap_checks.py safe`). Measured: 32.64 dp and 32.67 dp.

`tools/svg2vd.py` converts the SVG masters (it accepts only `<path>` and `<rect>`, solid or
gradient fills, `stop-opacity` and `fill-rule`, and refuses anything else: an unsupported
element or attribute is an error rather than being dropped). `tools/vd2svg.py` is its
independent inverse and renders the shipped VectorDrawables. It rejects anything it does not
render, and anything Android itself cannot draw or inflate: a painted stroke with no positive
width, a radial gradient with a radius of zero or less, a gradient with fewer than two
`<item>` stops. `verify.sh` takes no arguments, and fails when the reference or the
foreground cannot be read, or when compare gives no numeric result.
