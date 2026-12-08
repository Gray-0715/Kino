"""Post-R8 packaging checks for the S25. Run from the repository root."""
import re
import struct
import sys
import zipfile
import zlib

with zipfile.ZipFile(sys.argv[1]) as apk:
    dex = {n: apk.read(n) for n in apk.namelist() if re.fullmatch(r"classes\d*\.dex", n)}
    libs = {n.split("/")[-1]: apk.read(n) for n in apk.namelist() if n.startswith("lib/arm64-v8a/")}
    assert {"libass.so", "libasskt.so", "libmediainfo.so", "libmedia3ext.so", "libavcodec.so"} <= libs.keys()
    assert b"dav1d" in libs["libavcodec.so"]
    bridges = set()
    for name, data in libs.items():
        start = struct.unpack_from("<Q", data, 32)[0]
        size, count = struct.unpack_from("<HH", data, 54)
        for i in range(count):
            header = start + size * i
            if struct.unpack_from("<I", data, header)[0] == 1:
                assert struct.unpack_from("<Q", data, header + 48)[0] >= 16384, name
        bridges.update(re.findall(rb"io/github/[A-Za-z0-9_/$]+", data))
    for bridge in bridges:
        assert any(b"L" + bridge + b";" in d for d in dex.values()), bridge
    # Verify R8 keeps reflection targets for ass-media and Kotlin Serialization models.
    required_symbols = [
        b"extractorOutput",
        b"subtitleSample",
        b"AssRenderer",
        b"TrackKey$$serializer",
        b"WidgetContinueState$$serializer",
    ]
    for sym in required_symbols:
        assert any(sym in d for d in dex.values()), f"Missing R8-kept symbol: {sym!r}"
    print(len(libs), "ARM64 libraries, 16 KB ELF alignment,", len(bridges), "JNI descriptors,", len(required_symbols), "reflection/serializer symbols")

    # ART P profile: compressed dex headers followed by method/class data.
    p = apk.read("assets/dexopt/baseline.prof")
    m = apk.read("assets/dexopt/baseline.profm")
    assert p[:8] == b"pro\x00010\x00" and m.startswith(b"prm\x00")
    raw = zlib.decompress(p[17:])
    offset = 0
    assert p[8] > 0
    for _ in range(p[8]):
        length, classes, hot_bytes, checksum, methods = struct.unpack_from("<HHIII", raw, offset)
        offset += 16
        key = raw[offset:offset + length].decode().split("!")[-1]
        offset += length
        d = dex[key]
        assert checksum == zlib.crc32(d) or checksum == struct.unpack_from("<I", d, 8)[0], key
        assert methods == struct.unpack_from("<I", d, 88)[0], key
        assert classes or hot_bytes
        print(key, classes, "profiled classes,", hot_bytes, "hot-method bytes")
    print("Profile and metadata:", len(p), len(m), "bytes. Device compilation requires separate verification.")
