#!/usr/bin/env python3
"""Make every icon from art/icon.svg: Android's layers, and the Linux and Windows files. Needs ImageMagick (magick).   python3 tools/icon.py"""
import os, re, subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, 'app', 'src', 'main', 'res')
DESK = os.path.join(ROOT, 'desktop', 'src', 'main', 'resources')
NOTE = '<!-- made by tools/icon.py from art/icon.svg -->\n'


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'w') as f: f.write(text)


def vector(paths):
    return ('<?xml version="1.0" encoding="utf-8"?>\n' + NOTE + '<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="108dp" android:height="108dp"\n'
            '    android:viewportWidth="108" android:viewportHeight="108">\n' + ''.join(f'    <path android:fillColor="{c}" android:fillType="evenOdd" android:pathData="{d}" />\n' for c, d in paths) + '</vector>\n')


def main():
    paths = re.findall(r'<path fill="(#\w+)" fill-rule="evenodd" d="([^"]+)"/>', open(os.path.join(ROOT, 'art', 'icon.svg')).read())
    back, front = paths[0], paths[1:]
    write(f'{RES}/drawable/icon_back.xml', vector([back])); write(f'{RES}/drawable/icon_front.xml', vector(front))
    # Android tints the one-color version itself: one solid shape, with the near cup hollow and the door's frame cut out of the wall
    mast, arms, cup, hollow, *others, wall, roof, door, cross = [d for _, d in front]
    solid = [mast, arms, cup + hollow, *others, wall + door, roof]
    write(f'{RES}/drawable/icon_mono.xml', vector([('#FFFFFF', d) for d in solid]))
    write(f'{RES}/mipmap-anydpi/icon.xml', '<?xml version="1.0" encoding="utf-8"?>\n' + NOTE + '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
          '    <background android:drawable="@drawable/icon_back" />\n    <foreground android:drawable="@drawable/icon_front" />\n    <monochrome android:drawable="@drawable/icon_mono" />\n</adaptive-icon>\n')
    # desktop: the part a phone shows, with rounded corners
    os.makedirs(DESK, exist_ok=True); png = f'{DESK}/icon.png'
    subprocess.run(['magick', '-background', 'none', '-density', '700', f'{ROOT}/art/icon.svg', '-resize', '768x768', '-gravity', 'center', '-crop', '512x512+0+0', '+repage',
                    '(', '-size', '512x512', 'xc:none', '-fill', 'white', '-draw', 'roundrectangle 0,0 511,511 96,96', ')', '-compose', 'DstIn', '-composite', '-strip', png], check=True)
    subprocess.run(['magick', png, '-define', 'icon:auto-resize=256,128,64,48,32,24,16', f'{ROOT}/art/icon.ico'], check=True)


if __name__ == '__main__': main()
