# RustFormatter: `ant test-rust-formatter` passes again; match arms, trailing commas and comments follow rustfmt

## Summary

`ant test-rust-formatter -Drust.enabled=true` failed.  It now passes, with 54
tests where it had 2.  The tests check `org.congocc.codegen.rust.RustFormatter`
against rustfmt (edition 2024), against input that is not valid Rust, and
through its Java API and its command line.

Three problems were behind the failure, each hidden by the one before:

1. **The test did not compile.**  `RustFormatterTest` calls
   `new RustFormatter().format(crate)`, which no longer existed.  PR #243
   (`e5a3584`, 2026-05-18) added that method together with the test and its
   two golden files.  The next day, `227628a` replaced the whole formatter with
   a rewrite begun before #243, which kept only `main` and the package-private
   `formatFile`.
2. **Both golden files ended with a blank line** that rustfmt does not write: a
   formatted file ends with exactly one newline.
3. **The formatter wrote all of a `match`'s arms on one line**, as in
   `0 => 0, _ => {`.

The change:

* brings back a public entry point, `format(Node)`, which the test and any Java
  caller use;
* writes each match arm on a line of its own, with the commas that rustfmt
  writes after arms, and keeps `} =>` together after a struct pattern;
* drops the trailing comma of a list that it joins onto one line;
* fixes four pre-existing comment bugs, found during the work and each
  approved; the first would otherwise have spread to match arms, moving an
  arm's trailing comment to a line of its own;
* replaces the test with one that has 12 new golden cases whose expected output
  is rustfmt's, unparseable input, and tests of the API and the command line;
  compiles it into a directory of its own, and runs it from `ant test-rust`;
* corrects `docs/rust-target-hybrid-pr.md`, which still used `-Drust.on=true`
  (the property is `rust.enabled` since `cc99628`).

Over 258 Rust files of the repository, the output of the formatter is now
closer to rustfmt's for 240 files and further from it for none (see
[Verification](#verification)).  Code generation does not change: the Rust
target does not use `RustFormatter` (`FilesGenerator.outputRustFile` writes the
generated code as it is), and the generated files of all four languages are
byte for byte the same as before.

## Changes

### `RustFormatter.format(Node)`

```java
Crate crate = CongoCCParser.parseRustFile("hello.rs", "fn main(){\nprint!(\"Hello\");\n}\n");
String formatted = new RustFormatter().format(crate);
// formatted is "fn main() {\n    print!(\"Hello\");\n}\n"
```

* `public String format(Node node)` formats a tree that the Rust parser built,
  usually the `Crate` that `CongoCCParser.parseRustFile` returns, and returns
  the text.  The text has `\n` line ends and ends with exactly one newline; an
  empty file gives `"\n"`, as with rustfmt.  Lines longer than 100 columns are
  broken by the existing `wrapLongLines`, as before.
* Each call starts afresh (`reset()`), so an instance can format one tree after
  another.  An instance is not thread-safe, as before.
* Any node of the tree can be formatted on its own: it starts at indentation 0,
  with the comments before its first token.
* Input checking: `null`, or a tree that another parser built (its token source
  is not the `RustLexer`), throws `IllegalArgumentException` with a message
  that says what to pass instead.  A tree of another parser would otherwise
  format, without an error, to an empty string.  Input that is not valid Rust
  never reaches `format`: the parser throws `ParseException`, whose message
  gives the file, line and column.
* `formatFile`, which `main` calls, now calls `format`.  It ran the same steps
  (visit, wrap long lines, end with a newline), so the output of the command
  line changes only where the formatting rules below change it.
* The class comment has a usage section with this example.  It also corrects
  the claim that the class keeps the interface of the formatter it replaced: it
  kept `main` and `formatFile`, and `format(Node)` is now back.

### Match arms

| Source | Before | After (rustfmt agrees) |
|---|---|---|
| <pre>match n {<br>    0 => 0,<br>    1 => { log(n); n }<br>    2 => {},<br>    _ => loop { break 1; }<br>}</pre> | <pre>match n {<br>    0 => 0, 1 => {<br>        log(n);<br>        n<br>    }<br>    2 => {}, _ => loop {<br>        break 1;<br>    }<br>}</pre> | <pre>match n {<br>    0 => 0,<br>    1 => {<br>        log(n);<br>        n<br>    }<br>    2 => {}<br>    _ => loop {<br>        break 1;<br>    },<br>}</pre> |

* **Each arm starts a new line.**  The comma that ends an arm is a child of the
  `MatchExpression` node (the parser does not keep `MatchArm` nodes for most
  arms), and it now starts a new line, as the comma after a struct field
  already did (`isMatchArmComma`).
* **Arm commas follow rustfmt** (its `arm_comma`), not the source, through a new
  `visit(MatchExpression)`.  After an arm whose body is a plain block
  (`{ ... }`) or a labeled one (`'a: { ... }`), there is no comma: a comma in
  the source is dropped.  Every other arm gets one, the last arm included,
  where the source has none.  Rust lets the source leave it out after the last
  arm and after an arm whose body ends with a block, such as a loop, an
  `unsafe` block or a nested `match`.  A loop parses as a `LabeledBlock`, with
  or without a label, so a labeled block is recognized by its children: a
  `LoopLabel` and a `BlockExpression`.
* **`} =>` stays together** (gap 1).  A `=>` after a `}` now stays on the line of
  the `}`, as `;`, `,`, `)`, `else` and others already did.  The `}` closes a
  struct pattern written over several lines:

  ```rust
  Command::Run {
      configuration_file_path,
  } => configuration_file_path.len(),
  ```

  Before, the `=>` started a line of its own, and the arm after it joined the
  body's line.

### Trailing commas (gap 2)

The formatter joins a list that the source wrote one item per line onto one
line.  It kept the trailing comma, as in `execute_run(..., stderr_socket,)`;
rustfmt writes a trailing comma only in a list laid out one item per line.  The
comma is now dropped when the closing delimiter follows on the same line, for:
call and method arguments, function parameters, the parameters of function
pointer types and of `Fn(..)` sugar, tuple-struct and slice patterns, arrays,
use groups, generic parameters and arguments, closure parameters, and tuples,
tuple types and tuple patterns of two or more elements
(`isDroppableTrailingComma`).  Two commas are kept on purpose:

* the comma of a one-element tuple, `(a,)`: without it, `(a)` is just `a`;
* the commas in a macro's arguments (`vec![1, 2,]`): the parser keeps them as a
  token tree, and only the macro knows what they mean.

When a joined line is longer than 100 columns, `wrapLongLines` breaks it one
item per line again and adds the trailing comma back, as before.

### Match-arm commas (gap 3)

Covered under [Match arms](#match-arms): no comma after a plain or labeled
block, one after every other body, the last arm included.

### Comments

The match-arm change would have moved the trailing comment of an arm
(`0 => 0, // zero`) to a line of its own, through the first of these
pre-existing bugs.  The four were found during the work and fixed with
approval, the fourth after a first review of this change.

| Source | Before | After (rustfmt agrees) |
|---|---|---|
| <pre>struct S {<br>    a: u32, // field a<br>}<br><br>#[inline] // attribute<br>fn f() {<br>    let x = 1; // statement<br>    if x > 0 {<br>        g(x);<br>        // last line<br>    } // after the brace<br>    let y = 2;<br><br>    /* block */<br>    h(y);<br>}</pre> | <pre>struct S {<br>    a: u32,<br>    // field a<br>    }<br><br>#[inline]<br>// attribute<br>fn f() {<br>    let x = 1;<br>    // statement<br>    if x > 0 {<br>        g(x);<br>        // last line<br>        }<br>    // after the brace<br>    let y = 2;<br>    /* block */<br>    ␠␠␠␠<br>    h(y);<br>}</pre> | <pre>struct S {<br>    a: u32, // field a<br>}<br><br>#[inline] // attribute<br>fn f() {<br>    let x = 1; // statement<br>    if x > 0 {<br>        g(x);<br>        // last line<br>    } // after the brace<br>    let y = 2;<br><br>    /* block */<br>    h(y);<br>}</pre> |

(`␠` marks a space that the old output had on an otherwise blank line.)

1. **A trailing comment was moved to a line of its own** after a `;`, a `}`, an
   attribute's `]` or the comma of a struct field: wherever the next code
   would start a new line.  A comment keeps its place now, as rustfmt keeps it.
   The one exception is rustfmt's too: a comment right after the `{` that opens
   a block moves to the block's first line (`afterBlockOpening`).  The same
   applies to one-line `/* */` comments.
2. **After a comment, the `}` that closes a block was indented one level too
   deep** (143 times in 44 of the 258 files).  The comment's newline had
   already indented the next line at the block's level; the line of the `}` is
   now indented again, at the level of the `}` (`reindentCurrentLine`).  The
   same fix covers a block that holds only a `/* */` comment, whose `}` was
   joined to the comment, as in `fn f() {` then `/* c */}`: a block comment
   now clears the flag that marks an empty block, `{}`.  (A line comment ends
   its line, so the re-indented `}` after one needs nothing more.)
3. **Blank lines around comments.**  The newlines between the last code token
   and the next one were counted together, from the code token, so the
   newlines on the two sides of a comment on a line of its own added up to a
   blank line that the source did not have; and a blank line before a comment
   was written after it.  The gap is now counted from the end of the last
   token or comment (`lastSourceEnd`), and a line comment's own newline, which
   its token includes, is counted with the gap after it.  Blank lines are also
   written without the indentation's spaces (`emitPendingBlankLines`): on the
   258 files, the old output had 18,595 lines that held only spaces, the new
   output has none.
4. **Code after a block comment that has a line of its own joined the
   comment's line** when nothing before the comment had ended a line: after a
   line comment, or at the start of a file, as with a license header.  A blank
   line after such a comment was lost with it.

   | Source | Before | After (rustfmt agrees) |
   |---|---|---|
   | <pre>/* License */<br><br>use std::fmt;<br><br>fn main() {<br>    // note<br>    /* step */<br>    run();<br>}</pre> | <pre>/* License */ use std::fmt;<br><br>fn main() {<br>    // note<br>    /* step */ run();<br><br>}</pre> | <pre>/* License */<br><br>use std::fmt;<br><br>fn main() {<br>    // note<br>    /* step */<br>    run();<br>}</pre> |

   (The blank line before the old output's `}` came from bug 3.)  Code that
   the source put on a later line than a one-line block comment that starts
   its line now starts a new line, after the source's blank lines
   (`blockCommentOnOwnLine`, read by `needsNewlineBefore`).  Only a line break
   of the source counts: code that the source wrote on the comment's own line
   stays there (rustfmt would move it; see
   [below](#differences-from-rustfmt-that-remain-not-changed)), and a block
   comment after other code on its line, as in `f(a, /* c */ b)`, changes
   nothing.  Before, such code started a new line only when the code before
   the comment, a `;` for example, had asked for one.

### Tests

The test is now `tests/rust-formatter/org/congocc/codegen/rust/RustFormatterTest.java`
(package `org.congocc.codegen.rust`), with a README.  It replaces
`tests/rust-formatter/RustFormatterTest.java` (default package).

* **Golden files.**  Each `cases/<name>.rs` must format to `cases/<name>.expected`,
  character for character, and each expected file must format to itself.
  Every expected file is rustfmt's output for the input (rustfmt 1.10.0,
  `--edition 2024`), so the tests also check that the formatter agrees with
  rustfmt where it is meant to.  `hello.expected` and `match_if.expected` lost
  their final blank line (problem 2); 12 cases are new: `match_arms`,
  `match_struct_pattern`, `trailing_commas`, `comments`, `block_comments`,
  `blank_lines`, `attributes`, `use_groups`, `closures`, `generics`,
  `long_lines`, `empty`.
* **Unparseable input.**  Each `invalid/<name>.rs` must throw `ParseException`,
  from the API and from the command line, with a message that contains each
  line of `invalid/<name>.error`: the file, line and column, what was found and
  what was expected.  Four cases: a missing `)`, a missing `}`, a missing
  expression and an unterminated string.
* **API and command line**: the class comment's example; `null` and a Python
  tree rejected, with the exact message; empty input; one newline at the end;
  an instance reused; a subtree and a token formatted on their own; the trailing
  comma of a function-pointer type; macro arguments that keep their commas; a
  block comment inside an expression that stays there; code that the source
  wrote on the line of a block comment, which stays there too; a block that
  holds only a comment; `main` printing the formatted file, its usage message,
  and a file that does not exist.
* **Stricter than before.**  An input without its expected file, an expected
  file without its input, and an empty case directory are failures, where the
  old test skipped a case without its expected file.  A failure shows the first
  line that differs, with both lines written as Java string literals, so that
  trailing spaces and missing newlines can be seen, and the whole output is
  saved under `build/rust-formatter-tests/actual`.  The program prints `PASS`
  or `FAIL` per test with the line of the test that failed, and exits with
  status 1 if a test failed, 2 for a usage error, as `tests/cli` and
  `tests/rust-codegen` do; `--only` selects tests by name.

### Build

* `test-rust-formatter` compiles the test into `build/rust-formatter-tests/classes`,
  with `release="17"`, as `test-cli` and `test-rust-codegen` do.  It used to
  compile into `build/`, from which `ant jar` makes `congocc.jar`: with its new
  package, the test would have gone into the jar.  The test runs from the
  repository root (`dir="${basedir}"`, `--repo ${basedir}`), and
  `-Drust-formatter.args="-only <text>"` passes options to it.  It still runs
  only with `-Drust.enabled=true`, and still needs neither `rustc` nor `cargo`.
* `test-rust` now runs `test-rust-formatter` too, after `test-rust-codegen`.

### Documentation

* `docs/rust-target-hybrid-pr.md` (gap 4): `-Drust.on=true` becomes
  `-Drust.enabled=true` in its four places, and the commands for
  `examples/rust` (`test-rust`, `test-all`, `bench`) get the flag too, since
  those targets now need it.  The pre-existing issue "`ant test-rust-formatter`
  fails" points to this change.
* `tests/rust-formatter/README.md` (new): how to run the tests, what each test
  and case checks, how to add a case, and where the formatter still differs
  from rustfmt.

## Files changed

| File | Change |
|---|---|
| `src/java/org/congocc/codegen/rust/RustFormatter.java` | `format(Node)`, `reset()`, `endWithOneNewline()`; `formatFile` calls `format`; `visit(MatchExpression)` and the arm commas; `} =>`; trailing commas; the four comment fixes; documentation. |
| `tests/rust-formatter/org/congocc/codegen/rust/RustFormatterTest.java` | New test program (replaces `tests/rust-formatter/RustFormatterTest.java`, deleted). |
| `tests/rust-formatter/cases/hello.expected`, `match_if.expected` | Final blank line removed. |
| `tests/rust-formatter/cases/*.rs`, `*.expected` (24 new files) | 12 new golden cases. |
| `tests/rust-formatter/invalid/*.rs`, `*.error` (8 new files) | 4 unparseable inputs and their errors. |
| `tests/rust-formatter/README.md` | New. |
| `build.xml` | `test-rust-formatter` reworked; `test-rust` runs it. |
| `docs/rust-target-hybrid-pr.md` | `rust.on` becomes `rust.enabled`; pointer to this change. |
| `docs/rust-formatter-fix-pr.md` | This document. |
| `congocc.jar` | Rebuilt (it is tracked, and was already modified before this change). |

## Verification

Before the change, the test suites were run and the generated output of every
grammar for every language was saved, for comparison.

| Suite | Before | After |
|---|---|---|
| `ant test-rust-formatter -Drust.enabled=true` | fails: `RustFormatterTest.java` does not compile | pass: 54 tests |
| `ant test-cli` | pass | pass: 23 tests |
| `ant test` | pass | pass, with the same summary lines |
| `ant test-rust -Drust.enabled=true` (now runs `test-rust-formatter` too) | pass | pass: the same results (696 Rust tests in 42 `cargo test` runs, the 44 tests of `test-rust-codegen`), plus the 54 formatter tests |
| Generated output of every grammar for Java, Python, C# and Rust (`snapshot-generated-output`, `compare-generated-output`) | | the same: 252 grammar/language outputs identical, byte for byte |

**Each change is tested.**  Each part of the change was undone in turn, in a
copy of the formatter (24 such mutations: each comment fix, each comma rule,
`} =>`, the checks of `format`, `reset()`, and so on), and the tests run against
the copy: each mutation made at least one test fail.  The test program was also
checked against broken test data (an expected file with a trailing space, a
missing expected file, a missing input, an empty case directory, an `.error`
line that the message does not contain, valid input among the invalid cases)
and bad arguments: each gives the failure, the message and the exit status
described above, and a failed test fails the Ant build.

**Corpus.**  The formatter, before and after, and rustfmt formatted the 258
`.rs` files of the repository's generated crates and `examples/rust/testfiles`
(rustfmt cannot format 3 of them):

| | Before | After | rustfmt |
|---|---|---|---|
| Files formatted | 258 | 258 | 255 |
| Lines that differ from rustfmt's (255 files, counted with `difflib`) | 240,385 | 180,335 | |
| Files closer to rustfmt / further / the same distance | | 240 / 0 / 1 | |
| Lines that hold only spaces | 18,595 | 0 | 0 |
| Commas (255 files) | 262,090 | 252,033 | 252,859 |
| Files whose output differs from the before output other than in whitespace and commas | | 0 | |
| Files whose number of comments changed | | 0 | |
| Output that formats differently again (of which: does not parse) | 56 (43) | 44 (32) | |

The file at the same distance, `examples/rust/testfiles/join.rs`, changed
only for the better: a blank line from the source that rustfmt keeps too, and
lines of spaces now empty.  The last row comes from `wrapLongLines`, which can
produce code that is not valid Rust (see below); the change makes it rarer.
Of the 258 files, the fourth comment fix changes one,
`examples/rust/testfiles/comment.rs`, which rustfmt cannot format (a doc
comment in it documents nothing): three items that followed block comments
on lines of their own, once joined to them, now start their own lines, with
the blank lines of the source.  The numbers above do not change.

## Differences from rustfmt that remain (not changed)

These are outside this change; the test cases avoid them, and
`tests/rust-formatter/README.md` lists them.

* **Code that the source wrote on the line of a block comment that starts the
  line** stays there when nothing before the comment ended a line (after a
  line comment, or at the start of a file): `/* c */ run();`.  rustfmt moves
  the code to the next line.  The fourth comment fix, as approved, keeps only
  the source's line breaks.  Dropping the `sawSourceNewline` condition of its
  rule would follow rustfmt for statements and items.  But inside a list,
  where rustfmt joins the comment to the list (next bullet), the formatter
  would then split `/* c */ a` as well.
* **A comment that the source put on a line of its own inside a list** (call
  arguments, for example) keeps a line of its own, at the indentation of the
  statement; rustfmt joins it to the list: `foo(/* c */ a, b)`.
* **`wrapLongLines` can produce code that is not valid Rust**: it breaks a line
  inside generics (`HashMap<NodeIdentifier,` then `Vec<NodeIdentifier>> = ...`)
  and can add a comma after a `;`.
* **A file that holds only comments formats to an empty file**: the parse tree
  of a file with no items holds no token that the comments precede.
* **Tuple structs** are broken over lines: `struct Point(i32,` then `i32);`.
* **A `where` clause** is joined onto the signature's line, with a trailing
  comma.
* **The bars of a closure inside a macro invocation** get spaces: `| x |`.
* **rustfmt's width heuristics** are not implemented: it keeps short blocks,
  struct literals (`Self { a, b }`), struct patterns and enum struct variants
  on one line, and flattens `{ n }` to `n` in a match arm.
* **Blank lines right after `{` or before `}`** are kept; rustfmt removes them.
* rustfmt aligns consecutive trailing comments, sorts `use` declarations, keeps
  the comment of a block that holds only a comment on the line of its `{`, and
  writes function-pointer types as `fn(i32)`, where the formatter writes
  `fn (i32)`.
* **`main`** lets a `ParseException` or `NoSuchFileException` end the program
  with a stack trace, as before.

## Notes for the reviewer

* Nothing is committed or staged.  `tests/rust-formatter/RustFormatterTest.java`
  is deleted from the working tree only.
* `isBlockBody` decides from the parse tree, not the source text, whether an
  arm's body is a block; `isDroppableTrailingComma` decides from the node that
  holds the comma.  Both depend on node names of `examples/rust/Rust.ccc`
  (`MatchExpression`, `LabeledBlock`, `CallParams`, ...), as the rest of the
  formatter does.
* The README says that the output is rustfmt's "for the code that these tests
  hold": the formatter is a token-stream formatter with a fixed set of rules,
  not a reimplementation of rustfmt.

  🤖 Generated with [Claude Code](https://claude.com/claude-code)
