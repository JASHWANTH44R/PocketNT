//! Memory-safe RFB 3.8 (VNC) client engine supporting Raw, CopyRect, Hextile, Zlib,
//! and DesktopSize pseudo-encoding, exposed over a small C ABI for Android JNI.

use std::ffi::{c_char, c_int, c_ulong, c_void, CStr, CString};
use std::io::{self, BufReader, BufWriter, Read, Write};
use std::net::{Shutdown, TcpStream, ToSocketAddrs};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Duration;

const ENC_RAW: i32 = 0;
const ENC_COPYRECT: i32 = 1;
const ENC_HEXTILE: i32 = 5;
const ENC_ZLIB: i32 = 6;
const ENC_DESKTOP_SIZE: i32 = -223;

const MAX_DIM: usize = 16_384;
const MAX_ZLIB_LEN: usize = 64 * 1024 * 1024;
const MAX_TEXT_LEN: usize = 1024 * 1024;

// Minimal zlib FFI (uses system/NDK libz.so with zero external crate dependencies).
const Z_OK: c_int = 0;
const Z_STREAM_END: c_int = 1;
const Z_SYNC_FLUSH: c_int = 2;

#[repr(C)]
struct ZStream {
    next_in: *const u8,
    avail_in: u32,
    total_in: c_ulong,
    next_out: *mut u8,
    avail_out: u32,
    total_out: c_ulong,
    msg: *const c_char,
    state: *mut c_void,
    zalloc: *mut c_void,
    zfree: *mut c_void,
    opaque: *mut c_void,
    data_type: c_int,
    adler: c_ulong,
    reserved: c_ulong,
}

#[link(name = "z")]
extern "C" {
    fn zlibVersion() -> *const c_char;
    fn inflateInit_(strm: *mut ZStream, version: *const c_char, stream_size: c_int) -> c_int;
    fn inflate(strm: *mut ZStream, flush: c_int) -> c_int;
    fn inflateEnd(strm: *mut ZStream) -> c_int;
}

struct ZlibInflater {
    strm: Box<ZStream>,
    active: bool,
}

impl ZlibInflater {
    fn new() -> Result<Self, String> {
        let mut strm = Box::new(ZStream {
            next_in: std::ptr::null(),
            avail_in: 0,
            total_in: 0,
            next_out: std::ptr::null_mut(),
            avail_out: 0,
            total_out: 0,
            msg: std::ptr::null(),
            state: std::ptr::null_mut(),
            zalloc: std::ptr::null_mut(),
            zfree: std::ptr::null_mut(),
            opaque: std::ptr::null_mut(),
            data_type: 0,
            adler: 0,
            reserved: 0,
        });
        let rc = unsafe {
            inflateInit_(
                strm.as_mut(),
                zlibVersion(),
                std::mem::size_of::<ZStream>() as c_int,
            )
        };
        if rc != Z_OK {
            return Err(format!("zlib inflateInit_ failed ({rc})"));
        }
        Ok(Self { strm, active: true })
    }

    fn decompress(&mut self, comp: &[u8], out: &mut [u8]) -> Result<(), String> {
        if comp.len() > u32::MAX as usize || out.len() > u32::MAX as usize {
            return Err("zlib buffer exceeds u32".into());
        }
        self.strm.next_in = comp.as_ptr();
        self.strm.avail_in = comp.len() as u32;
        let mut written = 0usize;
        while written < out.len() && self.strm.avail_in > 0 {
            self.strm.next_out = out[written..].as_mut_ptr();
            self.strm.avail_out = (out.len() - written) as u32;
            let before = self.strm.avail_out;
            let rc = unsafe { inflate(self.strm.as_mut(), Z_SYNC_FLUSH) };
            let produced = (before - self.strm.avail_out) as usize;
            written += produced;
            if rc == Z_STREAM_END {
                break;
            }
            if rc != Z_OK {
                return Err(format!("zlib inflate failed ({rc})"));
            }
            if produced == 0 {
                break;
            }
        }
        self.strm.next_in = std::ptr::null();
        self.strm.avail_in = 0;
        if written < out.len() {
            return Err(format!("truncated zlib frame ({written}/{} bytes)", out.len()));
        }
        Ok(())
    }
}

impl Drop for ZlibInflater {
    fn drop(&mut self) {
        if self.active {
            unsafe {
                inflateEnd(self.strm.as_mut());
            }
            self.active = false;
        }
    }
}

#[repr(C)]
#[derive(Clone, Copy)]
pub struct VncCallbacks {
    pub ctx: *mut c_void,
    pub on_connected: Option<extern "C" fn(*mut c_void, i32, i32, *const c_char)>,
    pub on_fb_updated: Option<extern "C" fn(*mut c_void)>,
    pub on_clipboard: Option<extern "C" fn(*mut c_void, *const c_char)>,
    pub on_auth_required: Option<extern "C" fn(*mut c_void)>,
    pub on_disconnected: Option<extern "C" fn(*mut c_void, *const c_char)>,
    pub on_thread_exit: Option<extern "C" fn(*mut c_void)>,
}

unsafe impl Send for VncCallbacks {}
unsafe impl Sync for VncCallbacks {}

struct Framebuffer {
    width: usize,
    height: usize,
    pixels: Vec<i32>,
}

impl Framebuffer {
    fn new() -> Self {
        Self {
            width: 0,
            height: 0,
            pixels: Vec::new(),
        }
    }

    fn resize(&mut self, w: usize, h: usize) -> Result<(), String> {
        if w == 0 || h == 0 || w > MAX_DIM || h > MAX_DIM {
            return Err(format!("Invalid desktop dimensions: {w}x{h}"));
        }
        let total = w
            .checked_mul(h)
            .ok_or_else(|| "Desktop dimensions overflow".to_string())?;
        self.width = w;
        self.height = h;
        self.pixels = vec![0xFF000000u32 as i32; total];
        Ok(())
    }

    fn blit_raw(&mut self, buf: &[u8], rx: usize, ry: usize, rw: usize, rh: usize) {
        if self.pixels.is_empty() {
            return;
        }
        let mut src = 0usize;
        for y in 0..rh {
            let dy = ry + y;
            if dy >= self.height {
                break;
            }
            let row_off = dy * self.width;
            for x in 0..rw {
                if src + 3 >= buf.len() {
                    return;
                }
                let b = buf[src] as u32;
                let g = buf[src + 1] as u32;
                let r = buf[src + 2] as u32;
                src += 4;
                let dx = rx + x;
                if dx < self.width {
                    self.pixels[row_off + dx] = (0xFF000000 | (r << 16) | (g << 8) | b) as i32;
                }
            }
        }
    }

    fn fill_rect(&mut self, rx: usize, ry: usize, rw: usize, rh: usize, color: i32) {
        if self.pixels.is_empty() {
            return;
        }
        let y1 = ry.saturating_add(rh).min(self.height);
        let x1 = rx.saturating_add(rw).min(self.width);
        for y in ry.min(self.height)..y1 {
            let row = y * self.width;
            for x in rx.min(self.width)..x1 {
                self.pixels[row + x] = color;
            }
        }
    }

    fn copy_rect(&mut self, sx: usize, sy: usize, dx: usize, dy: usize, rw: usize, rh: usize) {
        if self.pixels.is_empty() || rw == 0 || rh == 0 {
            return;
        }
        let total = match rw.checked_mul(rh) {
            Some(v) => v,
            None => return,
        };
        let mut tmp = vec![0i32; total];
        for y in 0..rh {
            let src_y = sy + y;
            if src_y >= self.height {
                continue;
            }
            for x in 0..rw {
                let src_x = sx + x;
                if src_x < self.width {
                    tmp[y * rw + x] = self.pixels[src_y * self.width + src_x];
                }
            }
        }
        for y in 0..rh {
            let dst_y = dy + y;
            if dst_y >= self.height {
                continue;
            }
            for x in 0..rw {
                let dst_x = dx + x;
                if dst_x < self.width {
                    self.pixels[dst_y * self.width + dst_x] = tmp[y * rw + x];
                }
            }
        }
    }
}

struct SharedState {
    host: String,
    port: u16,
    running: AtomicBool,
    fb: Mutex<Framebuffer>,
    writer: Mutex<Option<BufWriter<TcpStream>>>,
    socket: Mutex<Option<TcpStream>>,
    cb: VncCallbacks,
}

pub struct VncHandle {
    shared: Arc<SharedState>,
    worker: Mutex<Option<JoinHandle<()>>>,
}

fn cstr_sanitized(s: &str) -> CString {
    let cleaned: String = s.chars().filter(|&c| c != '\0').collect();
    CString::new(cleaned).unwrap_or_else(|_| CString::new("error").unwrap())
}

fn latin1_to_utf8_no_nul(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len());
    for &b in bytes {
        if b != 0 {
            out.push(b as char);
        }
    }
    out
}

fn read_u8<R: Read>(r: &mut R) -> io::Result<u8> {
    let mut b = [0u8; 1];
    r.read_exact(&mut b)?;
    Ok(b[0])
}

fn read_u16<R: Read>(r: &mut R) -> io::Result<u16> {
    let mut b = [0u8; 2];
    r.read_exact(&mut b)?;
    Ok(u16::from_be_bytes(b))
}

fn read_u32<R: Read>(r: &mut R) -> io::Result<u32> {
    let mut b = [0u8; 4];
    r.read_exact(&mut b)?;
    Ok(u32::from_be_bytes(b))
}

fn read_i32<R: Read>(r: &mut R) -> io::Result<i32> {
    let mut b = [0u8; 4];
    r.read_exact(&mut b)?;
    Ok(i32::from_be_bytes(b))
}

fn read_pixel<R: Read>(r: &mut R) -> io::Result<i32> {
    let mut b = [0u8; 4];
    r.read_exact(&mut b)?;
    let blue = b[0] as u32;
    let green = b[1] as u32;
    let red = b[2] as u32;
    Ok((0xFF000000 | (red << 16) | (green << 8) | blue) as i32)
}

fn skip_exact<R: Read>(r: &mut R, mut n: usize) -> io::Result<()> {
    let mut scratch = [0u8; 1024];
    while n > 0 {
        let chunk = n.min(scratch.len());
        r.read_exact(&mut scratch[..chunk])?;
        n -= chunk;
    }
    Ok(())
}

fn write_update_request(shared: &SharedState, incremental: bool) -> io::Result<()> {
    let (w, h) = {
        let fb = shared.fb.lock().unwrap_or_else(|e| e.into_inner());
        (fb.width as u16, fb.height as u16)
    };
    let mut guard = shared.writer.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(out) = guard.as_mut() {
        let mut msg = [0u8; 10];
        msg[0] = 3;
        msg[1] = if incremental { 1 } else { 0 };
        msg[6..8].copy_from_slice(&w.to_be_bytes());
        msg[8..10].copy_from_slice(&h.to_be_bytes());
        out.write_all(&msg)?;
        out.flush()?;
    }
    Ok(())
}

fn decode_hextile<R: Read>(
    r: &mut R,
    fb: &mut Framebuffer,
    rx: usize,
    ry: usize,
    rw: usize,
    rh: usize,
) -> Result<(), String> {
    let mut bg = 0xFF000000u32 as i32;
    let mut fg = 0xFFFFFFFFu32 as i32;
    let mut raw_buf = [0u8; 16 * 16 * 4];
    let mut ty = ry;
    while ty < ry + rh {
        let th = 16.min(ry + rh - ty);
        let mut tx = rx;
        while tx < rx + rw {
            let tw = 16.min(rx + rw - tx);
            let sub = read_u8(r).map_err(|e| e.to_string())?;
            if (sub & 1) != 0 {
                let bytes = tw * th * 4;
                r.read_exact(&mut raw_buf[..bytes])
                    .map_err(|e| e.to_string())?;
                fb.blit_raw(&raw_buf[..bytes], tx, ty, tw, th);
                tx += 16;
                continue;
            }
            if (sub & 2) != 0 {
                bg = read_pixel(r).map_err(|e| e.to_string())?;
            }
            fb.fill_rect(tx, ty, tw, th, bg);
            if (sub & 4) != 0 {
                fg = read_pixel(r).map_err(|e| e.to_string())?;
            }
            if (sub & 8) != 0 {
                let n_sub = read_u8(r).map_err(|e| e.to_string())?;
                let colored = (sub & 16) != 0;
                for _ in 0..n_sub {
                    let c = if colored {
                        read_pixel(r).map_err(|e| e.to_string())?
                    } else {
                        fg
                    };
                    let xy = read_u8(r).map_err(|e| e.to_string())?;
                    let wh = read_u8(r).map_err(|e| e.to_string())?;
                    let sx = tx + ((xy >> 4) as usize);
                    let sy = ty + ((xy & 0x0F) as usize);
                    let sw = ((wh >> 4) as usize) + 1;
                    let sh = ((wh & 0x0F) as usize) + 1;
                    fb.fill_rect(sx, sy, sw, sh, c);
                }
            }
            tx += 16;
        }
        ty += 16;
    }
    Ok(())
}

fn handle_fb_update<R: Read>(
    r: &mut R,
    shared: &SharedState,
    zlib: &mut ZlibInflater,
) -> Result<(), String> {
    let _pad = read_u8(r).map_err(|e| e.to_string())?;
    let rects = read_u16(r).map_err(|e| e.to_string())?;
    let mut raw_buf: Vec<u8> = Vec::new();
    let mut comp_buf: Vec<u8> = Vec::new();

    for _ in 0..rects {
        let rx = read_u16(r).map_err(|e| e.to_string())? as usize;
        let ry = read_u16(r).map_err(|e| e.to_string())? as usize;
        let rw = read_u16(r).map_err(|e| e.to_string())? as usize;
        let rh = read_u16(r).map_err(|e| e.to_string())? as usize;
        let enc = read_i32(r).map_err(|e| e.to_string())?;

        if enc == ENC_DESKTOP_SIZE {
            {
                let mut fb = shared.fb.lock().unwrap_or_else(|e| e.into_inner());
                fb.resize(rw, rh)?;
            }
            if let Some(cb) = shared.cb.on_connected {
                let name = cstr_sanitized("Kali Desktop");
                cb(shared.cb.ctx, rw as i32, rh as i32, name.as_ptr());
            }
            continue;
        }

        match enc {
            ENC_RAW => {
                let bytes = rw
                    .checked_mul(rh)
                    .and_then(|v| v.checked_mul(4))
                    .ok_or_else(|| "Raw rect overflow".to_string())?;
                if bytes > MAX_ZLIB_LEN {
                    return Err(format!("Raw rect too large: {bytes}"));
                }
                if raw_buf.len() < bytes {
                    raw_buf.resize(bytes, 0);
                }
                r.read_exact(&mut raw_buf[..bytes])
                    .map_err(|e| e.to_string())?;
                let mut fb = shared.fb.lock().unwrap_or_else(|e| e.into_inner());
                fb.blit_raw(&raw_buf[..bytes], rx, ry, rw, rh);
            }
            ENC_COPYRECT => {
                let sx = read_u16(r).map_err(|e| e.to_string())? as usize;
                let sy = read_u16(r).map_err(|e| e.to_string())? as usize;
                let mut fb = shared.fb.lock().unwrap_or_else(|e| e.into_inner());
                fb.copy_rect(sx, sy, rx, ry, rw, rh);
            }
            ENC_HEXTILE => {
                let mut fb = shared.fb.lock().unwrap_or_else(|e| e.into_inner());
                decode_hextile(r, &mut fb, rx, ry, rw, rh)?;
            }
            ENC_ZLIB => {
                let zlen = read_u32(r).map_err(|e| e.to_string())? as usize;
                if zlen > MAX_ZLIB_LEN {
                    return Err(format!("Zlib rect too large: {zlen}"));
                }
                let bytes = rw
                    .checked_mul(rh)
                    .and_then(|v| v.checked_mul(4))
                    .ok_or_else(|| "Zlib output overflow".to_string())?;
                if bytes > MAX_ZLIB_LEN {
                    return Err(format!("Zlib output too large: {bytes}"));
                }
                if comp_buf.len() < zlen {
                    comp_buf.resize(zlen, 0);
                }
                if raw_buf.len() < bytes {
                    raw_buf.resize(bytes, 0);
                }
                r.read_exact(&mut comp_buf[..zlen])
                    .map_err(|e| e.to_string())?;
                zlib.decompress(&comp_buf[..zlen], &mut raw_buf[..bytes])?;
                let mut fb = shared.fb.lock().unwrap_or_else(|e| e.into_inner());
                fb.blit_raw(&raw_buf[..bytes], rx, ry, rw, rh);
            }
            _ => return Err(format!("Unsupported VNC encoding: {enc}")),
        }
    }

    if let Some(cb) = shared.cb.on_fb_updated {
        cb(shared.cb.ctx);
    }
    Ok(())
}

fn run_client(shared: &SharedState) -> Result<(), Option<String>> {
    let addr = format!("{}:{}", shared.host, shared.port)
        .to_socket_addrs()
        .map_err(|e| Some(e.to_string()))?
        .next()
        .ok_or_else(|| Some("Could not resolve VNC host".to_string()))?;

    let stream = TcpStream::connect_timeout(&addr, Duration::from_secs(5))
        .map_err(|e| Some(e.to_string()))?;
    let _ = stream.set_nodelay(true);
    let write_stream = stream.try_clone().map_err(|e| Some(e.to_string()))?;
    let stop_stream = stream.try_clone().map_err(|e| Some(e.to_string()))?;

    *shared.socket.lock().unwrap_or_else(|e| e.into_inner()) = Some(stop_stream);
    *shared.writer.lock().unwrap_or_else(|e| e.into_inner()) =
        Some(BufWriter::with_capacity(16 * 1024, write_stream));

    let mut reader = BufReader::with_capacity(64 * 1024, stream);

    // ProtocolVersion
    let mut ver = [0u8; 12];
    reader.read_exact(&mut ver).map_err(|e| Some(e.to_string()))?;
    let ver_str = String::from_utf8_lossy(&ver);
    if !ver_str.starts_with("RFB ") {
        return Err(Some(format!("Not a VNC server: {}", ver_str.trim())));
    }
    {
        let mut guard = shared.writer.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(out) = guard.as_mut() {
            out.write_all(b"RFB 003.008\n")
                .and_then(|_| out.flush())
                .map_err(|e| Some(e.to_string()))?;
        }
    }

    // Security handshake
    if ver_str.starts_with("RFB 003.003") {
        let sec = read_u32(&mut reader).map_err(|e| Some(e.to_string()))?;
        if sec == 2 {
            if let Some(cb) = shared.cb.on_auth_required {
                cb(shared.cb.ctx);
            }
            return Err(None);
        }
        if sec != 1 {
            return Err(Some(format!("Unsupported VNC security type {sec}")));
        }
    } else {
        let n_types = read_u8(&mut reader).map_err(|e| Some(e.to_string()))?;
        if n_types == 0 {
            let len = (read_u32(&mut reader).map_err(|e| Some(e.to_string()))? as usize).min(1024);
            let mut msg = vec![0u8; len];
            reader.read_exact(&mut msg).map_err(|e| Some(e.to_string()))?;
            return Err(Some(String::from_utf8_lossy(&msg).into_owned()));
        }
        let mut has_none = false;
        let mut has_vnc_auth = false;
        for _ in 0..n_types {
            match read_u8(&mut reader).map_err(|e| Some(e.to_string()))? {
                1 => has_none = true,
                2 => has_vnc_auth = true,
                _ => {}
            }
        }
        if !has_none {
            if has_vnc_auth {
                if let Some(cb) = shared.cb.on_auth_required {
                    cb(shared.cb.ctx);
                }
                return Err(None);
            }
            return Err(Some("No supported VNC auth type".into()));
        }
        {
            let mut guard = shared.writer.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(out) = guard.as_mut() {
                out.write_all(&[1u8])
                    .and_then(|_| out.flush())
                    .map_err(|e| Some(e.to_string()))?;
            }
        }
        let result = read_u32(&mut reader).map_err(|e| Some(e.to_string()))?;
        if result != 0 {
            return Err(Some(format!("VNC handshake rejected ({result})")));
        }
    }

    // ClientInit (shared = 1)
    {
        let mut guard = shared.writer.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(out) = guard.as_mut() {
            out.write_all(&[1u8])
                .and_then(|_| out.flush())
                .map_err(|e| Some(e.to_string()))?;
        }
    }

    // ServerInit
    let w = read_u16(&mut reader).map_err(|e| Some(e.to_string()))? as usize;
    let h = read_u16(&mut reader).map_err(|e| Some(e.to_string()))? as usize;
    skip_exact(&mut reader, 16).map_err(|e| Some(e.to_string()))?; // server pixel format
    let name_len = (read_u32(&mut reader).map_err(|e| Some(e.to_string()))? as usize).min(4096);
    let mut name_bytes = vec![0u8; name_len];
    reader
        .read_exact(&mut name_bytes)
        .map_err(|e| Some(e.to_string()))?;
    let name = String::from_utf8_lossy(&name_bytes).into_owned();

    {
        let mut fb = shared.fb.lock().unwrap_or_else(|e| e.into_inner());
        fb.resize(w, h).map_err(Some)?;
    }

    // SetPixelFormat (32bpp, 24-depth, LE, truecolor, R@16 G@8 B@0) + SetEncodings
    {
        let mut guard = shared.writer.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(out) = guard.as_mut() {
            let mut pf = [0u8; 20];
            pf[0] = 0;
            pf[4] = 32; // bpp
            pf[5] = 24; // depth
            pf[6] = 0; // big-endian = false
            pf[7] = 1; // truecolor = true
            pf[8..10].copy_from_slice(&255u16.to_be_bytes());
            pf[10..12].copy_from_slice(&255u16.to_be_bytes());
            pf[12..14].copy_from_slice(&255u16.to_be_bytes());
            pf[14] = 16; // red shift
            pf[15] = 8; // green shift
            pf[16] = 0; // blue shift
            out.write_all(&pf).map_err(|e| Some(e.to_string()))?;

            let encs = [ENC_ZLIB, ENC_HEXTILE, ENC_COPYRECT, ENC_RAW, ENC_DESKTOP_SIZE];
            let mut hdr = [0u8; 4];
            hdr[0] = 2;
            hdr[2..4].copy_from_slice(&(encs.len() as u16).to_be_bytes());
            out.write_all(&hdr).map_err(|e| Some(e.to_string()))?;
            for e in encs {
                out.write_all(&e.to_be_bytes())
                    .map_err(|err| Some(err.to_string()))?;
            }
            out.flush().map_err(|e| Some(e.to_string()))?;
        }
    }

    if let Some(cb) = shared.cb.on_connected {
        let cname = cstr_sanitized(&name);
        cb(shared.cb.ctx, w as i32, h as i32, cname.as_ptr());
    }

    write_update_request(shared, false).map_err(|e| Some(e.to_string()))?;
    let mut zlib = ZlibInflater::new().map_err(Some)?;

    while shared.running.load(Ordering::SeqCst) {
        let msg_type = read_u8(&mut reader).map_err(|e| Some(e.to_string()))?;
        match msg_type {
            0 => {
                handle_fb_update(&mut reader, shared, &mut zlib).map_err(Some)?;
                write_update_request(shared, true).map_err(|e| Some(e.to_string()))?;
            }
            1 => {
                skip_exact(&mut reader, 3).map_err(|e| Some(e.to_string()))?;
                let n_colors = read_u16(&mut reader).map_err(|e| Some(e.to_string()))? as usize;
                skip_exact(&mut reader, n_colors * 6).map_err(|e| Some(e.to_string()))?;
            }
            2 => { /* Bell */ }
            3 => {
                skip_exact(&mut reader, 3).map_err(|e| Some(e.to_string()))?;
                let len = read_u32(&mut reader).map_err(|e| Some(e.to_string()))? as usize;
                let keep = len.min(MAX_TEXT_LEN);
                let mut text = vec![0u8; keep];
                reader
                    .read_exact(&mut text)
                    .map_err(|e| Some(e.to_string()))?;
                if len > keep {
                    skip_exact(&mut reader, len - keep).map_err(|e| Some(e.to_string()))?;
                }
                if let Some(cb) = shared.cb.on_clipboard {
                    let s = latin1_to_utf8_no_nul(&text);
                    if let Ok(cs) = CString::new(s) {
                        cb(shared.cb.ctx, cs.as_ptr());
                    }
                }
            }
            _ => return Err(Some(format!("Unknown RFB message type {msg_type}"))),
        }
    }

    Ok(())
}

fn stop_shared(shared: &SharedState) {
    shared.running.store(false, Ordering::SeqCst);
    let sock = shared.socket.lock().unwrap_or_else(|e| e.into_inner()).take();
    if let Some(s) = sock {
        let _ = s.shutdown(Shutdown::Both);
    }
    *shared.writer.lock().unwrap_or_else(|e| e.into_inner()) = None;
}

#[no_mangle]
pub extern "C" fn vnc_create(host: *const c_char, port: i32, cb: VncCallbacks) -> *mut VncHandle {
    if host.is_null() || port <= 0 || port > 65535 {
        return std::ptr::null_mut();
    }
    let host_str = unsafe { CStr::from_ptr(host) }.to_string_lossy().into_owned();
    let shared = Arc::new(SharedState {
        host: host_str,
        port: port as u16,
        running: AtomicBool::new(false),
        fb: Mutex::new(Framebuffer::new()),
        writer: Mutex::new(None),
        socket: Mutex::new(None),
        cb,
    });
    Box::into_raw(Box::new(VncHandle {
        shared,
        worker: Mutex::new(None),
    }))
}

#[no_mangle]
pub extern "C" fn vnc_start(handle: *mut VncHandle) -> i32 {
    if handle.is_null() {
        return -1;
    }
    let h = unsafe { &*handle };
    if h.shared.running.swap(true, Ordering::SeqCst) {
        return 0;
    }
    let shared = Arc::clone(&h.shared);
    let spawned = thread::Builder::new()
        .name("kalibox-vnc-rs".into())
        .spawn(move || {
            let reason = match run_client(&shared) {
                Ok(()) => Some("closed".to_string()),
                Err(r) => r,
            };
            shared.running.store(false, Ordering::SeqCst);
            *shared.writer.lock().unwrap_or_else(|e| e.into_inner()) = None;
            *shared.socket.lock().unwrap_or_else(|e| e.into_inner()) = None;
            if let Some(msg) = reason {
                if let Some(cb) = shared.cb.on_disconnected {
                    let c = cstr_sanitized(&msg);
                    cb(shared.cb.ctx, c.as_ptr());
                }
            }
            if let Some(cb) = shared.cb.on_thread_exit {
                cb(shared.cb.ctx);
            }
        });
    match spawned {
        Ok(jh) => {
            *h.worker.lock().unwrap_or_else(|e| e.into_inner()) = Some(jh);
            0
        }
        Err(_) => {
            h.shared.running.store(false, Ordering::SeqCst);
            -1
        }
    }
}

#[no_mangle]
pub extern "C" fn vnc_stop(handle: *mut VncHandle) {
    if handle.is_null() {
        return;
    }
    let h = unsafe { &*handle };
    stop_shared(&h.shared);
}

#[no_mangle]
pub extern "C" fn vnc_destroy(handle: *mut VncHandle) {
    if handle.is_null() {
        return;
    }
    let h = unsafe { Box::from_raw(handle) };
    stop_shared(&h.shared);
    let jh = h.worker.lock().unwrap_or_else(|e| e.into_inner()).take();
    if let Some(jh) = jh {
        let _ = jh.join();
    }
}

#[no_mangle]
pub extern "C" fn vnc_dimensions(handle: *mut VncHandle, out_w: *mut i32, out_h: *mut i32) {
    if handle.is_null() {
        return;
    }
    let h = unsafe { &*handle };
    let fb = h.shared.fb.lock().unwrap_or_else(|e| e.into_inner());
    if !out_w.is_null() {
        unsafe { *out_w = fb.width as i32 };
    }
    if !out_h.is_null() {
        unsafe { *out_h = fb.height as i32 };
    }
}

#[no_mangle]
pub extern "C" fn vnc_copy_pixels(handle: *mut VncHandle, dst: *mut i32, dst_len: i32) -> i32 {
    if handle.is_null() || dst.is_null() || dst_len <= 0 {
        return 0;
    }
    let h = unsafe { &*handle };
    let fb = h.shared.fb.lock().unwrap_or_else(|e| e.into_inner());
    let n = fb.pixels.len().min(dst_len as usize);
    if n > 0 {
        unsafe {
            std::ptr::copy_nonoverlapping(fb.pixels.as_ptr(), dst, n);
        }
    }
    n as i32
}

#[no_mangle]
pub extern "C" fn vnc_send_pointer(handle: *mut VncHandle, x: i32, y: i32, mask: i32) {
    if handle.is_null() {
        return;
    }
    let h = unsafe { &*handle };
    if !h.shared.running.load(Ordering::SeqCst) {
        return;
    }
    let (w, ht) = {
        let fb = h.shared.fb.lock().unwrap_or_else(|e| e.into_inner());
        (fb.width as i32, fb.height as i32)
    };
    if w <= 0 || ht <= 0 {
        return;
    }
    let cx = x.clamp(0, w - 1) as u16;
    let cy = y.clamp(0, ht - 1) as u16;
    let mut msg = [0u8; 6];
    msg[0] = 5;
    msg[1] = mask as u8;
    msg[2..4].copy_from_slice(&cx.to_be_bytes());
    msg[4..6].copy_from_slice(&cy.to_be_bytes());
    let mut guard = h.shared.writer.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(out) = guard.as_mut() {
        let _ = out.write_all(&msg).and_then(|_| out.flush());
    }
}

#[no_mangle]
pub extern "C" fn vnc_send_key(handle: *mut VncHandle, keysym: i32, down: i32) {
    if handle.is_null() {
        return;
    }
    let h = unsafe { &*handle };
    if !h.shared.running.load(Ordering::SeqCst) {
        return;
    }
    let mut msg = [0u8; 8];
    msg[0] = 4;
    msg[1] = if down != 0 { 1 } else { 0 };
    msg[4..8].copy_from_slice(&(keysym as u32).to_be_bytes());
    let mut guard = h.shared.writer.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(out) = guard.as_mut() {
        let _ = out.write_all(&msg).and_then(|_| out.flush());
    }
}

#[no_mangle]
pub extern "C" fn vnc_send_clipboard(handle: *mut VncHandle, text: *const c_char) {
    if handle.is_null() || text.is_null() {
        return;
    }
    let h = unsafe { &*handle };
    if !h.shared.running.load(Ordering::SeqCst) {
        return;
    }
    let s = unsafe { CStr::from_ptr(text) }.to_string_lossy();
    let latin1: Vec<u8> = s
        .chars()
        .map(|c| if (c as u32) <= 0xFF { c as u8 } else { b'?' })
        .collect();
    let mut hdr = [0u8; 8];
    hdr[0] = 6;
    hdr[4..8].copy_from_slice(&(latin1.len() as u32).to_be_bytes());
    let mut guard = h.shared.writer.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(out) = guard.as_mut() {
        let _ = out
            .write_all(&hdr)
            .and_then(|_| out.write_all(&latin1))
            .and_then(|_| out.flush());
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;
    use std::sync::mpsc;

    // Tiny zlib compressor via libz for round-trip ENC_ZLIB testing.
    extern "C" {
        fn compress2(
            dest: *mut u8,
            dest_len: *mut c_ulong,
            source: *const u8,
            source_len: c_ulong,
            level: c_int,
        ) -> c_int;
    }

    struct TestCtx {
        tx: mpsc::Sender<String>,
    }

    extern "C" fn cb_conn(ctx: *mut c_void, w: i32, h: i32, name: *const c_char) {
        let t = unsafe { &*(ctx as *const TestCtx) };
        let n = unsafe { CStr::from_ptr(name) }.to_string_lossy();
        let _ = t.tx.send(format!("conn:{w}x{h}:{n}"));
    }
    extern "C" fn cb_upd(ctx: *mut c_void) {
        let t = unsafe { &*(ctx as *const TestCtx) };
        let _ = t.tx.send("upd".into());
    }
    extern "C" fn cb_clip(ctx: *mut c_void, text: *const c_char) {
        let t = unsafe { &*(ctx as *const TestCtx) };
        let s = unsafe { CStr::from_ptr(text) }.to_string_lossy();
        let _ = t.tx.send(format!("clip:{s}"));
    }
    extern "C" fn cb_auth(ctx: *mut c_void) {
        let t = unsafe { &*(ctx as *const TestCtx) };
        let _ = t.tx.send("auth".into());
    }
    extern "C" fn cb_disc(ctx: *mut c_void, reason: *const c_char) {
        let t = unsafe { &*(ctx as *const TestCtx) };
        let r = unsafe { CStr::from_ptr(reason) }.to_string_lossy();
        let _ = t.tx.send(format!("disc:{r}"));
    }

    fn push_rect_hdr(buf: &mut Vec<u8>, x: u16, y: u16, w: u16, h: u16, enc: i32) {
        buf.extend_from_slice(&x.to_be_bytes());
        buf.extend_from_slice(&y.to_be_bytes());
        buf.extend_from_slice(&w.to_be_bytes());
        buf.extend_from_slice(&h.to_be_bytes());
        buf.extend_from_slice(&enc.to_be_bytes());
    }

    #[test]
    fn rfb38_raw_zlib_hextile_copyrect_and_clipboard() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port() as i32;

        let server = thread::spawn(move || {
            let (mut s, _) = listener.accept().unwrap();
            s.write_all(b"RFB 003.008\n").unwrap();
            let mut client_ver = [0u8; 12];
            s.read_exact(&mut client_ver).unwrap();
            assert_eq!(&client_ver, b"RFB 003.008\n");
            // Security: 1 type (None=1)
            s.write_all(&[1, 1]).unwrap();
            assert_eq!(read_u8(&mut s).unwrap(), 1);
            // SecurityResult OK
            s.write_all(&0u32.to_be_bytes()).unwrap();
            // ClientInit
            let _shared = read_u8(&mut s).unwrap();
            // ServerInit 16x16 "KaliTest"
            let mut init = Vec::new();
            init.extend_from_slice(&16u16.to_be_bytes());
            init.extend_from_slice(&16u16.to_be_bytes());
            init.extend_from_slice(&[0u8; 16]);
            let name = b"KaliTest";
            init.extend_from_slice(&(name.len() as u32).to_be_bytes());
            init.extend_from_slice(name);
            s.write_all(&init).unwrap();

            // SetPixelFormat (20), SetEncodings (4 + 5*4 = 24), UpdateReq (10)
            let mut scratch = [0u8; 54];
            s.read_exact(&mut scratch).unwrap();

            // Send Update with 4 rects: Raw, Zlib, Hextile, CopyRect
            let mut msg = vec![0u8, 0u8];
            msg.extend_from_slice(&4u16.to_be_bytes());

            // 1. Raw (0,0, 1x1) red (BGRX = 0,0,255,0)
            push_rect_hdr(&mut msg, 0, 0, 1, 1, ENC_RAW);
            msg.extend_from_slice(&[0x11, 0x22, 0x33, 0x00]);

            // 2. Zlib (1,0, 1x1) green
            let raw_px = [0x00u8, 0xFF, 0x00, 0x00];
            let mut comp = vec![0u8; 64];
            let mut comp_len: c_ulong = comp.len() as c_ulong;
            let rc = unsafe { compress2(comp.as_mut_ptr(), &mut comp_len, raw_px.as_ptr(), 4, 6) };
            assert_eq!(rc, Z_OK);
            push_rect_hdr(&mut msg, 1, 0, 1, 1, ENC_ZLIB);
            msg.extend_from_slice(&(comp_len as u32).to_be_bytes());
            msg.extend_from_slice(&comp[..comp_len as usize]);

            // 3. Hextile (2,0, 2x2) solid bg blue
            push_rect_hdr(&mut msg, 2, 0, 2, 2, ENC_HEXTILE);
            msg.push(2); // BackgroundSpecified
            msg.extend_from_slice(&[0xAA, 0x00, 0x00, 0x00]);

            // 4. CopyRect (4,0, 1x1) from (0,0)
            push_rect_hdr(&mut msg, 4, 0, 1, 1, ENC_COPYRECT);
            msg.extend_from_slice(&0u16.to_be_bytes());
            msg.extend_from_slice(&0u16.to_be_bytes());

            s.write_all(&msg).unwrap();

            // Wait for incremental update request, then send clipboard
            let mut inc = [0u8; 10];
            s.read_exact(&mut inc).unwrap();
            let mut clip = vec![3u8, 0, 0, 0];
            let txt = b"hello-rs";
            clip.extend_from_slice(&(txt.len() as u32).to_be_bytes());
            clip.extend_from_slice(txt);
            s.write_all(&clip).unwrap();
            s.flush().unwrap();
            thread::sleep(Duration::from_millis(80));
        });

        let (tx, rx) = mpsc::channel();
        let ctx = Box::into_raw(Box::new(TestCtx { tx }));
        let cb = VncCallbacks {
            ctx: ctx as *mut c_void,
            on_connected: Some(cb_conn),
            on_fb_updated: Some(cb_upd),
            on_clipboard: Some(cb_clip),
            on_auth_required: Some(cb_auth),
            on_disconnected: Some(cb_disc),
            on_thread_exit: None,
        };
        let host = CString::new("127.0.0.1").unwrap();
        let h = vnc_create(host.as_ptr(), port, cb);
        assert!(!h.is_null());
        assert_eq!(vnc_start(h), 0);

        let mut events = Vec::new();
        for _ in 0..3 {
            events.push(rx.recv_timeout(Duration::from_secs(3)).unwrap());
        }
        assert_eq!(events[0], "conn:16x16:KaliTest");
        assert_eq!(events[1], "upd");
        assert_eq!(events[2], "clip:hello-rs");

        let mut w = 0i32;
        let mut ht = 0i32;
        vnc_dimensions(h, &mut w, &mut ht);
        assert_eq!((w, ht), (16, 16));
        let mut px = vec![0i32; 256];
        assert_eq!(vnc_copy_pixels(h, px.as_mut_ptr(), 256), 256);
        assert_eq!(px[0] as u32, 0xFF332211); // Raw
        assert_eq!(px[1] as u32, 0xFF00FF00); // Zlib
        assert_eq!(px[2] as u32, 0xFF0000AA); // Hextile
        assert_eq!(px[4] as u32, 0xFF332211); // CopyRect

        vnc_destroy(h);
        unsafe { drop(Box::from_raw(ctx)) };
        server.join().unwrap();
    }

    #[test]
    fn rfb38_auth_required() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port() as i32;
        let server = thread::spawn(move || {
            let (mut s, _) = listener.accept().unwrap();
            s.write_all(b"RFB 003.008\n").unwrap();
            let mut cv = [0u8; 12];
            s.read_exact(&mut cv).unwrap();
            s.write_all(&[1, 2]).unwrap(); // VncAuth only
            thread::sleep(Duration::from_millis(50));
        });
        let (tx, rx) = mpsc::channel();
        let ctx = Box::into_raw(Box::new(TestCtx { tx }));
        let cb = VncCallbacks {
            ctx: ctx as *mut c_void,
            on_connected: Some(cb_conn),
            on_fb_updated: Some(cb_upd),
            on_clipboard: Some(cb_clip),
            on_auth_required: Some(cb_auth),
            on_disconnected: Some(cb_disc),
            on_thread_exit: None,
        };
        let host = CString::new("127.0.0.1").unwrap();
        let h = vnc_create(host.as_ptr(), port, cb);
        assert_eq!(vnc_start(h), 0);
        assert_eq!(rx.recv_timeout(Duration::from_secs(3)).unwrap(), "auth");
        vnc_destroy(h);
        unsafe { drop(Box::from_raw(ctx)) };
        server.join().unwrap();
    }
}
