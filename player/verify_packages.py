"""Verify the built APK variants without requiring an Android device."""
from pathlib import Path
import re
from struct import unpack_from
from xml.etree import ElementTree
from zipfile import ZipFile

BUILD = Path(__file__).resolve().parent / "build"
ANDROID = "{http://schemas.android.com/apk/res/android}"


REQUIRED = {
    "libandroidx.graphics.path.so", "libavcodec.so", "libavdevice.so", "libavfilter.so",
    "libavformat.so", "libavutil.so", "libc++_shared.so", "libdatastore_shared_counter.so",
    "libffmpegJNI.so", "libmpv.so", "libplayer.so", "librtmp-jni.so", "libswresample.so", "libswscale.so",
}


def verify_libraries(libs: list[str]) -> None:
    if len(set(libs)) != len(libs) or any(Path(lib).parent.as_posix() != "lib/arm64-v8a" for lib in libs):
        raise ValueError(f"Duplicate or unexpected native library: {libs}")
    if missing := REQUIRED - {Path(lib).name for lib in libs}:
        raise ValueError(f"Missing native libraries: {missing}")


def verify_theme(theme: str) -> None:
    if not theme.startswith("@android:style/") or not theme.endswith(".NoActionBar"):
        raise ValueError(f"Check day and night title bar: {theme}")


ICON_PREFIX = b"Landroidx/compose/material/icons/"


def source_icons() -> set[bytes]:
    """Direct references in the player. Aliases and runtime lookups need separate checks."""
    pattern = re.compile(r"\bIcons\.((?:AutoMirrored\.)?(?:Rounded|Outlined|Filled|Sharp|TwoTone))\.(\w+)")
    return {
        ICON_PREFIX + (style.lower().replace(".", "/") + "/" + name + "Kt;").encode()
        for path in (BUILD.parent / "src/main").rglob("*.kt")
        for style, name in pattern.findall(path.read_text(encoding="utf-8"))
    }


def defined_icons(dex: bytes) -> set[bytes]:
    # Walk class_defs -> type_ids -> string_ids. A reference alone is not a definition.
    def uint(offset: int) -> int:
        return unpack_from("<I", dex, offset)[0]

    strings, types = uint(60), uint(68)
    count, start = uint(96), uint(100)
    icons = set()
    for entry in range(start, start + count * 32, 32):
        type_id = uint(entry)
        name_id = uint(types + type_id * 4)
        pos = uint(strings + name_id * 4)
        while dex[pos] & 0x80:  # ULEB128 length
            pos += 1
        pos += 1
        if dex.startswith(ICON_PREFIX, pos):
            icons.add(dex[pos:dex.index(b"\0", pos)])
    return icons


def verify_icons(defined: set[bytes], required: set[bytes]) -> None:
    if not required:
        raise ValueError("No Material icon references detected, check the source matcher")
    if missing := required - defined:
        raise ValueError(f"Missing Material icons: {sorted(missing)}")


def verify(variant: str, name: str) -> None:
    apk = BUILD / "outputs" / "apk" / variant / name
    with ZipFile(apk) as archive:
        bad = archive.testzip()
        if bad:
            raise ValueError(f"Corrupt entry {bad}")
        libs = [n for n in archive.namelist() if n.endswith(".so")]
        verify_libraries(libs)
        for lib in libs:
            header = archive.read(lib)[:20]
            if header[:6] != bytes.fromhex("7f454c460201") or int.from_bytes(header[18:20], "little") != 183:
                raise ValueError(f"Expected ELF64 AArch64 in {lib}")
        if "classes.dex" not in archive.namelist():
            raise ValueError(f"No DEX in {name}")
        icons = set()
        for entry in archive.namelist():
            if re.fullmatch(r"classes\d*\.dex", entry):
                icons.update(defined_icons(archive.read(entry)))
        required = source_icons()
        verify_icons(icons, required)
    manifests = BUILD / "intermediates" / "merged_manifests" / variant
    manifest = manifests / f"process{variant.capitalize()}Manifest" / "AndroidManifest.xml"
    app = ElementTree.parse(manifest).find("application")
    main = next(a for a in app.findall("activity") if a.get(ANDROID + "name") == "com.salt.video.MainActivity")
    theme = main.get(ANDROID + "theme", app.get(ANDROID + "theme", ""))
    verify_theme(theme)
    print(name, apk.stat().st_size, "bytes", len(libs), "ARM64 libraries", len(required), "referenced icons", theme)


if __name__ == "__main__":
    verify("debug", "player-debug.apk")
    verify("release", "player-release-unsigned.apk")
