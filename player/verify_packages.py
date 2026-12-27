"""Verify the built APK variants without requiring an Android device."""
from pathlib import Path
from xml.etree import ElementTree
from zipfile import ZipFile

BUILD = Path(__file__).resolve().parent / "build"
ANDROID = "{http://schemas.android.com/apk/res/android}"


def verify(variant: str, name: str) -> None:
    apk = BUILD / "outputs" / "apk" / variant / name
    with ZipFile(apk) as archive:
        bad = archive.testzip()
        if bad:
            raise ValueError(f"Corrupt entry {bad}")
        libs = [n for n in archive.namelist() if n.endswith(".so")]
        if not all(n.startswith("lib/arm64-v8a/") for n in libs):
            raise ValueError(f"Unexpected native library in {name}: {libs}")
        for lib in libs:
            header = archive.read(lib)[:20]
            if header[:6] != bytes.fromhex("7f454c460201") or int.from_bytes(header[18:20], "little") != 183:
                raise ValueError(f"Expected ELF64 AArch64 in {lib}")
        if "lib/arm64-v8a/libffmpegJNI.so" not in libs:
            raise ValueError(f"Missing FFmpeg audio support in {name}")
        required = {"libmpv.so", "libplayer.so", "libavcodec.so", "libavformat.so", "libavutil.so"}
        if missing := required - {Path(lib).name for lib in libs}:
            raise ValueError(f"Missing GSY mpv video libraries: {missing}")
        if "classes.dex" not in archive.namelist():
            raise ValueError(f"No DEX in {name}")
    manifests = BUILD / "intermediates" / "merged_manifests" / variant
    manifest = manifests / f"process{variant.capitalize()}Manifest" / "AndroidManifest.xml"
    app = ElementTree.parse(manifest).find("application")
    main = next(a for a in app.findall("activity") if a.get(ANDROID + "name") == "com.salt.video.MainActivity")
    theme = main.get(ANDROID + "theme", app.get(ANDROID + "theme", ""))
    if not theme.startswith("@android:style/") or not theme.endswith(".NoActionBar"):
        raise ValueError(f"Check day and night title bar in {name}: {theme}")
    print(name, apk.stat().st_size, "bytes", len(libs), "ARM64 libraries", theme)


if __name__ == "__main__":
    verify("debug", "player-debug.apk")
    verify("release", "player-release-unsigned.apk")
