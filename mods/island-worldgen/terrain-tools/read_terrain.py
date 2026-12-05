"""Sample occupied terrain straight from Minecraft 1.21.1 Anvil chunks."""

from collections import Counter, defaultdict
from gzip import decompress as gunzip
from io import BytesIO
from pathlib import Path
from struct import calcsize, unpack
from zlib import decompress


WORLD = Path(__file__).resolve().parents[3] / "island-terrain-test"
GROUND = -1664
BANDS = ((-128, 107), (107, 675), (675, 1550), (1550, 2650), (2650, 3600))
EMPTY = {"minecraft:air", "minecraft:cave_air", "minecraft:void_air"}
LIQUIDS = {"minecraft:water", "minecraft:lava"}


class Nbt:
    def __init__(self, data):
        self.stream = BytesIO(data)

    def number(self, kind):
        format_string = ">" + kind
        return unpack(format_string, self.stream.read(calcsize(format_string)))[0]

    def string(self):
        return self.stream.read(self.number("H")).decode("utf-8", errors="replace")

    def read(self, kind):
        if kind in (1, 2, 3, 4, 5, 6):
            return self.number("bhiqfd"[kind - 1])
        if kind == 7:
            return self.stream.read(self.number("i"))
        if kind == 8:
            return self.string()
        if kind == 9:
            item = self.number("B")
            return [self.read(item) for _ in range(self.number("i"))]
        if kind == 10:
            result = {}
            while item := self.number("B"):
                name = self.string()
                result[name] = self.read(item)
            return result
        if kind in (11, 12):
            return [self.number("i" if kind == 11 else "q") for _ in range(self.number("i"))]
        raise ValueError(kind)

    def root(self):
        assert self.number("B") == 10
        self.string()
        return self.read(10)


def chunks(world=WORLD):
    for region in sorted((world / "region").glob("r.*.*.mca")):
        with region.open("rb") as stream:
            locations = stream.read(4096)
            for index in range(0, len(locations), 4):
                sector = int.from_bytes(locations[index:index+3], "big")
                if sector == 0:
                    continue
                stream.seek(sector * 4096)
                length, compression = unpack(">IB", stream.read(5))
                data = stream.read(length - 1)
                if compression == 2:
                    data = decompress(data)
                elif compression == 1:
                    data = gunzip(data)
                elif compression != 3:
                    raise ValueError(f"Unexpected chunk compression {compression}")
                yield Nbt(data).root()


def sample():
    histogram = [Counter() for _ in BANDS]
    tops = [defaultdict(int) for _ in BANDS]
    completed = 0
    for chunk in chunks():
        if chunk["Status"] != "minecraft:full":
            continue
        completed += 1
        x, z = chunk["xPos"], chunk["zPos"]
        for section in chunk.get("sections", ()):
            y = 16 * section["Y"] - GROUND
            matches = [index for index, (low, high) in enumerate(BANDS) if y < high and y + 16 > low]
            if not matches or "block_states" not in section:
                continue
            states = section["block_states"]
            palette = [entry["Name"] for entry in states["palette"]]
            if all(block in EMPTY for block in palette):
                continue
            bits = max(4, (len(palette) - 1).bit_length())
            per_word = 64 // bits
            data = states.get("data")
            if data is None:
                block = palette[0]
                for match in matches:
                    low, high = BANDS[match]
                    stop = min(y + 16, high)
                    histogram[match][block] += 256 * (stop - max(y, low))
                    if block not in LIQUIDS:
                        tops[match][x, z] = max(tops[match].get((x, z), -500), stop - 1)
                continue
            for local_y in range(16):
                height = y + local_y
                match = next((index for index in matches if BANDS[index][0] <= height < BANDS[index][1]), None)
                if match is None:
                    continue
                for i in range(local_y * 256, (local_y + 1) * 256):
                    value = (data[i // per_word] >> (i % per_word * bits)) & ((1 << bits) - 1)
                    block = palette[value]
                    if block in EMPTY:
                        continue
                    histogram[match][block] += 1
                    if block not in LIQUIDS:
                        tops[match][x, z] = max(tops[match].get((x, z), -500), height)
    return completed, histogram, tops


if __name__ == "__main__":
    completed, histogram, tops = sample()
    print(f"Completed chunks: {completed}")
    for index, name in enumerate(("Surface", "Low", "Middle", "High", "Extreme")):
        heights = tops[index]
        print(name, len(heights), min(heights.values(), default=None), max(heights.values(), default=None), histogram[index].most_common(3))
