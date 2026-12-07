package org.congocc.app;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Tests of the output directory of the CongoCC command line: the {@code -d} flag.
 *
 * <h2>Running the tests</h2>
 * <pre>
 *   ant test-cli
 * </pre>
 * <p>or, by hand, after {@code ant jar} (from the repository root):</p>
 * <pre>
 *   javac --release 17 -cp congocc.jar -d build/cli-tests/classes \
 *         tests/cli/org/congocc/app/OutputDirectoryTest.java
 *   java -cp build/cli-tests/classes:congocc.jar org.congocc.app.OutputDirectoryTest \
 *        [--jar congocc.jar] [--work build/cli-tests/work]
 * </pre>
 * <p>The work directory is emptied first.  The program prints one {@code PASS},
 * {@code SKIP} or {@code FAIL} line per test, with the reason and the line of this
 * file of every failure, and exits with status 1 if a test failed.  A test is
 * skipped only when it needs a read-only directory and the file system does not
 * enforce that (as for root, or without POSIX permissions); the other tests run the
 * same code.</p>
 *
 * <h2>What is tested</h2>
 * <p>A relative {@code -d} is relative to the directory of the grammar file, not to
 * the current directory: {@link AppSettings#resolveOutputDirectory} says where it
 * is, and the command line checks that directory, and creates it, before generating
 * ({@code Main.prepareOutputDirectory}).  The command line once checked, and
 * created, the path relative to the current directory instead: run from anywhere
 * but the grammar's directory, it left an empty directory there, failed when the
 * current directory could not be written to, and let an output directory that could
 * not be used fail later, with a stack trace.</p>
 * <ul>
 *   <li>{@code resolve/...}: {@link AppSettings#resolveOutputDirectory}, called in
 *       this process.</li>
 *   <li>{@code cli/...}: congocc.jar, run as a separate process from a directory of
 *       the test's choice: where it writes, that it writes nothing anywhere else,
 *       its exit status, and its error messages.</li>
 * </ul>
 */
public final class OutputDirectoryTest {

    /** The longest that one run of the generator may take. */
    private static final long PROCESS_TIMEOUT_SECONDS = 120;

    /** The file name of the grammar that the tests generate from. */
    private static final String GRAMMAR_FILE = "Tiny.ccc";

    /** A grammar small enough to generate quickly, for every target language. */
    private static final String GRAMMAR = String.join("\n",
        "PARSER_PACKAGE=org.example.tiny;",
        "TOKEN : <A : \"a\"> ;",
        "Root : (<A>)* <EOF> ;",
        "");

    /** For each target language, a file that generating {@link #GRAMMAR} writes, relative to the output directory. */
    private static final Map<String, String> GENERATED_FILE = Map.of(
        "java", "org/example/tiny/TinyParser.java",
        "python", "tinyparser/parser.py",
        "csharp", "cs-tinyparser/Parser.cs",
        "rust", "Cargo.toml");

    /** The exit status of the command line's own errors, System.exit(-1): 255, or -1 on Windows. */
    private static final Set<Integer> ERROR_STATUS = Set.of(255, -1);

    /** Where the error messages of the output directory say they were found. */
    private static final Pattern REPORTED_BY =
        Pattern.compile("\\(Reported by org\\.congocc\\.app\\.Main\\.prepareOutputDirectory\\(Main\\.java:\\d+\\)\\)");

    /** What only a stack trace prints: its first line, a frame line, or a cause. */
    private static final Pattern STACK_TRACE =
        Pattern.compile("Exception in thread|^\\s+at \\S+\\(|^Caused by: ", Pattern.MULTILINE);

    private final Path jar;
    private final Path work;

    private String currentTest;
    private int passed;
    private final List<String> skipped = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();

    private OutputDirectoryTest(Path jar, Path work) {
        this.jar = jar;
        this.work = work;
    }

    public static void main(String[] args) throws IOException {
        Path jar = Path.of("congocc.jar");
        Path work = Path.of("build", "cli-tests", "work");
        String usage = "Usage: java " + OutputDirectoryTest.class.getName() + " [--jar <congocc.jar>] [--work <directory>]";
        for (int i = 0; i < args.length; i++) {
            // One dash is accepted for two, as by CongoCC itself and RustCodegenTest.
            String option = args[i].startsWith("--") ? args[i] : "-" + args[i];
            if (!Set.of("--jar", "--work").contains(option)) {
                System.err.println("OutputDirectoryTest: unexpected argument '" + args[i] + "'.\n" + usage);
                System.exit(2);
            }
            if (i + 1 >= args.length) {
                System.err.println("OutputDirectoryTest: the option '" + args[i] + "' needs a value.\n" + usage);
                System.exit(2);
            }
            Path value = Path.of(args[++i]);
            if (option.equals("--jar")) {
                jar = value;
            } else {
                work = value;
            }
        }
        jar = jar.toAbsolutePath().normalize();
        if (!Files.isRegularFile(jar)) {
            System.err.println("OutputDirectoryTest: " + jar + " does not exist; build it with 'ant jar' or pass --jar.");
            System.exit(2);
        }
        work = work.toAbsolutePath().normalize();
        deleteRecursively(work);
        Files.createDirectories(work);
        // The generator reports the paths it resolves from its current directory,
        // which the operating system gives without symbolic links: compare with the
        // same form.
        work = work.toRealPath();
        OutputDirectoryTest test = new OutputDirectoryTest(jar, work);
        test.runAll();
        System.exit(test.failures.isEmpty() ? 0 : 1);
    }

    private void runAll() {
        long start = System.nanoTime();
        System.out.println("Output directory (-d) tests (generator " + jar + ", work directory " + work + ")");
        test("resolve/absolute-directory-is-used-as-it-is", this::resolveAbsoluteDirectory);
        test("resolve/relative-directory-is-relative-to-the-grammar", this::resolveRelativeDirectory);
        test("resolve/parent-components-are-normalized", this::resolveParentComponents);
        test("resolve/relative-grammar-is-relative-to-the-current-directory", this::resolveRelativeGrammar);
        test("resolve/empty-and-dot-name-the-grammar-directory", this::resolveEmptyAndDot);
        test("resolve/grammar-at-the-root", this::resolveGrammarAtTheRoot);
        test("resolve/null-arguments-are-rejected", this::resolveNullArguments);
        for (String lang : List.of("java", "python", "csharp", "rust")) {
            test("cli/relative-d-from-another-directory/" + lang, () -> relativeFromAnotherDirectory(lang));
        }
        test("cli/relative-d-with-parent-components", this::relativeWithParentComponents);
        test("cli/relative-d-from-the-grammar-directory", this::relativeFromTheGrammarDirectory);
        test("cli/read-only-current-directory", this::readOnlyCurrentDirectory);
        test("cli/absolute-d", this::absoluteDirectory);
        test("cli/no-d", this::noDirectory);
        test("cli/empty-d-is-the-grammar-directory", this::emptyDirectory);
        test("cli/existing-directory-is-kept", this::existingDirectory);
        test("cli/d-names-a-file", this::directoryIsAFile);
        test("cli/d-cannot-be-created", this::directoryCannotBeCreated);
        test("cli/d-cannot-be-created-in-a-read-only-directory", this::directoryInReadOnlyDirectory);
        test("cli/d-cannot-be-written-to", this::directoryCannotBeWrittenTo);
        test("cli/d-without-a-value", this::directoryWithoutValue);
        System.out.printf(Locale.ROOT, "%n%d passed, %d skipped, %d failed (%.0f s)%n", passed, skipped.size(),
            failures.size(), (System.nanoTime() - start) / 1e9);
        for (String name : skipped) {
            System.out.println("  SKIPPED: " + name);
        }
        for (String name : failures) {
            System.out.println("  FAILED: " + name);
        }
    }

    // =====================================================================
    // AppSettings.resolveOutputDirectory, in this process
    // =====================================================================

    private void resolveAbsoluteDirectory() {
        Path grammar = absolute("r", "examples", "csharp", GRAMMAR_FILE);
        Path directory = absolute("tmp", "out");
        checkEquals(directory, AppSettings.resolveOutputDirectory(grammar, directory), "an absolute -d");
        // Used as it is, even unnormalized: the generator always took it so.
        Path unnormalized = absolute("tmp", "a", "..", "out");
        checkEquals(unnormalized, AppSettings.resolveOutputDirectory(grammar, unnormalized),
            "an absolute -d with '..'");
    }

    private void resolveRelativeDirectory() {
        Path grammar = absolute("r", "examples", "csharp", GRAMMAR_FILE);
        checkEquals(absolute("r", "examples", "csharp", "out"),
            AppSettings.resolveOutputDirectory(grammar, Path.of("out")), "-d out");
        checkEquals(absolute("r", "examples", "csharp", "a", "b"),
            AppSettings.resolveOutputDirectory(grammar, Path.of("a", "b")), "-d a/b");
    }

    private void resolveParentComponents() {
        // As the root build.xml once passed it, for examples/csharp/PPDirectiveLine.ccc.
        Path grammar = absolute("r", "examples", "csharp", GRAMMAR_FILE);
        checkEquals(absolute("r", "build", "generated-java"),
            AppSettings.resolveOutputDirectory(grammar, Path.of("..", "..", "build", "generated-java")),
            "-d ../../build/generated-java");
    }

    private void resolveRelativeGrammar() {
        Path currentDirectory = Path.of("").toAbsolutePath();
        checkEquals(currentDirectory.resolve("g").resolve("out"),
            AppSettings.resolveOutputDirectory(Path.of("g", GRAMMAR_FILE), Path.of("out")),
            "the grammar g/" + GRAMMAR_FILE + " with -d out");
        checkEquals(currentDirectory.resolve("out"),
            AppSettings.resolveOutputDirectory(Path.of(GRAMMAR_FILE), Path.of("out")),
            "the grammar " + GRAMMAR_FILE + " (in the current directory) with -d out");
    }

    private void resolveEmptyAndDot() {
        Path grammar = absolute("r", "g", GRAMMAR_FILE);
        checkEquals(absolute("r", "g"), AppSettings.resolveOutputDirectory(grammar, Path.of("")), "-d ''");
        checkEquals(absolute("r", "g"), AppSettings.resolveOutputDirectory(grammar, Path.of(".")), "-d .");
    }

    private void resolveGrammarAtTheRoot() {
        // Only a mistaken command line names a root directory as the grammar; the
        // method must still answer rather than fail.
        Path root = absolute();
        checkEquals(root.resolve("out"), AppSettings.resolveOutputDirectory(root, Path.of("out")),
            "the grammar path " + root + " with -d out");
    }

    private void resolveNullArguments() {
        checkThrows(NullPointerException.class, "the grammar file is null",
            () -> AppSettings.resolveOutputDirectory(null, Path.of("out")));
        checkThrows(NullPointerException.class, "the output directory is null",
            () -> AppSettings.resolveOutputDirectory(absolute("g", GRAMMAR_FILE), null));
    }

    /** @return an absolute path under the root of the file system, which need not exist */
    private static Path absolute(String... names) {
        Path path = Path.of("").toAbsolutePath().getRoot();
        for (String name : names) {
            path = path.resolve(name);
        }
        return path;
    }

    // =====================================================================
    // The command line, run as a separate process
    // =====================================================================

    private void relativeFromAnotherDirectory(String lang) throws IOException {
        Path base = testDirectory();
        Path grammarDirectory = writeGrammar(base.resolve("g")).getParent();
        Path run = Files.createDirectories(base.resolve("run"));
        Run gen = generate(run, "-lang", lang, "-d", "out", "../g/" + GRAMMAR_FILE);
        checkSucceeded(gen);
        checkGenerated(grammarDirectory.resolve("out"), lang, gen);
        // The old check created run/out, an empty directory.
        checkEmpty(run, "the current directory", gen);
    }

    private void relativeWithParentComponents() throws IOException {
        // The layout of the root build's old ppline-gen: run from the repository's
        // root, with -d relative to examples/csharp.
        Path base = testDirectory();
        Path repo = base.resolve("outer").resolve("repo");
        writeGrammar(repo.resolve("examples").resolve("csharp"));
        Run gen = generate(repo, "-d", "../../build/generated-java", "examples/csharp/" + GRAMMAR_FILE);
        checkSucceeded(gen);
        checkGenerated(repo.resolve("build").resolve("generated-java"), "java", gen);
        // The old check created the same path relative to the current directory:
        // base/build/generated-java, outside the "repository".
        checkEntries(base, Set.of("outer"), gen);
        checkEntries(base.resolve("outer"), Set.of("repo"), gen);
        checkEntries(repo, Set.of("build", "examples"), gen);
    }

    private void relativeFromTheGrammarDirectory() throws IOException {
        // How the examples' Ant builds run the generator: their relative -d values
        // must keep working as before.
        Path base = testDirectory();
        Path grammarDirectory = writeGrammar(base.resolve("g")).getParent();
        Run gen = generate(grammarDirectory, "-lang", "rust", "-d", "out", GRAMMAR_FILE);
        checkSucceeded(gen);
        checkGenerated(grammarDirectory.resolve("out"), "rust", gen);
        checkEntries(grammarDirectory, Set.of(GRAMMAR_FILE, "out"), gen);
    }

    private void readOnlyCurrentDirectory() throws Exception {
        Path base = testDirectory();
        Path grammarDirectory = writeGrammar(base.resolve("g")).getParent();
        Path run = Files.createDirectories(base.resolve("run"));
        withReadOnly(run, () -> {
            Run gen = generate(run, "-d", "out", "../g/" + GRAMMAR_FILE);
            // The old check failed here: "Cannot create directory out".
            checkSucceeded(gen);
            checkGenerated(grammarDirectory.resolve("out"), "java", gen);
            checkEmpty(run, "the current directory", gen);
        });
    }

    private void absoluteDirectory() throws IOException {
        Path base = testDirectory();
        Path grammarDirectory = writeGrammar(base.resolve("g")).getParent();
        Path run = Files.createDirectories(base.resolve("run"));
        Path out = base.resolve("elsewhere").resolve("out");
        Run gen = generate(run, "-lang", "python", "-d", out.toString(), "../g/" + GRAMMAR_FILE);
        checkSucceeded(gen);
        checkGenerated(out, "python", gen);
        checkEmpty(run, "the current directory", gen);
        checkEntries(grammarDirectory, Set.of(GRAMMAR_FILE), gen);
    }

    private void noDirectory() throws IOException {
        Path base = testDirectory();
        Path grammarDirectory = writeGrammar(base.resolve("g")).getParent();
        Path run = Files.createDirectories(base.resolve("run"));
        Run gen = generate(run, "../g/" + GRAMMAR_FILE);
        checkSucceeded(gen);
        checkGenerated(grammarDirectory, "java", gen);
        checkEmpty(run, "the current directory", gen);
    }

    private void emptyDirectory() throws IOException {
        // An empty -d resolved against the grammar's directory is that directory,
        // as without -d.
        Path base = testDirectory();
        Path grammarDirectory = writeGrammar(base.resolve("g")).getParent();
        Path run = Files.createDirectories(base.resolve("run"));
        Run gen = generate(run, "-lang", "csharp", "-d", "", "../g/" + GRAMMAR_FILE);
        checkSucceeded(gen);
        checkGenerated(grammarDirectory, "csharp", gen);
        checkEmpty(run, "the current directory", gen);
    }

    private void existingDirectory() throws IOException {
        Path base = testDirectory();
        Path grammarDirectory = writeGrammar(base.resolve("g")).getParent();
        Path out = Files.createDirectories(grammarDirectory.resolve("out"));
        Path kept = Files.writeString(out.resolve("keep.txt"), "kept\n");
        Path run = Files.createDirectories(base.resolve("run"));
        Run gen = generate(run, "-lang", "rust", "-d", "out", "../g/" + GRAMMAR_FILE);
        checkSucceeded(gen);
        checkGenerated(out, "rust", gen);
        checkEquals("kept\n", Files.readString(kept), "the content of " + kept + ", a file the output directory had");
        checkEmpty(run, "the current directory", gen);
    }

    private void directoryIsAFile() throws IOException {
        Path base = testDirectory();
        Path grammarDirectory = writeGrammar(base.resolve("g")).getParent();
        Path file = Files.writeString(grammarDirectory.resolve("out"), "a file, not a directory\n");
        Path run = Files.createDirectories(base.resolve("run"));
        Run gen = generate(run, "-d", "out", "../g/" + GRAMMAR_FILE);
        checkRejected(gen, file, "is not a directory.", Path.of("out"), grammarDirectory,
            "To fix: remove or rename that file, or give -d another path (a directory that does not exist yet is created).");
        checkEmpty(run, "the current directory", gen);
        checkEntries(grammarDirectory, Set.of(GRAMMAR_FILE, "out"), gen);
        checkEquals("a file, not a directory\n", Files.readString(file), "the content of " + file);
    }

    private void directoryCannotBeCreated() throws IOException {
        // A file where a directory of the path should be: creating the directory
        // fails whatever the permissions.
        Path base = testDirectory();
        Path grammarDirectory = writeGrammar(base.resolve("g")).getParent();
        Path blocker = Files.writeString(grammarDirectory.resolve("blocker"), "a file where a directory should be\n");
        Path run = Files.createDirectories(base.resolve("run"));
        Run gen = generate(run, "-lang", "rust", "-d", "blocker/out", "../g/" + GRAMMAR_FILE);
        checkRejected(gen, blocker.resolve("out"), "cannot be created (java.nio.file.", Path.of("blocker", "out"),
            grammarDirectory, "To fix: make sure that every part of that path that exists is a directory you can "
                + "write to, or give -d another directory.");
        checkEmpty(run, "the current directory", gen);
        checkEntries(grammarDirectory, Set.of(GRAMMAR_FILE, "blocker"), gen);
    }

    private void directoryInReadOnlyDirectory() throws Exception {
        Path base = testDirectory();
        Path grammarDirectory = writeGrammar(base.resolve("g")).getParent();
        Path run = Files.createDirectories(base.resolve("run"));
        withReadOnly(grammarDirectory, () -> {
            Run gen = generate(run, "-lang", "python", "-d", "out", "../g/" + GRAMMAR_FILE);
            // The old check created run/out, then the generator failed with an
            // AccessDeniedException and its stack trace.
            checkRejected(gen, grammarDirectory.resolve("out"), "cannot be created (java.nio.file.AccessDeniedException: ",
                Path.of("out"), grammarDirectory, "To fix: make sure that every part of that path that exists is a "
                    + "directory you can write to, or give -d another directory.");
            checkEmpty(run, "the current directory", gen);
            checkEntries(grammarDirectory, Set.of(GRAMMAR_FILE), gen);
        });
    }

    private void directoryCannotBeWrittenTo() throws Exception {
        Path base = testDirectory();
        writeGrammar(base.resolve("g"));
        Path out = Files.createDirectories(base.resolve("elsewhere").resolve("out"));
        Path run = Files.createDirectories(base.resolve("run"));
        withReadOnly(out, () -> {
            Run gen = generate(run, "-lang", "csharp", "-d", out.toString(), "../g/" + GRAMMAR_FILE);
            checkRejected(gen, out, "cannot be written to.", out, null,
                "To fix: give yourself write permission on that directory, or give -d another directory.");
            checkEmpty(run, "the current directory", gen);
            checkEmpty(out, "the output directory", gen);
        });
    }

    private void directoryWithoutValue() throws IOException {
        Path base = testDirectory();
        Path grammarDirectory = writeGrammar(base.resolve("g")).getParent();
        Path run = Files.createDirectories(base.resolve("run"));
        Run gen = generate(run, "../g/" + GRAMMAR_FILE, "-d");
        check(ERROR_STATUS.contains(gen.status()), "expected the exit status of an error, 255 (or -1 on Windows); "
            + gen.describe());
        checkContains(gen.stderr(), "-d flag with no output directory", "standard error");
        checkEmpty(run, "the current directory", gen);
        checkEntries(grammarDirectory, Set.of(GRAMMAR_FILE), gen);
    }

    // =====================================================================
    // The test runner
    // =====================================================================

    @FunctionalInterface
    private interface Body {
        void run() throws Exception;
    }

    /** A failed check: the message says what was expected and what was found. */
    private static final class Failure extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Failure(String message) {
            super(message);
        }
    }

    /** A test that cannot run here: the message says why. */
    private static final class Skipped extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Skipped(String message) {
            super(message);
        }
    }

    private void test(String name, Body body) {
        currentTest = name;
        long start = System.nanoTime();
        try {
            body.run();
            passed++;
            System.out.printf(Locale.ROOT, "PASS %s (%.1f s)%n", name, (System.nanoTime() - start) / 1e9);
        } catch (Skipped s) {
            skipped.add(name);
            System.out.println("SKIP " + name + ": " + s.getMessage());
        } catch (Throwable t) {
            failures.add(name);
            String message = t instanceof Failure ? t.getMessage() : t.toString();
            System.out.println("FAIL " + name + ": " + message.replace("\n", "\n    ") + "\n    (" + failureSite(t) + ")");
            if (!(t instanceof Failure)) {
                t.printStackTrace(System.out);
            }
        }
    }

    /** @return the line of this file where the failed check is */
    private static String failureSite(Throwable t) {
        for (StackTraceElement e : t.getStackTrace()) {
            if (e.getClassName().startsWith(OutputDirectoryTest.class.getName()) && !e.getMethodName().startsWith("check")
                && !e.getMethodName().equals("fail")) {
                return "OutputDirectoryTest.java:" + e.getLineNumber() + " in " + e.getMethodName();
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

    private static void checkEquals(Object expected, Object actual, String what) {
        if (!expected.equals(actual)) {
            fail(what + ": expected\n  " + expected + "\nbut found\n  " + actual);
        }
    }

    private static void checkContains(String text, String expected, String what) {
        if (!text.contains(expected)) {
            fail(what + " does not contain\n  " + expected + "\nIt is:\n" + indent(text));
        }
    }

    private static void checkThrows(Class<? extends Throwable> type, String message, Runnable code) {
        try {
            code.run();
        } catch (Throwable t) {
            check(type.isInstance(t), "expected " + type.getName() + " but " + t + " was thrown");
            checkEquals(message, t.getMessage(), "the message of " + type.getSimpleName());
            return;
        }
        fail("expected " + type.getName() + " (\"" + message + "\"), but nothing was thrown");
    }

    private static String indent(String text) {
        return "  | " + text.replace("\n", "\n  | ");
    }

    /** @return a new, empty directory for the current test */
    private Path testDirectory() throws IOException {
        Path directory = work.resolve(currentTest.replace('/', '_'));
        deleteRecursively(directory);
        return Files.createDirectories(directory);
    }

    /** Writes the grammar into a directory, which is created. @return the grammar file */
    private static Path writeGrammar(Path directory) throws IOException {
        Files.createDirectories(directory);
        return Files.writeString(directory.resolve(GRAMMAR_FILE), GRAMMAR);
    }

    /**
     * Runs a body with a directory made read-only, and makes it writable again
     * afterwards.  Skips the test if the file system has no POSIX permissions, or
     * lets this process write to the directory all the same (as it does root).
     */
    private static void withReadOnly(Path directory, Body body) throws Exception {
        PosixFileAttributeView view = Files.getFileAttributeView(directory, PosixFileAttributeView.class);
        if (view == null) {
            throw new Skipped("the file system has no POSIX permissions, so " + directory + " cannot be made read-only");
        }
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(directory);
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            if (Files.isWritable(directory)) {
                throw new Skipped("this process can write to " + directory + " although it is read-only "
                    + "(is it running as root?)");
            }
            body.run();
        } finally {
            Files.setPosixFilePermissions(directory, permissions);
        }
    }

    // =====================================================================
    // Processes and files
    // =====================================================================

    /** The result of a process: its exit status and what it printed. */
    private record Run(List<String> command, Path directory, int status, String stdout, String stderr) {
        String describe() {
            return "'" + String.join(" ", command) + "', run in " + directory + ", exited with status " + status
                + (stdout.isBlank() ? "" : "\nstdout:\n" + indent(stdout))
                + (stderr.isBlank() ? "" : "\nstderr:\n" + indent(stderr));
        }
    }

    /** Runs the generator under test in a directory, with -n (no check for a newer version) and -q. */
    private Run generate(Path directory, String... arguments) throws IOException {
        List<String> command = new ArrayList<>(List.of(javaExecutable(), "-jar", jar.toString(), "-n", "-q"));
        command.addAll(List.of(arguments));
        return run(directory, command);
    }

    private Run run(Path directory, List<String> command) throws IOException {
        // The output goes to files in the work directory itself, outside the
        // directories that the tests check.
        Path out = Files.createTempFile(work, "stdout", ".txt");
        Path err = Files.createTempFile(work, "stderr", ".txt");
        try {
            Process process = new ProcessBuilder(command).directory(directory.toFile())
                .redirectOutput(out.toFile()).redirectError(err.toFile()).start();
            if (!process.waitFor(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                fail("'" + String.join(" ", command) + "' did not finish within " + PROCESS_TIMEOUT_SECONDS + " seconds");
            }
            return new Run(command, directory, process.exitValue(), Files.readString(out), Files.readString(err));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while running " + command, e);
        } finally {
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
        }
    }

    private static String javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    private static void checkSucceeded(Run gen) {
        check(gen.status() == 0, "expected the generator to succeed; " + gen.describe());
    }

    /** Checks that the generator wrote the parser for a language into a directory. */
    private static void checkGenerated(Path directory, String lang, Run gen) throws IOException {
        Path file = directory.resolve(GENERATED_FILE.get(lang));
        check(Files.isRegularFile(file), "expected the generated file " + file + ", but "
            + (Files.isDirectory(directory) ? directory + " holds only " + entries(directory) : directory + " does not exist")
            + "; " + gen.describe());
    }

    /** Checks the error message for an output directory that cannot be used, and that nothing was generated. */
    private static void checkRejected(Run gen, Path directory, String problem, Path given, Path grammarDirectory,
                                      String remedy) {
        check(ERROR_STATUS.contains(gen.status()), "expected the exit status of an error, 255 (or -1 on Windows); "
            + gen.describe());
        String stderr = gen.stderr();
        check(stderr.startsWith("Error: the output directory " + directory + " " + problem),
            "standard error does not start with\n  Error: the output directory " + directory + " " + problem
                + "\n" + gen.describe());
        checkContains(stderr, "\n  It is the directory given with -d " + given + (grammarDirectory == null ? "."
            : ", which is relative: CongoCC resolves it against the directory of the grammar file, " + grammarDirectory
                + ", not against the current directory (an absolute -d is used as it is)."), "standard error");
        checkContains(stderr, "\n  " + remedy, "standard error");
        check(REPORTED_BY.matcher(stderr).find(), "standard error does not say where the problem was found, as in\n  "
            + REPORTED_BY.pattern() + "\n" + gen.describe());
        // A stack trace, not the name of the exception that the message gives as
        // the cause (such as java.nio.file.AccessDeniedException).
        for (String output : List.of(gen.stdout(), stderr)) {
            check(!STACK_TRACE.matcher(output).find(), "the generator printed a stack trace; " + gen.describe());
        }
        // That nothing was generated, each test checks on the directories.
    }

    private static void checkEmpty(Path directory, String what, Run gen) throws IOException {
        check(Files.isDirectory(directory), what + ", " + directory + ", is gone; " + gen.describe());
        check(entries(directory).isEmpty(), what + ", " + directory + ", should have stayed empty, but holds "
            + entries(directory) + "; " + gen.describe());
    }

    /** Checks that a directory holds exactly the entries named, and nothing else. */
    private static void checkEntries(Path directory, Set<String> expected, Run gen) throws IOException {
        Set<String> found = entries(directory);
        check(found.equals(new TreeSet<>(expected)), directory + " should hold exactly " + new TreeSet<>(expected)
            + ", but holds " + found + "; " + gen.describe());
    }

    /** @return the names of the entries of a directory, sorted */
    private static Set<String> entries(Path directory) throws IOException {
        try (Stream<Path> list = Files.list(directory)) {
            return list.map(p -> p.getFileName().toString()).collect(Collectors.toCollection(TreeSet::new));
        }
    }

    /**
     * Deletes a file or a directory tree, first making each directory writable, so
     * that a directory that a stopped run left read-only goes too.
     */
    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        Files.walkFileTree(path, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (Files.getFileAttributeView(dir, PosixFileAttributeView.class) != null) {
                    Set<PosixFilePermission> permissions = EnumSet.copyOf(Files.getPosixFilePermissions(dir));
                    permissions.addAll(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE));
                    Files.setPosixFilePermissions(dir, permissions);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
                if (e != null) {
                    throw e;
                }
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
