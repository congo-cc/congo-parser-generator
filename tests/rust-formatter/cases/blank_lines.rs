


use std::fmt;



const LIMIT: u32 = 10;
const OTHER: u32 = 20;

fn first() -> u32 {
    let a = LIMIT;


    let b = OTHER;
    if a < b {
        let c = a + b;

        print(c);
    }

    a
}


fn second() {}



