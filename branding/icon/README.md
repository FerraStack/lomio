# Lomio launcher icon

A faceted orange origami "L" whose foot crosses over a faceted violet aperture ring. The ring
holds an orange keyhole with a small dark four-point star, on a near-black tile (`#050407`).
Adaptive icon, 108 dp canvas, artwork inside the 66 dp safe circle.

Colours: L `#FFA20A`, `#FA6604`, `#DD400A`, foot `#FA4B00` to `#FD8A0F` (two-stop gradient),
foot facet `#FFA020`, `#E85A10`; ring blades `#E551F9`, `#C040F5`, `#8D0EFD`, `#730FE2`;
keyhole `#FFB020` to `#FF6A00` (two-stop gradient); star `#793110`.

| File | What it is |
| --- | --- |
| `icon.svg` | Background and foreground composed (108 x 108). |
| `ic_launcher_background.svg`, `ic_launcher_foreground.svg`, `ic_launcher_monochrome.svg` | The three adaptive-icon layers. Masters for the VectorDrawables. |
| `icon-512.png` | The 72 dp visible window, full-bleed at 512 px (store/listing icon). |
| `preview.png` | Circle, squircle and rounded-square masks, plus 48 px light/dark/themed checks. |

## Provenance

The mark is the operator-supplied logo (December 2026), traced as flat vectors in this
repository. The glow and soft highlight lines of the artwork are not drawn: a VectorDrawable
cannot carry them. Facets are flat fills or two-stop linear gradients. The ring is a flat
annulus between a 12-sided outline and an octagonal opening, split into six sector blades.
`icon-512.png` and `preview.png` are rendered from `icon.svg` with the commands in this
section; `preview.png` shows the 512 px icon under three masks plus 48 px checks.

```
rsvg-convert -w 512 -h 512 $TMPDIR/window.svg -o branding/icon/icon-512.png   # window.svg: icon.svg with viewBox="18 18 72 72"
```

## Store listing

`fastlane/metadata/android/en-US/images/icon.png` is a byte-for-byte copy of `icon-512.png`.
`tools/build.sh` does not write it: after replacing `icon-512.png`, run this from the
repository root (the CI icon job fails while the two differ):

```
cp branding/icon/icon-512.png fastlane/metadata/android/en-US/images/icon.png
```

## Android resources

`android/app/src/main/res/drawable/ic_launcher_{background,foreground,monochrome}.xml`
are generated from the three layer SVGs (108 x 108 dp viewport, gradients as
`aapt:attr` gradients). `mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml` wire
them as adaptive icon plus monochrome (themed icon) layer. minSdk is 28, so there are no
bitmap launcher icons for older Android versions.

```
branding/icon/tools/build.sh    # SVG layers -> VectorDrawables (python3)
branding/icon/tools/verify.sh   # (no arguments) VectorDrawables -> SVG -> PNG, compared with icon-512.png
```

`tools/svg2vd.py` converts the layers (it accepts only what they use: `<path>` and
`<rect>`, solid or gradient fills and strokes, `stop-opacity`) and refuses anything else:
an unsupported element or attribute (`opacity`, `fill-opacity`, `transform`, `style`, ...)
is an error rather than being dropped, and so is a stroke width of zero or less.
`tools/vd2svg.py` is its independent inverse, so `verify.sh` renders the shipped
VectorDrawables rather than the masters: it rasterises background plus foreground over
the 72 dp window at 512 px with `rsvg-convert`, compares the result with `icon-512.png`
with ImageMagick (limit: RMSE 1 % of full scale, currently about 0.1 %, at most 2 of
255 on any channel from 8-bit alpha rounding) and checks that the monochrome layer has the
same alpha silhouette as the foreground. `vd2svg.py` renders `fillAlpha`, `strokeAlpha`,
`fillType`, stroke width, cap and join, and solid or linear/radial gradient paints. It
decodes all four Android colour literals (`#RGB`, `#ARGB`, `#RRGGBB`, `#AARRGGBB`) and
rejects any other form. Anything it does not render is an error rather than ignored: any
attribute on `<vector>` other than the size and viewport (so `alpha`, `tint`, `tintMode`,
`autoMirrored`, ...), any element other than `<path>`, and any path or gradient attribute
outside the list above (`tools:` design-time attributes are allowed). It also rejects what
Android itself cannot draw or inflate, so the SVG render never stands in for a different
result: a painted stroke whose `strokeWidth` is zero or omitted (Android draws a hairline,
SVG draws nothing), a radial gradient with a radius of zero or less, a gradient with fewer
than two `<item>` stops, and an `<item>` that has child elements. `verify.sh` takes no
arguments (the limit is fixed at RMSE 0.01) and fails when the reference is missing or
unreadable or the comparison gives no numeric result.

```
python3 -I branding/icon/tools/test_verify.py   # probes: hostile variants must be rejected
```
