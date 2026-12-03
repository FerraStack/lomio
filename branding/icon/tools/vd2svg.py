#!/usr/bin/env python3
"""Renders the launcher VectorDrawables back to one SVG, independently of svg2vd.py.

Reads res/drawable/ic_launcher_{background,foreground}.xml (and optionally the
monochrome layer), stacks them like the adaptive icon does and writes an SVG of the
72 dp visible window (viewBox 18 18 72 72), so it can be rasterised and compared
with the approved reference render. Only the VectorDrawable subset the layers use
is understood (path, solid or aapt gradient fill/stroke, evenOdd, stroke width, cap and
join); any other element or attribute (fillAlpha, strokeAlpha, group, clip-path, trim
paths, ...) is rejected loudly instead of being silently ignored, so a change the
renderer cannot show never passes verification unnoticed.
With --mono it draws the monochrome layer alone, in black on a transparent background
like the source SVG, so it can be compared with ic_launcher_monochrome.svg.
usage: vd2svg.py <drawable-dir> <out.svg> [--mono]
"""
import sys
import xml.etree.ElementTree as ET

A = "{http://schemas.android.com/apk/res/android}"
AAPT = "{http://schemas.android.com/aapt}"

# Everything the renderer understands; the rest is an error (see check_supported).
SUPPORTED = {
    "vector": {"width", "height", "viewportWidth", "viewportHeight"},
    "path": {"pathData", "fillColor", "fillType", "strokeColor", "strokeWidth",
             "strokeLineCap", "strokeLineJoin"},
    "gradient": {"type", "startX", "startY", "endX", "endY", "centerX", "centerY",
                 "gradientRadius"},
    "item": {"offset", "color"},
}
SUPPORTED_ATTR_NAMES = {"android:fillColor", "android:strokeColor"}


def colour(argb):
    argb = argb.lstrip("#")
    alpha, rgb = int(argb[:2], 16) / 255, argb[2:]
    return f"#{rgb}", alpha


def check_supported(root, path):
    """Rejects every element or attribute the renderer would otherwise ignore."""
    def fail(what):
        raise SystemExit(f"{path}: unsupported {what}; vd2svg.py cannot render it, "
                         "so it would not be verified")

    def walk(el, parent):
        tag = el.tag.replace(AAPT, "aapt:")
        if tag == "aapt:attr":
            if el.get("name") not in SUPPORTED_ATTR_NAMES or parent != "path":
                fail(f"<aapt:attr name={el.get('name')!r}>")
            if set(el.attrib) != {"name"}:
                fail("attribute on <aapt:attr>")
        elif tag in SUPPORTED:
            expected = {"vector": None, "path": "vector", "gradient": "aapt:attr",
                        "item": "gradient"}[tag]
            if parent != expected:
                fail(f"placement of <{tag}>")
            for key in el.attrib:
                if not key.startswith(A) or key[len(A):] not in SUPPORTED[tag]:
                    fail(f"attribute {key.replace(A, 'android:')!r} on <{tag}>")
        else:
            fail(f"element <{tag}>")
        for child in el:
            walk(child, tag)

    walk(root, None)


def layer(path, uid, defs, body, mono):
    root = ET.parse(path).getroot()
    check_supported(root, path)
    assert root.get(A + "viewportWidth") == "108" and root.get(A + "viewportHeight") == "108"
    assert root.get(A + "width") == "108dp" and root.get(A + "height") == "108dp"
    for i, p in enumerate(root.iter("path")):
        out = [f'd="{p.get(A + "pathData")}"']

        def paint(prop, svg):
            nonlocal defs
            direct = p.get(A + prop)
            if direct:
                c, a = colour(direct)
                if mono:
                    c = "#000000"
                out.append(f'{svg}="{c}"' + (f' {svg}-opacity="{a:g}"' if a < 1 else ""))
                return True
            for attr in p.findall(AAPT + "attr"):
                if attr.get("name") != "android:" + prop:
                    continue
                if mono:
                    raise SystemExit(f"{path}: gradient in the monochrome layer is unsupported")
                g = attr.find("gradient")
                gid = f"{uid}{i}{prop}"
                kind = g.get(A + "type")
                stops = "".join(
                    f'<stop offset="{it.get(A + "offset")}" stop-color="{colour(it.get(A + "color"))[0]}" '
                    f'stop-opacity="{colour(it.get(A + "color"))[1]:g}"/>' for it in g.findall("item"))
                if kind == "linear":
                    defs.append(f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" '
                                f'x1="{g.get(A + "startX")}" y1="{g.get(A + "startY")}" '
                                f'x2="{g.get(A + "endX")}" y2="{g.get(A + "endY")}">{stops}</linearGradient>')
                elif kind == "radial":
                    defs.append(f'<radialGradient id="{gid}" gradientUnits="userSpaceOnUse" '
                                f'cx="{g.get(A + "centerX")}" cy="{g.get(A + "centerY")}" '
                                f'r="{g.get(A + "gradientRadius")}">{stops}</radialGradient>')
                else:
                    raise SystemExit(f"unsupported gradient type {kind!r}")
                out.append(f'{svg}="url(#{gid})"')
                return True
            return False

        if not paint("fillColor", "fill"):
            out.append('fill="none"')
        if p.get(A + "fillType") == "evenOdd":
            out.append('fill-rule="evenodd"')
        if paint("strokeColor", "stroke"):
            out.append(f'stroke-width="{p.get(A + "strokeWidth", "0")}"')
            if p.get(A + "strokeLineCap"):
                out.append(f'stroke-linecap="{p.get(A + "strokeLineCap")}"')
            if p.get(A + "strokeLineJoin"):
                out.append(f'stroke-linejoin="{p.get(A + "strokeLineJoin")}"')
        body.append(f'<path {" ".join(out)}/>')


def main():
    res, dst = sys.argv[1], sys.argv[2]
    mono = "--mono" in sys.argv
    defs, body = [], []
    if mono:
        layer(f"{res}/ic_launcher_monochrome.xml", "m", defs, body, True)
    else:
        layer(f"{res}/ic_launcher_background.xml", "b", defs, body, False)
        layer(f"{res}/ic_launcher_foreground.xml", "f", defs, body, False)
    svg = ('<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="18 18 72 72">'
           f'<defs>{"".join(defs)}</defs>{"".join(body)}</svg>\n')
    with open(dst, "w") as fh:
        fh.write(svg)


if __name__ == "__main__":
    main()
