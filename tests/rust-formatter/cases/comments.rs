// Header comment, followed by a blank line.

//! Inner documentation of the crate.

/* A block comment on its own line, before an item. */
/// Documentation of a struct.
struct Settings {
    width: u32, // trailing comment after a field
    height: u32,
}

#[inline] // trailing comment after an attribute
fn area(s: &Settings) -> u32 { // moved to the line after the brace
    let w = s.width; // trailing comment after a statement
    let h = s.height; /* trailing block comment */

    // An own-line comment after a blank line.
    let a = w * h;
    // A comment followed by a blank line.

    if a > 100 {
        log(a);
        // The last line of the inner block.
    } // trailing comment after a closing brace
    let b = a + 1;
    /* A block comment on its own line. */
    match b {
        0 => {}, // the comma before this comment goes
        1 => log(b),
        _ => log(a), // trailing comment after an arm
    }
    a
    // The last line of the function.
}
