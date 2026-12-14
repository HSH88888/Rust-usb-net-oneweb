package com.hsh.usbnet;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * 받은 APK 를 패키지 설치 프로그램에 넘겨 주는 **최소 ContentProvider**(순수 자바).
 *
 * <p>AndroidX 의 {@code FileProvider} 를 쓰지 않는다는 원칙(외부 라이브러리 0개) 때문에 직접 만들었다.
 * 설치 프로그램은 다른 앱이라 우리 앱 캐시 파일을 직접 읽을 수 없으므로, URI 로 읽기 권한을
 * 넘겨 주고({@code FLAG_GRANT_READ_URI_PERMISSION}) 이 프로바이더가 {@code openFile()} 로
 * 파일 서술자를 건네준다.</p>
 *
 * <p>URI 는 {@code content://com.hsh.usbnet.apk/<파일 이름>} 이고, 파일은 앱 캐시의
 * {@code updates/} 폴더 안에만 둔다. 이름에 경로 구분자가 들어오면 거부한다(다른 파일 노출 금지).</p>
 */
public class ApkProvider extends ContentProvider {

    public static final String AUTHORITY = "com.hsh.usbnet.apk";

    /** 받은 APK 를 두는 폴더(앱 캐시 안). 설치가 끝나면 시스템이 알아서 정리한다. */
    static final String DIR = "updates";

    /** 수신 중인 파일 이름 — Rust 코어가 이 파일의 fd 에 바이트를 쓴다. */
    static final String INCOMING = "RustUsbNet-update.apk";

    static File dir(Context ctx) {
        return new File(ctx.getCacheDir(), DIR);
    }

    /** 받은 APK 의 URI. `display` 는 설치 화면에 보일 이름(예: `RustUsbNet-v2.0.4.apk`). */
    static Uri uriFor(String file, String display) {
        Uri base = Uri.parse("content://" + AUTHORITY + "/" + file);
        if (display == null || display.isEmpty()) {
            return base;
        }
        return base.buildUpon().appendQueryParameter("name", display).build();
    }

    /** URI 경로에서 파일을 찾는다 — `updates/` 안의 단순한 이름만 허용한다. */
    private File resolve(String name) throws FileNotFoundException {
        if (name == null || name.isEmpty() || name.contains("/") || name.contains("\\")
                || name.contains("..") || name.startsWith(".")) {
            throw new FileNotFoundException("허용되지 않는 파일 이름: " + name);
        }
        return new File(dir(getContext()), name);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode == null || !mode.startsWith("r")) {
            // 설치는 읽기만 필요하다 — 쓰기로 열어 주지 않는다.
            throw new FileNotFoundException("읽기만 지원합니다: " + mode);
        }
        String name = uri.getLastPathSegment();
        File f = resolve(name);
        if (!f.isFile()) {
            throw new FileNotFoundException("파일이 없습니다: " + name);
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    /** 설치 화면이 이름·크기를 묻는다 — `_display_name` 과 `_size` 만 지원하면 된다. */
    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
            String sortOrder) {
        String name = uri.getLastPathSegment();
        if (name == null) {
            return null;
        }
        File f;
        try {
            f = resolve(name);
        } catch (FileNotFoundException e) {
            return null;
        }
        // 실제 파일 이름은 고정(`RustUsbNet-update.apk`)이고, 화면에는 버전이 붙은 이름을 쓴다.
        // (설치 중에 파일 이름을 바꾸면 네이티브가 쓰는 fd 와 어긌나므로 이름은 그대로 둔다.)
        String shown = uri.getQueryParameter("name");
        if (shown == null || shown.isEmpty()) {
            shown = f.getName();
        }
        String[] cols = projection != null ? projection
                : new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = shown;
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                row[i] = f.length();
            } else {
                row[i] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null; // 읽기 전용
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0; // 읽기 전용
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0; // 읽기 전용
    }
}
