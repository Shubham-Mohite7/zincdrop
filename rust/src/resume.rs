use std::collections::BTreeSet;
use std::fs;
use std::path::{Path, PathBuf};

/// Persists completed chunk indices per file so interrupted transfers can resume.
pub struct ResumeStore {
    state_path: PathBuf,
    completed: BTreeSet<(u32, u32)>,
}

impl ResumeStore {
    pub fn load(state_dir: &str, session_tag: &str) -> Self {
        let dir = Path::new(state_dir);
        let _ = fs::create_dir_all(dir);
        let state_path = dir.join(format!("resume_{session_tag}.bin"));
        let mut completed = BTreeSet::new();

        if let Ok(data) = fs::read(&state_path) {
            for chunk in data.as_chunks::<8>().0 {
                let file_idx = u32::from_be_bytes(chunk[0..4].try_into().unwrap());
                let chunk_idx = u32::from_be_bytes(chunk[4..8].try_into().unwrap());
                completed.insert((file_idx, chunk_idx));
            }
        }

        Self {
            state_path,
            completed,
        }
    }

    pub fn is_completed(&self, file_index: u32, chunk_index: u32) -> bool {
        self.completed.contains(&(file_index, chunk_index))
    }

    pub fn mark_completed(&mut self, file_index: u32, chunk_index: u32) {
        if self.completed.insert((file_index, chunk_index)) {
            let _ = self.flush();
        }
    }

    pub fn completed_for_file(&self, file_index: u32) -> Vec<u32> {
        self.completed
            .iter()
            .filter(|(f, _)| *f == file_index)
            .map(|(_, c)| *c)
            .collect()
    }

    pub fn flush(&self) -> std::io::Result<()> {
        let mut buf = Vec::with_capacity(self.completed.len() * 8);
        for (f, c) in &self.completed {
            buf.extend_from_slice(&f.to_be_bytes());
            buf.extend_from_slice(&c.to_be_bytes());
        }
        let tmp = self.state_path.with_extension("bin.tmp");
        fs::write(&tmp, &buf)?;
        fs::rename(&tmp, &self.state_path)?;
        Ok(())
    }

    pub fn clear(self) {
        let _ = fs::remove_file(self.state_path);
    }
}
