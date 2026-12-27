#!/usr/bin/env python3
"""Build and sign the True Rotation Lock LSPosed APK using local JDK + Android SDK 37."""

from __future__ import annotations

import argparse
import os
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC_DIR = ROOT / "src"
RES_DIR = ROOT / "res"
ASSETS_DIR = ROOT / "assets"
MANIFEST = ROOT / "AndroidManifest.xml"
TOOLS_DIR = ROOT / "tools"
STUBS_DIR = TOOLS_DIR / "xposed_stubs"
BUILD_DIR = ROOT / "build"
RELEASE_DIR = ROOT / "release"
KEYSTORE_PROPS = TOOLS_DIR / "keystore.properties"
DEFAULT_KEYSTORE = TOOLS_DIR / "release.jks"


def read_version() -> tuple[str, str]:
    text = MANIFEST.read_text(encoding="utf-8")
    m_name = re.search(r'android:versionName="([^"]+)"', text)
    m_code = re.search(r'android:versionCode="([^"]+)"', text)
    if not m_name or not m_code:
        raise RuntimeError("Missing versionName or versionCode in AndroidManifest.xml")
    return m_name.group(1), m_code.group(1)


def find_sdk() -> Path:
    for c in (
        os.environ.get("ANDROID_HOME"),
        os.environ.get("ANDROID_SDK_ROOT"),
        str(Path.home() / "AppData" / "Local" / "Android" / "Sdk"),
    ):
        if c and Path(c).is_dir():
            return Path(c)
    raise RuntimeError("Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT.")


def pick_sdk_dir(parent: Path, preferred_prefix: str) -> Path:
    items = sorted([p for p in parent.iterdir() if p.is_dir()], key=lambda p: p.name)
    for p in reversed(items):
        if p.name.startswith(preferred_prefix):
            return p
    if not items:
        raise RuntimeError(f"No subdirectories found under {parent}")
    return items[-1]


def find_jdk_bin() -> Path:
    javac_name = "javac.exe" if os.name == "nt" else "javac"
    env_home = os.environ.get("JAVA_HOME")
    if env_home and (Path(env_home) / "bin" / javac_name).is_file():
        return Path(env_home) / "bin"
    found = shutil.which("javac")
    if found:
        return Path(found).parent

    search_roots = [
        Path.home() / "AppData" / "Local" / "Programs" / "Temurin-17",
        Path.home() / "AppData" / "Local" / "Programs",
        Path.home() / ".jdks",
        Path(r"C:\Program Files\Android\Android Studio\jbr\bin"),
        Path(r"C:\Program Files\Java"),
        Path(r"C:\Program Files\Eclipse Adoptium"),
        Path(r"C:\Program Files\Microsoft"),
    ]
    for root in search_roots:
        if not root.exists():
            continue
        if (root / javac_name).is_file():
            return root
        for p in root.rglob(javac_name):
            return p.parent
    raise RuntimeError("JDK 17+ javac not found. Install JDK or set JAVA_HOME.")


def tool_exe(directory: Path, name: str) -> str:
    if os.name == "nt":
        for ext in (".exe", ".bat", ".cmd"):
            p = directory / f"{name}{ext}"
            if p.is_file():
                return str(p)
    return str(directory / name)


def run(cmd: list[str], env: dict[str, str] | None = None) -> None:
    redacted: list[str] = []
    hide_next = False
    for arg in cmd:
        if hide_next:
            redacted.append("***")
            hide_next = False
            continue
        if arg in ("-storepass", "-keypass", "--ks-pass", "--key-pass"):
            redacted.append(arg)
            hide_next = True
            continue
        redacted.append(arg)
    print(">", " ".join(redacted))
    subprocess.run(cmd, check=True, env=env)


def load_or_create_keystore(jdk_bin: Path, env: dict[str, str], tmp_dir: Path) -> dict[str, str]:
    props: dict[str, str] = {}
    if KEYSTORE_PROPS.is_file():
        for raw in KEYSTORE_PROPS.read_text(encoding="utf-8").splitlines():
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            props[k.strip()] = v.strip()
        ks_path = (TOOLS_DIR / props["storeFile"]).resolve()
        if ks_path.is_file():
            props["storePath"] = str(ks_path)
            return props

    store_pass = secrets.token_urlsafe(18)
    key_alias = "true_rotation_lock"
    keytool = tool_exe(jdk_bin, "keytool")
    tmp_ks = tmp_dir / "gen_release.jks"
    run(
        [
            keytool,
            "-genkeypair",
            "-v",
            "-keystore",
            str(tmp_ks),
            "-storetype",
            "PKCS12",
            "-alias",
            key_alias,
            "-keyalg",
            "RSA",
            "-keysize",
            "2048",
            "-validity",
            "10000",
            "-storepass",
            store_pass,
            "-keypass",
            store_pass,
            "-dname",
            "CN=True Rotation Lock, OU=HyperOS Module, O=TrueRotationLock, C=CN",
        ],
        env=env,
    )
    shutil.copy2(tmp_ks, DEFAULT_KEYSTORE)
    KEYSTORE_PROPS.write_text(
        f"storeFile={DEFAULT_KEYSTORE.name}\n"
        f"storePassword={store_pass}\n"
        f"keyAlias={key_alias}\n"
        f"keyPassword={store_pass}\n",
        encoding="utf-8",
    )
    return {
        "storeFile": DEFAULT_KEYSTORE.name,
        "storePath": str(DEFAULT_KEYSTORE),
        "storePassword": store_pass,
        "keyAlias": key_alias,
        "keyPassword": store_pass,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="Build True Rotation Lock APK")
    parser.add_argument("--install", action="store_true", help="Install signed APK via adb")
    args = parser.parse_args()

    ver_name, ver_code = read_version()
    sdk = find_sdk()
    build_tools = pick_sdk_dir(sdk / "build-tools", "37.")
    platform_dir = pick_sdk_dir(sdk / "platforms", "android-37")
    android_jar = platform_dir / "android.jar"
    jdk_bin = find_jdk_bin()

    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk_bin.parent)
    env["PATH"] = str(jdk_bin) + os.pathsep + env.get("PATH", "")

    print(f"Version     : {ver_name} ({ver_code})")
    print(f"JDK bin     : {jdk_bin}")
    print(f"Build-Tools : {build_tools}")
    print(f"Platform    : {platform_dir}")

    if BUILD_DIR.exists():
        shutil.rmtree(BUILD_DIR)
    RELEASE_DIR.mkdir(parents=True, exist_ok=True)

    aapt2 = tool_exe(build_tools, "aapt2")
    d8 = tool_exe(build_tools, "d8")
    zipalign = tool_exe(build_tools, "zipalign")
    apksigner = tool_exe(build_tools, "apksigner")
    javac = tool_exe(jdk_bin, "javac")

    # Use an ASCII-only temp staging directory because Windows aapt2/apksigner
    # fails on non-ASCII paths (e.g. Chinese folder names).
    with tempfile.TemporaryDirectory(prefix="trl_build_") as tmp_str:
        tmp = Path(tmp_str)
        stage_res = tmp / "res"
        stage_assets = tmp / "assets"
        stage_manifest = tmp / "AndroidManifest.xml"
        stage_src = tmp / "src"
        stage_stubs = tmp / "stubs"
        shutil.copytree(RES_DIR, stage_res)
        shutil.copytree(ASSETS_DIR, stage_assets)
        shutil.copy2(MANIFEST, stage_manifest)
        shutil.copytree(SRC_DIR, stage_src)
        shutil.copytree(STUBS_DIR, stage_stubs)

        res_flat = tmp / "res_flat.zip"
        gen_dir = tmp / "gen"
        stubs_classes = tmp / "stubs_classes"
        app_classes = tmp / "app_classes"
        dex_dir = tmp / "dex"
        for d in (gen_dir, stubs_classes, app_classes, dex_dir):
            d.mkdir(parents=True)

        # 1. Compile & link resources
        run([aapt2, "compile", "--dir", str(stage_res), "-o", str(res_flat)], env=env)
        unsigned_apk = tmp / "unsigned.apk"
        run(
            [
                aapt2,
                "link",
                "-o",
                str(unsigned_apk),
                "-I",
                str(android_jar),
                "--manifest",
                str(stage_manifest),
                "-A",
                str(stage_assets),
                "--java",
                str(gen_dir),
                "--min-sdk-version",
                "33",
                "--target-sdk-version",
                "37",
                "--auto-add-overlay",
                str(res_flat),
            ],
            env=env,
        )

        # 2. Compile Xposed compileOnly stubs
        stub_files = [str(p) for p in sorted(stage_stubs.rglob("*.java"))]
        run(
            [
                javac,
                "--release",
                "11",
                "-encoding",
                "UTF-8",
                "-cp",
                str(android_jar),
                "-d",
                str(stubs_classes),
                *stub_files,
            ],
            env=env,
        )

        # 3. Compile module & UI Java sources (with generated R.java)
        src_files = [str(p) for p in sorted(stage_src.rglob("*.java"))] + [
            str(p) for p in sorted(gen_dir.rglob("*.java"))
        ]
        cp = os.pathsep.join([str(android_jar), str(stubs_classes)])
        run(
            [
                javac,
                "--release",
                "11",
                "-encoding",
                "UTF-8",
                "-cp",
                cp,
                "-d",
                str(app_classes),
                *src_files,
            ],
            env=env,
        )

        # 4. Dex app classes ONLY (exclude Xposed stubs)
        class_files = [str(p) for p in sorted(app_classes.rglob("*.class"))]
        run(
            [
                d8,
                "--release",
                "--min-api",
                "33",
                "--lib",
                str(android_jar),
                "--output",
                str(dex_dir),
                *class_files,
            ],
            env=env,
        )

        # 5. Inject classes*.dex into APK
        with zipfile.ZipFile(unsigned_apk, "a", compression=zipfile.ZIP_DEFLATED) as zf:
            for dex in sorted(dex_dir.glob("*.dex")):
                zf.write(dex, dex.name)

        # 6. Zipalign
        aligned_apk = tmp / "aligned.apk"
        run([zipalign, "-f", "-p", "4", str(unsigned_apk), str(aligned_apk)], env=env)

        # 7. Sign with release keystore (V2 + V3) via ASCII temp keystore copy
        ks = load_or_create_keystore(jdk_bin, env, tmp)
        stage_ks = tmp / "release.jks"
        shutil.copy2(ks["storePath"], stage_ks)
        signed_tmp = tmp / f"TrueRotationLock-v{ver_name}.apk"
        run(
            [
                apksigner,
                "sign",
                "--min-sdk-version",
                "24",
                "--ks",
                str(stage_ks),
                "--ks-key-alias",
                ks["keyAlias"],
                "--ks-pass",
                f"pass:{ks['storePassword']}",
                "--key-pass",
                f"pass:{ks['keyPassword']}",
                "--v1-signing-enabled",
                "true",
                "--v2-signing-enabled",
                "true",
                "--v3-signing-enabled",
                "true",
                "--out",
                str(signed_tmp),
                str(aligned_apk),
            ],
            env=env,
        )
        run([apksigner, "verify", "--verbose", str(signed_tmp)], env=env)

        out_apk = RELEASE_DIR / f"TrueRotationLock-v{ver_name}.apk"
        shutil.copy2(signed_tmp, out_apk)
        print(f"\nSUCCESS: Built signed APK -> {out_apk} ({out_apk.stat().st_size} bytes)")

        if args.install:
            run(["adb", "install", "-r", str(signed_tmp)], env=env)
            print("Installed via ADB.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
