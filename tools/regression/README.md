# Morphingbird regression checks

The driver tests an installable plugin archive in a disposable JetBrains test project. It copies its samples and any requested Kyrgyz files. The original project and IDE settings remain untouched. The SHA-256 hashes of the required external test libraries are pinned in files.json.

## Requirements

Use Linux x86-64 with Java 21, Python 3.10+, curl and an extracted [IDEA Community 2024.3 distribution](https://www.jetbrains.com/intellij-repository/releases/com/jetbrains/intellij/idea/ideaIC/2024.3/ideaIC-2024.3.zip) or [IDEA 2026.3.1 distribution](https://download.jetbrains.com/idea/idea-2026.3.1.tar.gz). The launcher recognizes builds 243.21565.193 and 263.8311.190. The second uses its bundled Java 25 runtime. If present, HFST enables the live compiler, lookup, comparison and generation checks. Check the log for SKIP when running without HFST.

## Run from the repository root

```bash
python3 tools/build_local.py /path/to/idea-2024.3
plugin=build/distributions/morphingbird-0.3.0.zip
python3 tools/regression/run.py --plugin "$plugin"
python3 tools/regression/run.py --plugin "$plugin" --ide /path/to/idea-2024.3 --kir /path/to/apertium-kir --log idea243.log
python3 tools/regression/run.py --plugin "$plugin" --ide /path/to/idea-2026.3.1 --kir /path/to/apertium-kir --log idea263.log
```

Without the optional Kyrgyz repository, the IDE tests exercise synthetic examples. The reference run used [apertium-kir at c5d15a1](https://github.com/apertium/apertium-kir/tree/c5d15a1181eabc0b8dbf96290dafce8bad5b6232). Preserve the CRLF samples as checked in. The tests recreate two transducers in a temporary directory for the interactive comparison. The test driver exits with an error when JUnit fails or the expected number of checks is missing.

The contributor checks include a source-only draft, suggestions from earlier and current classes, separate input lists for analysis and generation, and two independent modules with an unrelated helper Makefile. `ContributorTest` covers the modes and test parsers, literal source filters, model search, bounded test suggestions and cancellation.

The separate JUnit 5 suite runs with `./gradlew :core:test`. The optional real-HFST round trip needs hfst-lexc, hfst-twolc, hfst-compose-intersect, hfst-invert, hfst-lookup, hfst-pair-test and hfst-strings2fst on PATH. The tiny lexc and TWOL sources in this directory are its fixtures. CoreRegressionTest is a separate main program. Supply `-Dkir.dir=/path/to/apertium-kir` to the Java process when running it.

## Static analysis

The core suite includes `SourceAnalysisTest` for scanner restarts, Unicode offsets, partial flag checks, repeated findings and TWOL witnesses. `GrammarAnalysisTest` covers grammar paths and explanations. `GrammarOracleTest` checks all 4,096 directed graphs on three lexicons plus a terminal. If `hfst-lexc` and `hfst-fst2strings` are installed, it also compares all 1,331 ordered triples from an eleven-operation inventory against HFST with flag processing enabled. The compiler toggle test starts with the default setting, enables local compilation and restores the setting. The installed-plugin checks also exercise the popup, Find window, source navigation, unsaved changes and lost readings.

Run the optional performance probe from the project root on Linux with a locally built distribution. Each input needs an adjacent `.twol` file with the same basename.

```bash
mkdir -p build/bench
unzip -p build/distributions/morphingbird-0.3.0.zip '*/lib/core-*.jar' > build/bench/core.jar
javac -proc:none -cp build/bench/core.jar -d build/bench tools/regression/FlowBenchmark.java
java -Xmx1g -cp build/bench:build/bench/core.jar FlowBenchmark /path/to/apertium-kir.kir.lexc
```

Each grammar gets eight warmups and twenty measured iterations. Times exclude disk I/O and UI rendering. The parse stage includes per-file TWOL checks. Validation includes the graph and flag passes. Explain measures the Root query on the same snapshot. The final measurement covers a batch of 1,000 cached diagnostic reads.
