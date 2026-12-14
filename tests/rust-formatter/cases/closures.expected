fn main() {
    let add = |a: i32, b: i32| a + b;
    let double = |x| x * 2;
    let constant = || 42;
    let owned = String::from("text");
    let consume = move || owned.len();
    let described = |value: i32| -> String {
        let text = value.to_string();
        text
    };
    let numbers: Vec<i32> = (1..10).filter(|n| n % 2 == 0).map(|n| double(n)).collect();
    let total = numbers.iter().fold(0, |acc, n| acc + n);
    let pairs = numbers.iter().map(|&n| (n, add(n, 1)));
    print(total, constant(), consume(), described(3), pairs);
}
