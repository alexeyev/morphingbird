package io.github.alexeyev.morphingbird.lexd;

import com.intellij.psi.tree.IElementType;
import io.github.alexeyev.morphingbird.refs.SymbolTokenType;
import io.github.alexeyev.morphingbird.refs.MorphingbirdSymbolReference.Kind;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;

/** Element types for lexd highlighting. */
public final class LexdTokenTypes {
    private LexdTokenTypes() {}
    public static final class T extends IElementType {
        public T(@NonNls @NotNull String n) { super(n, LexdLanguage.INSTANCE); }
    }
    public static final IElementType WHITESPACE = new T("WHITESPACE");
    public static final IElementType COMMENT    = new T("COMMENT");
    public static final IElementType KEYWORD    = new T("KEYWORD");   // PATTERNS/PATTERN/LEXICON
    public static final IElementType TAG        = new SymbolTokenType("TAG", LexdLanguage.INSTANCE, Kind.TAG);       // <np>
    public static final IElementType ARCHIPHONEME = new SymbolTokenType("ARCHIPHONEME", LexdLanguage.INSTANCE, Kind.ARCHIPHONEME); // {Z}
    public static final IElementType SIEVE      = new T("SIEVE");     // [l,impf,0cm]
    public static final IElementType IDENT      = new SymbolTokenType("IDENT", LexdLanguage.INSTANCE, Kind.NAMED);     // lexicon/pattern names
    public static final IElementType OTHER      = new T("OTHER");
}
