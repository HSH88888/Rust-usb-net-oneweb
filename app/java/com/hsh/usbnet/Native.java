package com.hsh.usbnet;

/** Rust 코어(`libusbnet.so`)와 자바 사이의 다리. fd 와 숫자·패킷 목록만 주고받는다. */
public final class Native {
    static {
        System.loadLibrary("usbnet");
    }

    private Native() {}

    /** USB 파이프(자바→네이티브), USB 파이프(네이티브→자바), TUN, 로그 파이프 fd 로 엔진을 시작한다. 0 = 성공. */
    public static native int start(int usbIn, int usbOut, int tun, int log, int role);

    /** 엔진과 그 스레드를 멈춘다. */
    public static native int stop();

    public static native long rxBytes();

    public static native long txBytes();

    public static native int conns();

    public static native int rttMs();

    /** 상대 폰 역할: 0 = 인터넷 주기(서버), 1 = 인터넷 받기(클라이언트), 255 = 모름. */
    public static native int peerRole();

    /** 링크 상태: 0 = 끊김, 1 = 살아 있음, 2 = 오류. */
    public static native int linkState();

    public static native long tcpOpen();

    public static native long udpOpen();

    /** 코어 버전(2.0.0 → 20000). */
    public static native int version();

    // --- 데이터 차단 -------------------------------------------------------

    /** 차단 VPN 의 TUN fd 로 블랙홀 드레인을 시작한다. 0 = 성공. */
    public static native int startBlackhole(int tun);

    /** 드레인을 멈춘다(fd 는 네이티브가 닫는다). */
    public static native int stopBlackhole();

    /** 지금까지 버린 패킷 수. */
    public static native long blackholePackets();

    /** 지금까지 버린 바이트 수. */
    public static native long blackholeBytes();

    /**
     * VPN 모드를 판단한다 — (터널 | 사유 &lt;&lt; 8).
     *
     * @param session   0 = 없음, 1 = USB 주기, 2 = USB 받기
     * @param kind      0 = 연결 없음, 1 = 와이파이, 2 = 모바일, 3 = 기타
     */
    public static native int decide(int session, int kind, boolean enabled, boolean capExceeded,
            int allowlist);

    /** 오늘 사용량·일일 한도 단계(0 없음, 1 여유, 2 주의, 3 거의 다 씀, 4 초과). */
    public static native int capLevel(long used, long limit);
}
