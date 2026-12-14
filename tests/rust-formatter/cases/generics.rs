use std::collections::HashMap;

pub struct Cache<'a, K: Eq + std::hash::Hash, V> {
    entries: HashMap<K, Vec<&'a V>>,
    capacity: usize,
}

impl<'a, K: Eq + std::hash::Hash, V> Cache<'a, K, V> {
    pub fn new(capacity: usize) -> Self {
        Cache::<'a, K, V>::with_entries(HashMap::new(), capacity)
    }

    fn with_entries(entries: HashMap<K, Vec<&'a V>>, capacity: usize) -> Self {
        Self::build(entries, capacity)
    }
}

fn largest<T: PartialOrd + Copy>(items: &[T]) -> Option<T> {
    let parsed = "5".parse::<u32>().ok();
    let nested: Vec<Vec<Option<u8>>> = Vec::new();
    let less = items.len() < 2 && parsed > Some(3) && nested.len() >= 0;
    if less {
        return None;
    }
    items.first().copied()
}
