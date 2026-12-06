# Rust Parser for the Rust Language

This directory contains a number of Java and Rust examples, including the benchmarking of Java and Rust parsers the Rust Language.

## Rust Language Parsers Testing

```
ant clean      // deletes org, rust-rustparser, rust-harness/target, tree-dump, *.class
ant compile    // compiles java parser for rust language, creates org.parser.rust package
ant test       // tests java parser for rust language

ant compile-tree-dump    // compiles TreeDump.java (used below)

ant rust-gen             // generates source code for rust parser for rust language in rust-rustparser directory;
                         // creates and populates rust-rustparser/test-data
ant compile-rust         // cargo build --release rust-harness and a local, embedded rust-rustparser
ant test-rust            // cargo test --release; java TreeDump; runs test-harness compare (all input from testfiles dir) 
ant bench                // times java TreeDump and test-harness bench on testfiles input
```

## Standalone Rust Parser for Rust Language

```
cd rust-rustparser
cargo build --release                // compile rust parser
cargo test --release -- --nocapture  // tests rust parser against *.rs in test-data subdirectory
```

