//! 자바(`com.hsh.usbnet.Native`) ↔ Rust. fd 와 숫자만 주고받는다.

use std::os::raw::c_void;
use std::sync::{Arc, Mutex};

use crate::blackhole::Drain;
use crate::firewall::{self, Input, NetworkKind, Session};
use crate::stats::{Snapshot, LINK_DOWN};

use super::engine::{Engine, EngineConfig};

static ENGINE: Mutex<Option<Arc<Engine>>> = Mutex::new(None);

/// 블랙홀 드레인(데이터 차단 VPN) — 한 번에 하나만 돈다.
static BLACKHOLE: Mutex<Option<Arc<Drain>>> = Mutex::new(None);

fn current() -> Option<Arc<Engine>> {
    ENGINE.lock().ok().and_then(|g| g.as_ref().cloned())
}

fn snapshot() -> Snapshot {
    current()
        .map(|e| e.snapshot())
        .unwrap_or_else(|| {
            let mut s = Snapshot::default();
            s.link = LINK_DOWN;
            s.peer_role = 255;
            s
        })
}

/// fd 를 넘겨 터널 엔진을 시작한다. 0 = 성공, -1 = 실패.
#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_start(
    _env: *mut c_void,
    _class: *mut c_void,
    usb_in: i32,
    usb_out: i32,
    tun: i32,
    log: i32,
    role: i32,
) -> i32 {
    if let Ok(mut g) = ENGINE.lock() {
        if let Some(old) = g.take() {
            old.stop();
        }
    }
    let cfg = EngineConfig {
        usb_in,
        usb_out,
        tun,
        log,
        role,
    };
    match Engine::start(cfg) {
        Ok(e) => {
            if let Ok(mut g) = ENGINE.lock() {
                *g = Some(e);
            }
            0
        }
        Err(_) => -1,
    }
}

#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_stop(_env: *mut c_void, _class: *mut c_void) -> i32 {
    let engine = ENGINE.lock().ok().and_then(|mut g| g.take());
    match engine {
        Some(e) => {
            e.stop();
            0
        }
        None => 0,
    }
}

#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_rxBytes(_env: *mut c_void, _class: *mut c_void) -> i64 {
    snapshot().link_rx as i64
}

#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_txBytes(_env: *mut c_void, _class: *mut c_void) -> i64 {
    snapshot().link_tx as i64
}

#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_conns(_env: *mut c_void, _class: *mut c_void) -> i32 {
    snapshot().conns
}

#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_rttMs(_env: *mut c_void, _class: *mut c_void) -> i32 {
    snapshot().rtt_ms as i32
}

#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_peerRole(_env: *mut c_void, _class: *mut c_void) -> i32 {
    snapshot().peer_role as i32
}

#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_linkState(_env: *mut c_void, _class: *mut c_void) -> i32 {
    snapshot().link as i32
}

/// 터널을 지나간 TCP/UDP 흐름 수(연결 수 표시용 보조).
#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_tcpOpen(_env: *mut c_void, _class: *mut c_void) -> i64 {
    snapshot().tcp_open as i64
}

#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_udpOpen(_env: *mut c_void, _class: *mut c_void) -> i64 {
    snapshot().udp_open as i64
}

#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_version(_env: *mut c_void, _class: *mut c_void) -> i32 {
    crate::VERSION as i32
}

// --- 데이터 차단(블랙홀) ------------------------------------------------

/// 차단 VPN 의 TUN fd 로 블랙홀 드레인을 시작한다. 0 = 성공, -1 = 실패.
#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_startBlackhole(
    _env: *mut c_void,
    _class: *mut c_void,
    tun: i32,
) -> i32 {
    stop_blackhole();
    match Drain::start_fd(tun) {
        Ok(d) => {
            if let Ok(mut g) = BLACKHOLE.lock() {
                *g = Some(d);
            }
            0
        }
        Err(_) => -1,
    }
}

/// 드레인을 멈춘다. fd 는 드레인 스레드가 닫는다.
#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_stopBlackhole(
    _env: *mut c_void,
    _class: *mut c_void,
) -> i32 {
    stop_blackhole();
    0
}

fn stop_blackhole() {
    let drain = BLACKHOLE.lock().ok().and_then(|mut g| g.take());
    if let Some(d) = drain {
        d.stop();
        d.join();
    }
}

fn blackhole() -> Option<Arc<Drain>> {
    BLACKHOLE.lock().ok().and_then(|g| g.as_ref().cloned())
}

#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_blackholePackets(
    _env: *mut c_void,
    _class: *mut c_void,
) -> i64 {
    blackhole().map(|d| d.packets() as i64).unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_blackholeBytes(
    _env: *mut c_void,
    _class: *mut c_void,
) -> i64 {
    blackhole().map(|d| d.bytes() as i64).unwrap_or(0)
}

/// VPN 모드 결정 — (터널 | 사유 << 8) 로 묶어 돌려준다.
#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_decide(
    _env: *mut c_void,
    _class: *mut c_void,
    session: i32,
    kind: i32,
    // jboolean 은 C 의 unsigned char 다 — Java 의 boolean 과 폭을 맞춘다.
    enabled: u8,
    cap_exceeded: u8,
    allowlist: i32,
) -> i32 {
    let input = Input {
        session: Session::from_i32(session),
        kind: NetworkKind::from_i32(kind),
        enabled: enabled != 0,
        cap_exceeded: cap_exceeded != 0,
        allowlist: allowlist.max(0) as usize,
    };
    let (tunnel, reason) = firewall::decide(&input);
    firewall::pack(tunnel, reason)
}

/// 오늘 사용량·일일 한도 단계(0 없음, 1 여유, 2 주의, 3 거의 다 씀, 4 초과).
#[no_mangle]
pub extern "C" fn Java_com_hsh_usbnet_Native_capLevel(
    _env: *mut c_void,
    _class: *mut c_void,
    used: i64,
    limit: i64,
) -> i32 {
    firewall::cap_level(used.max(0) as u64, limit.max(0) as u64)
}
