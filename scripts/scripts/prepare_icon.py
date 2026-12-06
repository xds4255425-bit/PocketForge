"""PocketForge: prepare the launcher icon for one build.

Priority:
  1. app-icon.png in the repo root (uploaded by the user in GitHub)
  2. --icon-url given on the workflow run (https image link)
  3. the website's own favicon (parsed from the page, else /favicon.ico)
  4. a generated default icon (never fails the build)

Writes mipmap-mdpi/hdpi/xhdpi/xxhdpi/xxxhdpi ic_launcher.png and
ic_launcher_round.png under android/app/src/main/res/.
Exit code is always 0 unless the arguments themselves are invalid:
a missing/unreadable icon must never break the APK build.
"""
import argparse
import io
import re
import sys
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "android/app/src/main/res"
SIZES = [("mipmap-mdpi", 48), ("mipmap-hdpi", 72), ("mipmap-xhdpi", 96),
         ("mipmap-xxhdpi", 144), ("mipmap-xxxhdpi", 192)]
UA = {"User-Agent": "Mozilla/5.0 PocketForge/1.0"}
MAX_BYTES = 5 * 1024 * 1024


def download(url, timeout=15):
    req = urllib.request.Request(url, headers=UA)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        if resp.status != 200:
            raise ValueError(f"HTTP {resp.status}")
        data = resp.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES or len(data) < 100:
        raise ValueError("image too large or too small")
    return data


def find_favicon(website_url):
    """Return favicon bytes, or None."""
    candidates = []
    try:
        html = download(website_url, timeout=15).decode("utf-8", errors="ignore")
        for m in re.finditer(
            r'<link[^>]+rel=["\'](?:shortcut icon|apple-touch-icon|icon)["\'][^>]*>',
            html, re.IGNORECASE):
            href = re.search(r'href=["\']([^"\']+)["\']', m.group(0))
            if href:
                candidates.append(urllib.parse.urljoin(website_url, href.group(1)))
        # Prefer apple-touch-icon / large icons first if several were found.
        for m in re.finditer(
            r'<link[^>]+href=["\']([^"\']+)["\'][^>]*rel=["\'](?:shortcut icon|apple-touch-icon|icon)["\']',
            html, re.IGNORECASE):
            candidates.append(urllib.parse.urljoin(website_url, m.group(1)))
    except Exception as exc:
        print(f"favicon: could not read page ({exc})")
    base = website_url.rstrip("/")
    candidates.append(urllib.parse.urljoin(base + "/", "favicon.ico"))
    seen = set()
    for url in candidates:
        if not url or url in seen or url.lower().endswith(".svg"):
            continue
        seen.add(url)
        try:
            print(f"favicon: trying {url}")
            return download(url)
        except Exception as exc:
            print(f"favicon: {url} failed ({exc})")
    return None


def load_square(data):
    from PIL import Image
    img = Image.open(io.BytesIO(data))
    if img.format == "ICO":
        # ICO files can hold several sizes; take the largest.
        try:
            img.size = max(img.info.get("sizes", [img.size]),
                           key=lambda s: s[0] * s[1])
        except Exception:
            pass
    img = img.convert("RGBA")
    w, h = img.size
    side = min(w, h)
    img = img.crop(((w - side) // 2, (h - side) // 2,
                    (w + side) // 2, (h + side) // 2))
    return img.resize((512, 512), Image.LANCZOS)


def default_icon():
    from PIL import Image, ImageDraw
    img = Image.new("RGBA", (512, 512), (14, 116, 144, 255))
    draw = ImageDraw.Draw(img)
    draw.ellipse((56, 56, 456, 456), fill=(255, 255, 255, 255))
    draw.ellipse((96, 96, 416, 416), fill=(14, 116, 144, 255))
    try:
        from PIL import ImageFont
        font = ImageFont.load_default(size=200)
        draw.text((256, 256), "P", fill=(255, 255, 255, 255),
                  font=font, anchor="mm")
    except Exception:
        draw.text((206, 156), "P", fill=(255, 255, 255, 255))
    return img


def write_icons(img512):
    from PIL import Image, ImageDraw
    for dirname, size in SIZES:
        folder = RES / dirname
        folder.mkdir(parents=True, exist_ok=True)
        img512.resize((size, size), Image.LANCZOS).save(
            folder / "ic_launcher.png", format="PNG")
        round_img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        mask = Image.new("L", (size, size), 0)
        ImageDraw.Draw(mask).ellipse((0, 0, size, size), fill=255)
        round_img.paste(img512.resize((size, size), Image.LANCZOS), (0, 0), mask)
        round_img.save(folder / "ic_launcher_round.png", format="PNG")
    print("icon: wrote mipmap icons")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", required=True)
    ap.add_argument("--icon-url", default="")
    ap.add_argument("--icon-file", default="app-icon.png")
    args = ap.parse_args()

    img = None
    local = ROOT / args.icon_file
    if local.is_file():
        print(f"icon: using uploaded file {args.icon_file}")
        try:
            img = load_square(local.read_bytes())
        except Exception as exc:
            print(f"icon: uploaded file unreadable ({exc}), trying next source")
    if img is None and args.icon_url.strip():
        print(f"icon: downloading {args.icon_url}")
        try:
            img = load_square(download(args.icon_url.strip()))
        except Exception as exc:
            print(f"icon: icon-url failed ({exc}), trying favicon")
    if img is None:
        print("icon: trying website favicon")
        try:
            data = find_favicon(args.url)
            if data:
                img = load_square(data)
        except Exception as exc:
            print(f"icon: favicon failed ({exc})")
    if img is None:
        print("icon: using generated default icon")
        img = default_icon()
    write_icons(img)
    return 0


if __name__ == "__main__":
    sys.exit(main())