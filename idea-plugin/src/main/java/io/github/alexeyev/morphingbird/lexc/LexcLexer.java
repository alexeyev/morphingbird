package io.github.alexeyev.morphingbird.lexc;

import com.intellij.lexer.LexerBase;
import com.intellij.psi.tree.IElementType;
import io.github.alexeyev.morphingbird.core.LexcScanner;
import io.github.alexeyev.morphingbird.core.LexcToken;
import org.jetbrains.annotations.NotNull;

/** One-token lookahead. The platform can stop lexing an edited range early. */
public final class LexcLexer extends LexerBase {

    private CharSequence buffer;
    private int startOffset;
    private int endOffset;

    private LexcScanner scanner;
    private LexcToken token;
    private int tokenStart;  // current token start (absolute)
    private int tokenEnd;    // current token end (absolute)

    @Override
    public void start(@NotNull CharSequence buffer, int startOffset, int endOffset,
                      int initialState) {
        this.buffer = buffer;
        this.startOffset = startOffset;
        this.endOffset = endOffset;
        scanner = new LexcScanner(buffer.subSequence(startOffset, endOffset));
        advance();
    }

    @Override
    public int getState() {
        return 0;  // the scanner is effectively stateless across tokens
    }

    @Override
    public IElementType getTokenType() {
        return token == null || token.kind == LexcToken.Kind.EOF ? null : LexcTokenTypes.of(token.kind);
    }

    @Override
    public int getTokenStart() {
        return tokenStart;
    }

    @Override
    public int getTokenEnd() {
        return tokenEnd;
    }

    @Override
    public void advance() {
        if (scanner == null) return;
        token = scanner.next();
        tokenStart = startOffset + token.start;
        tokenEnd = startOffset + token.end;
    }

    @Override
    public @NotNull CharSequence getBufferSequence() {
        return buffer;
    }

    @Override
    public int getBufferEnd() {
        return endOffset;
    }
}
