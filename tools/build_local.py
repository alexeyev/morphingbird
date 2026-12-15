"""Build an installable plugin with a local IDEA installation and JDK 21+."""
import argparse
from io import BytesIO
from pathlib import Path
import os
import re
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
VERSION = re.search(r'version = "([^"]+)"', (ROOT/"build.gradle.kts").read_text(encoding="utf-8"))[1]

def put(z, path, data):
    info = ZipInfo(path)
    info.compress_type = ZIP_DEFLATED
    info.external_attr = 0o100644 << 16
    z.writestr(info, data)

def jar(*dirs):
    buffer = BytesIO()
    with ZipFile(buffer, 'w') as z:
        put(z, "META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\r\n\r\n")
        for folder in dirs:
            for path in sorted(folder.rglob("*")):
                if not path.is_file():
                    continue
                name = path.relative_to(folder).as_posix()
                data = path.read_bytes()
                if name == 'META-INF/plugin.xml':
                    data = data.replace(b"<idea-plugin>", ('<idea-plugin>\n    <version>'+VERSION+
                        '</version>\n    <idea-version since-build="243"/>').encode(), 1)
                put(z, name, data)
    return buffer.getvalue()

def compile_java(module, dest, cp):
    sources = sorted((ROOT/module/"src/main/java").rglob("*.java"))
    dest.mkdir()
    subprocess.run(["java", "-m", "jdk.compiler/com.sun.tools.javac.Main", "-source", "21", "-target", "21",
                    "-proc:none", "-encoding", "UTF-8", "-d", str(dest),
                    "-cp", os.pathsep.join(map(str, cp)), *map(str, sources)], check=True)

def build(ide, output):
    lib = ide / "lib"
    if not (lib/"app.jar").exists():
        raise SystemExit("Expected the IDEA installation directory containing lib/app.jar")
    with tempfile.TemporaryDirectory() as tmp:
        core, plugin = Path(tmp)/"core", Path(tmp)/"plugin"
        compile_java("core", core, [])
        compile_java("idea-plugin", plugin, [core, *sorted(lib.glob("*.jar"))])
        output.parent.mkdir(exist_ok=True, parents=True)
        with ZipFile(output, "w") as z:
            put(z, f"morphingbird/lib/core-{VERSION}.jar", jar(core))
            put(z, f"morphingbird/lib/morphingbird-{VERSION}.jar",
                jar(plugin, ROOT/"idea-plugin/src/main/resources"))
    print(output.resolve())

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("idea", type=Path, help="IDEA 2024.3 installation directory")
    parser.add_argument("--out", type=Path, default=ROOT/f"build/distributions/morphingbird-{VERSION}.zip")
    args = parser.parse_args()
    build(args.idea, args.out)
