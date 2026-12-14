use std::collections::{
    BTreeMap,
    HashMap,
};

struct Wrapper<
    T,
>(T);

fn combine<A, B,>(
    first: A,
    second: B,
) -> (A, B,) {
    (
        first,
        second,
    )
}

impl Wrapper<i32> {
    fn get(
        self,
    ) -> i32 {
        self.0
    }
}

fn main() {
    let pair = combine(
        1,
        2,
    );
    let values = [
        10,
        20,
        30,
    ];
    let boxed: Box<dyn Fn(i32,) -> i32> = Box::new(|x| x);
    let sum = |a: i32, b: i32,| a + b;
    let text = String::from("x").replace(
        "x",
        "y",
    );
    let map: HashMap<String, Vec<u8,>,> = HashMap::new();
    let one = (1,);
    let one_type: (i32,) = one;
    let (single,) = one;
    let [head, tail,] = [1, 2];
    match pair {
        (a, b,) => sum(a, b,),
    };
    if let Some(
        v,
    ) = values.first() {
        print(*v);
    }
}
