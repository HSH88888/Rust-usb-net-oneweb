# RustUsbNet — USB-C 인터넷 공유 + 고른 앱만 데이터 (순수 Rust)

안드로이드 폰 두 대를 **USB-C 케이블로 직접 연결**해 한 폰의 인터넷을 다른 폰으로 넘겨 주고,
같은 앱에서 **고른 앱만 모바일 데이터를 쓰게** 막는 앱입니다.
루팅 없이, 외부 라이브러리 없이 동작합니다.

* 자바/Kotlin 쪽: Android SDK 표준 API 만 (AndroidX 없음, 레이아웃 XML 없이 코드로 화면 구성)
* Rust 쪽: **외부 크레이트 0개** — `std` 와 안드로이드 bionic 의 `dup`/`poll`/`shutdown` 심볼만 사용

**v2.0.0** 에서 `한앱 데이터`(phone-internet-only)의 데이터 차단 기능을 이 앱 하나로 합쳤습니다.
탭 두 개(`USB 인터넷` · `데이터 차단`)가 같은 서비스, 같은 VPN 상태머신을 씁니다.

## 어떻게 동작하나

### 1) USB 인터넷 (v1.0.3 그대로)

```
[받는 폰]                                                        [주는 폰]
앱들 ──► TUN (10.66.0.2/24) ──► 경량 TCP/UDP 스택 ──► 프레임 ──► USB-C ──► 프레임 ──► 중계 ──► 진짜 인터넷
         VpnService                (SYN+ACK, 순번, NAT)      CRC16      AOA 2.0       std::net
```

1. **USB-C 물리 계층** — 두 폰을 케이블로 이으면 한쪽이 USB Host, 다른 쪽이 Device 가 됩니다.
   * Host 인 폰은 AOA 2.0 컨트롤 전송(`51` get protocol, `52` send string, `53` start accessory)으로
     상대 폰을 **액세서리**로 전환하고, 재열거된 BULK IN/OUT 으로 바이트를 주고받습니다.
     문자열은 규격대로 **UTF-8 + NUL** 로 보냅니다(설명자가 `accessory_filter.xml` 과 맞아야 상대 폰이 앱을 찾습니다).
   * Device 인 폰은 `ACTION_USB_ACCESSORY_ATTACHED` 로 앱이 연결되면 `openAccessory()` 의
     파일 스트림을 씁니다.
2. **프레이밍** — `type(1) | flags(1) | length(2) | session(4) | payload | CRC16`. 한 프레임은
   **32KB** 까지(구버전 상대와는 HELLO 로 판을 확인해 1.4KB 로 낮춤), CRC 가 틀린 프레임은 버리고 계속 읽습니다.
3. **받는 폰(클라이언트)** — `VpnService` TUN 으로 모든 트래픽을 받아 경량 TCP/UDP 스택으로 중계합니다.
   **v2.0.0 수정**: 앱 데이터와 연결 응답(`TCP_OPEN_OK`)이 서로 다른 스레드에서 나가며 순서가
   뒤집혀 연결 직후 대량 전송이 섞이던 문제(재현율 약 12%)를 고쳤습니다 — 상태를 바꾼 잠금 안에서
   내보낼 것을 순서대로 쌓고 그대로 내보냅니다.
4. **주는 폰(서버)** — `MSG_TCP_OPEN` 을 받으면 실제 인터넷에 연결해 양방향 복사, UDP 는 세션마다 중계합니다.

### 2) 데이터 차단 (한앱 데이터 통합)

```
[차단 VPN]  0.0.0.0/0 ──► TUN ──► Rust 블랙홀 드레인(그대로 버림)
            허용 앱 + 인터넷 유지용 시스템 서비스는 addDisallowedApplication 으로 VPN 밖
```

* VPN 은 **한 번에 하나만** 켜지므로 두 기능이 각자 `VpnService` 를 열면 서로 빼앗습니다.
  그래서 **하나의 `UsbNetService` 안에 상태머신**을 두고, 지금 VPN 을 무엇으로 열지 스스로 정합니다.

| 상황 | VPN | 사유 |
|---|---|---|
| USB 인터넷 받기 중 | USB-C 터널 | USB 터널이 언제나 우선(회선 콜백도 이 VPN 을 건드리지 않음) |
| 차단 켜짐 · 모바일 | 블랙홀 | 모바일 데이터 차단 / 오늘 한도 초과 |
| 차단 켜짐 · 와이파이 | 없음 | 와이파이에서는 자동으로 풀고, 모바일로 돌아오면 다시 켬 |
| USB 중지·케이블 12초 끊김 | 블랙홀 전환 | 같은 서비스 안에서 즉시 전환(모바일 데이터 누수 방지) |
| 차단 꺼짐 · 허용 앱 0개 · 연결 없음 | 없음 | 아무것도 막지 않음 |

* 판단 자체는 **Rust 코어**(`rust/usbnet-core/src/firewall.rs`)가 하고, 자바는 JNI 로 정수 하나
  (`터널 | 사유 << 8`)를 받아 화면 문구만 만듭니다. 규칙이 한 곳에 있어 테스트로 고정됩니다.
* 허용하지 않은 앱의 패킷은 TUN 으로 들어와 Rust `blackhole` 드레인이 **읽어서 그대로 버립니다**
  (응답 없음 → 그 앱은 인터넷이 없는 것처럼 시간 초과).
* 인터넷 유지용 시스템 서비스 9종(GMS·GSF·NetworkStack·Captive Portal·다운로드 관리자·WebView) 중
  **설치된 것만** 자동으로 VPN 에서 뺍니다. Play 스토어와 다른 사용자 앱은 사용자가 고르지 않으면 계속 막습니다.

## 쓰는 법

1. 두 폰 모두에 APK 를 설치합니다.
2. **USB 인터넷** 탭 — **① 양쪽 폰에서 모드를 고릅니다** (주는 폰 **[인터넷 주기]**, 받는 폰 **[인터넷 받기]**,
   받는 폰은 VPN 동의를 허용) → **② 그다음 USB-C 케이블로 연결**합니다.
   화면에 지금 해야 할 단계가 ①②로 표시됩니다(현재 단계가 밝게).
3. **데이터 차단** 탭 —
   * [사용량 접근 권한 열기] 로 설정에서 이 앱의 사용량 접근을 켜면 오늘 사용량이 정확히 나옵니다
     (권한이 없으면 부팅 후 누적값으로 표시).
   * **데이터 차단** 스위치를 켜고, 허용할 앱을 체크합니다(검색창으로 찾기).
   * 일일 한도를 숫자 + MB/GB 로 넣고 **[한도 적용]** — 오늘 사용량이 한도를 넘으면 자동으로 차단합니다.
     **[한도 없음]** 은 한도를 지웁니다.
4. 끊을 때는 **[중지]**. 케이블이 잠깐 뽑혔다 다시 꽂히면 **1초 뒤 자동으로 다시 붙습니다**(중복 연결 없이).

## 화면

* **USB 인터넷**: USB 연결 상태(미연결 / Host / 액세서리), 현재 모드, 상대 폰 역할,
  실시간 송수신량(누적 + 속도), 활성 연결 수, 왕복 지연, 상태 로그
* **데이터 차단**: 차단 스위치, 현재 회선(와이파이/모바일), 차단 상태, 오늘 모바일 사용량,
  일일 한도·사용률, 허용/차단 수, 자동 제외 서비스 수, 버린 패킷 수,
  앱 검색 + 체크 목록, 상태 로그

## 빌드

Gradle 없이 `aapt2` + `javac` + `d8` + `apksigner` 로 만듭니다.

```sh
# 필요: rustc(aarch64-linux-android 타깃), Android SDK build-tools 34, JDK 17, NDK 링커
sh build.sh              # Rust + Java + 서명된 APK  -> dist/RustUsbNet-v2.0.0.apk
sh build.sh --no-rust    # 캐시된 .so 로 APK 만 다시
```

테스트(호스트에서 전부 실행, 실제 루프백 서버까지) — **67개**:

```sh
cd rust && cargo test --offline
```

* CRC/IPv4/TCP/UDP 체크섬, 프레이밍(손상 프레임 건너뛰기 포함)
* TCP 상태머신(SYN→SYN+ACK→데이터→FIN), 연결 직후 대량 전송 순서
* **실제 `127.0.0.1` TCP·UDP 서버를 상대로 한 종단 간 중계**
* **차단 판단 규칙**(USB 우선·와이파이 해제·한도 초과·허용 0개), 일일 한도 단계 경계(70/90/100%),
  **블랙홀 드레인**(바이트·패킷 수, 정지 뒤 고정), 서비스 상태 전이 통합 시나리오

## 권한

| 권한 | 쓰는 곳 |
|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE` | USB 중계, 회선 확인 |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS` | 터널·차단 유지 알림 |
| `BIND_VPN_SERVICE`(서비스) | `VpnService` — 사용자가 동의 |
| `PACKAGE_USAGE_STATS` | 오늘 모바일 사용량(`NetworkStatsManager`). 설정에서 직접 켜야 함 |
| `QUERY_ALL_PACKAGES` | 허용 앱 목록(Android 11+ 에서 전체 목록) |

## 확인된 한계

* 두 폰 모두 이 앱이 필요합니다(표준 USB 테더링과 다른 방식).
* 상대 폰이 AOA(액세서리) 모드를 지원해야 합니다. 지원하지 않으면 로그에 그렇게 표시됩니다.
* USB-C 케이블은 데이터 전송이 되는 것을 써야 합니다(충전 전용 케이블 불가).
* 받는 폰에서 ping 은 터널이 만든 로컬 응답입니다(실제 ICMP 는 비루팅 앱이 보낼 수 없음).
* 안드로이드의 VPN 은 한 번에 하나만 활성화되므로 다른 VPN 앱과 동시에 쓸 수 없습니다.
  다른 VPN 앱이 켜지면 차단이 풀리고 로그·알림에 그렇게 표시됩니다.
* 차단은 **허용 목록 방식**입니다 — 허용하지 않은 앱은 응답이 없어 시간 초과로 실패합니다(의도된 동작).

## 구조

```
rust/usbnet-core/src/
  crc.rs        CRC-16/CCITT
  frame.rs      프레이밍(길이/타입/세션/CRC16)
  ipv4.rs       IPv4 헤더 + 체크섬
  tcpseg.rs     TCP 세그먼트 + 의사헤더 체크섬 + MSS 옵션
  udpseg.rs     UDP 데이터그램
  icmpv4.rs     Echo 응답
  client.rs     TUN ↔ 경량 TCP/UDP 스택 ↔ 프레임(내보내는 순서 보장)
  server.rs     프레임 ↔ std::net 중계
  blackhole.rs  데이터 차단 TUN 드레인(읽어서 버리고 센다)
  firewall.rs   차단/해제 판단 규칙 + 일일 한도 계산(순수 로직)
  native/       안드로이드 접착제(JNI + fd 읽기/쓰기 스레드)
app/java/com/hsh/usbnet/
  MainActivity.java    두 탭 화면
  UsbNetService.java   VpnService + 통합 상태머신(USB 터널 / 블랙홀)
  UsbLink.java         AOA 2.0 / 액세서리 / BULK 파이프
  Guard.java           판단 값 풀기·표기·한도 입력 파싱
  GuardStore.java      설정(켜짐·허용 목록·한도)
  Networks.java        현재 회선
  Usage.java           오늘 모바일 사용량
  Apps.java            설치된 앱 목록
  EssentialServices.java  인터넷 유지용 시스템 서비스 9종
  Native.java          JNI 선언
```

## 라이선스

MIT
