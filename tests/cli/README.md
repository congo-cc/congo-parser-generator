# Tests of the command line

These tests check CongoCC's command line, `java -jar congocc.jar`, where its
output directory is concerned: the `-d` flag.

A relative `-d` is relative to the directory of the grammar file, not to the
current directory.  `AppSettings.resolveOutputDirectory` says where it is; the
command line checks that directory, and creates it, before it generates
anything (`Main.prepareOutputDirectory`), and the generator writes there
(unless the grammar sets `BASE_SRC_DIR`, which takes precedence over `-d`).  The
command line once checked, and created, the path relative to the current
directory instead.  Run from anywhere but the grammar's directory, it left an
empty directory behind (the root build's `ppline-gen` left one two levels above
the repository), failed when the current directory could not be written to, and
never checked the directory it actually wrote to, so that one that could not be
used failed later, with a stack trace.

## Running the tests

The tests need a JDK (17 or later) and nothing else.  From the repository root:

```sh
ant test-cli        # these tests
ant test-java       # these tests and the Java parser's
ant test            # these tests and all the examples' tests
```

`ant test-cli` builds `congocc.jar` first.  The tests can also be run by hand,
after `ant jar`:

```sh
javac --release 17 -cp congocc.jar -d build/cli-tests/classes \
      tests/cli/org/congocc/app/OutputDirectoryTest.java
java -cp build/cli-tests/classes:congocc.jar org.congocc.app.OutputDirectoryTest \
     [--jar congocc.jar] [--work build/cli-tests/work]
```

The program empties its work directory first, then prints one `PASS`, `SKIP`
or `FAIL` line per test, each failure with what was expected, what was found,
what the generator printed, and the line of `OutputDirectoryTest.java` that
checked it.  It exits with status 1 if a test failed (2 for a usage error).
What the tests generated stays in `build/cli-tests/work`, one directory per
test, for investigation; `ant clean` removes it.

Three tests need a read-only directory.  Where the file system does not enforce
that, as for root or without POSIX permissions, they are skipped, with the
reason; the other tests run the same code.

## What is tested

The `cli/...` tests run `congocc.jar` as a separate process, from a directory of
their choice, on a small grammar (`Tiny.ccc`, which each test writes), and check
its exit status, where the generated files are, that nothing was written
anywhere else, and, for the errors, each line of the message: what is wrong
with which directory (with the cause that the system gives, checked only up to
the name of its exception class, which can differ between systems), why that
directory, how to fix it, and the line of `Main.java` that found it; and that
no stack trace is printed.

| Tests | What they check |
|---|---|
| `resolve/...` | `AppSettings.resolveOutputDirectory`, called directly: an absolute directory is used as it is; a relative one, `.` and the empty path are resolved against the grammar's directory and normalized; a relative grammar path is relative to the current directory; a grammar path that is a root directory; null arguments. |
| `cli/relative-d-from-another-directory/<language>` | For Java, Python, C# and Rust: a relative `-d`, run from another directory, is written next to the grammar, and the current directory stays empty. |
| `cli/relative-d-with-parent-components` | `-d ../../build/generated-java` run from two levels above the grammar, as the root build's `ppline-gen` once ran: written to the intended directory, and nothing is created outside the "repository". |
| `cli/relative-d-from-the-grammar-directory` | Run from the grammar's directory, as the examples' Ant builds run it: unchanged. |
| `cli/read-only-current-directory` | A current directory that cannot be written to does not matter. |
| `cli/absolute-d`, `cli/no-d`, `cli/empty-d-is-the-grammar-directory` | An absolute `-d`, no `-d` and an empty `-d` behave as they always did. |
| `cli/existing-directory-is-kept` | An existing output directory is used, and what it holds is left alone. |
| `cli/d-names-a-file` | A `-d` that names a file: the error message, exit status 255, nothing generated, no stack trace. |
| `cli/d-cannot-be-created` | A `-d` whose path goes through a file: the error message, with the cause. |
| `cli/d-cannot-be-created-in-a-read-only-directory` | The grammar's directory is read-only, so a relative `-d` cannot be created: the error message. |
| `cli/d-cannot-be-written-to` | An existing output directory that is read-only: the error message. |
| `cli/d-without-a-value` | `-d` with nothing after it: the existing message. |
