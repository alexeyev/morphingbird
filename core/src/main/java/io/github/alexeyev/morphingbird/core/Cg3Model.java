package io.github.alexeyev.morphingbird.core;

import java.util.ArrayList;
import java.util.List;

/**
 * A lenient scanner + model extractor for CG3 constraint grammars
 * ({@code .rlx} disambiguation). For the cross-file index we need:
 * <ul>
 *   <li><b>LIST / SET definitions</b> ({@code LIST Nom = nom ;}) and their
 *       references, for intra-file navigation;</li>
 *   <li><b>morphological tag references</b> — the bare tag words like
 *       {@code nom}, which correspond to the lexc/HFST tags {@code <nom>}.
 *       This is the lexc↔CG3 bridge in the shared symbol graph.</li>
 * </ul>
 *
 * <p>CG3 comments are {@code #} to end of line. Tags inside lists are bare
 * identifiers; angle-bracketed tags can also appear and are normalised to the
 * {@code <tag>} canonical form so they unify with the lexc declarations.</p>
 */
public final class Cg3Model {

    /** A LIST or SET definition. */
    public static final class Def {
        public final String name;
        public final boolean isList;   // true LIST, false SET
        public final int start;
        public final int end;
        public Def(String name, boolean isList, int start, int end) {
            this.name = name; this.isList = isList; this.start = start; this.end = end;
        }
    }

    public final List<LexcModel.SymbolRef> nameRefs = new ArrayList<>();
    public final List<Def> definitions = new ArrayList<>();
    /**
     * Canonical tag references (e.g. {@code <nom>}) found in list bodies and
     * rules. Bare CG3 tags like {@code nom} are normalised to {@code <nom>}.
     */
    public final List<LexcModel.SymbolRef> tagRefs = new ArrayList<>();
    /** Names of sections, for the structure view. */
    public final List<LexcModel.SymbolRef> sections = new ArrayList<>();

    public Def definition(String name) {
        for (Def d : definitions) if (d.name.equals(name)) return d;
        return null;
    }

    // --- parsing -----------------------------------------------------------

    public static Cg3Model parse(String src) { return parse(src, () -> {}); }

    public static Cg3Model parse(String src, Runnable cancel) {
        var m = new Cg3Model();
        var scanner = new Cg3Scanner(src, 0, src.length(), 0);
        int ticks = 0;
        for (var kind = scanner.next(); kind != null; kind = scanner.next()) {
            if ((ticks++ & 1023) == 0) cancel.run();
            int start = scanner.start(), end = scanner.end();
            switch (kind) {
                case LIST_NAME, SET_NAME -> m.definitions.add(
                        new Def(scanner.word(), kind == Cg3Scanner.Kind.LIST_NAME, start, end));
                case SECTION -> m.sections.add(new LexcModel.SymbolRef(scanner.word(), start, end));
                case REFERENCE -> m.nameRefs.add(new LexcModel.SymbolRef(scanner.word(), start, end));
                case TAG -> {
                    String raw = scanner.word();
                    m.tagRefs.add(new LexcModel.SymbolRef(raw.startsWith("<") ? raw : "<" + raw + ">", start, end));
                }
                default -> { }
            }
        }
        return m;
    }
}
