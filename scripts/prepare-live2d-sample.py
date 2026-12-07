"""Build the optional PICO sample ZIP with pre-sized 4K texture atlases."""

import argparse
import io
import json
import posixpath
from pathlib import Path
from zipfile import ZIP_STORED, ZipFile

from PIL import Image


def prepare_sample(source: Path, destination: Path) -> None:
    with ZipFile(source) as original:
        names = original.namelist()
        settings, = [
            name for name in names
            if name.lower().endswith(".model3.json") and not name.startswith("__MACOSX/")
        ]
        references = json.loads(original.read(settings))["FileReferences"]
        textures = {
            posixpath.normpath(posixpath.join(posixpath.dirname(settings), name))
            for name in references["Textures"]
        }
        with ZipFile(destination, "w", compression=ZIP_STORED) as prepared:
            for name in names:
                data = original.read(name)
                if name in textures:
                    with Image.open(io.BytesIO(data)) as atlas:
                        if max(atlas.size) > 4096:
                            atlas.thumbnail((4096, 4096), Image.Resampling.LANCZOS, reducing_gap=2.0)
                            output = io.BytesIO()
                            atlas.save(output, format="PNG", compress_level=2)
                            data = output.getvalue()
                prepared.writestr(name, data)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    arguments = parser.parse_args()
    if arguments.source.resolve() == arguments.destination.resolve():
        parser.error("Source and destination must be different files.")
    prepare_sample(arguments.source, arguments.destination)
