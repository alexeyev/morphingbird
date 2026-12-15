# Verification of the local 0.2.0 distribution

The plugin ZIP was built with Java 21 against IntelliJ IDEA Community 2024.3. It uses the original plugin ID and minimum build 243. All editor tests loaded the packaged distribution, with isolated project roots and settings on Linux x86-64.

| Check | Result |
| --- | --- |
| Core JUnit 5 suite | 20 passed, including a real HFST round trip |
| Four targeted core examples | 4 passed, including the original TWOL line 8 failure |
| IDEA 2024.3, build 243.21565.193 | 32 passed |
| IDEA 2026.3.1, build 263.8311.190 | 32 passed |
| Original review suite, unchanged | All 15 passed on each build. These checks are included in the expanded suite. |
| Kyrgyz regression | 186 lexicons, 15,763 entries, 0 validation errors and 8 warnings |

The [Kyrgyz fixtures](https://github.com/apertium/apertium-kir/tree/c5d15a1181eabc0b8dbf96290dafce8bad5b6232) were also tested with hfst-lexc, cg-comp and hfst-twolc. All three accepted their respective source files. The whole TWOL file took about 204 seconds. The test for a malformed TWOL file produced an editor error on line 8. The eight static warnings on the real project have not been individually adjudicated.

## Example trace

For a directly compiled lexc and TWOL grammar the trace for **китепке** with reading **китеп&lt;n&gt;&lt;dat&gt;** found candidate paths through Nouns, N-INFL, FULL-NOMINAL-INFLECTION and CASES-DEFAULT. The intermediate string was **китеп&gt;{G}{A}**. HFST confirmed the pairs **{G} → к** and **{A} → е**. With the other symbols held fixed, hfst-pair-test attributed rejection of **г** to the devoicing rule and **а** to vowel harmony.

## Scope

The editor cases exercise headless IntelliJ fixtures, including actual lookup, pin, compare and generate button actions. They do not establish visual quality on a desktop, compatibility with every JetBrains IDE or support for every Makefile dialect. The full Gradle Plugin Verifier and Marketplace publishing pipeline were not run.

## Distribution digest

SHA-256 of morphingbird-0.2.0.zip

    5132cf93a364e6951f4079b92859e6f74195e39020410e95d26f28402ae8dba2

## Editor checks passing in both builds

- `At least one {G} target in Rules`
- `Cancel after text changes during the rename dialog`
- `Decline ambiguous definition within one file`
- `Find Usages for Noun`
- `Find Usages for nom`
- `Find all five occurrences across four languages`
- `Jump from sample.lexc to Noun`
- `Jump from sample.lexd to MyRoot`
- `Jump from sample.rlx to %<nom%>`
- `Jump from sample.twol to %{G%}`
- `Jump from sample.udx to %<nom%>`
- `Lookup dialog initializes and selects the current source`
- `Named usage in example.lexd`
- `Named usage in example.rlx`
- `Named usage in example.twol`
- `One guarded file prevents the entire edit`
- `PSI continuation resolves to declaration`
- `Quick fix respects live text, CRLF and inline comment`
- `Real hfst-twolc error highlighted on line 8`
- `Refuse stems, Root, collisions and malformed names`
- `Rename crlf saved`
- `Rename lf saved`
- `Rename lf unsaved`
- `Rename respects two independent multi-file HFST targets`
- `Rename stays in one transducer or declines an ambiguous edit`
- `Reparse changed file and reuse unchanged definition`
- `Split lexc rename including unsaved CRLF part`
- `Unrelated document edit preserves cached graph`
- `Workbench sees lost and newly ambiguous readings, then generates`
- `sample.lexc inline warning for Missing`
- `sample.rlx inline warning for what`
- `sample.udx inline warning for ghost`
