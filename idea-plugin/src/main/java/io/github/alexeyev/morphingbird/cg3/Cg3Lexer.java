package io.github.alexeyev.morphingbird.cg3;

import com.intellij.lexer.LexerBase;
import com.intellij.psi.tree.IElementType;
import io.github.alexeyev.morphingbird.core.Cg3Scanner;
import org.jetbrains.annotations.NotNull;

/** Use the same token roles for navigation, highlighting and diagnostics. */
public final class Cg3Lexer extends LexerBase {
    private CharSequence buffer;
    private int end;
    private Cg3Scanner scanner;
    private IElementType type;

    @Override public void start(@NotNull CharSequence text, int start, int end, int initialState) {
        this.buffer = text;
        this.end = end;
        scanner = new Cg3Scanner(text, start, end, initialState);
        advance();
    }

    @Override public void advance() {
        type = switch (scanner.next()) {
            case null -> null;
            case COMMENT -> Cg3TokenTypes.COMMENT;
            case SPACE -> Cg3TokenTypes.WHITESPACE;
            case STRING -> Cg3TokenTypes.STRING;
            case KEYWORD, SECTION -> Cg3TokenTypes.KEYWORD;
            case SET_NAME, LIST_NAME, REFERENCE -> Cg3TokenTypes.SETNAME;
            case TAG -> Cg3TokenTypes.TAG;
            case OTHER -> Cg3TokenTypes.OTHER;
        };
    }

    @Override public int getState() { return scanner.state(); }
    @Override public IElementType getTokenType() { return type; }
    @Override public int getTokenStart() { return scanner.start(); }
    @Override public int getTokenEnd() { return scanner.end(); }
    @Override public @NotNull CharSequence getBufferSequence() { return buffer; }
    @Override public int getBufferEnd() { return end; }
}
