// A fresh process owns one guest, its pack cache and all guest memory.
use std::fs::File;
use std::io::{self, Read, Write};
use std::os::unix::fs::FileExt;
use std::sync::OnceLock;
use std::time::{Instant, SystemTime, UNIX_EPOCH};
use tinydroid_core::gfx::geom::IRect;
use tinydroid_core::machine::{Config, Event, Machine};
use tinydroid_core::vm::Host;

mod fs;
mod net;
mod storage;
mod os {
    pub mod bell;
    pub mod sock;
    pub mod sys {
        // Bionic already returns Linux errno values.
        pub fn linux(error: i32) -> i32 {
            error
        }
    }
}
// The desktop DNS worker registers with the desktop checkpoint service.
// This process always exits at the end of a preview.
mod cold {
    pub struct Session;
    pub fn blind() -> Session {
        Session
    }
}

static SOURCES: OnceLock<[File; 3]> = OnceLock::new();
fn read(src: u32, offset: u64, dst: &mut [u8]) -> usize {
    let file = &SOURCES.get().unwrap()[src as usize];
    file.read_exact_at(dst, offset).map_or(0, |_| dst.len())
}
fn wall_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64
}

// The guest linker also reads addresses in its stack and mapped framework.
fn mapped(address: u64, length: usize) -> bool {
    let Some(end) = address.checked_add(length as u64) else {
        return false;
    };
    let Ok(maps) = std::fs::read_to_string("/proc/self/maps") else {
        return false;
    };
    maps.lines().any(|line| {
        let Some((range, access)) = line.split_once(' ') else {
            return false;
        };
        let Some((lo, hi)) = range.split_once('-') else {
            return false;
        };
        access.starts_with('r')
            && u64::from_str_radix(lo, 16).is_ok_and(|n| n <= address)
            && u64::from_str_radix(hi, 16).is_ok_and(|n| end <= n)
    })
}

struct AndroidHost {
    screen: (i32, i32),
    start: Instant,
    random: File,
    net: net::Net,
}
impl Host for AndroidHost {
    fn now(&self) -> u64 {
        self.start.elapsed().as_nanos() as u64 + 1_000_000_000
    }
    fn wall_ms(&self) -> i64 {
        wall_ms()
    }
    fn random(&mut self, bytes: &mut [u8]) {
        self.random.read_exact(bytes).unwrap()
    }
    fn log(&mut self, priority: i32, tag: &str, msg: &str) {
        if priority >= 5 {
            eprintln!("{tag}: {msg}");
        }
    }

    fn turned(&mut self, w: i32, h: i32) {
        self.screen = (w, h);
    }
    // A frame consists of a big-endian rectangle header and RGBA pixels.
    fn show(&mut self, all: &IRect, part: &IRect, pixels: &[u8], stride: usize, more: bool) {
        let mut out = io::stdout().lock();
        for value in [
            self.screen.0,
            self.screen.1,
            part.l,
            part.t,
            part.w(),
            part.h(),
            (more || part.b != all.b) as i32,
        ] {
            out.write_all(&value.to_be_bytes()).unwrap();
        }
        let width = part.w() as usize * 4;
        for row in 0..part.h() as usize {
            let off = row * stride;
            out.write_all(&pixels[off..off + width]).unwrap();
        }
        out.flush().unwrap();
    }
    fn resolve(&mut self, h: &str) -> Result<Vec<Vec<u8>>, i32> {
        self.net.resolve(h)
    }
    fn servers(&mut self) -> String {
        self.net.servers()
    }
    fn net_socket(&mut self, _f: i32, ty: i32) -> Result<i32, i32> {
        self.net.socket(ty)
    }
    fn net_connect(&mut self, h: i32, ip: &[u8], port: u16) -> Result<(), i32> {
        self.net.connect(h, ip, port)
    }
    fn net_send(&mut self, h: i32, b: &[u8], to: Option<(&[u8], u16)>) -> Result<usize, i32> {
        self.net.send(h, b, to)
    }
    fn net_recv(
        &mut self,
        h: i32,
        b: &mut [u8],
        peek: bool,
    ) -> Result<(usize, Option<(Vec<u8>, u16)>), i32> {
        self.net.recv(h, b, peek)
    }
    fn net_avail(&mut self, h: i32) -> usize {
        self.net.avail(h)
    }
    fn net_udp(&mut self, h: i32) -> bool {
        self.net.udp(h)
    }
    fn net_bind(&mut self, h: i32, ip: &[u8], port: u16) -> Result<(), i32> {
        self.net.bind(h, ip, port)
    }
    fn net_share(&mut self, h: i32) {
        self.net.share(h)
    }
    fn net_name(&mut self, h: i32, peer: bool) -> Option<(Vec<u8>, u16)> {
        self.net.name(h, peer)
    }
    fn net_shut(&mut self, h: i32, how: i32) {
        self.net.shut(h, how)
    }
    fn net_poll(&mut self, h: i32) -> u16 {
        self.net.poll(h)
    }
    fn net_error(&mut self, h: i32) -> i32 {
        self.net.error(h)
    }
    fn net_close(&mut self, h: i32) {
        self.net.close(h)
    }
    fn net_quiet(&mut self) -> u64 {
        self.net.quiet()
    }
    fn net_count(&mut self) -> [u64; 4] {
        self.net.count
    }
    fn net_belled(&mut self) -> bool {
        self.net.rang || os::sock::belled()
    }
    fn net_rang(&mut self) -> bool {
        std::mem::take(&mut self.net.rang) | os::sock::rang()
    }
}

fn run() -> Result<(), String> {
    let files = std::env::args()
        .skip(1)
        .map(File::open)
        .collect::<io::Result<Vec<_>>>()
        .map_err(|e| e.to_string())?;
    SOURCES
        .set(
            files
                .try_into()
                .map_err(|_| "Expected system pack, extra pack and APK")?,
        )
        .unwrap();
    let mut fs = fs::WebFs::new()?;
    let mut jars = Vec::new();
    for name in [
        "tinydroid.dex",
        "classes.dex",
        "classes2.dex",
        "classes3.dex",
        "classes4.dex",
        "classes5.dex",
        "classes6.dex",
    ] {
        if let Some(bytes) = fs.map_system(&format!("/system/framework/{name}")) {
            let jar = if name == "tinydroid.dex" {
                "tinydroid.jar"
            } else {
                "framework.jar"
            };
            jars.push((format!("/system/framework/{jar}"), bytes));
        }
    }
    let apk = "/data/app/preview.apk";
    fs.bind(apk, 2);
    let host = AndroidHost {
        start: Instant::now(),
        screen: (720, 1280),
        random: File::open("/dev/urandom").map_err(|e| e.to_string())?,
        net: net::Net::new(true, None),
    };
    let config = Config {
        net: true,
        cache: "/data/cache".into(),
        ..Config::default()
    };
    let mut machine = Machine::new(Box::new(host), Box::new(fs), &jars, &config)?;
    machine.open(apk)?;
    loop {
        let delay = machine.step(10_000_000);
        for event in machine.events() {
            match event {
                Event::Crash(reason) => return Err(reason),
                Event::Home => return Ok(()),
                Event::Open(app) => machine.open(&app)?,
                _ => {}
            }
        }
        if machine.vm.exit_code.is_some() {
            return Ok(());
        }
        let mut stdin = libc::pollfd {
            fd: 0,
            events: libc::POLLIN,
            revents: 0,
        };
        let timeout = (delay / 1_000_000).min(12) as i32;
        if unsafe { libc::poll(&mut stdin, 1, timeout) } > 0 {
            let mut input = [0; 12];
            if io::stdin().read_exact(&mut input).is_err() {
                return Ok(());
            }
            let word = |i: usize| i32::from_be_bytes(input[i..i + 4].try_into().unwrap());
            match word(0) {
                0..=3 => machine.touch(word(0), word(4) as f32, word(8) as f32),
                4 => machine.key(word(4), word(8), 0),
                5 => {
                    if let Some(c) = char::from_u32(word(4) as u32) {
                        machine.text(&c.to_string());
                    }
                }
                _ => {}
            }
        }
    }
}

fn main() {
    // Guest ARM64 pointers use the low 48 bits. Android's top-byte heap
    // tags cannot round-trip through the guest Android 11 linker.
    extern "C" {
        fn mallopt(option: i32, value: i32) -> i32;
    }
    unsafe {
        mallopt(-204, 0);
    }
    if let Err(error) = run() {
        eprintln!("EmuDroid Lite: {error}");
        std::process::exit(1);
    }
}
