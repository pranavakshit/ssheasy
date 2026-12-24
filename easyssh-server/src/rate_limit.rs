use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

#[derive(Clone, Default)]
pub struct RateLimiter {
    buckets: Arc<Mutex<HashMap<String, Vec<Instant>>>>,
}

impl RateLimiter {
    pub fn check(&self, key: &str, max_requests: usize, window_secs: u64) -> bool {
        let now = Instant::now();
        let cutoff = now - Duration::from_secs(window_secs);
        let mut map = self.buckets.lock().unwrap();
        let entry = map.entry(key.to_string()).or_default();
        entry.retain(|t| *t > cutoff);
        if entry.len() >= max_requests {
            return false;
        }
        entry.push(now);
        true
    }
}
