package io.github.alexeyev.morphingbird.refs;

import com.intellij.lang.ASTNode;
import com.intellij.lang.Language;
import com.intellij.psi.*;
import com.intellij.psi.impl.source.tree.LeafPsiElement;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.tree.ILeafElementType;
import io.github.alexeyev.morphingbird.core.SymbolIndex;
import io.github.alexeyev.morphingbird.index.MorphingbirdIndexService;
import io.github.alexeyev.morphingbird.refs.MorphingbirdSymbolReference.Kind;
import org.jetbrains.annotations.NotNull;

/** The flat parsers produce leaves. These leaves must expose references themselves. */
public final class SymbolTokenType extends IElementType implements ILeafElementType {
    final Kind kind;

    public SymbolTokenType(String name, Language language, Kind kind) {
        super(name, language);
        this.kind = kind;
    }

    @Override public @NotNull ASTNode createLeafNode(@NotNull CharSequence text) {
        return new SymbolLeaf(this, text);
    }

    public static final class SymbolLeaf extends LeafPsiElement {
        private final Kind kind;

        private SymbolLeaf(SymbolTokenType type, CharSequence text) {
            super(type, text);
            kind = type.kind;
        }

        Kind kind() { return kind; }

        String key() {
            String raw = getText().trim();
            if (kind == Kind.NAMED) {
                if (getLanguage() == io.github.alexeyev.morphingbird.cg3.Cg3Language.INSTANCE) return raw;
                return raw.replaceFirst("^@+", "");
            }
            if (kind == Kind.CONTINUATION) return raw;
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < raw.length(); i++) {
                if (raw.charAt(i) == '%' && i + 1 < raw.length()) i++;
                s.append(raw.charAt(i));
            }
            String value = s.toString();
            return kind == Kind.TAG && !value.startsWith("<") ? "<" + value + ">" : value;
        }

        boolean at(SymbolIndex.Loc loc) {
            var vf = getContainingFile().getVirtualFile();
            return loc != null && vf != null && loc.start == getTextOffset() && vf.getPath().equals(loc.file);
        }

        boolean declaration(SymbolIndex index, String path, String key) {
            return switch (kind) {
                case TAG -> index.tagDeclarations(key).stream().anyMatch(this::at);
                case ARCHIPHONEME -> index.archiphonemeDeclarations(key).stream().anyMatch(this::at);
                case CONTINUATION -> at(index.lexiconDefinition(key, path));
                case NAMED -> at(index.namedDefinition(key, path));
            };
        }

        public MorphingbirdSymbolReference reference(boolean navigating) {
            var vf = getContainingFile().getVirtualFile();
            if (vf == null) return null;
            var index = MorphingbirdIndexService.getInstance(getProject()).getIndex(vf);
            String key = key();
            String path = vf.getPath();
            if (kind == Kind.CONTINUATION && !index.isLexiconSite(key, path, getTextOffset())) return null;
            if (kind == Kind.NAMED && index.namedDefinition(key, path) == null) return null;
            if (!(navigating && (kind == Kind.ARCHIPHONEME || kind == Kind.TAG))
                    && declaration(index, path, key)) return null;
            return new MorphingbirdSymbolReference(this, new com.intellij.openapi.util.TextRange(0, getTextLength()),
                    kind, key);
        }

        @Override public PsiReference getReference() { return reference(false); }
        @Override public PsiReference @NotNull [] getReferences() {
            var ref = getReference();
            return ref == null ? PsiReference.EMPTY_ARRAY : new PsiReference[]{ref};
        }
    }
}
