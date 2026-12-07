"""Synthetic layout proof, not Android pixels. Run with python3 and Pillow, without a device:
python3 docs/test/inbox-quiet-fixture.py /tmp/lumo-nc-empty-before-fixture.png docs/shots

Matches the supplied BEFORE fixture's viewport, fonts, clock, date and zero items. The label is
outside the app viewport. Never inspect a notification store, log, device or screenshot service.
"""
import sys
from pathlib import Path
from xml.etree import ElementTree
from PIL import Image, ImageDraw, ImageFont, PngImagePlugin

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / 'app/src/main/res'
STRINGS = {node.attrib['name']: node.text for node in ElementTree.parse(RES / 'values/inbox_strings.xml').getroot() if node.tag == 'string'}
S = 3
BG, FG, TINT = (11, 14, 13), (242, 241, 236), (159, 212, 174)
SECONDARY = tuple(round(a + (b-a)*.62) for a,b in zip(BG, FG))

def render(width=360, height=740, scale=1):
    image = Image.new('RGB', (width*S, (height+26)*S), BG)
    draw = ImageDraw.Draw(image)
    def line(text, x, y, font_name, size, leading, weight, tracking, color, centered=False, font_scale=scale):
        face = ImageFont.truetype(str(RES / f'font/{font_name}.ttf'), round(size*S*font_scale))
        face.set_variation_by_axes([weight if axis['name'] == b'Weight' else axis['default'] for axis in face.get_variation_axes()])
        tracking_px = tracking*S*font_scale
        text_width = face.getlength(text) + (len(text)-1)*tracking_px
        start = x*S - (text_width/2 if centered else 0)
        asc, desc = face.getmetrics()
        baseline = round(y*S + (leading*S*font_scale-asc-desc)/2 + asc)
        assert start >= 0 and start + text_width <= width*S
        for i,ch in enumerate(text):
            advance = face.getlength(text[:i+1])-face.getlength(ch)+i*tracking_px
            draw.text((round(start+advance), baseline), ch, font=face, fill=color, anchor='ls')
    # Source geometry: StatusStrip + ClockTop, InboxMetrics.clockBand/clockGap;
    # LumoInbox quietGap; LumoSpace.inset/actionHeight/headerToGroup/section. No nav inset in baseline.
    top, clock_band, action_height = 90, 61*scale+4+8, max(52, 22*scale)
    list_height = height-16-action_height
    gap = max(28, .40*list_height-top-clock_band-28)
    title = top + clock_band + gap
    status = title + 25*scale + 8
    button = height-16-action_height
    assert top+clock_band <= title-28 and status+20*scale < button
    line('9:41', 20, top, 'fraunces', 34, 41, 400, -.4, FG)
    line('Tuesday, January 4', 20, top+41*scale+4, 'manrope', 15, 20, 400, -.1, SECONDARY)
    line(STRINGS['inbox_title'], width/2, title, 'manrope', 20, 25, 600, -.2, FG, True)
    line(STRINGS['inbox_empty'], width/2, status, 'manrope', 15, 20, 400, -.1, SECONDARY, True)
    line(STRINGS['inbox_search_history'], width/2, button+(action_height-22*scale)/2, 'manrope', 17, 22, 600, -.2, TINT, True)
    draw.rectangle((0, height*S, width*S, image.height), fill=(228,232,228))
    line('AFTER FIXTURE  /  synthetic data  /  not an S9 screenshot', 12, height, 'manrope', 10, 26, 600, 0, (35,42,38), font_scale=1)
    return image

if __name__ == '__main__':
    before_file, out = map(Path, sys.argv[1:])
    before = Image.open(before_file).convert('RGB'); after = render()
    assert before.size == after.size == (1080,2298)
    # A constrained, enlarged-type sanity check of the authored composition, not platform font scaling.
    render(320, 640, 1.6)
    out.mkdir(parents=True, exist_ok=True)
    meta = PngImagePlugin.PngInfo(); meta.add_text('Provenance', 'Offline source-layout approximation using bundled fonts and synthetic input. Not Android/Compose or device pixels.')
    after.save(out/'inbox-quiet-after-fixture.png', pnginfo=meta)
    strip = Image.new('RGB', (2*540+4,1149), (200,204,200))
    for index, image in enumerate([before, after]): strip.paste(image.resize((540,1149), Image.Resampling.LANCZOS), (index*544,0))
    strip.save(out/'inbox-quiet-comparison.png', pnginfo=meta)
    print('Default and constrained fixtures fit. Wrote', out/'inbox-quiet-comparison.png')
