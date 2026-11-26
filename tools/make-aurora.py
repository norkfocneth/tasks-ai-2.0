"""Bake feathered light curtains so the app only translates one texture per frame."""
from pathlib import Path
import numpy as np
from PIL import Image

dest = Path(__file__).resolve().parents[1] / "app/src/main/res/drawable-nodpi"
dest.mkdir(exist_ok=True)
y, x = np.mgrid[0:1440, 0:720]
x, y = x / 719, y / 1439
noise = np.random.default_rng(44).uniform(-.6,.6, x.shape)
for night in (False, True):
    base = (10,12,20) if night else (255,247,239)
    field = np.broadcast_to(np.array(base, dtype=float), (*x.shape,3)).copy()
    def glaze(color, mask):
        alpha = mask.clip(0,1)[...,None]
        field[:] = field*(1-alpha) + np.asarray(color)*alpha
    crest = .26 + .055*np.sin(7*x+.25) - .045*x
    glow = np.exp(-((y-crest)/.122)**2)
    glaze((120,171,189) if night else (161,235,231), .87*glow)
    glaze((250,160,197) if night else (249,191,213), .84*np.exp(-((y-crest+.052)/.082)**2)*(.52+.46*np.cos(5.4*x-.85)**2))
    glaze((111,221,233) if night else (182,248,244), .65*np.exp(-((y-crest-.037)/.059)**2-((x-.67)/.30)**2))
    glaze((55,38,60) if night else (242,218,231), .34*np.exp(-((x-.8)/.7)**2-((y-.78)/.26)**2))
    im=Image.fromarray((field+noise[...,None]).clip(0,255).astype('uint8'))
    im.save(dest/('aurora_night.webp' if night else 'aurora_day.webp'),quality=94,method=6)
