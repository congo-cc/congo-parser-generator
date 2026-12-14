/* Licensed under the MIT license. */

use std::fmt;

fn main() {
    // A line comment, then a block comment on a line of its own.
    /* step one */
    run();

    /* After a blank line. */
    let value = compute(1, /* inline */ 2);
    /* Before a blank line. */

    report(value);
    match value {
        // Before an arm.
        /* also before the arm */
        0 => run(),
        _ => {}
    }
}

fn first() {}
// A line comment between items.
/* A block comment between items. */
fn second() {}
