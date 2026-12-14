# Tests of the Rust formatter

These tests check `org.congocc.codegen.rust.RustFormatter`, which formats Rust
source code after the [Rust Style Guide](https://doc.rust-lang.org/style-guide/).
For the code that these tests hold, its output is the same as that of `rustfmt`
(edition 2024).  The formatter is a tool of its own, called from Java or from
the command line:

```java
Crate crate = CongoCCParser.parseRustFile("demo.rs", source);  // ParseException if source is not valid Rust
String formatted = new RustFormatter().format(crate);
```

```sh
java -cp congocc.jar org.congocc.codegen.rust.RustFormatter demo.rs
```

CongoCC's Rust target does not use it: `FilesGenerator.outputRustFile` writes
the generated Rust code as it is.

## Running the tests

The tests need a JDK (17 or later) and nothing else: neither `rustc` nor
`cargo`, and `rustfmt` only to write the expected output of a new case.  From
the repository root:

```sh
ant test-rust-formatter -Drust.enabled=true          # all the tests
ant test-rust-formatter -Drust.enabled=true -Drust-formatter.args="-only cases/comments"   # some of them
ant test-rust -Drust.enabled=true                    # these tests and the other Rust tests
```

Without `-Drust.enabled=true`, the target does nothing, as the other Rust
targets do.  `ant test-rust-formatter` builds `congocc.jar` first.  The tests
can also be run by hand, after `ant jar`:

```sh
javac --release 17 -cp congocc.jar -d build/rust-formatter-tests/classes \
      tests/rust-formatter/org/congocc/codegen/rust/RustFormatterTest.java
java -cp build/rust-formatter-tests/classes:congocc.jar \
     org.congocc.codegen.rust.RustFormatterTest [--repo .] [--work build/rust-formatter-tests/actual] [--only <text>]...
```

`--only` (or `-only`) runs the tests whose name contains the text; it can be
repeated.  The program prints one `PASS` or `FAIL` line per test, each failure
with what was expected, what was found, and the line of `RustFormatterTest.java`
that checked it.  When a golden file differs, the failure shows the first line
that differs, the expected line and the actual one written as Java string
literals, so that trailing spaces, tabs and a missing or extra newline can be
seen; the whole output is written to `build/rust-formatter-tests/actual`, which
`ant clean` removes.  The program exits with status 1 if a test failed, and 2
for a usage error (an `--only` that selects no test is one).

## What is tested

| Tests | What they check |
|---|---|
| `cases/<name>` | `cases/<name>.rs`, formatted, gives `cases/<name>.expected`, character for character. |
| `cases/<name>/again` | Formatting `cases/<name>.expected` gives it back unchanged: formatted code stays as it is. |
| `cases` | The directory holds at least one case. An input without its expected file, or an expected file without its input, is a failed test (`cases/<name>`) that names the missing file. |
| `invalid/<name>` | `invalid/<name>.rs` is not valid Rust: parsing it throws `ParseException`, whose message contains each line of `invalid/<name>.error` (the file, line and column of the error, what was found and what was expected). The pairing of the files is checked as for `cases`. |
| `invalid/<name>/command-line` | The command line, `RustFormatter.main`, reports the same error. |
| `api/...` | `RustFormatter.format(Node)`: the example of the class comment; `null` and a tree that another parser built are rejected with a message that says what to pass; empty input; exactly one newline at the end; an instance formats one tree after another; a subtree, and a token, format on their own; the cases that the golden files cannot hold (below). |
| `command-line/...` | `RustFormatter.main` prints the formatted file, prints how to use it when given no file, and reports a file that does not exist. |

The cases:

| Case | What it covers |
|---|---|
| `hello`, `match_if` | The first two cases: a function, a `match` with a block arm, `if` and `else`. |
| `match_arms` | Each arm on a line of its own, and its comma as rustfmt writes it: none after a plain block or a labeled one (a comma in the source is dropped), one after any other body (an `unsafe` block, a loop, a nested `match`, an expression), the last arm included. Guards, an attribute on an arm, an empty `match`. |
| `match_struct_pattern` | A struct pattern written over several lines keeps `} =>` on one line. |
| `trailing_commas` | A list laid out one item per line in the source, with a trailing comma, joined onto one line loses its trailing comma: call arguments, parameters, generic parameters and arguments, tuples and tuple patterns, slice and tuple-struct patterns, arrays, use groups, closure parameters, `Fn(..)` sugar. A one-element tuple, tuple type and tuple pattern keep theirs: Rust needs it. |
| `comments` | A comment after code stays after it, after a `;`, a `}`, an attribute's `]`, a field's comma and an arm's comma; one right after the `{` of a block moves to the block's first line. Comments on lines of their own, before and after blank lines, a block comment on a line of its own, a comment as the last line of a block. |
| `block_comments` | A block comment on a line of its own, at the start of the file, after a line comment, before a match arm and between items: the code after it starts a new line, after the blank lines of the source. A block comment inside an argument list stays there. |
| `blank_lines` | Runs of blank lines become one; none at the start or the end of the file; blank lines hold no spaces. |
| `attributes` | Inner and outer attributes, each on a line of its own. |
| `use_groups` | Use groups, `self`, globs, renames. |
| `closures` | Closures with and without types, `move`, a block body, closures as arguments. |
| `generics` | Lifetimes, bounds, a turbofish, nested generic types, comparisons next to generics. |
| `long_lines` | A call longer than 100 columns is laid out one argument per line, with a trailing comma. |
| `empty` | An empty file gives a single newline. |

## Adding a case

1. Write the input, `cases/<name>.rs`.
2. Write its expected output with rustfmt (the existing files were written
   with rustfmt 1.10.0):
   ```sh
   rustfmt --edition 2024 --emit stdout < tests/rust-formatter/cases/<name>.rs \
           > tests/rust-formatter/cases/<name>.expected
   ```
3. Run the tests.  If `cases/<name>` fails, the formatter differs from rustfmt
   on the input: fix the formatter, or, for one of the differences below that
   the formatter does not try to remove, change the input to avoid it (or check
   the case with an `api/...` test).  Do not edit an expected file by hand to
   make it match the formatter.

An unparseable input goes in `invalid/<name>.rs`, with the lines that the
parser's error message must contain in `invalid/<name>.error`.

## Where the formatter differs from rustfmt

The cases avoid these differences, which the formatter does not remove:

* The arguments of a macro keep a trailing comma (`vec![1, 2,]`): only the
  macro knows what its arguments mean.  This one is deliberate, and
  `api/macro-arguments-keep-their-commas` checks it.
* rustfmt's width heuristics are not implemented: rustfmt keeps a short
  `if c { a } else { b }`, a short struct literal (`Self { a, b }`) or enum
  struct variant on one line, where the formatter writes a line for each
  statement or field.  rustfmt wraps an `if` used as a match arm's body in a
  block.
* A function-pointer type gets a space before its parameters: `fn (i32) -> i32`.
* `use` declarations are not sorted.
* rustfmt removes blank lines right after a `{` and right before a `}`; the
  formatter keeps one.
* rustfmt aligns consecutive trailing comments, and keeps the comment of a block
  that holds only a comment on the line of its `{`.
* Code that the source wrote on the same line as a block comment that starts
  the line stays on that line when nothing before the comment ended a line
  (after a line comment, or at the start of a file), as in `/* c */ run();`;
  rustfmt moves the code to the next line.  The formatter starts a new line
  after such a comment only where the source had a line break, and
  `api/code-on-a-block-comments-line-stays-there` checks it.
* A comment that the source put on a line of its own inside a list (call
  arguments, for example) keeps a line of its own, at the indentation of the
  statement; rustfmt joins it to the list: `foo(/* c */ a, b)`.
* The tuple fields of a tuple struct are written one per line:
  `struct Point(i32,` then `i32);`.
* A `where` clause is joined onto the line of the signature.
* The bars of a closure inside a macro invocation get spaces: `| x |`.
* A line longer than 100 columns is broken only at the outermost bracket
  group that holds commas, and the break can produce code that is not valid
  Rust (a break inside generics, or a comma added after a `;`).
* A file that holds only comments formats to an empty file.
