package io.github.alexeyev.morphingbird.refs;

import com.intellij.lang.cacheBuilder.WordsScanner;
import com.intellij.lang.findUsages.FindUsagesProvider;
import com.intellij.psi.PsiElement;
import org.jetbrains.annotations.NotNull;

/** lexd and udx use the shared cross-format search. */
public final class AdditionalFindUsagesProvider implements FindUsagesProvider {
    @Override public WordsScanner getWordsScanner() { return null; }
    @Override public boolean canFindUsagesFor(@NotNull PsiElement e) { return e instanceof SymbolTokenType.SymbolLeaf; }
    @Override public String getHelpId(@NotNull PsiElement e) { return null; }
    @Override public @NotNull String getType(@NotNull PsiElement e) { return "morphology symbol"; }
    @Override public @NotNull String getDescriptiveName(@NotNull PsiElement e) { return e.getText(); }
    @Override public @NotNull String getNodeText(@NotNull PsiElement e, boolean full) { return e.getText(); }
}
