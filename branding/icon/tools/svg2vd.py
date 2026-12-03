#!/usr/bin/env python3
"""Minimal SVG -> Android VectorDrawable converter for the Lomio launcher layers.

Supports exactly what the layers use: <path> and full-bleed <rect> with fill /
stroke (solid colour or url(#id) to a linear/radial gradient, in userSpaceOnUse
or objectBoundingBox units, with optional stop-opacity), stroke-width,
-linecap, -linejoin and fill-rule. Bounding-box gradients are only accepted on
a <rect>, whose box is known. Anything else is rejected loudly.
usage: svg2vd.py in.svg out.xml [comment]
"""
import sys
import xml.etree.ElementTree as ET

NS = "{http://www.w3.org/2000/svg}"


def num(v):
    return f"{float(v):.4f}".rstrip("0").rstrip(".")


def argb(colour, opacity="1"):
    colour = colour.strip()
    if not (colour.startswith("#") and len(colour) == 7):
        raise SystemExit(f"unsupported colour {colour!r}")
    alpha = int(float(opacity) * 255 + 0.5)
    return f"#{alpha:02X}{colour[1:].upper()}"


def main():
    src, dst = sys.argv[1], sys.argv[2]
    comment = sys.argv[3] if len(sys.argv) > 3 else None
    root = ET.parse(src).getroot()
    vb = [float(v) for v in root.get("viewBox").split()]
    assert vb[:2] == [0, 0], "viewBox must start at 0,0"
    grads = {}
    for g in root.iter():
        tag = g.tag.replace(NS, "")
        if tag in ("linearGradient", "radialGradient"):
            grads[g.get("id")] = (tag, g)

    def gradient_xml(attr, ref, box, indent):
        tag, g = grads[ref]
        pad = " " * indent
        bbox = g.get("gradientUnits", "objectBoundingBox") == "objectBoundingBox"
        if bbox and box is None:
            raise SystemExit(f"gradient {ref} uses objectBoundingBox units on a non-rect element")
        if bbox:
            bx, by, bw, bh = box
            if tag == "radialGradient" and bw != bh:
                raise SystemExit(f"radial gradient {ref} needs a square box")

            def px(v, off, size):
                return num(off + float(v) * size)
        else:
            def px(v, off, size):
                return num(v)
            bx = by = 0
            bw = bh = 1
        if tag == "linearGradient":
            head = (f'{pad}    <gradient\n{pad}        android:type="linear"\n'
                    f'{pad}        android:startX="{px(g.get("x1", "0"), bx, bw)}"\n'
                    f'{pad}        android:startY="{px(g.get("y1", "0"), by, bh)}"\n'
                    f'{pad}        android:endX="{px(g.get("x2", "1" if bbox else "0"), bx, bw)}"\n'
                    f'{pad}        android:endY="{px(g.get("y2", "0"), by, bh)}">\n')
        else:
            head = (f'{pad}    <gradient\n{pad}        android:type="radial"\n'
                    f'{pad}        android:centerX="{px(g.get("cx", "0.5"), bx, bw)}"\n'
                    f'{pad}        android:centerY="{px(g.get("cy", "0.5"), by, bh)}"\n'
                    f'{pad}        android:gradientRadius="{num(float(g.get("r", "0.5")) * (bw if bbox else 1))}">\n')
        items = "".join(
            f'{pad}        <item android:offset="{s.get("offset")}" '
            f'android:color="{argb(s.get("stop-color"), s.get("stop-opacity", "1"))}" />\n'
            for s in g if s.tag.replace(NS, "") == "stop")
        return (f'{pad}<aapt:attr name="android:{attr}">\n{head}{items}'
                f'{pad}    </gradient>\n{pad}</aapt:attr>\n')

    def paint(attr, value, box):
        if value.startswith("url(#"):
            return "aapt", gradient_xml(attr, value[5:-1], box, 8)
        return "attr", f'android:{attr}="{argb(value)}"'

    paths = []
    uses_aapt = False
    for el in root.iter():
        tag = el.tag.replace(NS, "")
        if tag in ("svg", "defs", "title", "linearGradient", "radialGradient", "stop"):
            continue
        box = None
        if tag == "path":
            d = el.get("d")
        elif tag == "rect":
            if any(el.get(k) for k in ("x", "y", "rx", "ry")):
                raise SystemExit("unsupported <rect> attributes")
            w, h = float(el.get("width")), float(el.get("height"))
            d = f"M0,0 H{num(w)} V{num(h)} H0 Z"
            box = (0.0, 0.0, w, h)
        else:
            raise SystemExit(f"unsupported element <{tag}>")
        attrs = [f'android:pathData="{d}"']
        children = []
        fill = el.get("fill", "#000000")
        if fill != "none":
            kind, x = paint("fillColor", fill, box)
            (children if kind == "aapt" else attrs).append(x)
            if el.get("fill-rule") == "evenodd":
                attrs.append('android:fillType="evenOdd"')
        stroke = el.get("stroke")
        if stroke and stroke != "none":
            kind, x = paint("strokeColor", stroke, box)
            (children if kind == "aapt" else attrs).append(x)
            attrs.append(f'android:strokeWidth="{el.get("stroke-width", "1")}"')
            if el.get("stroke-linecap"):
                attrs.append(f'android:strokeLineCap="{el.get("stroke-linecap")}"')
            if el.get("stroke-linejoin"):
                attrs.append(f'android:strokeLineJoin="{el.get("stroke-linejoin")}"')
        uses_aapt |= bool(children)
        a = "\n        ".join(attrs)
        if children:
            paths.append(f"    <path\n        {a}>\n" + "".join(children) + "    </path>\n")
        else:
            paths.append(f"    <path\n        {a} />\n")

    w, h = vb[2], vb[3]
    ns = ' xmlns:android="http://schemas.android.com/apk/res/android"'
    if uses_aapt:
        ns += '\n    xmlns:aapt="http://schemas.android.com/aapt"'
    out = '<?xml version="1.0" encoding="utf-8"?>\n'
    if comment:
        out += f"<!-- {comment} -->\n"
    out += (f"<vector{ns}\n    android:width=\"{w:g}dp\"\n    android:height=\"{h:g}dp\"\n"
            f"    android:viewportWidth=\"{w:g}\"\n    android:viewportHeight=\"{h:g}\">\n")
    out += "".join(paths) + "</vector>\n"
    with open(dst, "w") as fh:
        fh.write(out)


if __name__ == "__main__":
    main()
