package io.github.alexeyev.morphingbird.refs;

import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.*;
import io.github.alexeyev.morphingbird.core.SymbolIndex;
import io.github.alexeyev.morphingbird.index.MorphingbirdIndexService;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/** Semantic references point to declarations. The explicit navigation action
 * can additionally take a lexc archiphoneme directly to a TWOL rule. */
public final class MorphingbirdSymbolReference extends PsiReferenceBase<PsiElement>
        implements PsiPolyVariantReference {
    public enum Kind { CONTINUATION, TAG, ARCHIPHONEME, NAMED }
    private final Kind kind;
    private final String key;

    public MorphingbirdSymbolReference(@NotNull PsiElement element, TextRange range, Kind kind, String key) {
        super(element, range);
        this.kind = kind;
        this.key = key;
    }

    public List<PsiElement> targets(boolean navigate) {
        var source = getElement().getContainingFile().getVirtualFile();
        if (source == null) return List.of();
        var project = getElement().getProject();
        var index = MorphingbirdIndexService.getInstance(project).getIndex(source);
        String path = source.getPath();
        var locs = new ArrayList<SymbolIndex.Loc>();
        switch (kind) {
            case CONTINUATION -> locs.addAll(index.lexiconDefinitions(key, path));
            case TAG -> locs.addAll(index.tagDeclarations(key));
            case ARCHIPHONEME -> {
                boolean twol = path.endsWith(".twol") || path.endsWith(".twoc") || path.endsWith(".twolc");
                if (navigate && !twol) locs.addAll(index.archiphonemeResolutions(key));
                if (locs.isEmpty()) locs.addAll(index.archiphonemeDeclarations(key));
                if (locs.isEmpty()) locs.addAll(index.archiphonemeResolutions(key));
            }
            case NAMED -> locs.add(index.namedDefinition(key, path));
        }
        List<PsiElement> out = new ArrayList<>();
        var psi = PsiManager.getInstance(project);
        for (var loc : locs) {
            ProgressManager.checkCanceled();
            if (loc == null || (loc.file.equals(path) && getElement().getTextRange().contains(loc.start))) continue;
            var vf = LocalFileSystem.getInstance().findFileByPath(loc.file);
            var file = vf == null ? null : psi.findFile(vf);
            var leaf = file == null ? null : file.findElementAt(loc.start);
            if (leaf != null) out.add(leaf);
        }
        return out;
    }

    @Override public ResolveResult @NotNull [] multiResolve(boolean incompleteCode) {
        return targets(false).stream().map(PsiElementResolveResult::new).toArray(ResolveResult[]::new);
    }

    @Override public PsiElement resolve() {
        var targets = targets(false);
        return targets.size() == 1 ? targets.getFirst() : null;
    }

    @Override public boolean isReferenceTo(@NotNull PsiElement element) {
        return targets(false).stream().anyMatch(target -> target.isEquivalentTo(element));
    }

    @Override public Object @NotNull [] getVariants() { return EMPTY_ARRAY; }
}
