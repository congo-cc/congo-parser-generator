#![allow(dead_code)]
#![cfg_attr(test, allow(unused))]

#[derive(Debug, Clone, PartialEq)]
#[repr(C)]
pub struct Point {
    #[doc = "The horizontal coordinate."]
    pub x: i32,
    pub y: i32,
}

#[cfg(test)]
mod tests {
    #[test]
    fn it_works() {
        #[allow(unused_variables)]
        let unused = 1;
        assert_eq!(2 + 2, 4);
    }
}
