package org.congocc.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URI;
import java.net.URLConnection;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.logging.Logger;
import java.util.regex.*;

import org.congocc.core.Grammar;


/**
 * Entry point.
 */
public final class Main {
    private static Logger logger = Logger.getLogger("congocc");
    public static final String PROG_NAME = "CongoCC Parser Generator";
    public static final String URL = "Go to https://discuss.congocc.org for more information.";
    private static String manifestContent = "", jarFileName = "congocc.jar";
    private static Path jarPath;
    private static final FileSystem fileSystem = FileSystems.getDefault();
    private static final Pattern symbolPattern = Pattern.compile("^(\\w+(\\.\\w+)*)(=(\\w+(\\.\\w+)*))?$");

    static {
        try {
            Enumeration<URL> urls = Main.class.getClassLoader().getResources("META-INF/MANIFEST.MF");
            while (urls.hasMoreElements()) {
                URL url = urls.nextElement();
                InputStream is = url.openStream();
                int available = is.available();
                byte[] bytes = new byte[available];
                is.read(bytes);
                is.close();
                String content = new String(bytes);
                if (content.contains("congocc.app.Main")) {
                    String path = url.getFile();
                    if (path.startsWith("file:")) {
                        path = path.substring(5);
                    }
                    int exclamIndex = path.lastIndexOf('!');
                    if (exclamIndex > 0) {
                        path = path.substring(0, exclamIndex);
                    }
                    jarPath = fileSystem.getPath(path);
                    jarFileName = jarPath.getFileName().toString();
                    manifestContent = content;
                    break;
                }
            }
        } catch (Exception e) {
            // Oh well, never mind!
        }
    }

    static void checkForNewer() {
        if (jarPath != null && Files.exists(jarPath)
             && (jarPath.endsWith("congocc.jar") || jarPath.endsWith("congocc-full.jar")))
           try {
                long jarLastModified = Files.getLastModifiedTime(jarPath).toMillis();
                if (System.currentTimeMillis() - jarLastModified < 3600000L) {
                    // If the current jarfile is less than an hour old, let's not bother.
                    return;
                }
                //URL url = new URL("https://parsers.org/download/congocc.jar");
                URL url = new URI("https://parsers.org/download/congocc.jar").toURL();
                URLConnection connection = url.openConnection();
                connection.setConnectTimeout(1000);
                long lastUpdate = connection.getLastModified();
                if (lastUpdate > jarLastModified) {
                    System.out.println("Found newer version of congocc at " + url);
                    System.out.println("Download it? (y/N)");
                    Scanner scanner = new Scanner(System.in);
                    String response = scanner.nextLine().trim().toLowerCase();
                    if (response.equals("y") || response.equals("yes")) {
                        boolean renamedFileSuccessfully = false;
                        String oldFilename = jarPath.getFileName().toString().replace("congocc",
                                "congocc-" + System.currentTimeMillis());
                        Path oldPath = jarPath.resolveSibling(oldFilename);
                        try {
                            Files.move(jarPath, oldPath);
                            renamedFileSuccessfully = true;
                        } catch (Exception e) {
                            System.out.println("Failed to save older version of jarfile");
                            System.out.println("Possibly directory " + oldPath.getParent() + " is not writeable.");
                            scanner.close();
                            return;
                        }
                        System.out.println("Updating jarfile...");
                        InputStream inputStream = url.openStream();
                        OutputStream fileOS = Files.newOutputStream(jarPath);
                        byte[] data = new byte[1024];
                        int byteContent;
                        while ((byteContent = inputStream.read(data, 0, 1024)) != -1) {
                            fileOS.write(data, 0, byteContent);
                        }
                        fileOS.close();
                        scanner.close();
                        System.out.println("Fetched newer jarfile from server.");
                        if (renamedFileSuccessfully)
                            System.out.println("Older jarfile is at: " + oldPath);
                        System.out.println("Exiting...");
                        System.exit(-1);
                    }
                }
            } catch (Exception e) {
                // Never mind.
            }
    }

    private static final String [] otherSupportedLanguages = new String[] {
        "python",
        "csharp",
        "rust"
    };

    static void usage() {
        List<String> validChoices = new ArrayList<>(Arrays.asList(otherSupportedLanguages));
        validChoices.add(0, "java");
        StringBuilder sb = new StringBuilder();
        int n = validChoices.size();

        for (int i = 0; i < n; i++) {
            sb.append(String.format("'%s'", validChoices.get(i)));
            if (i < (n - 2)) {
                sb.append(", ");
            }
            else if (i == (n - 2)) {
                sb.append(" and ");
            }
        }

        System.out.println("Usage:");
        System.out.println("    java -jar " + jarFileName + " grammarfile");
        System.out.println();
        System.out.println("The following command-line flags are available:");
        System.out.println(" -d <directory>    Specify the directory (absolute or relative to the grammarfile location) to place generated files");
        System.out.println("   For example:   -d ../../src/generated");
        System.out.println("   If this is unset, files are generated relative to the grammar file location.");
        System.out.println(" -lang <language>  Specify the language to generate code in (the default is 'java')");
        System.out.println("                     (valid choices are currently " + sb + ")");
        System.out.println(" -n                Suppress the check for a newer version");
        System.out.println(" -p                Define one or more comma-separated (no spaces) symbols to pass to the preprocessor.");
        System.out.println("   For example:   -p debug,strict");
        System.out.println(" -q                Quieter output");
        System.out.println(" -rust-allow-stubs With -lang rust, replace Java code that cannot be translated to Rust and");
        System.out.println("                   that affects parsing by stubs (reported as warnings) instead of errors.");
        System.out.println("                   The generated parser may then behave differently from the Java parser.");
        System.out.println();
    }

    /**
     * The main program.
     */
    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            bannerLine();
            usage();
            checkForNewer();
            System.exit(1);
        }
        logger.fine(String.format("CongoCC started with command line: %s", String.join(" ", args)));
        Path grammarFile = null, outputDirectory = null;
        String codeLang = "java";
        Map<String, String> preprocessorSymbols = new HashMap<>();
        boolean quiet = false, noNewerCheck = false, rustAllowStubs = false;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.charAt(0) == '-') {
                if (arg.startsWith("--")) arg = arg.substring(1);
                if (arg.equalsIgnoreCase("-p")) {
                    if (i == args.length-1) {
                        System.err.println("-p flag with no preprocessor symbols afterwards");
                        System.exit(-1);
                    }
                    String symbols = args[++i];
                    StringTokenizer st = new StringTokenizer(symbols, ",");
                    while (st.hasMoreTokens()) {
                        String s = st.nextToken().trim();
                        Matcher m = symbolPattern.matcher(s);
                        if (!m.find()) {
                            System.err.printf("-p flag with invalid argument '%s'%n", s);
                            System.exit(-1);
                        }
                        String name = m.group(1);
                        String value = m.group(4);
                        if (value == null) {
                            value = "1";
                        }
                        preprocessorSymbols.put(name, value);
                    }
                }
                else if (arg.equalsIgnoreCase("-d")) {
                    if (i==args.length-1) {
                        System.err.println("-d flag with no output directory");
                        System.exit(-1);
                    }
                    outputDirectory = Paths.get(args[++i]);
                }
                else if (arg.equalsIgnoreCase("-n")) {
                    noNewerCheck = true;
                }
                else if (arg.equalsIgnoreCase("-q") || arg.equalsIgnoreCase("-quiet")) {
                    quiet = true;
                }
                else if (arg.equalsIgnoreCase("-rust-allow-stubs")) {
                    rustAllowStubs = true;
                }
                else if (arg.equalsIgnoreCase("-lang")) {
                    String candidate = args[++i];

                    if (!candidate.equals("java")) {
                        if (!Arrays.asList(otherSupportedLanguages).contains(candidate.toLowerCase())) {
                            System.err.printf("Not a supported code generation language: '%s'%n", candidate);
                            System.exit(-1);
                        }
                        codeLang = candidate.toLowerCase();
                    }
                }
                else if (arg.toLowerCase().startsWith("-jdk")) {
                    System.err.println("The -jdk flag has been removed. It is currently ignored.");
                }
                else {
                    System.err.println("Ignoring unknown flag: " + arg);
                }
            } else {
                if (grammarFile == null) {
                    grammarFile = Paths.get(arg);
                    if (!Files.exists(grammarFile)) {
                        System.err.println("File " + grammarFile + " does not exist!");
                        System.exit(-1);
                    }
                }
                else {
                    System.err.println("Extraneous argument " + arg);
                    System.exit(-1);
                }
            }
        }
        if (rustAllowStubs && !codeLang.equals("rust")) {
            System.err.println("The -rust-allow-stubs flag only applies when generating Rust (-lang rust); it is ignored.");
        }
        if (!noNewerCheck) {
            checkForNewer();
        }
        if (grammarFile == null) {
            System.err.println("No input file specified");
            System.exit(-1);
        }
        if (!Files.exists(grammarFile)) {
            System.err.println("File " + grammarFile + " does not exist!");
            System.exit(-1);
        }
        if (outputDirectory != null) {
            String problem = prepareOutputDirectory(grammarFile, outputDirectory);
            if (problem != null) {
                System.err.println(problem);
                System.exit(-1);
            }
        }
        // The -d value is passed on as it was given: the generator resolves a relative
        // one the same way (AppSettings.resolveOutputDirectory), so it writes where
        // prepareOutputDirectory looked, unless the grammar sets BASE_SRC_DIR, which
        // takes precedence over -d (AppSettings.getParserOutputDirectory).
        int errorcode = mainProgram(grammarFile, outputDirectory, codeLang, quiet, rustAllowStubs, preprocessorSymbols);
        System.exit(errorcode);
    }

    /**
     * Checks the output directory given with {@code -d} before anything is generated,
     * and creates it if it does not exist yet, so that a directory that cannot be used
     * is reported in a few clear lines rather than by a stack trace in the middle of
     * code generation.
     *
     * <p>The directory checked is the one the generator writes to: a relative
     * {@code -d} is resolved against the grammar file's directory, not against the
     * current directory ({@link AppSettings#resolveOutputDirectory}).  Checking the
     * path as given, relative to the current directory, created an empty directory
     * there whenever the generator ran from anywhere else, failed when the current
     * directory could not be written to, and never checked the directory actually
     * written to.</p>
     *
     * @param grammarFile     the grammar file, as given on the command line
     * @param outputDirectory the directory, as given with {@code -d}
     * @return null if the directory exists, or has now been created, and can be written
     *         to; otherwise the error message, which says what is wrong with which
     *         directory, why that directory, how to fix it, and where in this file the
     *         problem was found
     */
    static String prepareOutputDirectory(Path grammarFile, Path outputDirectory) {
        Path directory = AppSettings.resolveOutputDirectory(grammarFile, outputDirectory);
        if (Files.exists(directory) && !Files.isDirectory(directory)) {
            return outputDirectoryProblem(directory, "is not a directory", grammarFile, outputDirectory,
                "remove or rename that file, or give -d another path (a directory that does not exist yet is created)",
                sourceLocation());
        }
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            return outputDirectoryProblem(directory, "cannot be created (" + e + ")", grammarFile, outputDirectory,
                "make sure that every part of that path that exists is a directory you can write to, "
                    + "or give -d another directory",
                sourceLocation());
        }
        if (!Files.isWritable(directory)) {
            return outputDirectoryProblem(directory, "cannot be written to", grammarFile, outputDirectory,
                "give yourself write permission on that directory, or give -d another directory",
                sourceLocation());
        }
        return null;
    }

    /**
     * Words the error message for an output directory that cannot be used.
     *
     * @param directory   the directory, as resolved
     * @param problem     what is wrong with it, to follow "the output directory ... "
     * @param grammarFile the grammar file, as given
     * @param given       the directory, as given with -d
     * @param remedy      how to fix the problem
     * @param location    where the problem was found ({@link #sourceLocation()})
     */
    private static String outputDirectoryProblem(Path directory, String problem, Path grammarFile, Path given,
                                                 String remedy, String location) {
        StringBuilder message = new StringBuilder("Error: the output directory ")
            .append(directory).append(' ').append(problem).append('.')
            .append("\n  It is the directory given with -d ").append(given);
        if (given.isAbsolute()) {
            message.append('.');
        } else {
            // Say why that directory: users often expect a relative path to be
            // relative to the current directory.  (The grammar's directory is the
            // empty path resolved like -d, so that it is computed as -d was.)
            Path grammarDirectory = AppSettings.resolveOutputDirectory(grammarFile, Paths.get(""));
            message.append(", which is relative: CongoCC resolves it against the directory of the grammar file, ")
                .append(grammarDirectory)
                .append(", not against the current directory (an absolute -d is used as it is).");
        }
        return message.append("\n  To fix: ").append(remedy).append('.')
            .append("\n  (Reported by ").append(location).append(')')
            .toString();
    }

    /**
     * @return the method, source file and line that called this method, for error
     *         messages that say where a problem was found
     */
    private static String sourceLocation() {
        // A StackWalker, not a Throwable's stack trace, which a JVM option
        // (-XX:-StackTraceInThrowable) can leave empty.
        return StackWalker.getInstance()
            .walk(frames -> frames.skip(1).findFirst())
            .map(caller -> caller.getClassName() + "." + caller.getMethodName() + "("
                + (caller.getFileName() == null ? "unknown file" : caller.getFileName())
                + (caller.getLineNumber() < 0 ? "" : ":" + caller.getLineNumber()) + ")")
            .orElse(Main.class.getName() + " (location unknown)");
    }

    /**
     * @deprecated Just here for backward compatibility. The jdkTarget parameter is ignored.
     */
    @Deprecated
    public static int mainProgram(Path grammarPath, Path outputDir, String codeLang, int jdkTarget, boolean quiet, Map<String, String> symbols)
    throws IOException {
        return mainProgram(grammarPath, outputDir, codeLang, quiet, symbols);
    }

    /**
     * @param grammarPath The input file
     * @param outputDir The output directory, if this is null, just use the directory where the input file is.
     *                  A relative path is relative to the directory of the input file.
     * @param quiet Whether to be silent (or quiet). Currently does nothing!
     * @return error code
     */
    public static int mainProgram(Path grammarPath, Path outputDir, String codeLang, boolean quiet, Map<String, String> symbols)
      throws IOException {
        return mainProgram(grammarPath, outputDir, codeLang, quiet, false, symbols);
    }

    /**
     * Runs CongoCC on one grammar file.
     *
     * <p>Example (generating a Rust parser, stubbing out untranslatable code):</p>
     * <pre>
     *   int status = Main.mainProgram(Paths.get("Rust.ccc"), null, "rust", true, true, Map.of());
     * </pre>
     *
     * @param grammarPath    the grammar file
     * @param outputDir      the output directory; if null, files are generated next to the grammar.
     *                       A relative path is relative to the grammar file's directory, not to the
     *                       current directory ({@link AppSettings#resolveOutputDirectory}).  Unlike
     *                       the command line, this method does not check the directory first: one
     *                       that cannot be used fails with an {@link IOException}.
     * @param codeLang       the target language: java, python, csharp or rust
     * @param quiet          whether to print less
     * @param rustAllowStubs only for the Rust target: replace Java code that cannot be translated
     *                       by stubs (reported as warnings) instead of reporting errors
     * @param symbols        preprocessor symbols
     * @return 0 on success, 1 if errors were reported (the files may still have been generated)
     */
    public static int mainProgram(Path grammarPath, Path outputDir, String codeLang, boolean quiet,
                                  boolean rustAllowStubs, Map<String, String> symbols)
      throws IOException {
        if (!quiet) bannerLine();
        Grammar grammar = new Grammar(outputDir, codeLang, quiet, symbols);
        grammar.getAppSettings().setRustAllowStubs(rustAllowStubs);
        grammar.parse(grammarPath, "DEFAULT");
        Errors errors = grammar.getErrors();
        grammar.doSanityChecks();
        if (errors.getErrorCount() > 0) {
            outputErrors(grammar, quiet);
            return 1;
        }
        grammar.generateLexer();
        if (errors.getErrorCount() > 0) {
            outputErrors(grammar, quiet);
            return 1;
        }
        grammar.checkUnparsedContent();
        grammar.reportDeadCode();
        grammar.generateFiles();
        if (errors.getErrorCount() > 0 && "rust".equalsIgnoreCase(codeLang)) {
            // The Rust target reports the Java code it cannot translate as
            // errors during code generation; do not claim success then.  (For
            // the other targets the messages are left as they were, so that
            // their output does not change.)
            System.out.println("Parser generated with " + errors.getErrorCount()
                                + " error(s); the generated code is incomplete (see below).");
        } else if (errors.getWarningCount() == 0 && !quiet) {
            System.out.println("Parser generated successfully.");
        } else if (errors.getWarningCount()>0) {
            System.out.println("Parser generated with 0 errors and "
                                + errors.getWarningCount() + " warnings.");
        }
        outputErrors(grammar, quiet);
        return (errors.getErrorCount() == 0) ? 0 : 1;
    }

    static void outputErrors(Grammar grammar, boolean quiet) {
        Errors errors = grammar.getErrors();
        for (String error : errors.getErrorMessages()) {
            System.err.println(error);
        }
        for (String warning : errors.getWarningMessages()) {
            System.err.println(warning);
        }
        if (!quiet) for (String info: errors.getInfoMessages()) {
            System.err.println(info);
        }
    }

    /**
     * This prints the banner line when the various tools are invoked. This
     * takes as argument the tool's full name and its version.
     */
    static public void bannerLine() {
    	System.out.println();
        System.out.println(Main.PROG_NAME + getBuiltOnString());
        System.out.println(Main.URL);
        System.out.println("(type \"java -jar congocc.jar\" with no arguments for help)\n");
        System.out.println();
    }


    static private String getBuiltOnString() {
    	if (manifestContent.equals("")) {
    		return "";
    	}
    	String buildDate = "unknown date";
    	String builtBy = "somebody";
    	StringTokenizer st = new StringTokenizer(manifestContent, ": \t\n\r", false);
    	while (st.hasMoreTokens()) {
    		String s = st.nextToken();
    		if (s.equals("Build-Date")) {
    			buildDate = st.nextToken();
    		}
    		if (s.equals("Built-By")) {
    			builtBy = st.nextToken();
    		}
    	}
    	return " (" + jarFileName + " built by " + builtBy + " on " + buildDate + ")";
    }
}
