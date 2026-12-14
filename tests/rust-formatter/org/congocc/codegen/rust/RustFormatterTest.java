package org.congocc.codegen.rust;

import org.congocc.parser.CongoCCParser;
import org.congocc.parser.Node;
import org.congocc.parser.ParseException;
import org.congocc.parser.rust.RustToken;
import org.congocc.parser.rust.ast.Crate;
import org.congocc.parser.rust.ast.MatchExpression;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Tests of {@link RustFormatter}: golden files, unparseable input, its API and its
 * command line.
 *
 * <h2>Running the tests</h2>
 * <pre>
 *   ant test-rust-formatter -Drust.enabled=true
 * </pre>
 * <p>or, by hand, after {@code ant jar} (from the repository root):</p>
 * <pre>
 *   javac --release 17 -cp congocc.jar -d build/rust-formatter-tests/classes \
 *         tests/rust-formatter/org/congocc/codegen/rust/RustFormatterTest.java
 *   java -cp build/rust-formatter-tests/classes:congocc.jar org.congocc.codegen.rust.RustFormatterTest \
 *        [--repo DIR] [--work DIR] [--only TEXT]...
 * </pre>
 * <p>{@code --repo} is the repository root (default: the current directory);
 * {@code --work} is where the output of a failed golden-file test is written
 * (default: {@code build/rust-formatter-tests/actual}); {@code --only} runs only
 * the tests whose names contain the text (it can be given more than once). The
 * program prints one {@code PASS} or {@code FAIL} line per test, every failure with
 * what was expected, what was found and where, and exits with status 1 if a test
 * failed, 2 for a usage error.</p>
 *
 * <h2>What is tested</h2>
 * <ul>
 *   <li>{@code cases/NAME}: {@code tests/rust-formatter/cases/NAME.rs}, parsed and
 *       formatted, gives {@code NAME.expected}, character for character. Every
 *       expected file is what {@code rustfmt --edition 2024} gives for the input
 *       (checked when the case was written), so these tests also check that the
 *       formatter agrees with rustfmt where it is meant to.
 *       {@code cases/NAME/again}: formatting {@code NAME.expected} gives it back
 *       unchanged, as formatting formatted code should.</li>
 *   <li>{@code invalid/NAME}: {@code tests/rust-formatter/invalid/NAME.rs} is not
 *       valid Rust: parsing it throws {@link ParseException} whose message holds
 *       every line of {@code NAME.error} (the file, line and column of the error,
 *       what was found and what was expected). {@code invalid/NAME/command-line}:
 *       the command line reports the same error.</li>
 *   <li>{@code api/...} and {@code command-line/...}: {@link RustFormatter#format}
 *       and {@link RustFormatter#main}, called in this process.</li>
 * </ul>
 * <p>A case directory with no case in it, an input without its expected file and an
 * expected file without its input are failures too, so that a missing file cannot
 * make a test vanish unnoticed.</p>
 */
public final class RustFormatterTest {

    private final Path repo;
    private final Path work;
    private final List<String> only;
    private final List<String> failures = new ArrayList<>();
    private int passed;

    private RustFormatterTest(Path repo, Path work, List<String> only) {
        this.repo = repo;
        this.work = work;
        this.only = only;
    }

    public static void main(String[] args) throws IOException {
        Path repo = Path.of(".");
        Path work = null;
        List<String> only = new ArrayList<>();
        String usage = "Usage: java " + RustFormatterTest.class.getName()
            + " [--repo <repository root>] [--work <directory>] [--only <text>]...";
        for (int i = 0; i < args.length; i++) {
            // '-only' is accepted for '--only' (and so on), as RustCodegenTest does: an
            // Ant property can then pass it (an XML comment cannot contain '--').
            String option = args[i].startsWith("--") ? args[i] : "-" + args[i];
            if (!Set.of("--repo", "--work", "--only").contains(option)) {
                System.err.println("RustFormatterTest: unexpected argument '" + args[i] + "'.\n" + usage);
                System.exit(2);
            }
            if (i + 1 >= args.length) {
                System.err.println("RustFormatterTest: the option '" + args[i] + "' needs a value.\n" + usage);
                System.exit(2);
            }
            String value = args[++i];
            switch (option) {
                case "--repo" -> repo = Path.of(value);
                case "--work" -> work = Path.of(value);
                default -> only.add(value);
            }
        }
        repo = repo.toAbsolutePath().normalize();
        if (!Files.isDirectory(repo.resolve("tests/rust-formatter/cases"))) {
            System.err.println("RustFormatterTest: " + repo + " is not the root of the CongoCC repository "
                + "(it has no tests/rust-formatter/cases); run from the repository root or pass --repo.\n" + usage);
            System.exit(2);
        }
        work = (work == null ? repo.resolve("build/rust-formatter-tests/actual") : work).toAbsolutePath().normalize();

        RustFormatterTest test = new RustFormatterTest(repo, work, only);
        test.runAll();
        if (!only.isEmpty() && test.passed + test.failures.size() == 0) {
            // A mistyped --only would otherwise pass, having tested nothing.
            System.err.println("RustFormatterTest: no test name contains any of " + only
                + "; run without --only to see the names of the tests.\n" + usage);
            System.exit(2);
        }
        System.out.println(test.passed + " passed, " + test.failures.size() + " failed");
        for (String name : test.failures) {
            System.out.println("  FAILED: " + name);
        }
        System.exit(test.failures.isEmpty() ? 0 : 1);
    }

    private void runAll() throws IOException {
        Path cases = repo.resolve("tests/rust-formatter/cases");
        Path invalid = repo.resolve("tests/rust-formatter/invalid");
        goldenFileTests(cases);
        invalidInputTests(invalid);
        apiTests(cases);
        commandLineTests(cases);
    }

    // ------------------------------------------------------------------------
    // Golden files: cases/NAME.rs gives cases/NAME.expected

    private void goldenFileTests(Path dir) throws IOException {
        List<String> names = pairedNames(dir, ".rs", ".expected", "cases",
            "write the expected output there (for code that the formatter formats as rustfmt does, "
            + "rustfmt --edition 2024 --emit stdout < NAME.rs gives it)");
        for (String name : names) {
            Path input = dir.resolve(name + ".rs");
            Path expectedFile = dir.resolve(name + ".expected");
            test("cases/" + name, () -> {
                String expected = Files.readString(expectedFile, StandardCharsets.UTF_8);
                String actual = formatSource(name + ".rs", Files.readString(input, StandardCharsets.UTF_8));
                checkSameText(expected, actual, "cases/" + name, input, expectedFile);
            });
            test("cases/" + name + "/again", () -> {
                String expected = Files.readString(expectedFile, StandardCharsets.UTF_8);
                String actual = formatSource(name + ".expected", expected);
                checkSameText(expected, actual, "cases/" + name + "/again", expectedFile, expectedFile);
            });
        }
    }

    /**
     * Fail, with the first difference, unless {@code actual} is {@code expected}. The
     * output is also written to the work directory, for a closer look.
     */
    private void checkSameText(String expected, String actual, String testName, Path input, Path expectedFile)
            throws IOException {
        if (expected.equals(actual)) {
            return;
        }
        Path saved = work.resolve(testName.replace('/', '_') + ".actual");
        Files.createDirectories(saved.getParent());
        Files.writeString(saved, actual, StandardCharsets.UTF_8);
        fail("formatting " + repo.relativize(input) + " does not give " + repo.relativize(expectedFile) + ";\n"
            + describeDifference(expected, actual) + "\n"
            + "The whole output is in " + saved + ".\n"
            + "Fix RustFormatter; or, if the new output is the right one (rustfmt agrees, where the formatter "
            + "is meant to agree with it), replace the expected file with it.");
    }

    // ------------------------------------------------------------------------
    // Unparseable input: invalid/NAME.rs gives the error that invalid/NAME.error describes

    private void invalidInputTests(Path dir) throws IOException {
        List<String> names = pairedNames(dir, ".rs", ".error", "invalid",
            "write there the lines that the parser's error message must contain");
        for (String name : names) {
            Path input = dir.resolve(name + ".rs");
            Path errorFile = dir.resolve(name + ".error");
            test("invalid/" + name, () -> {
                List<String> expectedLines = expectedErrorLines(errorFile);
                String source = Files.readString(input, StandardCharsets.UTF_8);
                ParseException e = expectParseException(() -> formatSource(name + ".rs", source),
                    "formatting " + repo.relativize(input));
                checkErrorMessage(e.getMessage(), expectedLines, errorFile);
            });
            test("invalid/" + name + "/command-line", () -> {
                List<String> expectedLines = expectedErrorLines(errorFile);
                ParseException e = expectParseException(() -> captureStandardOutput(
                        () -> RustFormatter.main(new String[] {input.toString()})),
                    "RustFormatter.main(" + input + ")");
                checkErrorMessage(e.getMessage(), expectedLines, errorFile);
            });
        }
    }

    /** @return the non-blank lines of an {@code .error} file, without trailing spaces */
    private static List<String> expectedErrorLines(Path errorFile) throws IOException {
        List<String> lines = new ArrayList<>();
        for (String line : Files.readAllLines(errorFile, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) lines.add(line.stripTrailing());
        }
        check(!lines.isEmpty(), errorFile + " lists no line that the error message must contain");
        return lines;
    }

    private void checkErrorMessage(String message, List<String> expectedLines, Path errorFile) {
        for (String line : expectedLines) {
            check(message != null && message.contains(line), "the error message does not contain\n  " + line
                + "\n(a line of " + repo.relativize(errorFile) + "). The message is:\n" + indent(String.valueOf(message)));
        }
    }

    private static ParseException expectParseException(Body code, String what) throws Exception {
        try {
            code.run();
        } catch (ParseException e) {
            return e;
        }
        throw fail(what + " did not throw " + ParseException.class.getName());
    }

    // ------------------------------------------------------------------------
    // The API: RustFormatter.format(Node)

    private void apiTests(Path cases) {
        test("api/class-comment-example", () -> {
            // The example in the class comment of RustFormatter, which says what it gives.
            Crate crate = CongoCCParser.parseRustFile("hello.rs", "fn main(){\nprint!(\"Hello\");\n}\n");
            checkEquals("fn main() {\n    print!(\"Hello\");\n}\n", new RustFormatter().format(crate),
                "the output of the example");
        });
        test("api/null-node", () -> checkThrows(IllegalArgumentException.class,
            "RustFormatter.format(Node) was given null instead of a Rust parse tree. Pass the root of the tree "
                + "to format, such as the Crate that CongoCCParser.parseRustFile(name, source) returns.",
            () -> new RustFormatter().format(null)));
        test("api/non-rust-tree", () -> {
            // A tree that another of CongoCC's parsers built would format to nothing.
            Node python = CongoCCParser.parsePythonFile("demo.py", "x = 1\n");
            String message = "RustFormatter.format(Node) was given a " + python.getClass().getName()
                + " whose token source is a " + python.getTokenSource().getClass().getName()
                + ", not the Rust lexer: it formats only trees that the Rust parser built. Parse the source "
                + "with CongoCCParser.parseRustFile(name, source) and pass the Crate it returns (or a node of "
                + "that tree).";
            checkThrows(IllegalArgumentException.class, message, () -> new RustFormatter().format(python));
        });
        test("api/empty-input", () -> {
            // rustfmt, too, gives a single newline for an empty file.
            checkEquals("\n", formatSource("empty.rs", ""), "the formatted empty file");
            checkEquals("\n", formatSource("blank.rs", "\n\n   \n\t\n"), "the formatted file of blank lines");
        });
        test("api/one-newline-at-end", () -> checkEquals("fn f() {}\n",
            formatSource("end.rs", "fn f() {}\n\n\n\n"), "the formatted file"));
        test("api/reuse-an-instance", () -> {
            // Each call starts afresh: no state is left over from the call before.
            String first = Files.readString(cases.resolve("comments.rs"), StandardCharsets.UTF_8);
            String second = Files.readString(cases.resolve("match_arms.rs"), StandardCharsets.UTF_8);
            RustFormatter formatter = new RustFormatter();
            String a1 = formatter.format(CongoCCParser.parseRustFile("comments.rs", first));
            String b = formatter.format(CongoCCParser.parseRustFile("match_arms.rs", second));
            String a2 = formatter.format(CongoCCParser.parseRustFile("comments.rs", first));
            checkEquals(formatSource("comments.rs", first), a1, "the first call's output");
            checkEquals(formatSource("match_arms.rs", second), b, "the second call's output");
            checkEquals(a1, a2, "the third call's output (the first call's input again)");
        });
        test("api/format-a-subtree", () -> {
            // A node inside a tree formats on its own, from indentation 0, with the comment
            // before its first token.
            Crate crate = CongoCCParser.parseRustFile("subtree.rs",
                "fn f(x: i32) -> i32 {\n    // before the match\n    match x { 0 => 1, _ => { x } }\n}\n");
            MatchExpression match = firstOfType(crate, MatchExpression.class);
            check(match != null, "the test's input has no MatchExpression");
            checkEquals("// before the match\nmatch x {\n    0 => 1,\n    _ => {\n        x\n    }\n}\n",
                new RustFormatter().format(match), "the formatted match expression");
        });
        test("api/format-a-token", () -> {
            Crate crate = CongoCCParser.parseRustFile("token.rs", "fn f() {}\n");
            RustToken fn = firstOfType(crate, RustToken.class);
            check(fn != null && fn.getType() == RustToken.TokenType.FN, "the first token of 'fn f() {}' is "
                + fn + ", not 'fn'");
            checkEquals("fn\n", new RustFormatter().format(fn), "the formatted 'fn' token");
        });
        test("api/function-pointer-type-trailing-comma", () -> {
            // The comma goes, as in the other lists of cases/trailing_commas. (The case is not
            // there because the formatter writes `fn (`, where rustfmt writes `fn(`: a
            // difference that this test leaves alone.)
            String formatted = formatSource("fnptr.rs", "type F = fn(i32, i32,) -> i32;\n");
            checkContains(formatted, "(i32, i32) -> i32;", "the formatted type alias");
        });
        test("api/macro-arguments-keep-their-commas", () -> {
            // A macro's arguments are a token tree whose meaning only the macro knows: a trailing
            // comma there is kept (rustfmt drops the one in vec![], which it knows).
            checkEquals("fn main() {\n    let v = vec![1, 2,];\n    m!(a, b,);\n}\n",
                formatSource("macros.rs", "fn main() {\n    let v = vec![\n        1,\n        2,\n    ];\n"
                    + "    m!(\n        a,\n        b,\n    );\n}\n"),
                "the formatted macro invocations");
        });
        test("api/block-comment-inside-an-expression-stays-inline", () -> {
            // Code after a block comment starts a new line only when the comment had a line of its own.
            checkEquals("fn f() {\n    g(a, /* c */ b);\n}\n",
                formatSource("inline.rs", "fn f() {\n    g(a, /* c */\n        b);\n}\n"),
                "the formatted function");
        });
        test("api/code-on-a-block-comments-line-stays-there", () -> {
            // Code after a block comment that has a line of its own starts a new line where the
            // source had a line break (cases/block_comments), and only there: code that the source
            // wrote on the comment's line stays on it. rustfmt moves such code to the next line as
            // well: a difference that this test documents.
            String source = "// A line comment.\n/* c */ fn main() {\n    // note\n    /* d */ run();\n}\n";
            checkEquals(source, formatSource("same-line.rs", source), "the formatted file");
        });
        test("api/comment-in-an-empty-block", () -> {
            // A block that holds only a comment is not empty: its '}' gets a line of its own, at the
            // block's indentation. (It once came out glued to a block comment, or after a line comment
            // indented one level too deep.) The comment moves to the block's first line, as any comment
            // right after a block's '{' does; rustfmt, for a block that holds only a comment, leaves
            // the comment on the brace's line instead: a difference that this test leaves alone.
            checkEquals("fn f() {\n    // nothing yet\n}\n",
                formatSource("empty-block.rs", "fn f() { // nothing yet\n}\n"), "the formatted function");
            checkEquals("fn f() {\n    /* nothing yet */\n}\n",
                formatSource("empty-block.rs", "fn f() { /* nothing yet */ }\n"), "the formatted function");
        });
    }

    // ------------------------------------------------------------------------
    // The command line: RustFormatter.main

    private void commandLineTests(Path cases) {
        test("command-line/prints-the-formatted-file", () -> {
            Path input = cases.resolve("match_if.rs");
            String expected = Files.readString(cases.resolve("match_if.expected"), StandardCharsets.UTF_8);
            checkEquals(expected, captureStandardOutput(() -> RustFormatter.main(new String[] {input.toString()})),
                "what RustFormatter.main(" + input + ") printed");
        });
        test("command-line/usage", () -> checkEquals(
            "Usage: java org.congocc.codegen.rust.RustFormatter <filename>" + System.lineSeparator(),
            captureStandardOutput(() -> RustFormatter.main(new String[0])), "what RustFormatter.main() printed"));
        test("command-line/missing-file", () -> {
            Path missing = repo.resolve("tests/rust-formatter/no-such-file.rs");
            try {
                captureStandardOutput(() -> RustFormatter.main(new String[] {missing.toString()}));
            } catch (NoSuchFileException e) {
                checkContains(String.valueOf(e.getMessage()), missing.toString(), "the message of NoSuchFileException");
                return;
            }
            throw fail("RustFormatter.main(" + missing + ") did not throw NoSuchFileException");
        });
    }

    // ------------------------------------------------------------------------
    // Helpers

    /** The body of a test, which may throw anything: a thrown exception fails the test. */
    @FunctionalInterface
    private interface Body {
        void run() throws Exception;
    }

    /** A failed check: its message says what was expected and what was found. */
    private static final class Failure extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Failure(String message) {
            super(message);
        }
    }

    private void test(String name, Body body) {
        if (!only.isEmpty() && only.stream().noneMatch(name::contains)) {
            return;
        }
        try {
            body.run();
            passed++;
            System.out.println("PASS " + name);
        } catch (Throwable t) {
            failures.add(name);
            String message = t instanceof Failure ? t.getMessage() : t.toString();
            System.out.println("FAIL " + name + ": " + message.replace("\n", "\n    ") + "\n    (" + failureSite(t) + ")");
            if (!(t instanceof Failure)) {
                t.printStackTrace(System.out);
            }
        }
    }

    /**
     * @return the names {@code NAME} of the files {@code NAME + inputSuffix} in {@code dir}, in order.
     *         Records a failed test for a directory that does not exist or holds no input, and for
     *         an input without its {@code NAME + resultSuffix} file or such a file without its input.
     */
    private List<String> pairedNames(Path dir, String inputSuffix, String resultSuffix, String testPrefix,
                                     String howToAddResult) throws IOException {
        TreeSet<String> inputs = new TreeSet<>();
        TreeSet<String> results = new TreeSet<>();
        if (Files.isDirectory(dir)) {
            try (Stream<Path> files = Files.list(dir)) {
                for (Path file : (Iterable<Path>) files::iterator) {
                    String fileName = file.getFileName().toString();
                    if (fileName.endsWith(inputSuffix)) {
                        inputs.add(fileName.substring(0, fileName.length() - inputSuffix.length()));
                    } else if (fileName.endsWith(resultSuffix)) {
                        results.add(fileName.substring(0, fileName.length() - resultSuffix.length()));
                    }
                }
            }
        }
        test(testPrefix, () -> check(!inputs.isEmpty(), "there is no " + inputSuffix + " file in " + dir
            + (Files.isDirectory(dir) ? "" : " (the directory does not exist)")
            + ": the tests have gone missing. Restore them from version control."));
        List<String> paired = new ArrayList<>();
        for (String name : inputs) {
            if (results.contains(name)) {
                paired.add(name);
            } else {
                test(testPrefix + "/" + name, () -> {
                    throw fail("there is no " + name + resultSuffix + " next to " + dir.resolve(name + inputSuffix)
                        + ": " + howToAddResult.replace("NAME", name) + ".");
                });
            }
        }
        for (String name : results) {
            if (!inputs.contains(name)) {
                test(testPrefix + "/" + name, () -> {
                    throw fail(dir.resolve(name + resultSuffix) + " has no " + name + inputSuffix
                        + " next to it: add the input, or remove the file.");
                });
            }
        }
        return paired;
    }

    /** @return the formatted code: the source parsed with the Rust parser and given to format() */
    private static String formatSource(String name, String source) {
        return new RustFormatter().format(CongoCCParser.parseRustFile(name, source));
    }

    /** @return what {@code code} printed on standard output, which is restored afterwards */
    private static String captureStandardOutput(Body code) throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PrintStream capture = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            System.setOut(capture);
            code.run();
        } finally {
            System.setOut(original);
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }

    /** @return the first node of the given type in a depth-first walk from {@code node}, or null */
    private static <T extends Node> T firstOfType(Node node, Class<T> type) {
        if (type.isInstance(node)) return type.cast(node);
        for (int i = 0; i < node.size(); i++) {
            T found = firstOfType(node.get(i), type);
            if (found != null) return found;
        }
        return null;
    }

    /**
     * @return where {@code actual} first differs from {@code expected}: the line and column, and
     *         both lines with their invisible characters shown, as Java string literals (so that
     *         trailing spaces, tabs and a missing or extra newline can be seen)
     */
    static String describeDifference(String expected, String actual) {
        List<String> e = linesWithEnds(expected);
        List<String> a = linesWithEnds(actual);
        int line = 0;
        while (line < e.size() && line < a.size() && e.get(line).equals(a.get(line))) line++;
        String expectedLine = line < e.size() ? literal(e.get(line)) : "(end of text)";
        String actualLine = line < a.size() ? literal(a.get(line)) : "(end of text)";
        int column = 0;
        if (line < e.size() && line < a.size()) {
            String x = e.get(line), y = a.get(line);
            while (column < x.length() && column < y.length() && x.charAt(column) == y.charAt(column)) column++;
        }
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.ROOT, "the first difference is at line %d, column %d:%n", line + 1, column + 1));
        for (int i = Math.max(0, line - 2); i < line; i++) {
            b.append("  same:     ").append(literal(e.get(i))).append('\n');
        }
        b.append("  expected: ").append(expectedLine).append('\n');
        b.append("  actual:   ").append(actualLine);
        return b.toString();
    }

    /** @return the lines of {@code text}, each with its {@code \n} if it has one */
    private static List<String> linesWithEnds(String text) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = text.indexOf('\n', start);
            end = end < 0 ? text.length() : end + 1;
            lines.add(text.substring(start, end));
            start = end;
        }
        return lines;
    }

    /** @return {@code s} as a Java string literal: quoted, with escapes for invisible characters */
    static String literal(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                default -> {
                    if (c < 0x20 || c == 0x7f) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else b.append(c);
                }
            }
        }
        return b.append('"').toString();
    }

    /** @return the line of this file where the failed check is */
    private static String failureSite(Throwable t) {
        for (StackTraceElement e : t.getStackTrace()) {
            if (e.getClassName().startsWith(RustFormatterTest.class.getName()) && !e.getMethodName().startsWith("check")
                && !e.getMethodName().equals("fail") && !e.getMethodName().startsWith("expect")) {
                return "RustFormatterTest.java:" + e.getLineNumber() + " in " + e.getMethodName();
            }
        }
        return "no location";
    }

    private static Failure fail(String message) {
        throw new Failure(message);
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            fail(message);
        }
    }

    private static void checkEquals(String expected, String actual, String what) {
        if (!expected.equals(actual)) {
            fail(what + " is not what was expected;\n" + describeDifference(expected, actual));
        }
    }

    private static void checkContains(String text, String expected, String what) {
        if (!text.contains(expected)) {
            fail(what + " does not contain\n  " + literal(expected) + "\nIt is:\n" + indent(text));
        }
    }

    private static void checkThrows(Class<? extends Throwable> type, String message, Body code) {
        try {
            code.run();
        } catch (Throwable t) {
            check(type.isInstance(t), "expected " + type.getName() + " but " + t + " was thrown");
            checkEquals(message, String.valueOf(t.getMessage()), "the message of " + type.getSimpleName());
            return;
        }
        fail("expected " + type.getName() + " (\"" + message + "\"), but nothing was thrown");
    }

    private static String indent(String text) {
        return "  | " + text.replace("\n", "\n  | ");
    }
}
