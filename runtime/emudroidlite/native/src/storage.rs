//! Guest MAP_SHARED views must reflect other mappings of the same inode
//! immediately, even before msync. Let the Android kernel own these pages.
use std::collections::HashMap;
use std::fs::File;
use std::os::fd::AsRawFd;
use std::os::unix::fs::FileExt;
use tinydroid_core::vfs::{Fs, MemFs};

#[derive(Default)]
pub struct SharedFiles {
    files: HashMap<u64, File>,
}

fn errno(e: std::io::Error) -> i32 {
    e.raw_os_error().unwrap_or(libc::EIO)
}

impl SharedFiles {
    pub fn file(&self, fs: &mut MemFs, handle: u32) -> Result<Option<&File>, i32> {
        if self.files.is_empty() { return Ok(None); }
        Ok(self.files.get(&fs.fstat(handle)?.ino))
    }

    pub fn backing(&mut self, fs: &mut MemFs, handle: u32) -> Result<&File, i32> {
        let stat = fs.fstat(handle)?;
        if let std::collections::hash_map::Entry::Vacant(slot) = self.files.entry(stat.ino) {
            // Always use anonymous storage. Guest paths never become host paths.
            let fd = unsafe { libc::syscall(libc::SYS_memfd_create, b"guest\0".as_ptr(), libc::MFD_CLOEXEC) };
            if fd < 0 { return Err(errno(std::io::Error::last_os_error())); }
            use std::os::fd::FromRawFd;
            let file = unsafe { File::from_raw_fd(fd as i32) };
            let mut buffer = vec![0u8; 65536];
            let mut offset = 0;
            while offset < stat.size {
                let n = fs.read(handle, offset, &mut buffer)?;
                if n == 0 { return Err(libc::EIO); }
                file.write_all_at(&buffer[..n], offset).map_err(errno)?;
                offset += n as u64;
            }
            slot.insert(file);
        }
        Ok(&self.files[&stat.ino])
    }
}

pub fn map(file: Option<&File>, offset: u64, address: u64, len: usize) -> Result<u64, i32> {
    let fixed = if address == 0 { 0 } else { libc::MAP_FIXED };
    let flags = if file.is_some() { libc::MAP_SHARED } else { libc::MAP_PRIVATE | libc::MAP_ANONYMOUS };
    let p = unsafe { libc::mmap(address as *mut _, len, libc::PROT_READ | libc::PROT_WRITE,
        flags | fixed, file.map_or(-1, AsRawFd::as_raw_fd), offset as i64) };
    if p == libc::MAP_FAILED { return Err(errno(std::io::Error::last_os_error())); }
    Ok(p as u64)
}
