package kr.hwpviewer;

import android.app.ActionBar;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.Toast;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import kr.hwpviewer.parser.DocConverter;
import kr.hwpviewer.parser.HwpException;

public class ViewerActivity extends Activity {
    static final String EXTRA_NAME = "name";
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final long MAX_FILE = 1024L * 1024 * 1024;
    private static final int M_BIGGER = 1, M_SMALLER = 2, M_PRINT = 3, M_SHARE = 4, M_MODE = 5;

    private WebView web;
    private ProgressBar progress;
    private Uri uri;
    private String name;
    private File workDir;     // 이 화면 전용 작업 폴더 (원본 사본 + 변환 결과 + 그림)
    private File srcCopy;
    private int textZoom;
    private boolean pageMode;
    private boolean loaded;
    private int generation;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        FrameLayout root = new FrameLayout(this);
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        progress = new ProgressBar(this);
        root.addView(progress, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);     // 쪽 높이 보정용 짧은 스크립트(앱이 만든 HTML만 표시)
        s.setAllowFileAccess(true);        // 변환 결과·그림(앱 캐시 폴더) 표시용
        s.setAllowContentAccess(false);
        s.setBuiltInZoomControls(true);    // 두 손가락 확대/축소
        s.setDisplayZoomControls(false);
        s.setSupportZoom(true);
        s.setDefaultTextEncodingName("utf-8");
        web.setBackgroundColor(Color.WHITE);

        textZoom = prefs().getInt("textZoom", 100);
        pageMode = prefs().getBoolean("pageMode", true);

        ActionBar ab = getActionBar();
        if (ab != null) ab.setDisplayHomeAsUpEnabled(true);

        uri = resolveUri(getIntent());
        if (uri == null) {
            Toast.makeText(this, "열 문서가 없습니다.", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        name = getIntent().getStringExtra(EXTRA_NAME);
        if (name == null) name = Recents.displayName(this, uri);
        setTitle(name);
        cleanOldWork();
        workDir = new File(new File(getCacheDir(), "work"), Long.toString(System.nanoTime()));
        load();
    }

    private android.content.SharedPreferences prefs() { return getSharedPreferences("viewer", MODE_PRIVATE); }

    private static Uri resolveUri(Intent i) {
        if (i == null) return null;
        if (Intent.ACTION_SEND.equals(i.getAction())) {
            Object o = i.getParcelableExtra(Intent.EXTRA_STREAM);
            return o instanceof Uri ? (Uri) o : null;
        }
        return i.getData();
    }

    private void applyViewSettings() {
        WebSettings s = web.getSettings();
        if (pageMode) {
            // 용지 전체 폭을 화면에 맞춰 보여주고, 손가락으로 확대
            s.setUseWideViewPort(true);
            s.setLoadWithOverviewMode(true);
            s.setTextZoom(100);
        } else {
            s.setUseWideViewPort(false);
            s.setLoadWithOverviewMode(false);
            s.setTextZoom(textZoom);
        }
    }

    private void load() {
        progress.setVisibility(View.VISIBLE);
        loaded = false;
        invalidateOptionsMenu();
        final int gen = ++generation;
        final boolean mode = pageMode;
        final File dir = new File(workDir, "v" + gen);
        EXEC.execute(() -> {
            String error = null;
            File html = new File(dir, "index.html");
            try {
                dir.mkdirs();
                if (srcCopy == null || !srcCopy.exists()) srcCopy = copyToCache(uri, new File(workDir, "source.bin"));
                final int[] seq = {0};
                try (Writer w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(html), StandardCharsets.UTF_8), 1 << 16)) {
                    DocConverter.convert(srcCopy, (fileName, mime, bytes) -> {
                        String safe = (seq[0]++) + "_" + fileName.replaceAll("[^A-Za-z0-9._-]", "_");
                        try (FileOutputStream fo = new FileOutputStream(new File(dir, safe))) {
                            fo.write(bytes);
                            return safe;
                        } catch (IOException e) {
                            return null;
                        }
                    }, w, mode);
                }
            } catch (HwpException e) {
                error = e.getMessage();
            } catch (OutOfMemoryError e) {
                error = "메모리가 부족해 문서를 열 수 없습니다.";
            } catch (SecurityException e) {
                error = "파일에 접근할 권한이 없습니다.\n파일을 다시 선택해 주세요.";
            } catch (Throwable e) {
                error = "문서를 여는 중 오류가 발생했습니다.\n(" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")";
            }
            final String err = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || gen != generation) return;
                progress.setVisibility(View.GONE);
                applyViewSettings();
                if (err == null) {
                    loaded = true;
                    web.loadUrl(Uri.fromFile(html).toString());
                    rememberRecent();
                } else {
                    web.getSettings().setUseWideViewPort(false);
                    web.loadDataWithBaseURL(null, errorHtml(err), "text/html", "utf-8", null);
                }
                invalidateOptionsMenu();
            });
        });
    }

    private void rememberRecent() {
        if (!"content".equals(uri.getScheme())) return;
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Recents.add(this, uri, name);
        } catch (Exception ignored) {
            // 일회성 권한만 받은 경우(메신저 등)에는 최근 목록에 남기지 않음
        }
    }

    /** 원본을 앱 캐시로 복사 — 큰 파일도 메모리에 올리지 않고 그대로 흘려 저장 */
    private File copyToCache(Uri u, File dst) throws IOException, HwpException {
        dst.getParentFile().mkdirs();
        try (InputStream in = getContentResolver().openInputStream(u);
             OutputStream out = new FileOutputStream(dst)) {
            if (in == null) throw new HwpException("파일을 열 수 없습니다.");
            byte[] buf = new byte[1 << 16];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
                if (total > MAX_FILE) throw new HwpException("1GB가 넘는 파일은 열 수 없습니다.");
            }
        } catch (java.io.FileNotFoundException e) {
            throw new HwpException("파일을 찾을 수 없습니다.\n이동되었거나 삭제되었을 수 있습니다.");
        }
        return dst;
    }

    private static String errorHtml(String msg) {
        StringBuilder sb = new StringBuilder();
        for (char c : msg.toCharArray()) {
            if (c == '<') sb.append("&lt;"); else if (c == '>') sb.append("&gt;"); else if (c == '&') sb.append("&amp;");
            else if (c == '\n') sb.append("<br>"); else sb.append(c);
        }
        return "<html><head><meta charset=utf-8><meta name=viewport content='width=device-width'></head>"
                + "<body style='font-family:sans-serif;padding:40px 24px;color:#444;text-align:center;line-height:1.7'>"
                + "<div style='font-size:42px'>📄</div><p>" + sb + "</p></body></html>";
    }

    private void cleanOldWork() {
        for (String sub : new String[]{"work", "img"}) {
            File[] dirs = new File(getCacheDir(), sub).listFiles();
            if (dirs == null) continue;
            long limit = System.currentTimeMillis() - 3 * 3600_000L;
            for (File d : dirs) if (d.lastModified() < limit) deleteTree(d);
        }
    }

    private static void deleteTree(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File c : k) deleteTree(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        if (!pageMode) {
            menu.add(0, M_SMALLER, 0, "가−").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
            menu.add(0, M_BIGGER, 1, "가+").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        }
        menu.add(0, M_MODE, 2, pageMode ? "모바일 보기 (화면 폭 맞춤)" : "쪽 보기 (한글과 같은 배치)");
        menu.add(0, M_PRINT, 3, "인쇄 / PDF로 저장").setEnabled(loaded);
        menu.add(0, M_SHARE, 4, "원본 파일 공유");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case android.R.id.home:
                finish();
                return true;
            case M_BIGGER:
                setZoom(textZoom + 15);
                return true;
            case M_SMALLER:
                setZoom(textZoom - 15);
                return true;
            case M_MODE:
                pageMode = !pageMode;
                prefs().edit().putBoolean("pageMode", pageMode).apply();
                load();
                return true;
            case M_PRINT: {
                PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
                String job = name.replaceAll("\\.(hwpx?|HWPX?)$", "");
                pm.print(job, web.createPrintDocumentAdapter(job),
                        new PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build());
                return true;
            }
            case M_SHARE: {
                Intent s = new Intent(Intent.ACTION_SEND);
                s.setType(name.toLowerCase().endsWith(".hwpx") ? "application/hwp+zip" : "application/x-hwp");
                s.putExtra(Intent.EXTRA_STREAM, uri);
                s.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    startActivity(Intent.createChooser(s, "공유"));
                } catch (Exception e) {
                    Toast.makeText(this, "공유할 수 없습니다.", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
        }
        return super.onOptionsItemSelected(item);
    }

    private void setZoom(int z) {
        textZoom = Math.max(55, Math.min(250, z));
        web.getSettings().setTextZoom(textZoom);
        prefs().edit().putInt("textZoom", textZoom).apply();
        Toast.makeText(this, "글자 크기 " + textZoom + "%", Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        if (workDir != null && isFinishing()) {
            final File d = workDir;
            EXEC.execute(() -> deleteTree(d));
        }
        super.onDestroy();
    }
}
