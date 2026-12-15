package io.github.alexeyev.morphingbird.nav;

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler;
import com.intellij.openapi.editor.Editor;
import com.intellij.psi.PsiElement;
import io.github.alexeyev.morphingbird.refs.SymbolTokenType.SymbolLeaf;
import org.jetbrains.annotations.Nullable;

public final class MorphingbirdGotoDeclarationHandler implements GotoDeclarationHandler {
    @Override public PsiElement @Nullable [] getGotoDeclarationTargets(@Nullable PsiElement source,
                                                                        int offset, Editor editor) {
        if (!(source instanceof SymbolLeaf symbol)) return null;
        var ref = symbol.reference(true);
        if (ref == null) return null;
        var targets = ref.targets(true);
        return targets.isEmpty() ? null : targets.toArray(PsiElement.EMPTY_ARRAY);
    }
}
