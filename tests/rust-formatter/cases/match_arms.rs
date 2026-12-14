fn classify(n: i32, flag: bool) -> &'static str {
    match n {
        0 => "zero",
        1 => { log("one"); "one" }
        2 => {},
        3 => 'done: { if flag { break 'done; } log("three"); },
        4 => unsafe { log("four"); risky() },
        5 => loop { log("five"); break "five"; }
        6 if flag => match n % 2 { 0 => "even", _ => "odd" }
        #[allow(unreachable_patterns)]
        7 | 8 => "seven or eight",
        _ => "other"
    }
}

fn empty(n: i32) {
    match n {}
}
