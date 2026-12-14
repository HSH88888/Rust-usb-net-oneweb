package com.hsh.usbnet;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 설치된 앱 목록.
 *
 * <p>VPN 의 `addDisallowedApplication` 에 넘기는 값이 **패키지 이름**이므로 여기서 이름표와
 * 섞이면 허용한 앱이 막히는 사고가 난다. 화면에는 이름표를 보여 주되 저장은 패키지 이름으로만
 * 한다.</p>
 */
final class Apps {

    private Apps() {}

    /** 목록 한 줄. */
    static final class Entry {
        final String pkg;
        final String label;
        final boolean system;

        Entry(String pkg, String label, boolean system) {
            this.pkg = pkg;
            this.label = label;
            this.system = system;
        }
    }

    /** 런처에 뜨는 앱(사용자가 실제로 쓰는 앱) — 시스템 앱은 빼고 준다. */
    static List<Entry> launchable(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Map<String, Entry> map = new LinkedHashMap<>();
        try {
            List<ResolveInfo> list = pm.queryIntentActivities(intent, 0);
            for (ResolveInfo ri : list) {
                if (ri.activityInfo == null) {
                    continue;
                }
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.equals(ctx.getPackageName())) {
                    continue;
                }
                Entry e = entry(ctx, pkg);
                if (e != null) {
                    map.put(pkg, e);
                }
            }
        } catch (Exception ignored) {
            // 조회 실패 시 아래 getInstalledApplications 결과로 채운다.
        }
        if (map.isEmpty()) {
            try {
                for (ApplicationInfo info : pm.getInstalledApplications(0)) {
                    if (info.packageName.equals(ctx.getPackageName())) {
                        continue;
                    }
                    Entry e = entry(ctx, info.packageName);
                    if (e != null && !e.system) {
                        map.put(e.pkg, e);
                    }
                }
            } catch (Exception ignored) {
                // 목록이 비어도 앱은 동작한다.
            }
        }
        ArrayList<Entry> out = new ArrayList<>(map.values());
        Collections.sort(out, BY_LABEL);
        return out;
    }

    static final Comparator<Entry> BY_LABEL = new Comparator<Entry>() {
        @Override
        public int compare(Entry a, Entry b) {
            return a.label.compareToIgnoreCase(b.label);
        }
    };

    /** 패키지 하나의 정보. 없으면 null. */
    static Entry entry(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return null;
        }
        PackageManager pm = ctx.getPackageManager();
        try {
            ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
            CharSequence label = pm.getApplicationLabel(info);
            boolean system = (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            return new Entry(pkg, label == null ? pkg : label.toString(), system);
        } catch (Exception e) {
            return null;
        }
    }

    static boolean isInstalled(Context ctx, String pkg) {
        try {
            ctx.getPackageManager().getApplicationInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static String labelOf(Context ctx, String pkg) {
        Entry e = entry(ctx, pkg);
        return e == null ? pkg : e.label;
    }
}
