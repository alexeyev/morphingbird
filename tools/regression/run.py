"""Headless Morphingbird regression tests on Linux. Run with --help for options."""
import argparse
import concurrent.futures
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
FILES = json.loads((HERE / "files.json").read_text())
CACHE = HERE / "cache"


def dependency(name):
    spec = FILES[name]
    target = CACHE / name
    if not target.exists():
        print("Fetching", name, flush=True)
        with tempfile.TemporaryDirectory(dir=CACHE) as tmp:
            part = Path(tmp) / name
            subprocess.run(["curl", "-fsSL", "--retry", "2", "--max-time", "120",
                            "-o", str(part), spec["url"]], check=True)
            if hashlib.sha256(part.read_bytes()).hexdigest() != spec["sha256"]:
                raise RuntimeError("Download checksum mismatch for " + name)
            part.replace(target)
    if hashlib.sha256(target.read_bytes()).hexdigest() != spec["sha256"]:
        raise RuntimeError("Cache checksum mismatch for " + name)
    return target


def prepare_samples(work, kir):
    samples = work / "samples"
    shutil.copytree(HERE / "samples", samples)
    if kir:
        (samples / "kir").mkdir()
        for ext in ["lexc", "twol"]:
            shutil.copyfile(kir / ("apertium-kir.kir." + ext), samples / "kir" / ("apertium-kir.kir." + ext))
        shutil.rmtree(samples / "duplicate")
        (samples / "duplicate").mkdir()
        files = [kir / "apertium-kir.kir@Cyrl-kir@Latn.lexc"]
        files.extend(kir / "dev" / "ortho" / ("cyr-" + lang + ".lexc") for lang in ["ara", "ipa", "lat"])
        for f in files:
            shutil.copyfile(f, samples / "duplicate" / f.name)
    return samples


def editor_tests(work, ide, kir, junit, log):
    product = json.loads((ide / "product-info.json").read_text())
    build = product["buildNumber"]
    print("IDEA", product["version"], "build", build, flush=True)
    boot = next(item for item in product["launch"] if item["os"] == "Linux" and item["arch"] == "amd64")
    cp = [work / "classes"] + [ide / "lib" / jar for jar in boot["bootClassPathJarNames"]]
    options = [opt.replace("$IDE_HOME", str(ide)) for opt in boot["additionalJvmArguments"]
               if not opt.startswith(("-Dsplash", "-Didea.paths.selector"))]
    java = "java"
    if build == "243.21565.193":
        cp.extend([ide / "lib/testFramework.jar", junit])
        cp.extend(sorted((ide / "lib/modules").glob("*.jar")))
    elif build == "263.8311.190":
        java = str(ide / "jbr/bin/java")
        extra = [n for n in FILES if n not in ("junit.jar",)]
        with concurrent.futures.ThreadPoolExecutor(max_workers=5) as pool:
            cp.extend(pool.map(dependency, extra))
        cp.append(junit)
        cp.extend(p for p in sorted((ide / "lib").glob("*.jar")) if p not in cp and p.name != "nio-fs.jar")
        bundled = ["platform-vcs-plugin", "xml-plugin", "platform-structureView-plugin", "platform-daemon-plugin"]
        options += ["-Didea.force.use.core.classloader=true",
                    "-Dplugin.path=" + os.pathsep.join(str(ide / "plugins" / name) for name in bundled)]
    else:
        raise ValueError("This driver supports IDEA Community 2024.3 or IDEA 2026.3.1. See README.")
    if shutil.which("hfst-twolc"):
        options.append("-Dmorphingbird.hfst=true")
    samples = prepare_samples(work, kir)
    if all(shutil.which(bin) for bin in ("hfst-lexc", "hfst-invert", "hfst-lookup")):
        for variant,entries in (("before", "cat%<n%>:cat # ;\ndog%<n%>:dog # ;"),
                                ("after", "cat%<n%>:cat # ;\ncat%<v%>:cat # ;")):
            text = "Multichar_Symbols\n%<n%> %<v%>\nLEXICON Root\n" + entries+"\n"
            input_file = work / (variant + ".lexc")
            input_file.write_text(text, encoding="utf-8")
            subprocess.run(["hfst-lexc", "-q", input_file, "-o", work / (variant + ".gen")], check=True, timeout=20)
            subprocess.run(["hfst-invert", "-i", work / (variant + ".gen"), "-o", work / (variant + ".ana")],
                           check=True, timeout=20)
        options.append(f"-Dmorphingbird.lookup={work}")
    path = os.pathsep.join(map(str, cp))
    compile_java(java, path, work, "MorphingbirdTest.java")
    command = [java, "-ea", "-Xmx2g", "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8",
               "-Didea.is.unit.test=true", "-Didea.classpath.index.enabled=false",
               f"-Dfixtures={samples}", f"-Didea.home.path={ide}", f"-Didea.plugins.path={work / 'plugins'}",
               f"-Didea.config.path={work / 'config'}", f"-Didea.system.path={work / 'system'}",
               f"-Didea.log.path={work / 'log'}", *options, "-cp", path,
               "org.junit.runner.JUnitCore", "MorphingbirdTest"]
    with log.open("w") as stream:
        rc = subprocess.run(command, stdout=stream, stderr=subprocess.STDOUT, cwd=work, timeout=180).returncode
    text = log.read_text(errors="replace")
    rows = re.findall(r"CHECK (?:PASS|FAIL) [^\n]+", text)
    for row in rows:
        print(row)
    print(f"{len(rows)} checks reached, {sum('CHECK FAIL ' in r for r in rows)} failed. Full JUnit output in {log}")
    if len(rows) != 32:
        print("Some checks could not run. Inspect the full log before attributing failures to the plugin.")
        return 2
    return rc


def compile_java(java, cp, work, name):
    subprocess.run([java, "-m", "jdk.compiler/com.sun.tools.javac.Main", "-proc:none", "-encoding", "UTF-8",
                    "-cp", cp, "-d", str(work / "classes"), str(HERE / name)], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ide", type=Path, help="Extracted IDEA directory containing product-info.json")
    parser.add_argument("--kir", type=Path, help="Optional checked-out apertium-kir tree, used read-only")
    parser.add_argument("--plugin", type=Path, required=True, help="Local Morphingbird distribution ZIP")
    parser.add_argument("--log", type=Path, default=Path("ide-test.log"), help="IDE test log, overwritten")
    args = parser.parse_args()
    CACHE.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="morphingbird-") as folder:
        work = Path(folder).resolve()
        (work / "classes").mkdir()
        with ZipFile(args.plugin) as archive:
            archive.extractall(work / "plugins")
        libs = list((work / "plugins").glob("*/lib/*.jar"))
        cp = os.pathsep.join(map(str, [work / "classes", *libs]))
        compile_java("java", cp, work, "CoreExamples.java")
        core = subprocess.run(["java", "-cp", cp, "CoreExamples"], cwd=work, timeout=60)
        if not args.ide:
            return core.returncode
        editor = editor_tests(work, args.ide.resolve(), args.kir, dependency("junit.jar"), args.log.resolve())
        return editor or core.returncode


if __name__ == "__main__":
    sys.exit(main())
