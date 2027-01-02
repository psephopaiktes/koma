"""Measure the three fixed DSLR chart pairs without saving images or patch values."""
import argparse
import hashlib
import os
import subprocess
import tempfile
from pathlib import Path

import numpy as np
import rawpy
from PIL import Image

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
SRC = Path("app/src/main/java/dev/koma/camera")
# Pin the alpha 9 camera source directory independently of commit metadata.
BASE_TREE = "e8023b31031157217a05c34112d033643c92f31b"
# Sampling geometry depends on this specific set of unmodified chart pairs.
ORIGINALS = {
    "raw100": "faf21ca981e2834e0cfcd4e2136d790cfa93985aa44aa1c43f744f27152f203b",
    "jpg100": "8e8e8f5b5ee65308451f384049e671f1a8d0c68fa12921775a0ea2afb448041f",
    "raw400": "0e8dd9ac401fe1061b5e06f279b25b8c2634366731ad86b00bd48fb20499928d",
    "jpg400": "c490db0024b0ce970bcf58308c867028dae5f3ae83dfc0a4195fc1f1470f769e",
    "raw800": "824b18225de2d07602275cbc7dfaf8e0b72bfab2c0db7ecb071acac4d97c8f7e",
    "jpg800": "df385343d0fee5ed6e3b107df11d77839335a49050e248bfaccb7c3ccbd74a79",
}
Y = np.array([.2126, .7152, .0722])


def linear(x):
    return np.where(x > .04045, ((x + .055) / 1.055) ** 2.4, x / 12.92)


def samples(rgb):
    # Left chart only. Coordinates measured on a 1/8 view of the camera JPEG.
    if rgb.shape != (5504, 8256, 3):
        raise ValueError("Unexpected chart dimensions")
    return np.array([
        np.median(rgb[y*8-60:y*8+60, x*8-60:x*8+60], axis=(0, 1))
        for y in (253, 292, 331, 370) for x in (255, 294, 334, 373, 413, 452)
    ])


def chart(negative, jpeg):
    with Image.open(jpeg) as im:
        expected = linear(samples(np.asarray(im)) / 255)
    with rawpy.imread(str(negative)) as raw:
        rgb = raw.postprocess(
            output_color=rawpy.ColorSpace.sRGB, use_camera_wb=True,
            no_auto_bright=True, gamma=(1, 1), output_bps=16,
            half_size=False, user_flip=0, highlight_mode=rawpy.HighlightMode.Ignore,
        )
        y, x = (np.asarray(rgb.shape[:2]) - [5504, 8256]) // 2
        observed = samples(rgb[y:y+5504, x:x+8256]) / 65535
    observed *= .18 / observed[21]
    return observed, expected


def chroma(rgb):
    relative = rgb / (rgb @ Y)[:, None]
    return relative[:, [0, 2]] - relative[:, [1]]


def fit(rgb, expected):
    # Coefficients are descriptive. The script never rewrites the app's profile.
    gray = np.column_stack([rgb[18:] @ Y, expected[18:] @ Y])[::-1]
    print("ISO 100 gray pairs (input Y, output Y)\n", gray.round(5))
    x, y = chroma(rgb[:18]), chroma(expected[:18])
    weight = 1 / (1 + np.sum(x*x, axis=1))
    xtw = x.T * weight
    delta = np.linalg.solve(xtw @ x + 4 * np.eye(2), xtw @ (y-x))
    print("Chroma residual matrix (row-vector convention)\n", delta.round(5))


def oklab(rgb):
    lms = rgb @ np.array([
        [.4122214708, .5363325363, .0514459929],
        [.2119034982, .6806995451, .1073969566],
        [.0883024619, .2817188376, .6299787005],
    ]).T
    return np.cbrt(lms) @ np.array([
        [.2104542553, .7936177850, -.0040720468],
        [1.9779984951, -2.428592205, .4505937099],
        [.0259040371, .7827717662, -.8086757660],
    ]).T


def render(inputs, baseline):
    # Extract alpha 9 into a throwaway directory. The working tree stays untouched.
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp)
        src = ROOT / SRC
        if baseline:
            src = folder
            files = subprocess.check_output(
                ["git", "ls-tree", "--name-only", BASE_TREE], cwd=ROOT, text=True)
            for name in files.splitlines():
                if name.endswith(".kt"):
                    (src / name).write_bytes(subprocess.check_output(
                        ["git", "show", f"{BASE_TREE}:{name}"], cwd=ROOT))
        sources = [path for name in ("Dng*", "Model", "CameraLight", "SensorNoise",
                                     "LibraryState", "Film", "Snap*", "CameraResponse")
                   for path in sorted(src.glob(name + ".kt"))]
        jar = folder / "probe.jar"
        # KT_CP allows a standalone compiler with a separate Kotlin standard library.
        cp = os.environ.get("KT_CP")
        options = ["-cp", cp] if cp else ["-include-runtime"]
        subprocess.run(["kotlinc", *options, *sources, HERE / "Check.kt", "-d", jar], check=True)
        run = ["-cp", str(jar) + os.pathsep + cp, "dev.koma.camera.CheckKt"] if cp else ["-jar", jar]
        output = subprocess.check_output(["java", *run], input=inputs, text=True)
        codes = np.array(output.split(), dtype=int).reshape(-1, 24, 3)
        return linear(codes / 255)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ORIGINALS:
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    for name, sha in ORIGINALS.items():
        with getattr(args, name).open("rb") as file:
            if hashlib.file_digest(file, "sha256").hexdigest() != sha:
                parser.error(f"{name} differs from the reference original")
    train = chart(args.raw100, args.jpg100)
    fit(*train)
    check = chart(args.raw400, args.jpg400)
    data = [train, check, chart(args.raw800, args.jpg800)]
    inputs = "".join(" ".join(f"{v:.8f}" for v in rgb.flat) + "\n" for rgb, _ in data)
    target = oklab(np.stack([expected for _, expected in data]))
    scores = []
    for label, baseline in [("alpha09", True), ("working tree", False)]:
        predicted = oklab(render(inputs, baseline))
        errors = 100 * np.linalg.norm(predicted - target, axis=-1)
        for iso, row in zip([100, 400, 800], errors):
            print(f"{label} ISO {iso}   mean {row.mean():.3f}   max {row.max():.3f}")
        scores.append((errors[1:].mean(axis=1), errors[1:].max(axis=1)))
    (old_mean, old_max), (new_mean, new_max) = scores
    if np.any(new_mean >= old_mean) or np.any(new_max > old_max):
        raise SystemExit("ISO 400 or 800 did not pass the mean and maximum error criteria")


if __name__ == "__main__":
    main()
