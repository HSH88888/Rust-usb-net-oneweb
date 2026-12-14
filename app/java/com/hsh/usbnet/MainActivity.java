package com.hsh.usbnet;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 화면 두 개 — **[USB 인터넷]** 과 **[데이터 차단]**.
 *
 * <p>레이아웃 XML 없이 코드로 그린다. 위쪽 탭으로 화면을 바꾸고, 두 화면은 같은
 * {@link UsbNetService} 의 상태(정적 필드)를 0.5초마다 읽어 보여 준다.</p>
 */
public class MainActivity extends Activity {

    private static final int REQ_VPN = 1001;
    private static final int REQ_GUARD_VPN = 1002;

    private static final int TAB_USB = 0;
    private static final int TAB_BLOCK = 1;

    private static final int BG = 0xFF0B0F14;
    private static final int CARD = 0xFF141C24;
    private static final int LINE = 0xFF223040;
    private static final int TEXT = 0xFFE6F0F6;
    private static final int DIM = 0xFF8FA3B0;
    private static final int GREEN = 0xFF4ADE80;
    private static final int BLUE = 0xFF60A5FA;
    private static final int AMBER = 0xFFFBBF24;
    private static final int RED = 0xFFF87171;

    private int tab = TAB_USB;
    private TextView tabUsb;
    private TextView tabBlock;
    private View usbPage;
    private View blockPage;

    // USB 화면
    private TextView usbValue;
    private TextView modeValue;
    private TextView peerValue;
    private TextView rxValue;
    private TextView txValue;
    private TextView connValue;
    private TextView rttValue;
    private TextView apkValue;
    private TextView statusPill;
    private TextView orderStep1;
    private TextView orderStep2;
    private TextView logView;
    private ScrollView logScroll;

    // 차단 화면
    private TextView blockPill;
    private TextView netValue;
    private TextView guardValue;
    private TextView todayLabel;
    private TextView todayValue;
    private TextView capLabel;
    private TextView capValue;
    private TextView capPctValue;
    private TextView allowValue;
    private TextView sysValue;
    private TextView dropValue;
    private TextView capHint;
    private TextView appCount;
    private TextView blockLog;
    private ScrollView blockLogScroll;
    private Switch guardSwitch;
    private Button usageButton;
    private EditText capInput;
    private EditText searchInput;
    private Button unitMb;
    private Button unitGb;
    private Button periodMonthly;
    private Button periodDaily;
    private LinearLayout appList;

    private boolean nativeOk = true;

    private long lastRx = -1;
    private long lastTx = -1;
    private long lastAt = 0;
    private int lastLog = -1;
    private double rxSpeed = 0;
    private double txSpeed = 0;

    private boolean unitIsGb = true;
    private int capPeriod = Guard.PERIOD_MONTHLY;
    /** 마지막으로 물어본 상대 앱 버전 — 같은 상대에게 업데이트를 반복해 권하지 않으려고. */
    private int askedPeerVer = -1;
    /** 앱 업데이트 대화상자가 떠 있는가. */
    private boolean apkDialogShowing = false;
    /** 지난 화면 주기의 APK 전송 상태(받음 완료 순간을 한 번만 잡으려고). */
    private int lastApkState = -1;
    private boolean usageOk = false;
    private long todayBytes = 0;
    private long todayAt = 0;
    private boolean switchGuard = false;
    private boolean awaitingGuard = false;
    private String filter = "";
    private List<Apps.Entry> allApps = new ArrayList<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refreshUsb();
            refreshBlock();
            long now = System.currentTimeMillis();
            if (now - todayAt > 5_000L) {
                todayAt = now;
                io.execute(new Runnable() {
                    @Override
                    public void run() {
                        final int period = new GuardStore(MainActivity.this).capPeriod();
                        final long bytes = Usage.mobileBytes(getApplicationContext(), period);
                        final boolean ok = Usage.hasAccess(getApplicationContext());
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                todayBytes = bytes;
                                usageOk = ok;
                                refreshBlockNumbers();
                            }
                        });
                    }
                });
            }
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 화면을 만들기 전에 저장된 한도 기준을 읽는다(기본값 = 한 달 기준).
        capPeriod = new GuardStore(this).capPeriod();
        setContentView(buildUi());
        try {
            Native.version();
        } catch (Throwable t) {
            nativeOk = false;
            AppLog.add("네이티브 라이브러리를 불러오지 못했습니다: " + t);
        }
        usageOk = Usage.hasAccess(this);
        loadAppsAsync();
        showTab(TAB_USB);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        usageOk = Usage.hasAccess(this);
        capPeriod = new GuardStore(this).capPeriod();
        syncCapInput();
        applyPeriodUi();
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        io.shutdownNow();
        super.onDestroy();
    }

    /** 액세서리로 연결되면 시스템이 이 화면을 띄운다 — 실행 중인 터널에 알려 준다. */
    private void handleIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        if (UsbManager.ACTION_USB_ACCESSORY_ATTACHED.equals(intent.getAction())) {
            AppLog.add("USB-C 액세서리로 이 폰이 연결되었습니다");
            if (UsbNetService.running) {
                try {
                    Intent fwd = new Intent(this, UsbNetService.class);
                    fwd.setAction(UsbManager.ACTION_USB_ACCESSORY_ATTACHED);
                    startService(fwd);
                } catch (Exception e) {
                    AppLog.add("서비스에 액세서리 연결을 전달하지 못했습니다: " + e);
                }
                UsbNetService.connectUsb();
            } else if (UsbNetService.restoreClient) {
                // 케이블이 끊겨 차단 모드로 내려갔던 상태 — 받기를 다시 시작한다.
                startMode(UsbNetService.ROLE_CLIENT);
            } else {
                AppLog.add("모드를 고르면 이 연결로 바로 시작합니다");
            }
        }
    }

    // --- 화면 뼈대 ---------------------------------------------------------

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(16), dp(16), dp(8));

        TextView title = textView("RustUsbNet", 24, TEXT, true);
        root.addView(title);

        TextView sub = textView("USB-C 인터넷 공유 + 고른 앱만 모바일 데이터", 12, DIM, false);
        sub.setPadding(0, dp(2), 0, dp(10));
        root.addView(sub);

        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabUsb = tabView("USB 인터넷");
        tabBlock = tabView("데이터 차단");
        tabUsb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTab(TAB_USB);
            }
        });
        tabBlock.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTab(TAB_BLOCK);
            }
        });
        tabs.addView(tabUsb, weight(1f));
        tabs.addView(tabBlock, weight(1f));
        root.addView(tabs, matchWidth(0, 0, 0, dp(8)));

        FrameLayout content = new FrameLayout(this);
        usbPage = buildUsbPage();
        blockPage = buildBlockPage();
        content.addView(usbPage, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        content.addView(blockPage, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(content, lp);
        return root;
    }

    private TextView tabView(String label) {
        TextView t = textView(label, 14, DIM, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(11), 0, dp(11));
        t.setBackground(roundRect(CARD, dp(10), LINE));
        return t;
    }

    private void showTab(int which) {
        tab = which;
        usbPage.setVisibility(which == TAB_USB ? View.VISIBLE : View.GONE);
        blockPage.setVisibility(which == TAB_BLOCK ? View.VISIBLE : View.GONE);
        tabUsb.setTextColor(which == TAB_USB ? GREEN : DIM);
        tabBlock.setTextColor(which == TAB_BLOCK ? BLUE : DIM);
        if (which == TAB_BLOCK) {
            syncCapInput();
            refreshBlock();
        }
    }

    // --- USB 인터넷 화면 ---------------------------------------------------

    private View buildUsbPage() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        statusPill = textView("●  대기 중", 15, GREEN, true);
        statusPill.setGravity(Gravity.CENTER);
        statusPill.setPadding(dp(12), dp(10), dp(12), dp(10));
        statusPill.setBackground(roundRect(CARD, dp(10), LINE));
        root.addView(statusPill, matchWidth(0, 0, 0, dp(10)));

        // 연결 순서 — 지금 해야 할 단계를 색으로 보여 준다(① 모드 선택 → ② 케이블).
        LinearLayout order = new LinearLayout(this);
        order.setOrientation(LinearLayout.VERTICAL);
        order.setBackground(roundRect(CARD, dp(10), LINE));
        order.setPadding(dp(14), dp(10), dp(14), dp(10));
        order.addView(textView("연결 순서", 11, DIM, true));
        orderStep1 = textView(UsbLink.ORDER_STEP1, 13, AMBER, true);
        orderStep1.setPadding(0, dp(4), 0, dp(3));
        orderStep2 = textView(UsbLink.ORDER_STEP2, 13, DIM, true);
        order.addView(orderStep1);
        order.addView(orderStep2);
        root.addView(order, matchWidth(0, 0, 0, dp(2)));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(CARD, dp(12), LINE));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        usbValue = addRow(card, "USB 연결");
        modeValue = addRow(card, "현재 모드");
        peerValue = addRow(card, "상대 폰");
        rxValue = addRow(card, "받은 양");
        txValue = addRow(card, "보낸 양");
        connValue = addRow(card, "활성 연결");
        rttValue = addRow(card, "왕복 지연");
        apkValue = addRow(card, "앱 업데이트");
        root.addView(card, matchWidth(0, dp(2), 0, dp(2)));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(10), 0, dp(6));

        Button give = button("인터넷 주기", GREEN, 0xFF07240F);
        give.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startMode(UsbNetService.ROLE_SERVER);
            }
        });
        Button take = button("인터넷 받기", BLUE, 0xFF071C33);
        take.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startMode(UsbNetService.ROLE_CLIENT);
            }
        });
        Button stop = button("중지", 0xFF2A3542, TEXT);
        stop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopTunnel();
            }
        });
        buttons.addView(give, weight(1f));
        buttons.addView(take, weight(1f));
        buttons.addView(stop, weight(1f));
        root.addView(buttons);

        addLogHeader(root, 6);

        logView = textView("", 11, 0xFFB6C7D3, false);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logScroll = new ScrollView(this);
        logScroll.setBackground(roundRect(CARD, dp(10), LINE));
        logScroll.setPadding(dp(10), dp(8), dp(10), dp(8));
        logScroll.addView(logView);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(logScroll, lp);
        return root;
    }

    // --- 데이터 차단 화면 --------------------------------------------------

    private View buildBlockPage() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        blockPill = textView("●  차단 꺼짐", 15, DIM, true);
        blockPill.setGravity(Gravity.CENTER);
        blockPill.setPadding(dp(12), dp(10), dp(12), dp(10));
        blockPill.setBackground(roundRect(CARD, dp(10), LINE));
        root.addView(blockPill, matchWidth(0, 0, 0, dp(8)));

        // 스위치
        LinearLayout switchCard = new LinearLayout(this);
        switchCard.setOrientation(LinearLayout.HORIZONTAL);
        switchCard.setGravity(Gravity.CENTER_VERTICAL);
        switchCard.setBackground(roundRect(CARD, dp(10), LINE));
        switchCard.setPadding(dp(14), dp(8), dp(10), dp(8));
        LinearLayout switchText = new LinearLayout(this);
        switchText.setOrientation(LinearLayout.VERTICAL);
        switchText.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        switchText.addView(textView("데이터 차단", 15, TEXT, true));
        switchText.addView(textView("모바일 데이터에서 고른 앱만 인터넷", 11, DIM, false));
        switchCard.addView(switchText);
        guardSwitch = new Switch(this);
        guardSwitch.setChecked(false);
        guardSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                if (switchGuard) {
                    return;
                }
                if (checked) {
                    requestGuardOn();
                } else {
                    applyGuard(false);
                }
            }
        });
        switchCard.addView(guardSwitch);
        root.addView(switchCard, matchWidth(0, 0, 0, dp(2)));

        // 상태 카드
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(CARD, dp(12), LINE));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        netValue = addRow(card, "현재 회선");
        guardValue = addRow(card, "차단 상태");
        TextView[] usageSlot = new TextView[1];
        todayValue = addRow(card, Guard.usageLabel(capPeriod), usageSlot);
        todayLabel = usageSlot[0];
        TextView[] capSlot = new TextView[1];
        capValue = addRow(card, Guard.limitLabel(capPeriod), capSlot);
        capLabel = capSlot[0];
        capPctValue = addRow(card, "한도 사용률");
        allowValue = addRow(card, "허용 / 차단");
        sysValue = addRow(card, "자동 제외 서비스");
        dropValue = addRow(card, "버린 패킷");
        root.addView(card, matchWidth(0, dp(2), 0, dp(2)));

        // 사용량 권한
        LinearLayout permCard = new LinearLayout(this);
        permCard.setOrientation(LinearLayout.VERTICAL);
        permCard.setBackground(roundRect(CARD, dp(10), LINE));
        permCard.setPadding(dp(14), dp(10), dp(14), dp(10));
        TextView permTitle = textView("오늘 사용량 읽기", 11, DIM, true);
        permCard.addView(permTitle);
        usageButton = button("사용량 접근 권한 열기", AMBER, 0xFF2A2005);
        usageButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(Usage.accessIntent(MainActivity.this));
                } catch (Exception e) {
                    AppLog.add("사용량 설정 화면을 열지 못했습니다: " + e);
                }
            }
        });
        LinearLayout.LayoutParams permLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        permLp.setMargins(0, dp(6), 0, 0);
        permCard.addView(usageButton, permLp);
        root.addView(permCard, matchWidth(0, dp(2), 0, dp(2)));

        // 한도 입력 — 기준(한 달/하루) + 값 + 자동 차단
        LinearLayout capCard = new LinearLayout(this);
        capCard.setOrientation(LinearLayout.VERTICAL);
        capCard.setBackground(roundRect(CARD, dp(10), LINE));
        capCard.setPadding(dp(14), dp(10), dp(14), dp(10));
        capCard.addView(textView("한도 (넘으면 자동 차단)", 11, DIM, true));

        capCard.addView(textView("한도 기준", 12, DIM, false));
        LinearLayout periodRow = new LinearLayout(this);
        periodRow.setOrientation(LinearLayout.HORIZONTAL);
        periodRow.setGravity(Gravity.CENTER_VERTICAL);
        periodRow.setPadding(0, dp(4), 0, dp(2));
        periodMonthly = button(Guard.periodButton(Guard.PERIOD_MONTHLY), GREEN, 0xFF07240F);
        periodDaily = button(Guard.periodButton(Guard.PERIOD_DAILY), 0xFF2A3542, TEXT);
        periodMonthly.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectCapPeriod(Guard.PERIOD_MONTHLY);
            }
        });
        periodDaily.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectCapPeriod(Guard.PERIOD_DAILY);
            }
        });
        periodRow.addView(periodMonthly, weight(1f));
        periodRow.addView(periodDaily, weight(1f));
        capCard.addView(periodRow);

        LinearLayout capRow = new LinearLayout(this);
        capRow.setOrientation(LinearLayout.HORIZONTAL);
        capRow.setGravity(Gravity.CENTER_VERTICAL);
        capRow.setPadding(0, dp(6), 0, 0);
        capInput = new EditText(this);
        capInput.setHint("예: 500 또는 1.5");
        capInput.setHintTextColor(DIM);
        capInput.setTextColor(TEXT);
        capInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        capInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        capInput.setSingleLine(true);
        capInput.setBackground(roundRect(0xFF0E151C, dp(8), LINE));
        capInput.setPadding(dp(10), dp(8), dp(10), dp(8));
        capInput.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        capRow.addView(capInput);

        unitMb = button("MB", 0xFF2A3542, TEXT);
        unitGb = button("GB", GREEN, 0xFF07240F);
        unitMb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                unitIsGb = false;
                paintUnits();
            }
        });
        unitGb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                unitIsGb = true;
                paintUnits();
            }
        });
        capRow.addView(unitMb, smallWeight());
        capRow.addView(unitGb, smallWeight());
        capCard.addView(capRow);

        LinearLayout capButtons = new LinearLayout(this);
        capButtons.setOrientation(LinearLayout.HORIZONTAL);
        capButtons.setPadding(0, dp(6), 0, 0);
        Button apply = button("한도 적용", BLUE, 0xFF071C33);
        apply.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyCap();
            }
        });
        Button clear = button("한도 없음", 0xFF2A3542, TEXT);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                capInput.setText("");
                new GuardStore(MainActivity.this).setCapBytes(0);
                capHint.setText(Guard.limitLabel(capPeriod) + " 없음");
                capHint.setTextColor(DIM);
                UsbNetService.poke(MainActivity.this);
                refreshBlock();
            }
        });
        capButtons.addView(apply, weight(1f));
        capButtons.addView(clear, weight(1f));
        capCard.addView(capButtons);

        capHint = textView("", 11, DIM, false);
        capHint.setPadding(0, dp(4), 0, 0);
        capCard.addView(capHint);
        root.addView(capCard, matchWidth(0, dp(2), 0, dp(2)));

        // 허용 앱
        LinearLayout appsCard = new LinearLayout(this);
        appsCard.setOrientation(LinearLayout.VERTICAL);
        appsCard.setBackground(roundRect(CARD, dp(10), LINE));
        appsCard.setPadding(dp(14), dp(10), dp(14), dp(10));
        appsCard.addView(textView("허용할 앱 (체크한 앱만 데이터 사용)", 11, DIM, true));

        searchInput = new EditText(this);
        searchInput.setHint("앱 검색");
        searchInput.setHintTextColor(DIM);
        searchInput.setTextColor(TEXT);
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        searchInput.setSingleLine(true);
        searchInput.setInputType(InputType.TYPE_CLASS_TEXT);
        searchInput.setBackground(roundRect(0xFF0E151C, dp(8), LINE));
        searchInput.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        searchLp.setMargins(0, dp(6), 0, dp(2));
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                // 쓰지 않는다.
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                filter = s == null ? "" : s.toString();
                rebuildAppList();
            }

            @Override
            public void afterTextChanged(Editable s) {
                // 쓰지 않는다.
            }
        });
        appsCard.addView(searchInput, searchLp);

        appCount = textView("앱 목록을 불러오는 중…", 11, DIM, false);
        appCount.setPadding(0, dp(2), 0, dp(2));
        appsCard.addView(appCount);

        appList = new LinearLayout(this);
        appList.setOrientation(LinearLayout.VERTICAL);
        appsCard.addView(appList);
        root.addView(appsCard, matchWidth(0, dp(2), 0, dp(2)));

        addLogHeader(root, 8);
        blockLog = textView("", 11, 0xFFB6C7D3, false);
        blockLog.setTypeface(Typeface.MONOSPACE);
        blockLog.setTextIsSelectable(true);
        blockLogScroll = new ScrollView(this);
        blockLogScroll.setBackground(roundRect(CARD, dp(10), LINE));
        blockLogScroll.setPadding(dp(10), dp(8), dp(10), dp(8));
        blockLogScroll.addView(blockLog);
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(150));
        root.addView(blockLogScroll, logLp);

        paintUnits();
        paintPeriods();
        return scroll;
    }

    /** 한도 기준을 바꿔 저장하고 화면·서비스에 반영한다. */
    private void selectCapPeriod(int period) {
        capPeriod = period;
        new GuardStore(this).setCapPeriod(period);
        paintPeriods();
        applyPeriodUi();
        UsbNetService.poke(this);
        refreshBlock();
    }

    private void paintPeriods() {
        if (periodMonthly == null || periodDaily == null) {
            return;
        }
        boolean monthly = capPeriod == Guard.PERIOD_MONTHLY;
        periodMonthly.setBackground(roundRect(monthly ? GREEN : 0xFF2A3542, dp(10),
                monthly ? GREEN : 0xFF2A3542));
        periodMonthly.setTextColor(monthly ? 0xFF07240F : TEXT);
        periodDaily.setBackground(roundRect(monthly ? 0xFF2A3542 : GREEN, dp(10),
                monthly ? 0xFF2A3542 : GREEN));
        periodDaily.setTextColor(monthly ? TEXT : 0xFF07240F);
    }

    /** 기준이 바뀌었을 때 상단 카드 행 이름·한도 힌트 문구를 맞춘다. */
    private void applyPeriodUi() {
        if (todayLabel != null) {
            todayLabel.setText(Guard.usageLabel(capPeriod));
        }
        if (capLabel != null) {
            capLabel.setText(Guard.limitLabel(capPeriod));
        }
        if (capHint != null) {
            long cap = new GuardStore(this).capBytes();
            capHint.setText(cap > 0
                    ? Guard.limitLabel(capPeriod) + " " + Guard.bytes(cap) + " — 넘으면 자동으로 차단합니다"
                    : Guard.limitLabel(capPeriod) + " 없음");
            capHint.setTextColor(DIM);
        }
        paintPeriods();
    }

    private void paintUnits() {
        unitMb.setBackground(roundRect(unitIsGb ? 0xFF2A3542 : GREEN, dp(8),
                unitIsGb ? 0xFF2A3542 : GREEN));
        unitMb.setTextColor(unitIsGb ? TEXT : 0xFF07240F);
        unitGb.setBackground(roundRect(unitIsGb ? GREEN : 0xFF2A3542, dp(8),
                unitIsGb ? GREEN : 0xFF2A3542));
        unitGb.setTextColor(unitIsGb ? 0xFF07240F : TEXT);
    }

    // --- 동작 -------------------------------------------------------------

    private void startMode(int role) {
        if (role == UsbNetService.ROLE_CLIENT) {
            Intent prepare = VpnService.prepare(this);
            if (prepare != null) {
                try {
                    startActivityForResult(prepare, REQ_VPN);
                    return;
                } catch (Exception e) {
                    AppLog.add("VPN 동의 화면을 열지 못했습니다: " + e);
                    return;
                }
            }
        }
        launch(role);
    }

    private void launch(int role) {
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, 77);
        }
        Intent i = new Intent(this, UsbNetService.class);
        i.setAction(UsbNetService.ACTION_START);
        i.putExtra(UsbNetService.EXTRA_ROLE, role);
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                startForegroundService(i);
            } else {
                startService(i);
            }
        } catch (Exception e) {
            AppLog.add("서비스를 시작하지 못했습니다: " + e);
        }
    }

    private void stopTunnel() {
        Intent i = new Intent(this, UsbNetService.class);
        i.setAction(UsbNetService.ACTION_STOP);
        try {
            startService(i);
        } catch (Exception e) {
            AppLog.add("중지 요청 실패: " + e);
        }
    }

    /** 차단 스위치를 켜려 한다 — VPN 동의가 없으면 먼저 받는다. */
    private void requestGuardOn() {
        Intent prepare = VpnService.prepare(this);
        if (prepare != null) {
            awaitingGuard = true;
            try {
                startActivityForResult(prepare, REQ_GUARD_VPN);
            } catch (Exception e) {
                awaitingGuard = false;
                AppLog.add("VPN 동의 화면을 열지 못했습니다: " + e);
                revertSwitch();
            }
            return;
        }
        applyGuard(true);
    }

    private void applyGuard(boolean on) {
        new GuardStore(this).setEnabled(on);
        if (on && new GuardStore(this).allowList().isEmpty()) {
            capHint.setText("허용할 앱을 하나 이상 체크해 주세요 (지금은 막지 않습니다)");
            capHint.setTextColor(AMBER);
        }
        UsbNetService.poke(this);
        refreshBlock();
    }

    private void revertSwitch() {
        switchGuard = true;
        guardSwitch.setChecked(false);
        switchGuard = false;
    }

    private void applyCap() {
        String text = capInput.getText().toString();
        long bytes = Guard.parseCapBytes(text, unitIsGb);
        if (bytes < 0) {
            capHint.setText("숫자로 입력해 주세요 (예: 500 또는 1.5)");
            capHint.setTextColor(RED);
            return;
        }
        new GuardStore(this).setCapBytes(bytes);
        if (bytes == 0) {
            capHint.setText(Guard.limitLabel(capPeriod) + " 없음");
        } else {
            capHint.setText(Guard.limitLabel(capPeriod) + " " + Guard.bytes(bytes)
                    + " — 넘으면 자동으로 차단합니다");
        }
        capHint.setTextColor(DIM);
        UsbNetService.poke(this);
        refreshBlock();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) {
                launch(UsbNetService.ROLE_CLIENT);
            } else {
                AppLog.add("VPN 동의가 취소되었습니다");
            }
        } else if (requestCode == REQ_GUARD_VPN) {
            awaitingGuard = false;
            if (resultCode == RESULT_OK) {
                applyGuard(true);
            } else {
                AppLog.add("VPN 동의가 취소되어 차단을 켜지 못했습니다");
                revertSwitch();
            }
        }
    }

    // --- 앱 목록 -----------------------------------------------------------

    private void loadAppsAsync() {
        io.execute(new Runnable() {
            @Override
            public void run() {
                final List<Apps.Entry> list = Apps.launchable(getApplicationContext());
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        allApps = list;
                        rebuildAppList();
                    }
                });
            }
        });
    }

    private void rebuildAppList() {
        if (appList == null) {
            return;
        }
        final GuardStore store = new GuardStore(this);
        final List<String> allowed = store.allowList();
        String q = filter.trim().toLowerCase(Locale.US);
        List<Apps.Entry> shown = new ArrayList<>();
        for (Apps.Entry e : allApps) {
            if (allowed.contains(e.pkg)
                    || q.isEmpty()
                    || e.label.toLowerCase(Locale.US).contains(q)
                    || e.pkg.toLowerCase(Locale.US).contains(q)) {
                shown.add(e);
            }
        }
        Collections.sort(shown, new Comparator<Apps.Entry>() {
            @Override
            public int compare(Apps.Entry a, Apps.Entry b) {
                boolean aa = allowed.contains(a.pkg);
                boolean bb = allowed.contains(b.pkg);
                if (aa != bb) {
                    return aa ? -1 : 1;
                }
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        appList.removeAllViews();
        int rows = 0;
        for (Apps.Entry e : shown) {
            if (rows >= 300) {
                break;
            }
            rows++;
            CheckBox cb = new CheckBox(this);
            cb.setText(e.label);
            cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            cb.setTextColor(TEXT);
            cb.setChecked(allowed.contains(e.pkg));
            cb.setPadding(dp(2), dp(2), dp(2), dp(2));
            final String pkg = e.pkg;
            cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton b, boolean checked) {
                    new GuardStore(MainActivity.this).setAllowed(pkg, checked);
                    updateAppCount();
                    UsbNetService.poke(MainActivity.this);
                    refreshBlock();
                }
            });
            appList.addView(cb);
        }
        if (shown.isEmpty()) {
            appList.addView(textView("해당하는 앱이 없습니다", 12, DIM, false));
        }
        updateAppCount();
    }

    private void updateAppCount() {
        int allowed = new GuardStore(this).allowList().size();
        int total = allApps.isEmpty() ? 0 : allApps.size();
        if (total == 0) {
            appCount.setText("허용 " + allowed + "개");
            return;
        }
        appCount.setText("허용 " + allowed + "개 · 차단 " + Math.max(0, total - allowed) + "개 (목록 " + total + "개)");
    }

    // --- 갱신 -------------------------------------------------------------

    private void refreshUsb() {
        boolean running = UsbNetService.running;
        int mode = UsbNetService.mode;
        boolean linked = running && !"미연결".equals(UsbNetService.usbStatus);

        if (!running) {
            orderStep1.setTextColor(AMBER);
            orderStep2.setTextColor(DIM);
        } else if (!linked) {
            orderStep1.setTextColor(GREEN);
            orderStep2.setTextColor(AMBER);
        } else {
            orderStep1.setTextColor(GREEN);
            orderStep2.setTextColor(GREEN);
        }

        if (!running) {
            statusPill.setText("●  대기 중 — " + UsbLink.ORDER_STEP1);
            statusPill.setTextColor(DIM);
        } else if (linked) {
            statusPill.setText("●  " + UsbNetService.usbStatus);
            statusPill.setTextColor(GREEN);
        } else if (mode == UsbNetService.ROLE_CLIENT) {
            statusPill.setText("●  인터넷 받는 중 · " + UsbLink.ORDER_STEP2 + " 하세요");
            statusPill.setTextColor(AMBER);
        } else {
            statusPill.setText("●  인터넷 주는 중 · " + UsbLink.ORDER_STEP2 + " 하세요");
            statusPill.setTextColor(AMBER);
        }

        usbValue.setText(running ? UsbNetService.usbStatus : "미연결");
        modeValue.setText(mode == UsbNetService.ROLE_CLIENT
                ? "인터넷 받기 (VPN)"
                : mode == UsbNetService.ROLE_SERVER ? "인터넷 주기 (중계)" : "없음");

        int peer = nativeOk ? Native.peerRole() : 255;
        int peerVer = nativeOk ? Native.peerAppVer() : 0;
        String verText = peerVer > 0 ? " · v" + ver(peerVer) : "";
        peerValue.setText(peer == 0 ? "주는 폰과 연결됨" + verText
                : peer == 1 ? "받는 폰과 연결됨" + verText : "확인 안 됨");

        long rx = running && nativeOk ? Native.rxBytes() : 0;
        long tx = running && nativeOk ? Native.txBytes() : 0;
        long now = System.currentTimeMillis();
        if (lastRx >= 0 && now > lastAt) {
            double dt = (now - lastAt) / 1000.0;
            double nrx = Math.max(0, rx - lastRx) / dt;
            double ntx = Math.max(0, tx - lastTx) / dt;
            rxSpeed = rxSpeed * 0.5 + nrx * 0.5;
            txSpeed = txSpeed * 0.5 + ntx * 0.5;
        }
        lastRx = rx;
        lastTx = tx;
        lastAt = now;

        rxValue.setText(size(rx) + "   " + speed(rxSpeed));
        txValue.setText(size(tx) + "   " + speed(txSpeed));
        connValue.setText(running && nativeOk ? String.valueOf(Native.conns()) : "0");
        int rtt = nativeOk ? Native.rttMs() : 0;
        rttValue.setText(running && rtt > 0 ? rtt + " ms" : "-");

        refreshApk(running, peerVer);

        int added = AppLog.added();
        if (added != lastLog) {
            lastLog = added;
            String text = tailLog(150);
            logView.setText(text);
            blockLog.setText(text);
            logScroll.post(new Runnable() {
                @Override
                public void run() {
                    logScroll.fullScroll(View.FOCUS_DOWN);
                }
            });
            blockLogScroll.post(new Runnable() {
                @Override
                public void run() {
                    blockLogScroll.fullScroll(View.FOCUS_DOWN);
                }
            });
        }
    }

    private String tailLog(int max) {
        String[] lines = AppLog.snapshot();
        StringBuilder sb = new StringBuilder();
        int from = Math.max(0, lines.length - max);
        for (int i = from; i < lines.length; i++) {
            sb.append(lines[i]).append('\n');
        }
        return sb.toString();
    }

    // --- 앱(APK) 업데이트 --------------------------------------------------

    /**
     * 앱 업데이트 행과 대화상자를 그린다.
     *
     * <ul>
     *   <li>상대 앱이 **내 앱보다 구버전**이면 "지금 내 앱을 USB로 보낼까요?" 를 묻고,
     *       [보내기]를 누르면 내 설치 파일(`sourceDir`)의 fd 를 네이티브에 넘긴다.</li>
     *   <li>상대가 보내 준 APK 를 받아 검증을 마치면(RECEIVED) "설치할까요?" 를 묻는다.</li>
     * </ul>
     */
    private void refreshApk(boolean running, int peerVer) {
        if (apkValue == null) {
            return;
        }
        int state = nativeOk ? Native.apkState() : Native.APK_IDLE;
        boolean justReceived = state == Native.APK_RECEIVED && lastApkState != Native.APK_RECEIVED;
        lastApkState = state;

        if (state == Native.APK_SENDING || state == Native.APK_RECEIVING) {
            long done = Native.apkProgress();
            long total = Native.apkTotal();
            int pct = total > 0 ? (int) Math.min(100L, done * 100L / total) : 0;
            apkValue.setText((state == Native.APK_SENDING ? "보내는 중 " : "받는 중 ")
                    + size(done) + " / " + size(total) + " (" + pct + "%)");
            apkValue.setTextColor(BLUE);
        } else if (state == Native.APK_SENT) {
            apkValue.setText("보냄 완료 — v" + ver(Native.apkAppVer()));
            apkValue.setTextColor(GREEN);
        } else if (state == Native.APK_RECEIVED) {
            apkValue.setText("받음 완료 — v" + ver(Native.apkAppVer()) + " (설치 대기)");
            apkValue.setTextColor(GREEN);
            if (justReceived) {
                askInstall();
            }
        } else if (state == Native.APK_FAILED) {
            apkValue.setText("실패 — " + apkErrorText(Native.apkError()));
            apkValue.setTextColor(RED);
        } else {
            apkValue.setText(running && peerVer > 0
                    ? "내 v" + ver(Native.version()) + " · 상대 v" + ver(peerVer)
                    : "-");
            apkValue.setTextColor(DIM);
        }

        if (running && peerVer > 0 && peerVer < Native.version()
                && state != Native.APK_SENDING && state != Native.APK_RECEIVING) {
            askSendApk(peerVer);
        }
    }

    /** 상대 앱이 구버전이면 내 APK 를 보낼지 묻는다(상대 버전마다 한 번). */
    private void askSendApk(final int peerVer) {
        if (apkDialogShowing || askedPeerVer == peerVer || isFinishing()) {
            return;
        }
        askedPeerVer = peerVer;
        apkDialogShowing = true;
        new AlertDialog.Builder(this)
                .setTitle("상대 폰 앱 업데이트")
                .setMessage("상대 폰 앱(v" + ver(peerVer) + ")이 구버전입니다. 지금 내 앱(v"
                        + ver(Native.version()) + ")을 USB로 보낼까요?")
                .setPositiveButton("보내기", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        sendMyApk();
                    }
                })
                .setNegativeButton("나중에", null)
                .setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(android.content.DialogInterface d) {
                        apkDialogShowing = false;
                    }
                })
                .show();
    }

    /** 내 설치 파일(`sourceDir`)을 열어 fd 만 네이티브에 넘긴다(Rust 가 복제해 쓴다). */
    private void sendMyApk() {
        ParcelFileDescriptor pfd = null;
        try {
            File apk = new File(getApplicationInfo().sourceDir);
            pfd = ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY);
            int rc = Native.sendApkFd(pfd.getFd());
            if (rc == 0) {
                AppLog.add("내 앱 APK(" + apk.getName() + ", " + size(apk.length())
                        + ")를 상대 폰으로 보냅니다");
            } else {
                AppLog.add("APK 전송을 시작하지 못했습니다 (code " + rc + ")");
                Toast.makeText(this, "APK 전송을 시작하지 못했습니다", Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            AppLog.add("내 APK 파일을 열지 못했습니다: " + e);
        } finally {
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Exception ignored) {
                    // 이미 닫혔다.
                }
            }
        }
    }

    /** 상대가 보내 준 새 버전을 받았으면 설치할지 묻는다. */
    private void askInstall() {
        if (apkDialogShowing || isFinishing()) {
            return;
        }
        final int v = Native.apkAppVer();
        AppLog.add("새 앱 v" + ver(v) + " 수신 완료 — 설치 여부를 묻습니다");
        apkDialogShowing = true;
        new AlertDialog.Builder(this)
                .setTitle("앱 업데이트")
                .setMessage("새 버전(v" + ver(v) + ")을 받았습니다. 설치할까요?")
                .setPositiveButton("설치", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        installApk("RustUsbNet-v" + ver(v) + ".apk");
                    }
                })
                .setNegativeButton("나중에", null)
                .setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(android.content.DialogInterface d) {
                        apkDialogShowing = false;
                    }
                })
                .show();
    }

    /**
     * 받은 APK 를 설치 화면으로 넘긴다.
     *
     * <p>출처를 알 수 없는 앱 설치가 꺼져 있으면 먼저 설정 화면으로 안내한다(Android 8+).
     * 설치 프로그램은 다른 앱이라 우리 캐시 파일을 직접 못 읽는다 — {@link ApkProvider} URI 로
     * 읽기 권한을 넘긴다.</p>
     */
    private void installApk(String displayName) {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(this)
                    .setTitle("설치 허용이 필요합니다")
                    .setMessage("이 앱이 출처를 알 수 없는 앱을 설치하도록 허용해야 합니다.\n"
                            + "설정에서 RustUsbNet 을 허용한 뒤 다시 [설치]를 눌러 주세요.")
                    .setPositiveButton("설정 열기", new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int which) {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Exception e) {
                                AppLog.add("설치 허용 설정을 열지 못했습니다: " + e);
                            }
                        }
                    })
                    .setNegativeButton("닫기", null)
                    .show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(ApkProvider.uriFor(ApkProvider.INCOMING, displayName),
                "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
            AppLog.add("설치 화면을 엽니다 — " + displayName);
        } catch (Exception e) {
            AppLog.add("설치 화면을 열지 못했습니다: " + e);
            Toast.makeText(this, "설치 화면을 열지 못했습니다", Toast.LENGTH_SHORT).show();
        }
    }

    /** `20003` 같은 숫자를 `2.0.3` 으로. */
    private static String ver(int v) {
        if (v <= 0) {
            return "?";
        }
        return (v / 10000) + "." + ((v / 100) % 100) + "." + (v % 100);
    }

    /** APK 전송 실패 이유를 화면 문구로. */
    private static String apkErrorText(int code) {
        switch (code) {
            case Native.APK_ERR_NO_FILE:
                return "보낼 파일/받을 파일 없음";
            case Native.APK_ERR_IO:
                return "파일을 읽거나 쓰지 못함";
            case Native.APK_ERR_LINK:
                return "USB 링크 끊김";
            case Native.APK_ERR_SIZE:
                return "받은 크기가 다름";
            case Native.APK_ERR_CRC:
                return "내용 검증(CRC32) 실패";
            case Native.APK_ERR_BUSY:
                return "이미 전송 중";
            default:
                return "알 수 없음";
        }
    }

    private void refreshBlock() {
        if (!awaitingGuard) {
            boolean on = new GuardStore(this).enabled();
            switchGuard = true;
            guardSwitch.setChecked(on);
            switchGuard = false;
        }
        refreshBlockNumbers();
    }

    private void refreshBlockNumbers() {
        int reason = UsbNetService.guardReason;
        String status = UsbNetService.guardStatus;
        boolean active = UsbNetService.guardActive;

        blockPill.setText("●  " + status);
        if (active) {
            blockPill.setTextColor(BLUE);
        } else if (reason == Guard.REASON_USB_CLIENT || reason == Guard.REASON_USB_SERVER
                || reason == Guard.REASON_WIFI) {
            blockPill.setTextColor(AMBER);
        } else if (reason == Guard.REASON_BLOCK_CAP) {
            blockPill.setTextColor(RED);
        } else {
            blockPill.setTextColor(DIM);
        }

        netValue.setText(UsbNetService.networkLabel);
        guardValue.setText(status);
        long cap = new GuardStore(this).capBytes();
        // 한도가 있으면 서비스가 기준에 맞춰 읽은 값을, 없으면 화면이 폴링한 값을 보여 준다.
        long used = cap > 0 ? UsbNetService.capUsedBytes : todayBytes;
        todayLabel.setText(Guard.usageLabel(capPeriod));
        capLabel.setText(Guard.limitLabel(capPeriod));
        todayValue.setText(usageOk
                ? Guard.bytes(used)
                : Guard.bytes(used) + " (부팅 후 누적)");

        capValue.setText(cap > 0 ? Guard.bytes(cap) : "없음");
        if (cap > 0 && !usageOk) {
            // 권한이 없으면 부팅 후 누적값이라 사용률을 믿을 수 없다 — 자동 차단도 켜지 않는다.
            capPctValue.setText("권한 필요");
            capPctValue.setTextColor(AMBER);
        } else if (cap > 0) {
            double pct = Guard.percent(used, cap);
            int level = Guard.capLevel(used, cap);
            capPctValue.setText(String.format(Locale.US, "%.1f%%", pct));
            capPctValue.setTextColor(level == Guard.LEVEL_EXCEEDED ? RED
                    : level == Guard.LEVEL_CRITICAL ? AMBER
                    : level == Guard.LEVEL_WARNING ? AMBER : TEXT);
        } else {
            capPctValue.setText("-");
            capPctValue.setTextColor(DIM);
        }

        int allowed = new GuardStore(this).allowList().size();
        int total = allApps.size();
        allowValue.setText(total > 0
                ? allowed + " / " + Math.max(0, total - allowed)
                : allowed + " / -");
        sysValue.setText(UsbNetService.systemAllowCount + "개");

        if (active && nativeOk) {
            dropValue.setText(size(Native.blackholeBytes()) + "  ("
                    + Native.blackholePackets() + "개)");
        } else {
            dropValue.setText("-");
        }

        usageButton.setVisibility(usageOk ? View.GONE : View.VISIBLE);
    }

    private void syncCapInput() {
        long cap = new GuardStore(this).capBytes();
        if (cap <= 0) {
            capInput.setText("");
            capHint.setText(Guard.limitLabel(capPeriod) + " 없음");
            capHint.setTextColor(DIM);
            return;
        }
        if (cap % 1_000_000_000L == 0) {
            unitIsGb = true;
            capInput.setText(String.valueOf(cap / 1_000_000_000L));
        } else {
            unitIsGb = false;
            capInput.setText(String.valueOf(cap / 1_000_000L));
        }
        paintUnits();
        capHint.setText(Guard.limitLabel(capPeriod) + " " + Guard.bytes(cap)
                + " — 넘으면 자동으로 차단합니다");
        capHint.setTextColor(DIM);
    }

    // --- 상태 로그 복사 ----------------------------------------------------

    /** `상태 로그` 제목과 그 오른쪽 `[로그 복사]` 버튼을 한 줄로 붙인다. */
    private void addLogHeader(LinearLayout parent, int topPad) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, dp(topPad), 0, dp(4));

        TextView title = textView("상태 로그", 12, DIM, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(title);

        Button copy = new Button(this);
        copy.setText("로그 복사");
        copy.setAllCaps(false);
        copy.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        copy.setTextColor(TEXT);
        copy.setTypeface(Typeface.DEFAULT_BOLD);
        copy.setBackground(roundRect(0xFF223040, dp(8), LINE));
        copy.setPadding(dp(12), dp(7), dp(12), dp(7));
        copy.setMinWidth(0);
        copy.setMinimumWidth(0);
        copy.setMinHeight(0);
        copy.setMinimumHeight(0);
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyLog();
            }
        });
        header.addView(copy, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        parent.addView(header);
    }

    /** 지금까지 쌓인 상태 로그 전체(최근 300줄)를 클립보드로 복사한다. */
    private void copyLog() {
        String[] lines = AppLog.snapshot();
        if (lines.length == 0) {
            Toast.makeText(this, "복사할 로그가 없습니다", Toast.LENGTH_SHORT).show();
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(lines[i]);
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) {
                Toast.makeText(this, "로그를 복사하지 못했습니다", Toast.LENGTH_SHORT).show();
                return;
            }
            cm.setPrimaryClip(ClipData.newPlainText("RustUsbNet 로그", sb.toString()));
            Toast.makeText(this, "로그 " + lines.length + "줄이 복사되었습니다",
                    Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            AppLog.add("로그를 복사하지 못했습니다: " + e);
            Toast.makeText(this, "로그를 복사하지 못했습니다", Toast.LENGTH_SHORT).show();
        }
    }

    // --- 작은 도우미 -------------------------------------------------------

    private TextView addRow(LinearLayout parent, String label) {
        return addRow(parent, label, null);
    }

    /** 행을 만들고, `labelOut` 이 있으면 왼쪽 이름표 TextView 를 담아 준다(기준에 따라 이름이 바뀌는 행). */
    private TextView addRow(LinearLayout parent, String label, TextView[] labelOut) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(4), 0, dp(4));
        TextView l = textView(label, 13, DIM, false);
        l.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = textView("-", 13, TEXT, true);
        v.setTypeface(Typeface.MONOSPACE);
        v.setGravity(Gravity.END);
        v.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1.6f));
        row.addView(l);
        row.addView(v);
        parent.addView(row);
        if (labelOut != null && labelOut.length > 0) {
            labelOut[0] = l;
        }
        return v;
    }

    private Button button(String label, int fill, int ink) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setTextColor(ink);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(roundRect(fill, dp(10), fill));
        b.setPadding(dp(6), dp(12), dp(6), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout.LayoutParams weight(float w) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, w);
        lp.setMargins(dp(3), 0, dp(3), 0);
        return lp;
    }

    private LinearLayout.LayoutParams smallWeight() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 0.5f);
        lp.setMargins(dp(4), 0, 0, 0);
        return lp;
    }

    private LinearLayout.LayoutParams matchWidth(int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(l, t, r, b);
        return lp;
    }

    private TextView textView(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        t.setTextColor(color);
        if (bold) {
            t.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return t;
    }

    private GradientDrawable roundRect(int fill, int radius, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        d.setStroke(Math.max(1, dp(1)), stroke);
        return d;
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private static String size(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    private static String speed(double bps) {
        if (bps < 1) {
            return "0 B/s";
        }
        if (bps < 1024) {
            return String.format(Locale.US, "%.0f B/s", bps);
        }
        if (bps < 1024 * 1024) {
            return String.format(Locale.US, "%.1f KB/s", bps / 1024.0);
        }
        return String.format(Locale.US, "%.2f MB/s", bps / (1024.0 * 1024.0));
    }
}
