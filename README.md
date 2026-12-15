# Morphingbird

**Apertium-like structured projects on finite-state morphology support for IntelliJ-based IDEs.**

![CI](https://github.com/alexeyev/morphingbird/actions/workflows/ci.yml/badge.svg)


Language support targeting [Apertium](https://www.apertium.org/)-style morphological-transducer
projects in IntelliJ-based IDEs. It understands ten cooperating source formats —
**lexc**, **lexd**, **twol**, **twoc**, **CG3** (`.rlx`), lttoolbox
**`.dix`/`.lsx`/`.metadix`** XML, the Apertium→UD **`.udx`** mapping, and
**`.spellrelax`** — and builds a **cross-file symbol graph** so you can navigate
"what comes from where" and "what depends on what" across files and across formats
(hopefully).

| This repository is a contributor-built effort and is **not** an official Apertium or JetBrains product. |
|-|

---

## Local build 0.2.0

Based on [the 0.1.2 source revision](https://github.com/alexeyev/morphingbird/tree/396dcd92cc3cd7190415e35f87e1a0eedaaf7f33). The local build uses the existing plugin ID. It replaces a previously installed copy. The build is unsigned and has not been published to Marketplace.

To install, open **Settings → Plugins → ⚙ → Install Plugin from Disk**, select `morphingbird-0.2.0.zip` without extracting it and restart if prompted. Java 21 is the bytecode baseline. The plugin descriptor targets IntelliJ Platform 243 and newer. The automated platform tests cover IDEA 2024.3 and 2026.3.1 on Linux.

### Analyze, generate and compare

1. Make the HFST command-line tools available on the IDE process’s `PATH`. Build your project in the normal way.
2. Open **Tools → Morphingbird — Analyze and Compare**. Choose the analyzer for words or generator for lexical strings such as `китеп<n><dat>`. The selected binary must already map in the desired direction. Lookup calls `hfst-lookup` from left to right.
3. Enter one item per line and press **Run**. **Pin results** keeps the inputs, direction and output sets in this dialog. Rebuild the same binary or choose a different one and press **Compare**. The comparison groups additions and losses by input, flags newly ambiguous inputs and shows when the final reading disappears. It ignores weights and output order. **Clear baseline** unlocks the list and direction.
4. In **Source trace**, choose a reading and its lexc source. Optionally provide TWOL source for rule locations and the compiled TWOL rules for verification. In a typical Apertium checkout the latter is a file such as `.deps/kir.twol.hfst`. Use the rule archive produced by `hfst-twolc` before composition.

The non-modal dialog holds the baseline until it closes. It reads compiled files from disk and uses current editor text for source tracing. Unsaved source changes only affect binary results after rebuilding. The lookup limit is 10,000 distinct inputs with an 8 MiB tool-output limit. The plugin creates temporary files for HFST and removes them at the end.

**Reading a trace.** Lexc paths are bounded, literal reconstructions from one source file. The search stops after 12 paths, 128 nested states or 500,000 examined entries. Complex regular expressions, flags and split lexicons may prevent reconstruction. A source hit is a possible rule centre. A verified correspondence means HFST composition produced the observed surface for an intermediate form. With TWOL source and compiled rules, the plugin also tries up to 16 single-symbol substitutions drawn from the alphabet. It names rejecting rules reported by `hfst-pair-test`. This is a partial explanation of the reading. A minimized binary alone cannot recover the original sequence of source operations.

### Editing safely

Use **Rename Apertium Lexicon** on a declaration or continuation. The action checks the current document snapshot, exact ranges, guarded regions and file writability before the first change. It declines reserved names, collisions, unresolved ownership and ambiguous shared fragments. It does not rename the entry point `Root` or matching stem text. Tag insertion uses the current declaration block and preserves inline comments.

The index groups sources by content root and the nearest Apertium module marker. It recognizes direct `hfst-lexc` Makefile recipes with literal input lists, simple variable substitutions and the common automatic variables `$<` and `$^`. It reads Makefiles as text. Complex recipes, generated inputs and shell expansion can obscure ownership. Otherwise each file declaring `Root` is treated as an independent transducer. Unambiguous fragments can join a single root. When there are multiple roots, local definitions take precedence and unresolved links are left for review.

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
    archiphonemes missing alphabet pairs and explicit centres, and lexicons unreachable from Root. Each
    diagnostic carries a structured kind, so the IDE can attach a targeted quick-fix.
  - **Tier 2 (background, ground-truth):** compiles the current file with the real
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
- **"Run Apertium Regression Tests" action** (Tools menu): runs `apertium-regtest`
  for the module and streams the results into a console, with `file:line:col`
  diagnostics (across all source formats) made clickable. Available whenever the
  project has a `test/tests.json`. Shells the real tool, so results match the command
  line exactly (the module must be compiled first, as regtest needs the artifacts).
- **"Show Build Pipeline" action** (Tools menu): reconstructs the module's build and
  runtime pipeline from `modes.xml` and the Makefile, then opens a generated Markdown
  document with a Mermaid flowchart (source files → compiler tools → built artifacts →
  modes) plus plain-language tips — what toolkits are in use, the analysis/generation
  split, and a heads-up for any source file that no build rule seems to consume.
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
python3 tools/regression/run.py --plugin build/distributions/morphingbird-0.2.0.zip --ide /path/to/idea-2024.3 --kir /path/to/apertium-kir
```

See [the test guide](tools/regression/README.md) for both IDE builds, external dependencies and fixture details. The source distribution includes the original exploratory programs alongside the maintained JUnit tests. Some historical programs refer to the original developer’s local datasets.

---

## License

Licensed under the [MIT License](LICENSE).

The plugin invokes the (GPL-licensed) Apertium/HFST/CG-3 toolchain strictly as external processes found on your PATH — nothing from those projects is bundled or linked.
