"""Prepare the founder portrait for the website (owner-supplied photograph only).

Usage (from the repo root):
    python -I assets/people/make_founder_portrait.py

Reads  assets/people/source/rahul-shukla-founder.<jpg|jpeg|png|webp>  (original kept unchanged)
Writes apps/web/public/images/people/rahul-shukla-founder.jpg
       - colour converted to sRGB/RGB, EXIF and other metadata removed (no GPS or camera data is published)
       - longest side at most 2000 px (never upscaled); framing is NOT altered (the page crops with CSS, object-top)
Then prints the width/height to put into `people.founder` in apps/web/src/lib/assets.ts.
"""
import pathlib
import sys

from PIL import Image, ImageOps

ROOT = pathlib.Path(__file__).resolve().parents[2]
SRC_DIR = ROOT / "assets" / "people" / "source"
OUT = ROOT / "apps" / "web" / "public" / "images" / "people" / "rahul-shukla-founder.jpg"
MAX_SIDE = 2000


def main() -> int:
    found = [p for p in SRC_DIR.glob("rahul-shukla-founder.*") if p.suffix.lower() in {".jpg", ".jpeg", ".png", ".webp"}]
    if len(found) != 1:
        print(f"expected exactly one source file rahul-shukla-founder.(jpg|jpeg|png|webp) in {SRC_DIR}, found {len(found)}")
        return 1
    img = ImageOps.exif_transpose(Image.open(found[0]))  # honour camera rotation, then drop EXIF
    img = img.convert("RGB")
    img.thumbnail((MAX_SIDE, MAX_SIDE), Image.Resampling.LANCZOS)
    clean = Image.new("RGB", img.size)
    clean.paste(img)  # new image: no metadata carried over
    OUT.parent.mkdir(parents=True, exist_ok=True)
    clean.save(OUT, "JPEG", quality=88, optimize=True, progressive=True)
    print(f"wrote {OUT.relative_to(ROOT)}  width={clean.width} height={clean.height}  bytes={OUT.stat().st_size}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
