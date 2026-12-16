# Morphingbird

**Apertium-like structured projects on finite-state morphology support for IntelliJ-based IDEs.**

![CI](https://github.com/alexeyev/morphingbird/actions/workflows/ci.yml/badge.svg)


Language support targeting [Apertium](https://www.apertium.org/)-style morphological-transducer
projects in IntelliJ-based IDEs. It understands ten cooperating source formats —
**lexc**, **lexd**, **twol** (including **twolc**), **twoc**, **CG3** (`.rlx`), lttoolbox
**`.dix`/`.lsx`/`.metadix`** XML, the Apertium→UD **`.udx`** mapping, and
**`.spellrelax`** — and builds a **cross-file symbol graph** so you can navigate
"what comes from where" and "what depends on what" across files and across formats
(hopefully).

| This repository is a contributor-built effort and is **not** an official Apertium or JetBrains product. |
|-|

---

## Local build 0.3.0

Install `morphingbird-0.3.0.zip` under **Settings → Plugins → ⚙ → Install Plugin from Disk**. Leave the ZIP intact and restart if prompted. This unsigned local build updates the existing plugin ID. It targets IntelliJ Platform 243 and later and uses Java 21.

### Start from a word

For a known form, use **Go to Declaration** on a one-word input in a declared `test/*-input.txt` file. A lexical input such as `^китеп<n><dat>$` already carries a lemma. Surface forms such as `китепке` need a reading in the matching expected or gold file. Follow a stem in lexc to its continuation class. Ambiguous forms can have several targets.

For a missing lemma, open the main lexc file and choose **Tools → Morphingbird — Analyze and Compare**. Select the word in **Inputs** and choose **Find a model entry**. This search works offline with source files alone.

1. Enter the proposed lemma, for example `подкаст`. Enter a model with the intended inflection, such as `китеп`. Optionally restrict matches to a lexicon or class, such as `Nouns`.
2. Review the model and follow **Go to entry** or **Go to class**. The list ranks at most 30 literal examples by spelling. Similar spelling alone does not establish the part of speech or paradigm.
3. Review the editable draft. For identical upper and lower stems the example produces `подкаст:подкаст N-INFL ;`. Copy it into the appropriate lexicon only after checking the class. The dialog never edits the grammar or test suite.
4. Edit the surface and reading fields. **Analyze form** and **Generate form** put examples into separate input lists. Run each list against the corresponding rebuilt transducer. Record expected results independently. A grammar can accept its own incorrect output.

The workbench suggests unambiguous local files. In a module with several dictionaries, select the intended source and binary explicitly. A model search uses one lexc file. Complex expressions and flagged entries can be absent from its list.

### Choose tests before changing a class

Open **Analyze and Compare → Suggested tests**. Enter a known lemma and choose **Suggest tests**. The list comes from the selected lexc source. For spellings, first select a generator in **Lookup and comparison** and enable **Include surfaces**. This runs a local HFST lookup on request.

1. Choose **Remember sample** before editing. Leave the dialog open. You can also start with a separate copy of the earlier source and generator.
2. Edit the stem or class, or switch to the new source. Rebuild and choose the matching generator if you want spellings. Choose **Suggest tests** again for the same lemma.
3. Review the earlier, current and shared readings. Select multiple rows and use **Add readings to Generate** or **Add surfaces to Analyze**. Clear any pinned lookup before adding inputs. Review the editable list and compare the same examples against both builds. Remembering a sample does not pin the lookup results.

For example, after changing `китеп` from `N-INFL` to `N-INFL-SG`, the earlier sample can still supply `китептер` and `китептерге` for testing. The samples live in the dialog and leave test files unchanged.

A sample follows short paths of literal tags from matching stems to a terminal in one lexc file. It can include several homonyms. It stops at 96 readings, eight tags, 12,000 visited states or 60,000 transitions. Flags, compounds, preprocessing and split sources can affect real results. A missing row in a sample alone does not establish a regression. Check the selected examples against the binaries and independent expectations.

### Explain a grammar

Open a lexc project and put the caret on a lexicon name or an entry. Select **Tools → Morphingbird — Explain Grammar**, or use the editor context menu. On a new warning, **Alt+Enter → Explain grammar path and impact** opens the same view. Select a row to jump to the source. Type to filter the rows.

The static checks use current editor text and run entirely inside the IDE. They need no binaries, network connection, external services or credentials. **Background compiler checks are now opt-in.** Enable **Tools → Morphingbird — Background Compiler Checks** per project to also run installed HFST and CG3 compilers. Explicit lookup, build and test actions still use their local tools.

To try all five checks, open [the small example project](tools/regression/samples/flow) as a project on its own.

| Try this | What to look for |
| --- | --- |
| Inspect `Unused` in `parts.lexc` | The header reports two entries unreachable from `Root`. One warning covers the entire block. |
| Explain `dog Loop` in `root.lexc` | The walk reaches `Loop` and repeats. Add `# ;` inside `Loop` to give it an exit. |
| Explain `@R.Class.V@` in `parts.lexc` | Jump to the setter in `root.lexc`. It sets `Class` to `N`. Change the requirement to `@R.Class.N@` and the warning disappears. |
| Explain `Inflect` | The upstream list includes the cat entry and excludes the dog branch. **Find all** opens the full set in the IDE’s Find window. |
| Inspect `suffix.twolc` | Jump between two competing rule centres. Follow the empty intersection warning to both set declarations. |

### Browse all findings

Select a source file in the Project view or open it in the editor, then choose **Tools → Morphingbird — Grammar Diagnostics**. Type to filter groups. Select a group to see its source locations, then select a line to jump to it. The report also indicates when the checker had to skip a path or stop a search.

When a file has more than 200 findings, repeated references to each missing symbol share a highlight. The editor displays up to 200 groups. **Alt+Enter → Browse all grammar diagnostics** on a condensed warning opens the full list.

The checker uses the open document for edits, including large files with plain-text highlighting. For a read-only partial preview it reads the complete saved file. Locations beyond the preview show a line number, column and excerpt. No IDE size settings change.

### Reading the results

- **Paths and impact.** Forward traversal starts at `Root`. Reverse traversal starts at `#`. A reachable cycle with any exit is productive. Missing continuations make completion uncertain. Ambiguous targets, duplicate declarations and unfinished entries suppress path proofs. Structural dependencies are a conservative estimate of what an edit could affect. They include alternatives that flags or two-level rules might later remove. A source entry can represent many analyses. The popup gives example paths, tags and downstream lexicons. Only **Find all** creates navigation objects for the full upstream list.
- **Flags.** The checker follows declared `P`, `N`, `R`, `D`, `C` and `U` operations in single forms and matching upper and lower sequences. It warns when every resolved path into an entry fails. A successful alternative cancels the warning. An opaque operation suppresses conclusions at its destination and all descendants. Independent paths remain available. The search stops at 4,096 states, 65,536 work steps or 32 active features. If it stops early, tentative flag warnings are discarded and structural checks remain available.
- **TWOL.** In `.twol`, `.twoc` and `.twolc` files, look for competing outputs, a required and forbidden pair, disjoint literal sets and symbols beyond a word boundary. For overlapping contexts, Explain Grammar gives a concrete sequence of pairs around the gap and links the rule centres. A local overlap may be intentional. The bounded search samples literal pairs, sets, alternatives, optional groups, short repetitions and simple `where` bindings in named rules. Exceptions and unsupported expressions can prevent a match. Use the local toolchain for full composition.
- **CG3 and dictionaries.** Set references and declaration names stay separate from literal tags. Navigation ignores XML comments, CDATA and declarations. Dictionary indexing never resolves external entities.

### Analyze, generate and compare

1. Make the HFST command-line tools available on the IDE process’s `PATH`. Build your project in the normal way.
2. Open **Tools → Morphingbird — Analyze and Compare**. Choose the analyzer for words or generator for lexical strings such as `китеп<n><dat>`. The selected binary must already map in the desired direction. Lookup calls `hfst-lookup` from left to right.
3. Enter one item per line and press **Run**. **Pin results** keeps the inputs, direction and output sets in this dialog. Rebuild the same binary or choose a different one and press **Compare**. The comparison groups additions and losses by input, flags newly ambiguous inputs and shows when the final reading disappears. It ignores weights and output order. **Clear baseline** unlocks the list and direction.
4. In **Source trace**, choose a reading and its lexc source. Entries marked **[Lost]** come from the pinned build. Tracing them checks the current source against the earlier reading. Optionally provide TWOL source for rule locations and the compiled TWOL rules for verification. In a typical Apertium checkout the latter is a file such as `.deps/kir.twol.hfst`. Use the rule archive produced by `hfst-twolc` before composition.

The non-modal dialog holds the baseline until it closes. It reads compiled files from disk and uses current editor text for source tracing. Unsaved source changes only affect binary results after rebuilding. The lookup limit is 10,000 distinct inputs with an 8 MiB tool-output limit. The plugin creates temporary files for HFST and removes them at the end.

**Reading a trace.** Lexc paths are bounded, literal reconstructions from one source file. The search stops after 12 paths, 128 nested states or 500,000 examined entries. Complex regular expressions, flags and split lexicons may prevent reconstruction. A source hit is a possible rule centre. A verified correspondence means HFST composition produced the observed surface for an intermediate form. With TWOL source and compiled rules, the plugin also tries up to 16 single-symbol substitutions drawn from the alphabet. It names rejecting rules reported by `hfst-pair-test`. This is a partial explanation of the reading. A minimized binary alone cannot recover the original sequence of source operations.

### Editing safely

Use **Rename Apertium Lexicon** on a declaration or continuation. The action checks the current document snapshot, exact ranges, guarded regions and file writability before the first change. It declines reserved names, collisions, unresolved ownership and ambiguous shared fragments. It does not rename the entry point `Root` or matching stem text. Tag insertion uses the current declaration block and preserves inline comments.

The index groups sources by content root and the nearest Apertium module marker. It reads Makefiles without running them. It recognizes direct `hfst-lexc` calls and plain concatenation such as `cat $(SOURCES) | $(LEXC) -o $@`, with literal file lists, simple variables, `$<` and `$^`. Filters, generated inputs and shell expansion can obscure which files are compiled together.

A shared continuation needs exactly one declaration in each build that uses it. **Go to Declaration** offers the distinct destinations and **Explain Grammar** shows each path separately. Rename requires a single common destination. When the build is unknown, each file declaring `Root` is treated as an independent transducer. Unambiguous fragments can join a single root. When there are multiple roots, local definitions take precedence and unresolved links are left for review.

## What it does

- **Syntax highlighting** for lexc, twol, and CG3, with distinct colors for the
  load-bearing symbols (tags, archiphonemes, continuation classes, rule names).
- **Structure view** for lexc: one node per `LEXICON` with its entry count — the
  primary way to navigate an 18k-line lexicon.
- **Cross-file, cross-DSL navigation** (works *from* lexc, twol, CG3, and
  lttoolbox `.dix`/`.lsx`):
  - a continuation-class reference → its `LEXICON` (possibly in another file);
  - a tag `<nom>` → its declaration in `Multichar_Symbols`, from lexc, from a CG3
    `nom`, or from a lttoolbox `<s n="nom"/>` / `<sdef n="nom"/>`;
  - an archiphoneme `{G}` → matching **twol** rule centres, including simple
    variable bindings in `where`, with alphabet pairs as a fallback. Reverse
    navigation reaches the lexc declaration.
  - twol/CG3 Set/LIST names → their definitions; lttoolbox `<par>` → `<pardef>`.
- **Go to Symbol** over every `LEXICON` in the project.
- **Find Usages** and **reference highlighting** in lexc, twol, and CG3, via real
  PSI references resolved through the symbol index — so Find Usages on a tag lists
  its lexc *and* CG3 *and* lttoolbox sites together.
- **Rename** a `LEXICON` and its resolved continuations in one undoable command.
- **Customizable syntax colors** for every language — Settings → Editor → Color
  Scheme has an *Apertium lexc / twol / CG3 / lexd / UD mapping / spellrelax* page,
  each with a live, fully-representative preview so every token color can be tuned.
- **Index-driven completion** in lexc (continuation classes, tags, archiphonemes),
  twol (archiphonemes, sets), and CG3 (tags, LIST/SET names) — tags are offered with
  their plain-language gloss shown inline (e.g. `nom`  Nominative case).
- **Hover documentation**: hovering a tag explains it (`<gen>` → "Genitive case"),
  shows how many times it is declared and used, and warns if it is never declared;
  archiphonemes show whether a twol rule resolves them; LEXICON / set names show
  where they are defined. Structured agreement tags are decoded too — `s_1sg` →
  "Subject agreement: 1st person singular".
- **Quick-fixes**: an "undeclared tag" warning offers a one-click *Declare tag
  `<nom>` in Multichar_Symbols* fix that inserts the tag (correctly `%`-escaped) into
  a uniquely identified lexicon’s symbol block, then reveals the edit.
- **Structure view** for lexc (lexicons), twol (sets, definitions, rules), and CG3
  (LIST/SET definitions, sections).
- **Two-tier validation**:
  - **Tier 1 (instant, compiler-free):** cross-file consistency the compiler does
    *not* surface — unresolved continuation classes, tags used but never declared,
    archiphonemes missing alphabet pairs and explicit centres, graph reachability, flag conflicts and selected TWOL contradictions. Each
    diagnostic carries a structured kind, so the IDE can attach a targeted quick-fix.
  - **Tier 2 (optional, background):** compiles the current file with the real
    toolchain (`hfst-lexc` / `hfst-twolc` / `cg-comp`) on an isolated temp copy and
    surfaces the compiler's own diagnostics inline.
- **"Apertium mode" run configuration** with a `modes.xml`-driven mode picker, input
  fed on stdin, and clickable `file:line:col` compiler errors in the run console.
- **lttoolbox `.dix`/`.lsx`/`.metadix`** treated as schema-driven XML, so IntelliJ's
  bundled XML support provides validation, completion, and structure.
- **Apertium→Universal Dependencies `.udx` mappings** parsed and joined to the shared
  tag graph: the Apertium tags a `.udx` maps (e.g. `nom` → `Case=Nom`) navigate to
  their lexc declarations, Find Usages spans them, and the validator flags a `.udx`
  that maps a tag the morphology never declares.
- **Tagger file inspection**. Right-click a `.prob` file and select *Analyze Tagger Model*.
  Morphingbird identifies empty files, zero-filled files and the known template fingerprint.
  Other files have unknown training status. The read-only report counts candidate strings
  in the bytes and compares spellings with declarations. Training, learned probabilities,
  model coverage and decision frequency cannot be inferred from those counts.
- **Run Apertium Regression Tests** runs `apertium-regtest test` in the selected module. It prompts before continuing when it sees unsaved inputs, missing or outdated artifacts, or groups without stored expectations. Some runner versions initialize expectations from the current outputs. Establish them on a known-good build first. Review the console even if the exit code is unchanged.
- **Show Build Pipeline** uses the selected module’s `modes.xml`, `Makefile.am` (or `Makefile`) and `test/tests.json`. It lists active programs, command-based groups and simple source filters. In a workspace with multiple modules, open a file inside the desired one.
- **Source trace** recognizes literal `cat $< | grep -v 'marker' > $@` pipelines in an explicit lexc rule. A matched filter removes the whole source line, including comments, from that direction. Any HFST verification covers surviving TWOL correspondences only.
- **Build warnings** use timestamps, unsaved documents and explicit prerequisites. They cannot establish binary provenance or follow arbitrary Make functions, includes, scripts or custom shell commands. An intentionally older snapshot may trigger a warning. Neither lookup nor regression testing runs a build.
- **lexd `.lexd` lexicons** (Apertium's pattern/lexicon format, used by Athabaskan and
  other languages): tags, archiphonemes, and LEXICON/PATTERN names parsed and joined to
  the shared graph, with syntax highlighting that distinguishes tags, archiphonemes,
  and morphophonological sieves.

---

## Architecture

The design separates a pure, testable core from the IDE integration.

### `core/` — the symbol-graph engine (zero dependencies)

Plain Java, no IntelliJ imports, independently unit-testable:

- `LexcScanner` / `LexcToken` — a handwritten escape-aware lexc scanner. The `%`
  escape is the single hardest detail in the language (`%<n%>` is a tag, `%{A%}` an
  archiphoneme, `%>` a literal boundary, `% ` a literal space, `%!` a literal bang).
  The scanner computes both the raw text and the canonical escape-stripped symbol.
- `LexcParser` / `LexcModel` — a lenient parser producing lexicons, entries,
  continuation references, and `Multichar_Symbols` declarations. Never throws.
- `TwolModel` — indexes alphabet pairs, explicit and variable-bound rule centres, named sets and rule titles separately.
- `Cg3Model` — extracts CG3 `LIST`/`SET` definitions and tag references, normalising
  bare CG3 tags (`nom`) to the canonical `<nom>` so they unify across DSLs.
- `SymbolIndex` — the centerpiece: ingests the per-file models and answers all the
  navigation, dependency, completion, rename, and Tier-1 validation queries. A tag is
  one logical node whether written as lexc `%<np%>`, CG3 `np`, or lttoolbox
  `<s n="np"/>`.
- `LexcFlow` and `TwolChecks` compute source-level diagnostics and clickable paths.
- `CompilerRunner` — Tier-2: runs the real toolchain on an isolated temp copy and
  parses diagnostics. Also IntelliJ-free, so it is testable against an installed
  toolchain.

### `idea-plugin/` — the IntelliJ integration

Thin adapters over the core:

- **Languages** (`lexc`, `twol`, `cg3` packages): `Language`, `FileType`, `Lexer`
  (wrapping the core scanners), `SyntaxHighlighter`, `ParserDefinition` (flat PSI —
  structure and intelligence come from the index, not a heavy PSI tree), commenters,
  brace matcher, structure view, color settings, completion.
- **`index.MorphingbirdIndexService`** caches parsed contributions per file and joins them
  into module graphs. Document edits and VFS changes invalidate the affected contribution.
- **`refs`** provides symbol-bearing PSI leaves, a cross-format reference search and the
  guarded rename action.
- **`nav`** — go-to-declaration and Go-to-Symbol, index-backed.
- **`validation`** — the Tier-1 annotator (index diagnostics) and the Tier-2
  `ExternalAnnotator` (background compiler).
- **`run`** — the run configuration, type/factory, settings editor, `modes.xml`
  reader, toolchain locator, console filter, gutter run-marker, and config producer.
- **`lttoolbox`** — registers the dix schema identifiers for the XML half.

---

## Building

A multi-module Gradle build (wrapper included; the IntelliJ Platform Gradle
plugin is declared in `idea-plugin/build.gradle.kts`). Run from the repo root:

```bash
./gradlew :core:build                  # build + test the dependency-free core
./gradlew :morphingbird:buildPlugin    # → idea-plugin/build/distributions/morphingbird-<version>.zip
./gradlew :morphingbird:runIde         # launches a sandbox IDE with the plugin
./gradlew :morphingbird:verifyPlugin   # JetBrains Plugin Verifier (downloads IDEs; CI runs this)
```

(The plugin subproject lives in the `idea-plugin/` directory but its Gradle
project name is `morphingbird`, so the distribution and its content root are
named after the plugin.)

`core` is a real project dependency of the plugin — the distribution zip
contains `core-<version>.jar` alongside the plugin jar.

### Reproduce the local distribution

With JDK 21, Python 3.10+ and an extracted IDEA Community 2024.3 installation, run the following from the project root. The local builder compiles against the installed platform, packages all resources, patches the descriptor and writes a deterministic ZIP. It skips signing, publishing, searchable-options generation and the Gradle Plugin Verifier.

```bash
python3 tools/build_local.py /path/to/idea-2024.3
./gradlew :core:test
python3 tools/regression/run.py --plugin build/distributions/morphingbird-0.3.0.zip --ide /path/to/idea-2024.3 --kir /path/to/apertium-kir
```

See [the test guide](tools/regression/README.md) for both IDE builds, external dependencies and fixture details. The source distribution includes the original exploratory programs alongside the maintained JUnit tests. Some historical programs refer to the original developer’s local datasets.

---

## License

Licensed under the [MIT License](LICENSE).

The plugin invokes the (GPL-licensed) Apertium/HFST/CG-3 toolchain strictly as external processes found on your PATH — nothing from those projects is bundled or linked.
