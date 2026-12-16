# Morphingbird 0.3.0 verification

Built locally on Linux x86-64 with Java 21 and the IntelliJ IDEA Community 2024.3 SDK. The archive is unsigned. All IDE checks load the packaged plugin into disposable headless projects.

## Shared sources

All 67 core tests passed with HFST 3.16.2 available. The installed plugin passed 51 checks in 43 headless tests on IDEA Community 2024.3. They include navigation to alternative declarations, Find Usages, refusal of a partial rename and detection of an unsaved edit affecting one target. Repeating the core checks across the 216 pinned project snapshots produced identical diagnostics and pipeline results.

## Earlier 0.3.0 verification

The following checks through **Contributor workflows** cover the build before shared-source support.

| Check | Result |
| --- | --- |
| Core JUnit 5 | 60 passed with HFST 3.16.2 available |
| Three lexicons and one terminal | 4,096 graphs agreed with independent transitive closure |
| Flag sequences | All 1,331 triples of eleven flag operations agreed with HFST using `obey-flags` |
| Kyrgyz regression | 186 lexicons, 15,763 entries, zero errors and 16 warnings in the three-file fixture |
| IDEA Community 2024.3, build 243.21565.193 | 47 checks passed in 42 installed-plugin tests |
| IDEA 2026.3.1, build 263.8311.190 | 47 checks passed in 42 installed-plugin tests |
| IDEA 2024.3 without HFST | 45 editor checks passed, two tool-dependent checks skipped |
| JetBrains Plugin Verifier 1.411, offline | Compatible with both builds. One deprecated API use on 263 |

The flag and graph comparisons are included in the core test count. The flag matrix covers single-feature sequences. Separate tests cover joins, cycles and split sources. The editor checks exercise the native popup and Find window, navigation to a setter in a second file, stale offsets, edits before saving, opt-in compilation, a comparison with a lost reading and a TWOL rule conflict. No graphical desktop review or Marketplace upload was performed.

The verifier reported the deprecated `DaemonCodeAnalyzer.restart()` call used when changing the project compiler setting. The overload taking a reason is unavailable at the 243 compatibility floor. The 263 SDK contained the platform and a subset of bundled plugins. The verifier logged layout warnings for missing, unrelated modules.

## Contributor workflows

The Kyrgyz fixture used [apertium-kir at c5d15a1](https://github.com/apertium/apertium-kir/tree/c5d15a1181eabc0b8dbf96290dafce8bad5b6232). Tests loaded the packaged actions on IDEA 2024.3 and changed disposable copies.

- Both a surface test with a stored analysis and a lexical test resolved to the same stem. Following the stem reached its inflection class.
- Searching for a model produced an editable draft for a missing word. Both navigation buttons opened the intended locations. Source text stayed unchanged.
- The graph matched the main Makefile.am despite a nested Makefile. All 34 test groups appeared, including the command-only group. A generation trace identified the source line excluded by an explicit direction filter.
- A lookup warned about an unsaved source. The regression action offered cancellation for a stale build before starting a process. A deliberate run kept the warning in the console. A separate check exercised missing saved expectations.
- A singular-only edit lost two plural examples in both analysis and generation. The existing project suite had no new failures for that edit. The workbench detected the losses using pinned examples. Suggested tests independently surfaced both earlier plural readings and sent the two corresponding spellings to the analyzer input list.

Across 216 pinned repositories, an independent XML reader agreed on the names, ordered programs and input file sets of all 1,106 modes in 195 files. An independent JSON reader agreed on the mode and command of all 883 test groups in 182 configurations. The 27,617 diagnostic rows for 1,513 indexed files matched the previous 0.3.0 run byte for byte. This compares outputs across builds and does not establish precision.

The model search completed on 96 top-level lexc files. Of those, 87 returned at least one literal candidate. All 2,351 returned references and class locations matched the corresponding identifiers. Repeating the search with the first lemma put an exact match first in all 87 cases. For the first candidate in each file, 71 of the 87 searches also produced one or more short literal test readings. The checks do not evaluate linguistic suitability.

## Previous 0.3.0 measurements

The remaining corpus, fault injection and timing results refer to the earlier build at commit `963f106`. The shared-source checks are listed above.

### Apertium regression run

The test used 216 pinned project snapshots. The IDE and core agreed on diagnostic totals, continuation counts and tag counts in all 280 scopes across 213 projects with supported inputs. Together these scopes contained 1,513 files. The sample included 100 projects labelled Languages, 65 labelled Incubator, six carrying both topics and 42 carrying neither.

| Check | Observed result |
| --- | --- |
| Unmodified top-level lexc files | Path reports available for all 96 |
| Missing continuations | The checker and HFST agreed on all 139 file and name combinations across 93 compiled sources |
| Planted lexc faults | All 96 dead ends, 96 unreachable lexicons and 96 flag contradictions found. No planted warnings remained after repair |
| Flag witnesses in real sources | All 22 marked entries disappeared when HFST enforced the flags. Each control survived |
| CG3 | No tag warning within a declaration name across 213 top-level files |
| Dictionaries | Counts agreed with an independent XML parser for all four kinds of symbols in 505 parseable dictionaries. No indexed positions inside comments across 510 inputs |
| Planted TWOL faults | All 179 conflicts and 179 empty intersections found. All repaired controls clean. One source lacked the sections needed for this test |
| Natural TWOL overlaps | 45 source locations in 12 files. Every linked rule-title pair occurred in the HFST notices. HFST reported overlaps in 29 of 173 completed compilations |
| Large sources | All 41 expected highlights in four full plain-text documents. All six locations in the Finnish partial preview were accessible through the report |

A TWOL notice can describe one expansion of a rule or an intentional interaction. Comparing titles checks the rules involved. It does not prove that the complete transducer accepts a specific witness. The independent compiler comparisons exclude inputs that failed to compile or exceeded the resource limit. Passing a grammar parser also cannot establish whether every tag is declared in the intended project.

### Controlled Kyrgyz edit

The checker found 14,121 upstream source entries for the dative entry in `CASES-DEFAULT`, including the stem `китеп`. This counts structural dependencies, including intermediate entries. In an in-memory copy, the test redirected that stem to a new self-loop. The dative entry no longer listed the stem. Explaining the stem exposed the loop, and the checker reported exactly one dead-end lexicon. The original source stayed unchanged.

### Timing

The probe used the same core JAR as the installable ZIP. Each cell gives the median and 95th percentile in milliseconds over twenty runs after eight warmups. Source text was already in memory. A fresh index was built on each iteration.

| Source | Entries | Parse and index | Validate | Explain Root |
| --- | ---: | ---: | ---: | ---: |
| [Kyrgyz](https://github.com/apertium/apertium-kir/tree/c5d15a1181eabc0b8dbf96290dafce8bad5b6232) | 15,763 | 38.7 / 72.1 | 6.3 / 8.5 | 1.0 / 2.1 |
| [Kazakh](https://github.com/apertium/apertium-kaz/tree/4c25b0cebed06759f08712649930665831bb70c9) | 37,842 | 56.1 / 111.3 | 13.9 / 25.3 | 1.7 / 3.8 |
| [Tatar](https://github.com/apertium/apertium-tat/tree/18fe9e45d5672d6f6113291197449e7522df1b3e) | 60,183 | 77.5 / 288.7 | 15.5 / 38.0 | 1.7 / 7.2 |

The first stage includes the TWOL checks. The validation stage includes graph traversal. The three dictionaries have few active flag operations. Use the separate flag tests for that path. Timing excludes IDE scheduling, display, disk reads, full Find results and external tools. See [the test guide](README.md) to reproduce the measurements. These timings depend on machine load and JVM warmup.

## Current distribution digest

SHA-256 of `morphingbird-0.3.0.zip`

    e727f1cfb3467211cae94c714eaea92f9df99c6d63cb9bfc0da9577b22d65911
