package org.congocc.codegen.rust;

import org.congocc.parser.CongoCCParser;
import org.congocc.parser.Node;
import org.congocc.parser.rust.ast.*;
import org.congocc.parser.rust.RustLexer;
import org.congocc.parser.rust.RustToken;
import org.congocc.parser.rust.RustToken.TokenType;
import static org.congocc.parser.rust.RustToken.TokenType.*;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Formats Rust source code per the official Rust Style Guide
 * (https://doc.rust-lang.org/style-guide/). Drop-in replacement for the
 * earlier token-only formatter that only handled '{', '}' and ';'.
 *
 * <h2>Usage</h2>
 * <p>Parse the source with {@link CongoCCParser#parseRustFile(String, CharSequence)}
 * (or {@link CongoCCParser#parseRustFile(Path)}) and pass the tree to
 * {@link #format(Node)}, which returns the formatted text:</p>
 * <pre>{@code
 *   Crate crate = CongoCCParser.parseRustFile("hello.rs", "fn main(){\nprint!(\"Hello\");\n}\n");
 *   String formatted = new RustFormatter().format(crate);
 *   // formatted is "fn main() {\n    print!(\"Hello\");\n}\n"
 * }</pre>
 * <p>Parsing input that is not valid Rust throws
 * {@link org.congocc.parser.ParseException}, whose message gives the file,
 * line and column of the error. From the command line,
 * {@code java -cp congocc.jar org.congocc.codegen.rust.RustFormatter file.rs}
 * prints the formatted file.</p>
 *
 * <p>An instance can format any number of trees, one after the other: each
 * call of {@link #format(Node)} starts afresh. An instance is not thread-safe:
 * give each thread its own.</p>
 *
 * <h2>How it works</h2>
 * <p>This implementation walks the parsed AST as a token stream and decides,
 * for each token, whether it should be preceded by a space, a newline (with
 * indentation), or nothing. Decisions are made from:
 * <ul>
 *   <li>the token's own type,</li>
 *   <li>the type of the previously emitted token,</li>
 *   <li>for ambiguous tokens ({@code &}, {@code *}, {@code -}, {@code <},
 *       {@code >}, {@code |}), the AST parent class which disambiguates
 *       unary vs binary, generics vs comparison, and closure-param vs
 *       bit-or.</li>
 * </ul>
 *
 * <p>Layout rules enforced:
 * <ul>
 *   <li>4-space indentation.</li>
 *   <li>K&amp;R brace style: opening brace stays on the parent line; the
 *       block body is on its own indented lines; the closing brace is on a
 *       line of its own at the parent indent. Empty blocks render as
 *       {@code {}}.</li>
 *   <li>{@code }} followed by {@code else}, {@code ;}, {@code ,}, {@code )},
 *       {@code ]}, {@code .}, {@code ?} or {@code =>} stays on the same
 *       line. The last of these keeps a match arm whose pattern ends with
 *       a {@code }} (a struct pattern) on one line: {@code } => body}.</li>
 *   <li>Each match arm starts a new line. As rustfmt does, an arm whose
 *       body is a block ({@code { ... }} or {@code 'label: { ... }}) has
 *       no comma after it, and every other arm has one, the last arm
 *       included.</li>
 *   <li>A trailing comma before the closing delimiter of a list that is
 *       laid out on one line is dropped, as rustfmt does: {@code f(a, b,)}
 *       becomes {@code f(a, b)}. The comma of a one-element tuple,
 *       {@code (a,)}, is kept: Rust needs it. So are the commas in a macro
 *       invocation's arguments, whose meaning only the macro knows.</li>
 *   <li>Spaces around binary operators; no space around {@code ::},
 *       {@code .}, {@code ..}, {@code ..=}.</li>
 *   <li>Space after {@code ,}, {@code :} (in type/field annotations) and
 *       {@code ;}; no space before them.</li>
 *   <li>No space between an identifier (or {@code )}, {@code ]}, {@code ?},
 *       turbofish {@code >}) and a following {@code (} or {@code [}, so that
 *       function calls and indexing render contiguously.</li>
 *   <li>Comments preserved: a comment keeps the same trailing-vs-own-line
 *       position it had in the source (decided by whether the source had a
 *       newline between the previous token and the comment), except that a
 *       comment right after the {@code {} that opens a block moves to the
 *       block's first line, as rustfmt does. Code that the source put on a
 *       line after a comment that has a line of its own starts a new line
 *       too.</li>
 *   <li>Blank lines from the source (runs of two or more newlines) are
 *       preserved as a single blank line between items, before and after
 *       comments too. Blank lines hold no spaces.</li>
 * </ul>
 *
 * <p>Besides {@link #format(Node)}, the class keeps the interface of the
 * formatter it replaced: {@link #main(String[])} and
 * {@link #formatFile(String)}.
 */
public class RustFormatter extends Node.Visitor {
    { this.visitUnparsedTokens = true; }

    // ----- Output state ---------------------------------------------------
    private final StringBuilder buffer = new StringBuilder();
    private int currentIndentation;
    private final int indentAmount = 4;
    private final String eol = "\n";

    /** Type of the last real (non-whitespace) token emitted, or null at start. */
    private TokenType prev;
    /** Last real token emitted; used to peek at its AST parent. */
    private RustToken prevTok;
    /** True when the write cursor is at the start of a (possibly indented) line. */
    private boolean atLineStart = true;
    /** Number of blank lines to insert before the next non-whitespace emission. */
    private int pendingBlankLines;
    /** A newline has been requested before the next non-whitespace token. */
    private boolean wantNewlineNext;
    /**
     * Source-driven: at least one newline appeared in the source between the
     * last token or comment emitted and the one being emitted.
     */
    private boolean sawSourceNewline;
    /**
     * End offset, in the source, of the last token or comment emitted, or -1
     * before the first. The source between it and the next token holds only
     * whitespace, so its newlines are the line breaks and blank lines that
     * the source had there. Counting from the last comment as well as from
     * the last code token keeps the newlines on the two sides of a comment
     * apart: counted together, they once made a phantom blank line after a
     * comment on a line of its own.
     */
    private int lastSourceEnd = -1;
    /**
     * True when the last thing emitted was a line comment. Its token ends
     * with its newline (the lexer's LINE_COMMENT includes it), which the
     * gap that follows does not hold, so that newline is counted apart.
     */
    private boolean lastWasLineComment;
    /**
     * True when the last one-line block comment emitted started its output
     * line. Code that the source put on a later line than such a comment
     * starts a new line too (see needsNewlineBefore), instead of joining the
     * comment's line. needsNewlineBefore reads it only when a block comment
     * is the last thing written and the output is not at the start of a
     * line, which happens only after a one-line block comment, the kind that
     * sets it: a multi-line block comment ends with a new line.
     */
    private boolean blockCommentOnOwnLine;
    /** True immediately after a '{' is emitted: an empty block stays inline. */
    private boolean justOpenedBrace;
    /**
     * Tracks closure-bar parity: true between the opening {@code |} and the
     * closing {@code |} of a closure parameter list. Used to give
     * "no space after opening |", "no space before closing |", and
     * "space after closing |" the right behavior without lookahead.
     */
    private boolean inClosureBars;

    // ----- Token classification helpers ----------------------------------

    /**
     * Tokens that count as "identifier-like" suffixes. When one of these is
     * followed by '(' or '[', the next token must abut (function call,
     * indexing, or generic argument list closing).
     */
    private static final Set<TokenType> IDENT_LIKE = EnumSet.of(
        ID, RAW_IDENTIFIER, SELF, SELF2, SUPER, CRATE, DOLLAR_CRATE,
        RPAREN, RBRACKET, HOOK, GT,
        // Literal tokens are atomic for the purposes of "next token abuts":
        // e.g., `42.method()` has no space, even though dot-after-literal is
        // unusual.
        INTEGER_LITERAL, FLOATING_POINT_LITERAL, CHAR_LITERAL,
        STRING_LITERAL, BYTE_LITERAL, BYTE_STRING_LITERAL,
        C_STRING_LITERAL, RAW_STRING_LITERAL, RAW_STRING_LITERAL_HASH
    );

    /**
     * Tokens that look like punctuation closers and must not be preceded by
     * a space, even when the producing rules above would otherwise add one.
     */
    private static final Set<TokenType> NO_SPACE_BEFORE = EnumSet.of(
        COMMA, SEMICOLON, RPAREN, RBRACKET, HOOK,
        DOT, DOT_DOT, DOT_DOT_EQUALS, ELLIPSIS,
        DOUBLE_COLON, COLON
    );

    /**
     * Tokens after which no space should ever be inserted (punctuation
     * openers, dotted-path joins, attribute hashes, unary-like prefixes).
     */
    private static final Set<TokenType> NO_SPACE_AFTER = EnumSet.of(
        LPAREN, LBRACKET,
        DOT, DOT_DOT, DOT_DOT_EQUALS, ELLIPSIS,
        DOUBLE_COLON,
        HASH, DOLLAR, AT,
        // '!' is special: macro indicator and unary not both want no space
        // after - handled here as a single rule.
        EXCLAM
    );

    /**
     * AST parent-class names that mark a {@code &}, {@code *}, {@code -}, or
     * {@code !} token as unary (i.e., a prefix operator with no space after).
     */
    private static final Set<String> UNARY_PARENT_NAMES = Set.of(
        "UnaryExpression", "ReferenceType", "RawPointerType",
        "ReferencePattern", "ShorthandSelf"
    );

    /**
     * AST parent-class names that mark a {@code <} or {@code >} token as a
     * generic-argument or generic-parameter delimiter rather than a
     * comparison operator.
     */
    private static final Set<String> GENERIC_PARENT_NAMES = Set.of(
        "GenericArgs", "GenericParams", "QualifiedPathType",
        "GenericArgsBinding", "GenericArgsBounds", "TypePathFn",
        "TraitBound"
    );

    /**
     * AST parent-class names that mark a {@code |} token as a closure
     * parameter delimiter rather than a bit-or operator.
     */
    private static final Set<String> CLOSURE_PARENT_NAMES = Set.of(
        "ClosureExpression", "ClosureParameters"
    );

    // ---------------------------------------------------------------------
    // Visitor entry points

    /**
     * Visits a token. Unparsed (whitespace, comment) and parsed tokens all
     * arrive here because we set {@code visitUnparsedTokens=true}. Output
     * spacing is decided here for every emission.
     */
    void visit(RustToken tok) {
        TokenType t = tok.getType();
        String text = tok.toString();

        // EOF carries no text; nothing to emit.
        if (t == EOF) return;

        // Source whitespace (the SKIP rule) is discarded by the lexer and
        // never reaches the visitor as a real token. Instead, before we
        // emit each token, we inspect the gap between the previous token
        // and this one (via offsets in the TokenSource) to recover
        // newline information.
        if (t == WHITESPACE) {
            // Defensive: in case the lexer ever delivers a WHITESPACE
            // token (it doesn't today), treat it like the gap check.
            int newlines = countNewlines(text);
            if (newlines >= 1) sawSourceNewline = true;
            if (newlines >= 2 && prev != null) {
                pendingBlankLines = Math.max(pendingBlankLines, 1);
            }
            return;
        }

        // Recover source-newline info from the gap before this token.
        updateSourceNewlineFromGap(tok);

        if (t == LINE_COMMENT) {
            emitLineComment(text);
        } else if (t == MULTILINE_COMMENT) {
            emitBlockComment(text);
        } else {
            emitToken(tok, t, text);
        }

        // The next gap starts where this token or comment ends.
        lastSourceEnd = tok.getEndOffset();
        lastWasLineComment = (t == LINE_COMMENT);
    }

    /**
     * Inspect the source text between the end of the last token or comment
     * emitted ({@link #lastSourceEnd}) and the beginning of {@code tok}. If
     * it contains newlines, update the {@code sawSourceNewline} flag and the
     * {@code pendingBlankLines} counter accordingly. This is how we recover
     * layout intent from the input despite WHITESPACE being a SKIP token
     * that the lexer discards.
     *
     * <p>The gap is measured from the last comment too, not only from the
     * last code token: otherwise the newlines before and after a comment on
     * a line of its own would add up to a blank line that the source does
     * not have. A line comment's token holds its own newline, which is
     * counted here as part of the gap that follows it, so that a blank line
     * after a line comment is kept.
     */
    private void updateSourceNewlineFromGap(RustToken tok) {
        // Line breaks before the first token or comment are not kept.
        if (lastSourceEnd < 0) return;
        int newlines = lastWasLineComment ? 1 : 0;
        CharSequence src = tok.getTokenSource();
        if (src != null) {
            // The bound on src.length() guards against a token whose offsets
            // are not in this source, so that such a token loses only its
            // line-break information instead of failing the whole format.
            int gapEnd = Math.min(tok.getBeginOffset(), src.length());
            for (int i = lastSourceEnd; i < gapEnd; i++) {
                if (src.charAt(i) == '\n') newlines++;
            }
        }
        if (newlines >= 1) sawSourceNewline = true;
        if (newlines >= 2) {
            pendingBlankLines = Math.max(pendingBlankLines, 1);
        }
    }

    /**
     * Formats a match expression. Its children are visited in order, as for
     * any other node, with the comments before them; what this method adds
     * is the comma after each arm, which follows rustfmt rather than the
     * source:
     * <ul>
     *   <li>an arm whose body is a block, {@code { ... }} or
     *       {@code 'label: { ... }}, has no comma: one in the source is
     *       dropped (any comment before it is kept);</li>
     *   <li>every other arm has a comma, the last arm included: when the
     *       source has none, one is added right after the body, before any
     *       comment that follows. (Rust lets the last arm leave its comma
     *       out, and any arm whose body ends with a block, such as
     *       {@code loop { ... }}, {@code unsafe { ... }} or a nested
     *       {@code match}.)</li>
     * </ul>
     * <p>An arm's comma, from the source or added, starts a new line (see
     * {@link #emitToken} and {@link #emitArmComma}), so each arm is on a
     * line of its own.
     *
     * <p>The structure is read from the parse tree: the MatchExpression's
     * children are the {@code match} keyword, the scrutinee, {@code {}, any
     * inner attributes, then for each arm its pattern (a MatchArm node when
     * the arm has attributes or a guard), {@code =>}, the body and the
     * optional {@code ,}; then {@code }}. The child after a {@code =>} token
     * is therefore an arm's body.
     */
    void visit(MatchExpression match) {
        List<Node> children = match.children(visitUnparsedTokens);
        boolean nextIsBody = false;
        // The source comma after a block body, to be skipped when reached.
        Node commaToDrop = null;
        for (int i = 0; i < children.size(); i++) {
            Node child = children.get(i);
            if (child == commaToDrop) {
                commaToDrop = null;
                continue;
            }
            visit(child);
            // A comment does not change where we are in the arm.
            if (child.isUnparsed()) continue;
            if (nextIsBody) {
                nextIsBody = false;
                Node comma = armCommaAfter(children, i + 1);
                if (isBlockBody(child)) {
                    commaToDrop = comma;
                } else if (comma == null) {
                    emitArmComma();
                }
            } else if (isTokenOfType(child, RIGHT_ARROW2)) {
                nextIsBody = true;
            }
        }
    }

    /**
     * @return the comma that follows an arm's body in a MatchExpression's
     *         children, starting the search at {@code from} and skipping
     *         comments; null when the next parsed child is not a comma (the
     *         arm has none in the source)
     */
    private static Node armCommaAfter(List<Node> children, int from) {
        for (int i = from; i < children.size(); i++) {
            Node child = children.get(i);
            if (child.isUnparsed()) continue;
            return isTokenOfType(child, COMMA) ? child : null;
        }
        return null;
    }

    /**
     * Test whether a match arm's body is a block that rustfmt writes without
     * a comma after it: a plain block, or a labeled one ({@code 'a: {...}}).
     * Every other body takes a comma, including {@code unsafe}, {@code async}
     * and {@code const} blocks and the block-like {@code if}, {@code match}
     * and loop expressions (rustfmt's {@code arm_comma} makes the same
     * choice). A labeled block parses as a LabeledBlock that holds a
     * LoopLabel and a BlockExpression; loops, labeled or not, also parse as
     * LabeledBlock, but hold a loop expression instead.
     */
    private static boolean isBlockBody(Node body) {
        if (body instanceof BlockExpression) return true;
        return body instanceof LabeledBlock && body.size() == 2
                && body.get(0) instanceof LoopLabel
                && body.get(1) instanceof BlockExpression;
    }

    /** @return true if {@code node} is a token of the given type */
    private static boolean isTokenOfType(Node node, TokenType type) {
        return node instanceof RustToken && ((RustToken) node).getType() == type;
    }

    // ---------------------------------------------------------------------
    // Emission helpers

    /**
     * Emit a real (non-comment, non-whitespace) token, applying the spacing
     * and indentation rules.
     */
    private void emitToken(RustToken tok, TokenType t, String text) {
        boolean isClose = (t == RBRACE);
        boolean inlineBrace = (t == LBRACE || t == RBRACE) && isInlineBrace(tok);

        // Dedent before a closing brace so the brace itself lines up with
        // the enclosing block - but only for "real" blocks. Inline braces
        // (such as a use tree's '{...}') never changed the indentation.
        if (isClose && !inlineBrace) {
            currentIndentation = Math.max(0, currentIndentation - indentAmount);
            // A comment before this '}' ended its line, and newLine()
            // indented the next line at once, at the block's inner level:
            // put that line at the outer level that the '}' belongs to.
            if (atLineStart) reindentCurrentLine();
        }

        // Empty-block fast path: '{' immediately followed by '}' stays on
        // one line with no inner newline or indent change. A block comment
        // between them clears justOpenedBrace: that block is not empty, and
        // its '}' must not join the comment's line. A line comment between
        // them ends its line, so the '}' after it is at the start of a line
        // already (re-indented above), and this path leaves it there.
        if (isClose && justOpenedBrace) {
            justOpenedBrace = false;
            wantNewlineNext = false;
            pendingBlankLines = 0;
            sawSourceNewline = false;
            buffer.append(text);
            atLineStart = false;
            prev = t;
            prevTok = tok;
            return;
        }
        justOpenedBrace = false;

        // A '}' followed by certain trailing punctuation (e.g., ';' to end
        // a struct literal, ',' inside an argument list, or 'else') stays
        // on the same line. The decision lives in needsNewlineBefore().
        boolean newlineBefore = needsNewlineBefore(t, tok);
        boolean spaceBefore = !newlineBefore && needsSpaceBefore(t, tok);

        // A list's trailing comma goes when its closing delimiter follows on
        // the same line: the source may have laid the list out one item per
        // line, with a trailing comma, and this formatter joins it. rustfmt
        // writes a trailing comma only after the last item of a list laid
        // out vertically; if the joined line is too long, wrapLongLines()
        // lays the list out vertically again and adds the comma back. The
        // spacing decided above does not depend on the comma: none of these
        // closing delimiters takes a space before it.
        if (!newlineBefore && prev == COMMA && endsWithComma()
                && isDroppableTrailingComma(prevTok, tok)) {
            buffer.setLength(buffer.length() - 1);
        }

        if (newlineBefore) {
            newLine();
        } else if (spaceBefore && !atLineStart) {
            buffer.append(' ');
        }

        // Pending blank lines only take effect when at line start, so we
        // don't accidentally tear apart an expression.
        if (atLineStart) emitPendingBlankLines();

        buffer.append(text);
        atLineStart = false;
        wantNewlineNext = false;
        sawSourceNewline = false;

        // Update post-emission state.
        if (t == LBRACE) {
            if (inlineBrace) {
                // Inline brace (e.g., a use tree {Foo, Bar}): no indent
                // change and no forced newline. The next token sits
                // beside the '{'.
                justOpenedBrace = false;
            } else {
                currentIndentation += indentAmount;
                wantNewlineNext = true;
                justOpenedBrace = true;
            }
        } else if (t == SEMICOLON) {
            wantNewlineNext = true;
        } else if (t == RBRACE) {
            // After a closing brace, the next item generally starts on its
            // own line. Whether that happens is decided by the next
            // token's needsNewlineBefore() check (which is overridden for
            // certain stitching tokens).
            wantNewlineNext = true;
        } else if (t == BIT_OR && isClosureBar(tok)) {
            // Toggle in/out of a closure's parameter bars. The
            // needsSpaceBefore() rule for BIT_OR consults this state so
            // that we get "no space after opening |" but "space after
            // closing |".
            inClosureBars = !inClosureBars;
        } else if (t == RBRACKET && isAttributeClose(tok)) {
            // After the ']' that closes an outer/inner attribute, force a
            // newline so the attribute sits on its own line above the
            // item it decorates - e.g.,
            //   #[derive(Clone)]
            //   struct Foo { ... }
            wantNewlineNext = true;
        } else if (t == COMMA && (isItemListComma(tok) || isMatchArmComma(tok))) {
            // Commas separating "definition-list" items (struct fields,
            // enum variants, tuple-struct fields) always introduce a new
            // line so each item gets its own. This produces the Rust
            // Style Guide's preferred layout for type definitions even
            // when the source happened to fit on one line. The comma that
            // ends a match arm does the same, so that each arm is on a
            // line of its own, as the Style Guide and rustfmt have it.
            wantNewlineNext = true;
        }

        prev = t;
        prevTok = tok;
    }

    /**
     * Emit the comma that ends a match arm whose body is not a block and
     * that has no comma in the source: the last arm, or an arm whose body
     * ends with a block, such as a loop. It goes right after the body, and
     * like an arm comma from the source (see
     * {@link #emitToken}) it starts a new line. There is no token for it,
     * so {@link #prevTok} stays the body's last token, which is where the
     * next gap in the source starts too.
     */
    private void emitArmComma() {
        buffer.append(',');
        atLineStart = false;
        justOpenedBrace = false;
        sawSourceNewline = false;
        wantNewlineNext = true;
        prev = COMMA;
    }

    /**
     * Test whether a comma that is about to be followed by {@code closer},
     * on the same line, is a trailing comma that rustfmt drops. It is when
     * {@code closer} closes a list and the comma belongs to one of the lists
     * below, which mean the same with and without a trailing comma:
     * <ul>
     *   <li>call and method-call arguments, function parameters, the
     *       parameters of a function-pointer type and of {@code Fn(..)}
     *       sugar, tuple-struct and slice patterns, and array
     *       expressions;</li>
     *   <li>a use group ({@code use a::{b, c}}), generic parameters and
     *       arguments, and closure parameters;</li>
     *   <li>tuples, tuple types and tuple patterns with two or more
     *       elements. A one-element tuple needs its comma: {@code (a,)} is
     *       a tuple, {@code (a)} is just {@code a}.</li>
     * </ul>
     * Other commas are kept: in particular those inside a macro invocation's
     * arguments, which the parser keeps as a token tree (their parent is a
     * DelimTokenTree) and whose meaning only the macro knows.
     */
    private boolean isDroppableTrailingComma(RustToken comma, RustToken closer) {
        if (comma == null || !closesList(closer)) return false;
        Node list = comma.getParent();
        if (list instanceof CallParams || list instanceof FunctionParameters
                || list instanceof MaybeNamedFunctionParameters
                || list instanceof TypePathFn || list instanceof TupleStructPattern
                || list instanceof SlicePattern || list instanceof ArrayExpression
                || list instanceof UseTree || list instanceof GenericArgs
                || list instanceof GenericParams || list instanceof ClosureParameters) {
            return true;
        }
        if (list instanceof ParentheticalExpression || list instanceof TupleType
                || list instanceof TuplePattern) {
            // The trailing comma is one of the list's commas: two or more
            // commas mean two or more elements.
            return countChildTokens(list, COMMA) >= 2;
        }
        return false;
    }

    /**
     * Test whether {@code tok} closes a list whose trailing comma
     * {@link #isDroppableTrailingComma} may drop: {@code )}, {@code ]}, the
     * {@code }} of a use group, the {@code >} of generics, or the second
     * {@code |} of closure parameters (inClosureBars is still true when it
     * is emitted).
     */
    private boolean closesList(RustToken tok) {
        TokenType t = tok.getType();
        return t == RPAREN || t == RBRACKET
                || (t == RBRACE && isInlineBrace(tok))
                || (t == GT && isGenericDelimiter(tok))
                || (t == BIT_OR && isClosureBar(tok) && inClosureBars);
    }

    /** @return the number of {@code node}'s children that are tokens of the given type */
    private static int countChildTokens(Node node, TokenType type) {
        int n = 0;
        for (int i = 0; i < node.size(); i++) {
            if (isTokenOfType(node.get(i), type)) n++;
        }
        return n;
    }

    /** @return true if the last character written is a comma */
    private boolean endsWithComma() {
        int n = buffer.length();
        return n > 0 && buffer.charAt(n - 1) == ',';
    }

    /**
     * Decide whether a newline should precede the current token.
     */
    private boolean needsNewlineBefore(TokenType cur, RustToken tok) {
        if (prev == null) return false; // very first token
        if (atLineStart) return false;  // already on a fresh line

        // A closing brace usually goes on its own line - except for an
        // inline brace (e.g., use-tree '{...}') which is kept on a
        // single line. The empty-block case is handled before this
        // method is called.
        if (cur == RBRACE) return !isInlineBrace(tok);

        // Code that the source put on a line after a block comment that has
        // a line of its own starts a new line too, as rustfmt has it. It
        // once joined the comment's line whenever nothing before the comment
        // had asked for a new line: after a line comment, or at the start of
        // a file, as in `/* License */ fn main() {}`. Only a line break of
        // the source is kept this way: code that the source put on the
        // comment's own line stays there, and so does code after a block
        // comment that follows other code on its line, as in
        // `f(a, /* c */ b)`.
        if (prev == MULTILINE_COMMENT && blockCommentOnOwnLine && sawSourceNewline) {
            return true;
        }

        // Tokens that "stitch" onto a prior '}' (keep them on the same line):
        // ';', ',', ')', ']', '.', '?', 'else', and '=>'. A '=>' after a '}'
        // follows a match arm's struct pattern, as in `Foo { a, b } => a`
        // (or a brace-delimited matcher of a macro_rules! rule), and
        // rustfmt keeps it on the pattern's line.
        if (prev == RBRACE) {
            if (cur == SEMICOLON || cur == COMMA || cur == RPAREN
                    || cur == RBRACKET || cur == DOT || cur == HOOK
                    || cur == DOT_DOT || cur == DOT_DOT_EQUALS
                    || cur == ELSE || cur == RIGHT_ARROW2) {
                return false;
            }
            return true;
        }

        return wantNewlineNext;
    }

    /**
     * Decide whether a single space should precede the current token. This
     * runs AFTER {@link #needsNewlineBefore(TokenType, RustToken)}; if a
     * newline is emitted, leading indentation replaces any space.
     */
    private boolean needsSpaceBefore(TokenType cur, RustToken tok) {
        if (prev == null) return false;
        if (atLineStart) return false;

        // Hard rules: no space before these tokens, regardless of what came
        // before.
        if (NO_SPACE_BEFORE.contains(cur)) {
            return false;
        }

        // '<' or '>' acting as a generic delimiter: no surrounding space.
        if (cur == LT && isGenericDelimiter(tok)) return false;
        if (cur == GT && isGenericDelimiter(tok)) return false;

        // '|' acting as a closure parameter delimiter: no space *before*
        // a closing '|' (we're still inside the bars) but normal rules
        // apply for the opening '|' itself.
        if (cur == BIT_OR && isClosureBar(tok) && inClosureBars) return false;

        // Hard rules: no space after these tokens, regardless of what comes
        // next.
        if (NO_SPACE_AFTER.contains(prev)) return false;

        // No space directly inside an inline brace (use trees): the
        // opening '{' abuts its first item, the closing '}' abuts the
        // last.
        if (prev == LBRACE && isInlineBrace(prevTok)) return false;
        if (cur == RBRACE && isInlineBrace(tok)) return false;

        // Closure bar previously emitted: behavior depends on whether
        // we're inside the bars (just emitted opening '|', body's first
        // token follows: no space) or outside (just emitted closing '|',
        // closure body follows: space).
        if (prev == BIT_OR && isClosureBar(prevTok)) {
            return !inClosureBars;
        }

        // Lifetime apostrophe-style tokens are atomic ('a, 'static, '_).
        // The lexer never emits a stray ' so no rule needed here.

        // Ambiguous '&', '*', '-', '&&': unary if their AST parent says so.
        // No space after a unary prefix operator.
        if (prev == BIT_AND || prev == STAR || prev == MINUS || prev == SC_AND) {
            if (isUnaryUse(prevTok)) return false;
        }

        // '<' previously emitted as a generic opener: no space after.
        if (prev == LT && isGenericDelimiter(prevTok)) return false;

        // '!' after an identifier is a macro indicator (foo!): no space.
        if (cur == EXCLAM && (prev == ID || prev == RAW_IDENTIFIER)) return false;

        // '(' or '[' immediately after identifier-like: function call /
        // indexing / tuple-struct construction - no space.
        if ((cur == LPAREN || cur == LBRACKET) && IDENT_LIKE.contains(prev)) {
            return false;
        }

        // '<' opening a generic after an identifier-like or '::': no space.
        if (cur == LT && isGenericDelimiter(tok)) {
            if (IDENT_LIKE.contains(prev) || prev == DOUBLE_COLON) return false;
        }

        // '<' after a turbofish '::' (e.g., foo::<T>()): no space (already
        // covered by NO_SPACE_AFTER for DOUBLE_COLON, but explicit here).
        if (cur == LT && prev == DOUBLE_COLON) return false;

        // After '}' we want a single space before continuation tokens that
        // stayed on the same line via the needsNewlineBefore() exception
        // (e.g., 'else'). The punctuation cases were already filtered out
        // by the NO_SPACE_BEFORE set above.
        if (prev == RBRACE) {
            return true;
        }

        // Default: insert a space between any two tokens.
        return true;
    }

    /**
     * Test whether a {@code &}, {@code *}, {@code -}, or {@code &&} token
     * acts as a unary prefix operator. We check the AST parent's class
     * name, which is set by the grammar.
     */
    private boolean isUnaryUse(RustToken tok) {
        if (tok == null) return false;
        Node parent = tok.getParent();
        if (parent == null) return false;
        return UNARY_PARENT_NAMES.contains(parent.getClass().getSimpleName());
    }

    /**
     * Test whether a {@code <} or {@code >} token is a generic-argument or
     * generic-parameter delimiter (rather than a comparison operator).
     */
    private boolean isGenericDelimiter(RustToken tok) {
        if (tok == null) return false;
        Node parent = tok.getParent();
        if (parent == null) return false;
        return GENERIC_PARENT_NAMES.contains(parent.getClass().getSimpleName());
    }

    /**
     * Test whether a {@code |} token is a closure parameter delimiter
     * (rather than a bit-or operator).
     */
    private boolean isClosureBar(RustToken tok) {
        if (tok == null) return false;
        Node parent = tok.getParent();
        if (parent == null) return false;
        return CLOSURE_PARENT_NAMES.contains(parent.getClass().getSimpleName());
    }

    /**
     * Test whether a brace token belongs to a construct that should be
     * formatted inline (no newline / indent change on '{' and no newline
     * before '}'). Currently this is just use-tree groups, which the
     * Rust Style Guide says should stay on a single line whenever they
     * fit.
     */
    private boolean isInlineBrace(RustToken tok) {
        if (tok == null) return false;
        Node parent = tok.getParent();
        if (parent == null) return false;
        return "UseTree".equals(parent.getClass().getSimpleName());
    }

    /**
     * Test whether a {@code ,} token separates items in a type-definition
     * list (struct/union fields, enum variants, tuple-struct fields).
     * Such items render one per line even when the original source put
     * them on a single line - the Rust Style Guide's recommendation.
     */
    private boolean isItemListComma(RustToken tok) {
        if (tok == null) return false;
        Node parent = tok.getParent();
        if (parent == null) return false;
        String name = parent.getClass().getSimpleName();
        return "StructFields".equals(name) || "EnumItems".equals(name)
                || "TupleFields".equals(name);
    }

    /**
     * Test whether a {@code ,} token ends a match arm. The commas between
     * arms are children of the MatchExpression itself; the commas inside a
     * pattern or a body belong to nodes below it (or, inside a macro
     * invocation, to its DelimTokenTree).
     */
    private boolean isMatchArmComma(RustToken tok) {
        return tok != null && tok.getParent() instanceof MatchExpression;
    }

    /**
     * Test whether a {@code ]} token closes an outer or inner attribute
     * (e.g., the {@code ]} in {@code #[derive(Clone)]}).
     */
    private boolean isAttributeClose(RustToken tok) {
        if (tok == null) return false;
        Node parent = tok.getParent();
        if (parent == null) return false;
        String name = parent.getClass().getSimpleName();
        return "OuterAttribute".equals(name) || "InnerAttribute".equals(name);
    }

    // ---------------------------------------------------------------------
    // Comment handling

    /**
     * Emit a line comment ({@code //...}). A line comment that the source
     * placed on its own line keeps that placement; one that trailed code
     * on the same line keeps that placement too, as rustfmt has it, even
     * where the code would start a new line next (after a {@code ;}, a
     * {@code }}, an attribute's {@code ]} or a comma that ends an item or a
     * match arm). The exception, also rustfmt's, is a comment right after
     * the {@code {} that opens a block: it moves to the block's first line.
     */
    private void emitLineComment(String text) {
        // The lexer's LINE_COMMENT includes the terminating newline, which
        // newLine() below writes instead.
        String stripped = text.replaceAll("\\s+$", "");

        // Decide own-line vs trailing position.
        boolean ownLine = atLineStart || sawSourceNewline || afterBlockOpening();
        if (!atLineStart && ownLine) {
            newLine();
        } else if (!atLineStart) {
            // Trailing comment: separate by a single space.
            if (!endsWithSpace()) buffer.append(' ');
        }

        if (atLineStart) emitPendingBlankLines();

        buffer.append(stripped);
        newLine();
        wantNewlineNext = false;
        sawSourceNewline = false;
        prev = LINE_COMMENT;
        // prevTok intentionally NOT updated: spacing decisions about
        // ambiguous operators look at the *last code* token, not the
        // comment.
    }

    /**
     * Emit a block (/* ... *\/) comment. Multi-line comments preserve their
     * internal layout but are re-indented so each line aligns with the
     * surrounding code. A one-line block comment keeps its position, on a
     * line of its own or after code, as {@link #emitLineComment} does. When
     * it starts its line, code that the source put on a later line starts a
     * new line too (see {@link #blockCommentOnOwnLine}).
     */
    private void emitBlockComment(String text) {
        boolean multiLine = text.contains("\n");
        // A block with a comment in it is not empty.
        justOpenedBrace = false;
        if (multiLine) {
            // Always put a multi-line block comment on its own line.
            if (!atLineStart) newLine();
            emitPendingBlankLines();
            String[] lines = text.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                if (i == 0) {
                    buffer.append(line);
                } else {
                    newLine();
                    // Preserve the comment's relative indentation by
                    // trimming the source's leading whitespace and
                    // re-indenting from currentIndentation.
                    String trimmedLeft = line.replaceFirst("^\\s*", "");
                    if (!trimmedLeft.isEmpty()) buffer.append(trimmedLeft);
                }
            }
            newLine();
            wantNewlineNext = false;
            sawSourceNewline = false;
            prev = MULTILINE_COMMENT;
        } else {
            // Inline /* ... */: surround with a space if not at line start.
            boolean ownLine = sawSourceNewline || afterBlockOpening();
            if (!atLineStart && ownLine) {
                newLine();
            } else if (!atLineStart && !endsWithSpace()) {
                buffer.append(' ');
            }
            // On a line of its own, the comment gets the blank lines that
            // the source had before it (they were once written after it).
            if (atLineStart) emitPendingBlankLines();
            // Read by needsNewlineBefore for the code that follows.
            blockCommentOnOwnLine = atLineStart;
            buffer.append(text);
            atLineStart = false;
            sawSourceNewline = false;
            prev = MULTILINE_COMMENT;
        }
    }

    // ---------------------------------------------------------------------
    // Low-level output primitives

    private void newLine() {
        // Trim trailing spaces on the line we are about to leave so we
        // don't emit dangling whitespace.
        int len = buffer.length();
        int end = len;
        while (end > 0) {
            char c = buffer.charAt(end - 1);
            if (c == ' ' || c == '\t') {
                end--;
            } else {
                break;
            }
        }
        if (end != len) buffer.setLength(end);
        buffer.append(eol);
        indentLine();
        atLineStart = true;
    }

    private void indentLine() {
        for (int i = 0; i < currentIndentation; i++) buffer.append(' ');
    }

    /**
     * Remove the indentation of the current line, when nothing but
     * indentation has been written on it: the spaces after the last newline
     * (or at the very start). A line that holds anything else is left alone.
     */
    private void trimCurrentLineIndent() {
        int end = buffer.length();
        while (end > 0 && buffer.charAt(end - 1) == ' ') end--;
        if (end == 0 || buffer.charAt(end - 1) == '\n') {
            buffer.setLength(end);
        }
    }

    /**
     * At the start of a line, indent it again at {@link #currentIndentation},
     * which has changed since newLine() indented it.
     */
    private void reindentCurrentLine() {
        trimCurrentLineIndent();
        indentLine();
    }

    /**
     * At the start of a line, write the blank lines that the source had
     * before what comes next ({@link #pendingBlankLines}), if any. newLine()
     * has already indented the current line: that indentation is taken off
     * first, or the blank lines would hold its spaces, and the line after
     * the blank lines is indented instead.
     */
    private void emitPendingBlankLines() {
        if (pendingBlankLines <= 0) return;
        trimCurrentLineIndent();
        for (int i = 0; i < pendingBlankLines; i++) buffer.append(eol);
        indentLine();
        pendingBlankLines = 0;
    }

    /**
     * @return true right after the {@code {} that opens a block, before
     *         anything else in the block was written: emitToken() wants a
     *         newline after such a brace, but not after the inline brace of
     *         a use group
     */
    private boolean afterBlockOpening() {
        return prev == LBRACE && wantNewlineNext;
    }

    private boolean endsWithSpace() {
        int n = buffer.length();
        if (n == 0) return true;
        char c = buffer.charAt(n - 1);
        return c == ' ' || c == '\t' || c == '\n';
    }

    private int countNewlines(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\n') n++;
        }
        return n;
    }

    // ---------------------------------------------------------------------
    // Line wrapping (post-processing)

    /**
     * Recommended maximum line width per the Rust Style Guide. Lines that
     * exceed this width are post-processed to break at the outermost
     * bracketed group containing commas.
     */
    private static final int MAX_LINE_WIDTH = 100;

    /**
     * Indentation used when breaking a long line. Matches {@link #indentAmount}.
     */
    private static final int WRAP_INDENT = 4;

    /**
     * Maximum number of recursive wrap passes per line. Prevents pathological
     * inputs from running away.
     */
    private static final int WRAP_RECURSION_LIMIT = 8;

    /**
     * Reformat the buffer's contents so that any line longer than
     * {@link #MAX_LINE_WIDTH} is broken at the outermost bracketed group
     * (with top-level commas) on that line. The output is multi-line, with
     * the inner items at {@code outer-indent + 4} spaces, the trailing
     * close bracket back at {@code outer-indent}.
     *
     * <p>Strings and char literals are tracked so that brackets and commas
     * inside them are NOT considered "top level". Line comments
     * ({@code //...}) and block comments ({@code /*...*\/}) are similarly
     * skipped over so their contents aren't accidentally treated as
     * structural tokens.
     */
    private String wrapLongLines(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        while (i <= text.length()) {
            int lineEnd = text.indexOf('\n', i);
            if (lineEnd < 0) lineEnd = text.length();
            String line = text.substring(i, lineEnd);
            out.append(wrapLine(line, WRAP_RECURSION_LIMIT));
            if (lineEnd < text.length()) out.append('\n');
            i = lineEnd + 1;
            if (lineEnd == text.length()) break;
        }
        return out.toString();
    }

    /**
     * Wrap a single line if needed, recursively wrapping the result. Returns
     * the original line if it fits or no suitable break point is found.
     */
    private String wrapLine(String line, int depth) {
        if (depth <= 0 || line.length() <= MAX_LINE_WIDTH) return line;

        // Leading indentation.
        int lead = 0;
        while (lead < line.length() && line.charAt(lead) == ' ') lead++;
        String leadStr = line.substring(0, lead);

        // Find the outermost wrappable bracket group: the first '{', '[' or
        // '(' whose matching close is later on this line and that contains
        // at least one top-level comma. Skip brackets inside string/char
        // literals or comments.
        int openPos = findOuterOpenBracket(line, lead);
        if (openPos < 0) {
            // No openable bracket on this line. This commonly happens to a
            // "continuation" line of an already-broken multi-line group,
            // e.g. the field list inside a struct literal where '{' is on
            // the previous line. If the line has top-level commas, break
            // at each so every item appears on its own line.
            return wrapAtTopLevelCommas(line, leadStr, depth);
        }

        char open = line.charAt(openPos);
        char close;
        switch (open) {
            case '[': close = ']'; break;
            case '(': close = ')'; break;
            case '{': close = '}'; break;
            default: return line;
        }
        int closePos = findMatchingClose(line, openPos, open, close);
        if (closePos < 0) return line;

        // Split inner content by top-level commas.
        java.util.List<Integer> commaPositions = findTopLevelCommas(line, openPos + 1, closePos);
        if (commaPositions.isEmpty()) return line;

        String innerIndent = leadStr;
        for (int k = 0; k < WRAP_INDENT; k++) innerIndent += ' ';

        // The bit before the open bracket (inclusive of the bracket).
        String prefix = line.substring(0, openPos + 1);
        // The bit after the close bracket (inclusive of it).
        String suffix = line.substring(closePos);

        // Build the broken-out form. Each item on its own line, each with
        // a trailing comma (per the Rust Style Guide's rule for items
        // formatted across multiple lines).
        StringBuilder b = new StringBuilder();
        b.append(prefix).append('\n');
        int itemStart = openPos + 1;
        for (int commaIdx = 0; commaIdx <= commaPositions.size(); commaIdx++) {
            int itemEnd = commaIdx < commaPositions.size() ? commaPositions.get(commaIdx) : closePos;
            String item = line.substring(itemStart, itemEnd).trim();
            if (!item.isEmpty()) {
                b.append(innerIndent).append(item).append(',').append('\n');
            }
            itemStart = itemEnd + 1;
        }
        b.append(leadStr).append(suffix);

        // Recurse over the result to break any remaining long lines.
        String wrapped = b.toString();
        StringBuilder out = new StringBuilder();
        int p = 0;
        while (p <= wrapped.length()) {
            int e = wrapped.indexOf('\n', p);
            if (e < 0) e = wrapped.length();
            out.append(wrapLine(wrapped.substring(p, e), depth - 1));
            if (e < wrapped.length()) out.append('\n');
            p = e + 1;
            if (e == wrapped.length()) break;
        }
        return out.toString();
    }

    /**
     * Break {@code line} at every top-level comma. Each segment after the
     * first is re-indented to {@code leadStr} (the original line's indent).
     * Used for continuation lines that already sit inside an open
     * bracket whose opener is on a previous line.
     */
    private String wrapAtTopLevelCommas(String line, String leadStr, int depth) {
        java.util.List<Integer> commas = findTopLevelCommas(line, leadStr.length(), line.length());
        if (commas.isEmpty()) return line;

        StringBuilder b = new StringBuilder();
        int start = 0;
        for (int i = 0; i <= commas.size(); i++) {
            int end = i < commas.size() ? commas.get(i) + 1 : line.length();
            String segment = line.substring(start, end);
            if (i == 0) {
                b.append(segment);
            } else {
                // Trim leading whitespace from continuation segments and
                // re-indent to the original line's indent. Skip segments
                // that are pure whitespace - these typically arise from a
                // trailing comma whose post-comma "item" is empty.
                int trim = 0;
                while (trim < segment.length() && segment.charAt(trim) == ' ') trim++;
                String trimmed = segment.substring(trim);
                if (trimmed.isEmpty()) continue;
                b.append('\n').append(leadStr).append(trimmed);
            }
            start = end;
        }
        // If the original line did not have a trailing comma, the final
        // segment (e.g., "last_item") was appended without one. The Rust
        // Style Guide asks for a trailing comma on multi-line lists, so
        // add one when the result's final non-blank line does not yet
        // end in a comma. This is a no-op when there's already a
        // trailing comma in the source.
        appendTrailingCommaIfMissing(b);
        String wrapped = b.toString();
        // Recurse over the result.
        String[] lines = wrapped.split("\n", -1);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            out.append(wrapLine(lines[i], depth - 1));
            if (i < lines.length - 1) out.append('\n');
        }
        return out.toString();
    }

    /**
     * Helper for the comma-fallback wrap. Inspects the StringBuilder's
     * final non-empty line and, if it doesn't already end in a comma,
     * appends one. Used to add a trailing comma to the last item of a
     * multi-line list that didn't have one in the source.
     */
    private void appendTrailingCommaIfMissing(StringBuilder b) {
        int n = b.length();
        // Walk back over trailing whitespace.
        int i = n - 1;
        while (i >= 0 && (b.charAt(i) == ' ' || b.charAt(i) == '\t')) i--;
        if (i < 0) return;
        // If the final non-whitespace character is already a comma, or
        // is a bracket that doesn't take a trailing comma, leave the
        // builder alone.
        char c = b.charAt(i);
        if (c == ',' || c == '{' || c == '[' || c == '(' || c == '\n') return;
        // Insert a ',' right after the last non-whitespace character.
        b.insert(i + 1, ',');
    }

    /**
     * Find the position of the outermost (top-level) opening bracket on the
     * line that has a matching close on the same line AND contains at
     * least one top-level comma. Returns -1 if none.
     *
     * <p>"Outermost" here means the first such bracket at depth 0 (counting
     * from the start of the line, ignoring contents of strings/comments).
     */
    private int findOuterOpenBracket(String line, int from) {
        int n = line.length();
        for (int i = from; i < n; i++) {
            char c = line.charAt(i);
            // Skip strings and char literals.
            if (c == '"' || c == '\'') {
                int end = skipStringLiteral(line, i);
                if (end < 0) return -1; // Unterminated string; can't safely wrap.
                i = end;
                continue;
            }
            // Skip line comments and block comments.
            if (c == '/' && i + 1 < n) {
                char d = line.charAt(i + 1);
                if (d == '/') return -1; // No structure after a line comment.
                if (d == '*') {
                    int end = line.indexOf("*/", i + 2);
                    if (end < 0) return -1;
                    i = end + 1;
                    continue;
                }
            }
            if (c == '[' || c == '(' || c == '{') {
                char close;
                switch (c) {
                    case '[': close = ']'; break;
                    case '(': close = ')'; break;
                    default: close = '}'; break;
                }
                int matchEnd = findMatchingClose(line, i, c, close);
                if (matchEnd > 0 && !findTopLevelCommas(line, i + 1, matchEnd).isEmpty()) {
                    return i;
                }
                // Otherwise: this bracket doesn't help. Continue searching
                // *after* its close (if found) so we don't return a
                // nested one.
                if (matchEnd > 0) {
                    i = matchEnd;
                }
            }
        }
        return -1;
    }

    /**
     * Find the position of the bracket that closes the bracket at
     * {@code openPos} on the same line. Returns -1 if not found on this
     * line. Skips strings, char literals, and comments.
     */
    private int findMatchingClose(String line, int openPos, char open, char close) {
        int depth = 0;
        int n = line.length();
        for (int i = openPos; i < n; i++) {
            char c = line.charAt(i);
            if (c == '"' || c == '\'') {
                int end = skipStringLiteral(line, i);
                if (end < 0) return -1;
                i = end;
                continue;
            }
            if (c == '/' && i + 1 < n) {
                char d = line.charAt(i + 1);
                if (d == '/') return -1;
                if (d == '*') {
                    int end = line.indexOf("*/", i + 2);
                    if (end < 0) return -1;
                    i = end + 1;
                    continue;
                }
            }
            if (c == open) depth++;
            else if (c == close) {
                depth--;
                if (depth == 0) return i;
            } else if (c == '(' || c == '[' || c == '{') {
                // Nested different bracket: track only the matching kind by
                // recursing. To keep this simple, just walk through the
                // nested group.
                char inOpen = c;
                char inClose;
                switch (inOpen) {
                    case '[': inClose = ']'; break;
                    case '(': inClose = ')'; break;
                    default: inClose = '}'; break;
                }
                int nestedEnd = findMatchingClose(line, i, inOpen, inClose);
                if (nestedEnd < 0) return -1;
                i = nestedEnd;
            }
        }
        return -1;
    }

    /**
     * Within {@code line[from..to)}, return the byte positions of commas at
     * depth 0 (i.e., not inside any nested bracket / string / comment).
     */
    private java.util.List<Integer> findTopLevelCommas(String line, int from, int to) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        int depth = 0;
        for (int i = from; i < to; i++) {
            char c = line.charAt(i);
            if (c == '"' || c == '\'') {
                int end = skipStringLiteral(line, i);
                if (end < 0 || end >= to) return out;
                i = end;
                continue;
            }
            if (c == '/' && i + 1 < to) {
                char d = line.charAt(i + 1);
                if (d == '/') return out;
                if (d == '*') {
                    int end = line.indexOf("*/", i + 2);
                    if (end < 0 || end >= to) return out;
                    i = end + 1;
                    continue;
                }
            }
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == ',' && depth == 0) out.add(i);
        }
        return out;
    }

    /**
     * Given that {@code line.charAt(start)} is a {@code "} or {@code '},
     * return the position of the matching closing quote, accounting for
     * backslash escapes. Returns -1 if the literal is unterminated on this
     * line.
     */
    private int skipStringLiteral(String line, int start) {
        char quote = line.charAt(start);
        int n = line.length();
        // Rust raw strings (r"...", r#"..."#) are not handled here; if we
        // see an r"..." we still treat it as a normal string for the
        // purpose of skipping, which is correct as long as there are no
        // escaped quotes inside. This is a fallback; precise handling can
        // be added if needed.
        for (int i = start + 1; i < n; i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < n) {
                i++;
                continue;
            }
            if (c == quote) return i;
        }
        return -1;
    }

    // ---------------------------------------------------------------------
    // Public entry points

    /**
     * Formats a parsed Rust tree and returns the formatted source code.
     *
     * <p>The usual argument is the {@link Crate} that
     * {@link CongoCCParser#parseRustFile(String, CharSequence)} returns,
     * which formats the whole file:</p>
     * <pre>{@code
     *   Crate crate = CongoCCParser.parseRustFile("demo.rs", source);
     *   String formatted = new RustFormatter().format(crate);
     * }</pre>
     * <p>Any other node of a Rust parse tree formats just its part of the
     * source, starting at indentation 0, with the comments that come before
     * its first token. Parse errors happen before this method is called:
     * the parser throws {@link org.congocc.parser.ParseException}.</p>
     *
     * <p>The result has {@code \n} line ends and ends with exactly one
     * newline; a tree with no tokens gives {@code "\n"}, as rustfmt gives
     * for an empty file. Lines longer than the Style Guide's maximum of 100
     * characters are broken at the outermost bracket group that holds
     * commas, where there is one.</p>
     *
     * <p>Each call starts afresh, so an instance can format any number of
     * trees, one after the other (not at the same time: an instance is not
     * thread-safe).</p>
     *
     * @param node the root of the tree to format: a node, or a token, of a
     *             tree that the Rust parser built; not null
     * @return the formatted code
     * @throws IllegalArgumentException if {@code node} is null, or is not
     *         part of a tree that the Rust parser built (it would format to
     *         nothing, since only the Rust parser's tokens are written)
     */
    public String format(Node node) {
        if (node == null) {
            throw new IllegalArgumentException(
                    "RustFormatter.format(Node) was given null instead of a Rust parse tree. "
                    + "Pass the root of the tree to format, such as the Crate that "
                    + "CongoCCParser.parseRustFile(name, source) returns.");
        }
        Object tokenSource = node.getTokenSource();
        if (!(tokenSource instanceof RustLexer)) {
            throw new IllegalArgumentException(
                    "RustFormatter.format(Node) was given a " + node.getClass().getName()
                    + " whose token source is "
                    + (tokenSource == null ? "missing" : "a " + tokenSource.getClass().getName())
                    + ", not the Rust lexer: it formats only trees that the Rust parser built. "
                    + "Parse the source with CongoCCParser.parseRustFile(name, source) and pass "
                    + "the Crate it returns (or a node of that tree).");
        }
        reset();
        visit(node);
        // Post-process: wrap any line that exceeds the Style Guide's
        // recommended maximum width.
        return endWithOneNewline(wrapLongLines(buffer.toString()));
    }

    /**
     * Set every field of the output state back to its initial value, so that
     * {@link #format(Node)} can be called again on the same instance.
     */
    private void reset() {
        buffer.setLength(0);
        currentIndentation = 0;
        prev = null;
        prevTok = null;
        atLineStart = true;
        pendingBlankLines = 0;
        wantNewlineNext = false;
        sawSourceNewline = false;
        lastSourceEnd = -1;
        lastWasLineComment = false;
        blockCommentOnOwnLine = false;
        justOpenedBrace = false;
        inClosureBars = false;
    }

    /**
     * @return {@code text} with whatever whitespace it ends with replaced by
     *         one newline: the formatted text may end with a newline and the
     *         next line's indentation (written by newLine() after a trailing
     *         comment), with no newline at all (after the last token), or be
     *         empty. A well-formed text file ends with exactly one newline.
     */
    private String endWithOneNewline(String text) {
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) end--;
        return text.substring(0, end) + eol;
    }

    private static FileSystem fileSystem = FileSystems.getDefault();

    /**
     * Formats a Rust source file and prints the result on standard output.
     * With no argument, it prints how to use it.
     *
     * <pre>
     *   java -cp congocc.jar org.congocc.codegen.rust.RustFormatter file.rs
     * </pre>
     *
     * @param args the path of the file to format
     * @throws IOException if the file cannot be read
     * @throws org.congocc.parser.ParseException if the file is not valid
     *         Rust; its message gives the file, line and column of the error
     */
    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            System.out.println("Usage: java org.congocc.codegen.rust.RustFormatter <filename>");
            return;
        }
        formatFile(args[0]);
    }

    /**
     * Formats a Rust source file with {@link #format(Node)} and prints the
     * result on standard output.
     *
     * @param filename the path of the file to format
     * @throws IOException if the file cannot be read
     */
    static void formatFile(String filename) throws IOException {
        Path path = fileSystem.getPath(filename);
        Crate root = CongoCCParser.parseRustFile(path);
        System.out.print(new RustFormatter().format(root));
    }
}
