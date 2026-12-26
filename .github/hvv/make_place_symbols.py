#!/usr/bin/env python3
"""Draws the icons of the user's places for the map, out of the app's own drawings of them.

The map takes its symbols from textures, one for every density of a screen. Those of the app are made of all its
symbols at once. The places have textures of their own, so that nothing else has to change for them. Run this after an
icon in MyPlace.java or a color in places.xml has changed:

  pip install cairosvg pillow
  python3 .github/hvv/make_place_symbols.py
"""

import io
import math
import os
import re
import xml.etree.ElementTree as ET

import cairosvg
from PIL import Image

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')
MY_PLACE = 'android/app/src/main/java/app/organicmaps/hvv/MyPlace.java'
APP_DRAWABLES = 'android/app/src/main/res/drawable'
SDK_DRAWABLES = 'android/sdk/src/main/res/drawable'
TEXTURES = 'data/symbols'
VALUES = 'android/app/src/main/res/values'
# The files with the colors for each version of the map. A later one takes the place of an earlier one.
COLORS = {
    'light': [VALUES + '/places.xml'],
    'dark': [VALUES + '/places.xml', VALUES + '/mocha.xml', VALUES + '-night/places.xml'],
}
ANDROID = '{http://schemas.android.com/apk/res/android}'

# As in libs/drape_frontend/visual_params.cpp.
SCALES = {'mdpi': 1.0, 'hdpi': 1.5, 'xhdpi': 2.0, '6plus': 2.4, 'xxhdpi': 3.0, 'xxxhdpi': 3.5}

# All in density-independent pixels: the icon with its rim, the colored disc, and the drawing on it.
SIZE = 28
RIM = 1.75
DRAWING = 15
# Transparent pixels around each symbol, so that none gets anything from its neighbor.
MARGIN = 2


def read_icons():
    """The name and the drawing of every icon that a place can have."""
    with open(os.path.join(ROOT, MY_PLACE), encoding='utf-8') as file:
        source = file.read()
    pattern = (r'\w+\("(\w+)",\s+R\.string\.\w+,\s+(app\.organicmaps\.sdk\.)?R\.drawable\.(\w+),'
               r'\s+R\.color\.place_(\w+)\)')
    found = re.findall(pattern, source)
    assert len(found) == source.count('R.color.place_') and all(name == color for name, _, _, color in found), found
    icons = [(name, os.path.join(SDK_DRAWABLES if sdk else APP_DRAWABLES, drawable + '.xml'))
             for name, sdk, drawable, _ in found]
    # The bicycle that is locked somewhere, see MyPlaces.java.
    icons.append(('bicycle', SDK_DRAWABLES + '/ic_bookmark_bicycle_parking.xml'))
    return sorted(icons)


def read_colors(files):
    """The colors by their names, without those that only stand for another one."""
    colors = {}
    for path in files:
        for color in ET.parse(os.path.join(ROOT, path)).getroot().iter('color'):
            colors[color.get('name')] = color.text
    return {name: colors[value[len('@color/'):]] if value.startswith('@') else value for name, value in colors.items()}


def read_paths(drawable):
    """The size of a vector drawing of Android and its shapes as SVG. Groups that move or turn them aren't supported."""
    root = ET.parse(os.path.join(ROOT, drawable)).getroot()
    for group in root.iter('group'):
        for name in ('translateX', 'translateY', 'rotation'):
            assert float(group.get(ANDROID + name, 0)) == 0, drawable
        for name in ('scaleX', 'scaleY'):
            assert float(group.get(ANDROID + name, 1)) == 1, drawable
    shapes = []
    for path in root.iter('path'):
        rule = 'evenodd' if path.get(ANDROID + 'fillType') == 'evenOdd' else 'nonzero'
        shapes.append(f'<path fill-rule="{rule}" d="{path.get(ANDROID + "pathData")}"/>')
    return float(root.get(ANDROID + 'viewportWidth')), float(root.get(ANDROID + 'viewportHeight')), ''.join(shapes)


def draw(drawable, color, drawing, rim, pixels):
    width, height, shapes = read_paths(drawable)
    scale = DRAWING / max(width, height)
    middle = SIZE / 2
    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {SIZE} {SIZE}">'
           f'<circle cx="{middle}" cy="{middle}" r="{middle}" fill="#000" fill-opacity="0.25"/>'
           f'<circle cx="{middle}" cy="{middle}" r="{middle - 0.5}" fill="{rim}"/>'
           f'<circle cx="{middle}" cy="{middle}" r="{middle - RIM}" fill="{color}"/>'
           f'<g fill="{drawing}" transform="translate({middle - width * scale / 2} {middle - height * scale / 2}) '
           f'scale({scale})">'
           f'{shapes}</g></svg>')
    png = cairosvg.svg2png(bytestring=svg.encode(), output_width=pixels, output_height=pixels)
    return Image.open(io.BytesIO(png)).convert('RGBA')


def write_texture(folder, icons, colors, scale):
    pixels = round(SIZE * scale)
    cell = pixels + 2 * MARGIN
    columns = math.ceil(math.sqrt(len(icons)))
    rows = math.ceil(len(icons) / columns)
    # The textures of a phone have sides that are powers of two.
    width, height = (2 ** math.ceil(math.log2(count * cell)) for count in (columns, rows))
    texture = Image.new('RGBA', (width, height), (0, 0, 0, 0))
    root = ET.Element('root')
    file = ET.SubElement(root, 'file', height=str(height), width=str(width))
    for i, (name, drawable) in enumerate(icons):
        x, y = i % columns * cell, i // columns * cell
        icon = draw(drawable, colors['place_' + name], colors['place_drawing'], colors['place_rim'], pixels)
        texture.paste(icon, (x + MARGIN, y + MARGIN))
        ET.SubElement(file, 'symbol', maxX=str(x + cell), maxY=str(y + cell), minX=str(x), minY=str(y),
                      name='place-' + name)
    os.makedirs(folder, exist_ok=True)
    texture.save(os.path.join(folder, 'places.png'), optimize=True)
    ET.indent(root, ' ')
    with open(os.path.join(folder, 'places.xml'), 'w', encoding='utf-8') as out:
        out.write('<!DOCTYPE skin>\n' + ET.tostring(root, encoding='unicode') + '\n')


def main():
    icons = read_icons()
    for version, files in COLORS.items():
        colors = read_colors(files)
        for density, scale in SCALES.items():
            write_texture(os.path.join(ROOT, TEXTURES, density, version), icons, colors, scale)
    print(f'{len(icons)} symbols: ' + ', '.join(name for name, _ in icons))


if __name__ == '__main__':
    main()
