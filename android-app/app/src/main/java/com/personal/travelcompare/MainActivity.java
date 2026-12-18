package com.personal.travelcompare;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_PICK_IMAGES = 1001;
    private static volatile MainActivity sActiveActivity;
    private static volatile String sPendingAutoReportJson = null;

    public static void deliverAutoCompareReport(final String reportJson) {
        MainActivity act = sActiveActivity;
        if (act != null && act.mainWebView != null) {
            act.evalJs("window.__onAutoCompareFinished && window.__onAutoCompareFinished("
                    + JSONObject.quote(reportJson) + ")");
        } else {
            sPendingAutoReportJson = reportJson;
        }
    }

    private WebView mainWebView;
    private LinearLayout workbenchLayout;
    private TextView workbenchTitleView;
    private LinearLayout tabStripLayout;
    private ProgressBar compareProgress;
    private WebView compareWebView;
    private Button btnCapturePage;
    private Button btnRunCompare;

    private SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newCachedThreadPool();

    private static class CapturedTab {
        final String label;
        final Bitmap bitmap;
        CapturedTab(String label, Bitmap bitmap) {
            this.label = label;
            this.bitmap = bitmap;
        }
    }

    private static class TabSpec {
        String name;
        String url;
        String scheme;
        String pkg;
    }

    private final List<CapturedTab> capturedTabs = new ArrayList<>();
    private final List<TabSpec> currentTabSpecs = new ArrayList<>();
    private final List<TextView> tabChipViews = new ArrayList<>();
    private int activeTabIndex = 0;
    private String currentWorkbenchQuery = "";

    private int dp(int v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private GradientDrawable roundedBg(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) {
            gd.setStroke(dp(1), strokeColor);
        }
        return gd;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.parseColor("#1677FF"));
        prefs = getSharedPreferences("travel_compare_prefs", Context.MODE_PRIVATE);

        FrameLayout root = new FrameLayout(this);

        // 1. Main UI WebView
        mainWebView = new WebView(this);
        configureWebView(mainWebView, false);
        mainWebView.setWebViewClient(new WebViewClient());
        mainWebView.setWebChromeClient(new WebChromeClient());
        mainWebView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");
        root.addView(mainWebView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 2. Built-in Multi-Platform Auto-Search & Price Capture Workbench
        buildWorkbenchOverlay();
        root.addView(workbenchLayout, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
        sActiveActivity = this;
        mainWebView.loadUrl("file:///android_asset/app.html");
    }

    @Override
    protected void onResume() {
        super.onResume();
        sActiveActivity = this;
        evalJs("window.__refreshAccStatus && window.__refreshAccStatus()");
        if (sPendingAutoReportJson != null) {
            final String pending = sPendingAutoReportJson;
            sPendingAutoReportJson = null;
            mainHandler.postDelayed(() -> evalJs("window.__onAutoCompareFinished && window.__onAutoCompareFinished("
                    + JSONObject.quote(pending) + ")"), 400);
        }
    }

    private void configureWebView(WebView wv, boolean isExternalBrowser) {
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setTextZoom(100);
        if (isExternalBrowser) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
            s.setUserAgentString("Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36");
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            cm.setAcceptThirdPartyCookies(wv, true);
        }
    }

    private void buildWorkbenchOverlay() {
        workbenchLayout = new LinearLayout(this);
        workbenchLayout.setOrientation(LinearLayout.VERTICAL);
        workbenchLayout.setBackgroundColor(Color.parseColor("#F4F6F9"));
        workbenchLayout.setVisibility(View.GONE);

        // Top Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setBackgroundColor(Color.parseColor("#1677FF"));
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(10), dp(10), dp(10), dp(10));

        TextView btnBack = new TextView(this);
        btnBack.setText("← 返回");
        btnBack.setTextColor(Color.WHITE);
        btnBack.setTextSize(14);
        btnBack.setTypeface(Typeface.DEFAULT_BOLD);
        btnBack.setPadding(dp(8), dp(6), dp(10), dp(6));
        btnBack.setBackground(roundedBg(Color.parseColor("#33FFFFFF"), 0, 8));
        btnBack.setOnClickListener(v -> closeWorkbench());
        topBar.addView(btnBack);

        workbenchTitleView = new TextView(this);
        workbenchTitleView.setTextColor(Color.WHITE);
        workbenchTitleView.setTextSize(15);
        workbenchTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        workbenchTitleView.setSingleLine(true);
        workbenchTitleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.setMargins(dp(10), 0, dp(8), 0);
        topBar.addView(workbenchTitleView, titleLp);

        TextView btnOpenNative = new TextView(this);
        btnOpenNative.setText("打开该App");
        btnOpenNative.setTextColor(Color.parseColor("#1677FF"));
        btnOpenNative.setTextSize(12);
        btnOpenNative.setTypeface(Typeface.DEFAULT_BOLD);
        btnOpenNative.setPadding(dp(10), dp(6), dp(10), dp(6));
        btnOpenNative.setBackground(roundedBg(Color.WHITE, 0, 8));
        btnOpenNative.setOnClickListener(v -> {
            if (activeTabIndex >= 0 && activeTabIndex < currentTabSpecs.size()) {
                TabSpec ts = currentTabSpecs.get(activeTabIndex);
                openAppInternal(ts.scheme, ts.pkg, ts.url, currentWorkbenchQuery, ts.name);
            }
        });
        topBar.addView(btnOpenNative);
        workbenchLayout.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Platform Switcher Tab Strip
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setBackgroundColor(Color.WHITE);
        hsv.setPadding(dp(8), dp(7), dp(8), dp(7));

        tabStripLayout = new LinearLayout(this);
        tabStripLayout.setOrientation(LinearLayout.HORIZONTAL);
        hsv.addView(tabStripLayout);
        workbenchLayout.addView(hsv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Progress Bar
        compareProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        compareProgress.setMax(100);
        workbenchLayout.addView(compareProgress, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        // Live Compare WebView
        compareWebView = new WebView(this);
        configureWebView(compareWebView, true);
        compareWebView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (u == null) return false;
                String scheme = u.getScheme() != null ? u.getScheme().toLowerCase() : "";
                if ("http".equals(scheme) || "https".equals(scheme)) {
                    return false; // Keep normal H5 search inside workbench!
                }
                // Block involuntary App hijack popups so user can smoothly switch tabs inside workbench
                return true;
            }
        });
        compareWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (compareProgress != null) {
                    compareProgress.setProgress(newProgress);
                    compareProgress.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
                }
            }
        });
        workbenchLayout.addView(compareWebView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Bottom Capture & AI Compare Bar
        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setBackgroundColor(Color.WHITE);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setPadding(dp(10), dp(8), dp(10), dp(8));

        btnCapturePage = new Button(this);
        btnCapturePage.setAllCaps(false);
        btnCapturePage.setText("➕ 记入此页价格 (0/4)");
        btnCapturePage.setTextSize(13);
        btnCapturePage.setTextColor(Color.parseColor("#1677FF"));
        btnCapturePage.setBackground(roundedBg(Color.parseColor("#E6F4FF"), Color.parseColor("#1677FF"), 10));
        LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(0, dp(42), 1.1f);
        capLp.setMargins(0, 0, dp(8), 0);
        btnCapturePage.setOnClickListener(v -> captureCurrentWorkbenchTab(true));
        bottomBar.addView(btnCapturePage, capLp);

        btnRunCompare = new Button(this);
        btnRunCompare.setAllCaps(false);
        btnRunCompare.setText("🤖 AI 汇总比价");
        btnRunCompare.setTextSize(13);
        btnRunCompare.setTextColor(Color.WHITE);
        btnRunCompare.setTypeface(Typeface.DEFAULT_BOLD);
        btnRunCompare.setBackground(roundedBg(Color.parseColor("#1677FF"), 0, 10));
        LinearLayout.LayoutParams runLp = new LinearLayout.LayoutParams(0, dp(42), 1.0f);
        runLp.setMargins(0, 0, dp(6), 0);
        btnRunCompare.setOnClickListener(v -> finishAndRunAiCompare());
        bottomBar.addView(btnRunCompare, runLp);

        Button btnClear = new Button(this);
        btnClear.setAllCaps(false);
        btnClear.setText("清空");
        btnClear.setTextSize(12);
        btnClear.setTextColor(Color.parseColor("#6B7280"));
        btnClear.setBackground(roundedBg(Color.parseColor("#F3F4F6"), 0, 10));
        LinearLayout.LayoutParams clrLp = new LinearLayout.LayoutParams(dp(56), dp(42));
        btnClear.setOnClickListener(v -> {
            clearCapturedTabs();
            Toast.makeText(this, "已清空比价篮", Toast.LENGTH_SHORT).show();
        });
        bottomBar.addView(btnClear, clrLp);

        workbenchLayout.addView(bottomBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void clearCapturedTabs() {
        for (CapturedTab ct : capturedTabs) {
            if (ct.bitmap != null && !ct.bitmap.isRecycled()) {
                ct.bitmap.recycle();
            }
        }
        capturedTabs.clear();
        updateCaptureButtons();
    }

    private void updateCaptureButtons() {
        int n = capturedTabs.size();
        if (btnCapturePage != null) {
            btnCapturePage.setText("➕ 记入此页价格 (" + n + "/4)");
        }
        if (btnRunCompare != null) {
            btnRunCompare.setText(n > 0 ? ("🤖 AI 汇总比价 (" + n + "家)") : "🤖 AI 汇总比价");
        }
    }

    private void selectWorkbenchTab(int index) {
        if (index < 0 || index >= currentTabSpecs.size()) return;
        activeTabIndex = index;
        for (int i = 0; i < tabChipViews.size(); i++) {
            TextView chip = tabChipViews.get(i);
            if (i == index) {
                chip.setTextColor(Color.WHITE);
                chip.setBackground(roundedBg(Color.parseColor("#1677FF"), 0, 99));
            } else {
                chip.setTextColor(Color.parseColor("#374151"));
                chip.setBackground(roundedBg(Color.parseColor("#F3F4F6"), Color.parseColor("#E5E7EB"), 99));
            }
        }
        TabSpec spec = currentTabSpecs.get(index);
        compareWebView.loadUrl(spec.url);
    }

    private boolean captureCurrentWorkbenchTab(boolean showToastMsg) {
        if (capturedTabs.size() >= 4) {
            if (showToastMsg) {
                Toast.makeText(this, "最多同时对比 4 个平台页面，请点右侧「AI 汇总比价」", Toast.LENGTH_SHORT).show();
            }
            return false;
        }
        int w = compareWebView.getWidth();
        int h = compareWebView.getHeight();
        if (w <= 0 || h <= 0) return false;

        try {
            Bitmap raw = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
            Canvas c = new Canvas(raw);
            compareWebView.draw(c);

            int targetW = 540;
            int targetH = Math.max(1, (int) ((long) h * targetW / w));
            Bitmap scaled = Bitmap.createScaledBitmap(raw, targetW, targetH, true);
            if (scaled != raw) raw.recycle();

            String tabName = (activeTabIndex >= 0 && activeTabIndex < currentTabSpecs.size())
                    ? currentTabSpecs.get(activeTabIndex).name
                    : ("平台 #" + (capturedTabs.size() + 1));
            capturedTabs.add(new CapturedTab(tabName, scaled));
            updateCaptureButtons();

            if (showToastMsg) {
                Toast.makeText(this, "✅ 已记入【" + tabName + "】当前价格！切到上方其他平台继续记入，或点右侧汇总", Toast.LENGTH_SHORT).show();
            }
            return true;
        } catch (Exception e) {
            if (showToastMsg) {
                Toast.makeText(this, "抓屏失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
            return false;
        }
    }

    private void finishAndRunAiCompare() {
        if (capturedTabs.isEmpty()) {
            captureCurrentWorkbenchTab(false);
        }
        if (capturedTabs.isEmpty()) {
            Toast.makeText(this, "请先等待页面加载后再比价", Toast.LENGTH_SHORT).show();
            return;
        }

        final List<CapturedTab> snapshot = new ArrayList<>(capturedTabs);
        capturedTabs.clear();
        updateCaptureButtons();
        closeWorkbench();
        evalJs("window.__switchToShotTab && window.__switchToShotTab()");

        executor.execute(() -> {
            try {
                int colWidth = snapshot.size() == 1 ? 720 : 540;
                int gap = 12;
                int headerH = 48;
                int maxH = 0;
                List<Bitmap> norm = new ArrayList<>();

                for (CapturedTab ct : snapshot) {
                    Bitmap b = ct.bitmap;
                    if (b.getWidth() != colWidth) {
                        int nh = Math.max(1, (int) ((long) b.getHeight() * colWidth / b.getWidth()));
                        Bitmap sb = Bitmap.createScaledBitmap(b, colWidth, nh, true);
                        if (sb != b) b.recycle();
                        b = sb;
                    }
                    norm.add(b);
                    if (b.getHeight() > maxH) maxH = b.getHeight();
                }

                int totalW = norm.size() * colWidth + (norm.size() - 1) * gap;
                int totalH = maxH + headerH;
                Bitmap combined = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.RGB_565);
                Canvas canvas = new Canvas(combined);
                canvas.drawColor(Color.parseColor("#F0F2F5"));

                Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                barPaint.setColor(Color.parseColor("#1677FF"));
                Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                textPaint.setColor(Color.WHITE);
                textPaint.setTextSize(24f);
                textPaint.setFakeBoldText(true);

                for (int i = 0; i < norm.size(); i++) {
                    int left = i * (colWidth + gap);
                    canvas.drawRect(left, 0, left + colWidth, headerH, barPaint);
                    String label = (i + 1) + ". " + snapshot.get(i).label;
                    canvas.drawText(label, left + 14, 33, textPaint);
                    canvas.drawBitmap(norm.get(i), left, headerH, null);
                    norm.get(i).recycle();
                }

                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                combined.compress(Bitmap.CompressFormat.JPEG, 82, baos);
                combined.recycle();

                String dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
                evalJs("window.__onScreenshotsPicked && window.__onScreenshotsPicked("
                        + snapshot.size() + "," + JSONObject.quote(dataUrl) + ", '')");
            } catch (Exception e) {
                evalJs("window.__onScreenshotsPicked && window.__onScreenshotsPicked(0, '', "
                        + JSONObject.quote("合成比价画面失败: " + e.getMessage()) + ")");
            }
        });
    }

    private void closeWorkbench() {
        workbenchLayout.setVisibility(View.GONE);
        compareWebView.stopLoading();
    }

    private void evalJs(final String script) {
        mainHandler.post(() -> {
            if (mainWebView != null) {
                mainWebView.evaluateJavascript(script, null);
            }
        });
    }

    private void copyInternal(String text) {
        if (text == null || text.trim().isEmpty()) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("travel_query", text.trim()));
        }
    }

    private void openAppInternal(String schemeUrl, String packageName, String fallbackUrl,
                                 String copyKeyword, String appLabel) {
        boolean hasKw = copyKeyword != null && !copyKeyword.trim().isEmpty();
        if (hasKw) {
            copyInternal(copyKeyword.trim());
        }

        // 1. 优先使用直达搜索结果页的原生 DeepLink Scheme（自动填词直搜，绝不停留空白首页）
        if (schemeUrl != null && !schemeUrl.trim().isEmpty()) {
            for (String singleScheme : schemeUrl.split("\\|\\|")) {
                String sc = singleScheme.trim();
                if (sc.isEmpty()) continue;
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(sc));
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(intent);
                    Toast.makeText(MainActivity.this,
                            "已直达 " + appLabel + " 搜索：" + (hasKw ? copyKeyword.trim() : ""),
                            Toast.LENGTH_SHORT).show();
                    return;
                } catch (Exception ignored) {
                }
            }
        }

        // 2. 备选：通过包名拉起已装客户端（同时已将关键词写入系统剪贴板）
        if (packageName != null && !packageName.trim().isEmpty()) {
            for (String singlePkg : packageName.split("\\|")) {
                String pkg = singlePkg.trim();
                if (pkg.isEmpty()) continue;
                try {
                    Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(launch);
                        Toast.makeText(MainActivity.this,
                                (hasKw ? "已自动复制「" + copyKeyword.trim() + "」，在" + appLabel + "搜索框粘贴即可" : "正在打开" + appLabel),
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                } catch (Exception ignored) {
                }
            }
        }

        // 3. 未安装该 App 时打开 H5 网页版
        if (fallbackUrl != null && !fallbackUrl.trim().isEmpty()) {
            try {
                Intent web = new Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl.trim()));
                web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(web);
                return;
            } catch (Exception ignored) {
            }
        }

        Toast.makeText(MainActivity.this,
                "手机未安装" + appLabel + (hasKw ? "（关键词已复制）" : ""),
                Toast.LENGTH_SHORT).show();
    }

    private Bitmap decodeScaledBitmap(Uri uri, int targetWidth) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(is, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= targetWidth) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        Bitmap raw;
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            raw = BitmapFactory.decodeStream(is, null, opts);
        }
        if (raw == null) return null;
        int scaledHeight = Math.max(1, (int) ((long) raw.getHeight() * targetWidth / raw.getWidth()));
        Bitmap scaled = Bitmap.createScaledBitmap(raw, targetWidth, scaledHeight, true);
        if (scaled != raw) raw.recycle();
        return scaled;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_IMAGES) return;
        if (resultCode != Activity.RESULT_OK || data == null) {
            evalJs("window.__onScreenshotsPicked && window.__onScreenshotsPicked(0, '', '')");
            return;
        }

        final List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            ClipData clip = data.getClipData();
            int count = Math.min(clip.getItemCount(), 4);
            for (int i = 0; i < count; i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null) uris.add(u);
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }

        if (uris.isEmpty()) {
            evalJs("window.__onScreenshotsPicked && window.__onScreenshotsPicked(0, '', '')");
            return;
        }

        executor.execute(() -> {
            List<Bitmap> bitmaps = new ArrayList<>();
            try {
                int colWidth = uris.size() == 1 ? 720 : 540;
                int gap = 12;
                int headerH = 46;
                int maxH = 0;

                for (Uri u : uris) {
                    Bitmap b = decodeScaledBitmap(u, colWidth);
                    if (b != null) {
                        bitmaps.add(b);
                        if (b.getHeight() > maxH) maxH = b.getHeight();
                    }
                }

                if (bitmaps.isEmpty()) {
                    evalJs("window.__onScreenshotsPicked && window.__onScreenshotsPicked(0, '', '图片读取失败')");
                    return;
                }

                int totalW = bitmaps.size() * colWidth + (bitmaps.size() - 1) * gap;
                int totalH = maxH + headerH;
                Bitmap combined = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.RGB_565);
                Canvas canvas = new Canvas(combined);
                canvas.drawColor(Color.parseColor("#F0F2F5"));

                Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                barPaint.setColor(Color.parseColor("#1677FF"));

                Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                textPaint.setColor(Color.WHITE);
                textPaint.setTextSize(26f);
                textPaint.setFakeBoldText(true);

                for (int i = 0; i < bitmaps.size(); i++) {
                    int left = i * (colWidth + gap);
                    canvas.drawRect(left, 0, left + colWidth, headerH, barPaint);
                    canvas.drawText("截图 #" + (i + 1), left + 18, 32, textPaint);
                    canvas.drawBitmap(bitmaps.get(i), left, headerH, null);
                }

                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                combined.compress(Bitmap.CompressFormat.JPEG, 82, baos);
                combined.recycle();

                String b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
                String dataUrl = "data:image/jpeg;base64," + b64;
                int finalCount = bitmaps.size();
                evalJs("window.__onScreenshotsPicked && window.__onScreenshotsPicked("
                        + finalCount + "," + JSONObject.quote(dataUrl) + ", '')");
            } catch (Exception e) {
                evalJs("window.__onScreenshotsPicked && window.__onScreenshotsPicked(0, '', "
                        + JSONObject.quote("处理截图出错: " + e.getMessage()) + ")");
            } finally {
                for (Bitmap b : bitmaps) {
                    if (b != null && !b.isRecycled()) b.recycle();
                }
            }
        });
    }

    @Override
    public void onBackPressed() {
        if (workbenchLayout != null && workbenchLayout.getVisibility() == View.VISIBLE) {
            if (compareWebView != null && compareWebView.canGoBack()) {
                compareWebView.goBack();
            } else {
                closeWorkbench();
            }
            return;
        }
        if (mainWebView != null && mainWebView.canGoBack()) {
            mainWebView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (sActiveActivity == this) sActiveActivity = null;
        super.onDestroy();
        clearCapturedTabs();
        executor.shutdownNow();
    }

    public class AndroidBridge {

        @JavascriptInterface
        public String getPref(String key, String defVal) {
            return prefs.getString(key, defVal);
        }

        @JavascriptInterface
        public void savePref(String key, String val) {
            prefs.edit().putString(key, val != null ? val : "").apply();
        }

        @JavascriptInterface
        public void showToast(final String msg) {
            mainHandler.post(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show());
        }

        @JavascriptInterface
        public void copyText(final String text, final String toastMsg) {
            mainHandler.post(() -> {
                copyInternal(text);
                if (toastMsg != null && !toastMsg.isEmpty()) {
                    Toast.makeText(MainActivity.this, toastMsg, Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void openExternalUrl(final String url) {
            mainHandler.post(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "无法打开链接: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void openApp(final String schemeUrl, final String packageName, final String fallbackUrl,
                            final String copyKeyword, final String appLabel) {
            mainHandler.post(() -> openAppInternal(schemeUrl, packageName, fallbackUrl, copyKeyword, appLabel));
        }

        @JavascriptInterface
        public void openCompareWorkbench(final String queryTitle, final String tabsJson) {
            mainHandler.post(() -> {
                try {
                    JSONArray arr = new JSONArray(tabsJson);
                    if (arr.length() == 0) return;

                    clearCapturedTabs();
                    currentTabSpecs.clear();
                    tabChipViews.clear();
                    tabStripLayout.removeAllViews();
                    currentWorkbenchQuery = queryTitle != null ? queryTitle : "";
                    workbenchTitleView.setText("同屏搜价: " + currentWorkbenchQuery);

                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        TabSpec ts = new TabSpec();
                        ts.name = o.optString("name", "平台" + (i + 1));
                        ts.url = o.optString("url", "https://m.baidu.com/");
                        ts.scheme = o.optString("scheme", "");
                        ts.pkg = o.optString("pkg", "");
                        currentTabSpecs.add(ts);

                        final int idx = i;
                        TextView chip = new TextView(MainActivity.this);
                        chip.setText(ts.name);
                        chip.setTextSize(13);
                        chip.setTypeface(Typeface.DEFAULT_BOLD);
                        chip.setPadding(dp(12), dp(6), dp(12), dp(6));
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        lp.setMargins(0, 0, dp(8), 0);
                        chip.setOnClickListener(v -> selectWorkbenchTab(idx));
                        tabStripLayout.addView(chip, lp);
                        tabChipViews.add(chip);
                    }

                    workbenchLayout.setVisibility(View.VISIBLE);
                    selectWorkbenchTab(0);
                    Toast.makeText(MainActivity.this,
                            "已自动带入关键词搜价！点顶部切换平台，点底部「记入此页价格」后一键AI比价",
                            Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "打开比价台失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public boolean isAccessibilityReady() {
            return CompareAccessibilityService.sInstance != null;
        }

        @JavascriptInterface
        public void openAccessibilitySettings() {
            mainHandler.post(() -> {
                try {
                    Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    Toast.makeText(MainActivity.this,
                            "请在已下载的应用/服务中找到「智比出行·跨App自动查价助手」并开启（用完可随时关闭）",
                            Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "无法打开无障碍设置: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public String getInstalledAppsJson() {
            JSONObject obj = new JSONObject();
            String[][] checks = {
                    {"amap", "com.autonavi.minimap"},
                    {"meituan", "com.sankuai.meituan"},
                    {"ctrip", "ctrip.android.view"},
                    {"fliggy", "com.taobao.trip|com.taobao.taobao"},
                    {"tongcheng", "com.tongcheng.android"},
                    {"zhixing", "com.yipiao"},
                    {"qunar", "com.Qunar"}
            };
            for (String[] pair : checks) {
                boolean found = false;
                for (String single : pair[1].split("\\|")) {
                    try {
                        if (getPackageManager().getLaunchIntentForPackage(single.trim()) != null) {
                            found = true;
                            break;
                        }
                    } catch (Exception ignored) {
                    }
                }
                try {
                    obj.put(pair[0], found);
                } catch (Exception ignored) {
                }
            }
            return obj.toString();
        }

        @JavascriptInterface
        public void startAutoCrossAppCompare(final String taskJson) {
            mainHandler.post(() -> {
                CompareAccessibilityService svc = CompareAccessibilityService.sInstance;
                if (svc == null) {
                    Toast.makeText(MainActivity.this, "请先开启「智比出行·跨App自动查价助手」无障碍开关", Toast.LENGTH_LONG).show();
                    openAccessibilitySettings();
                    return;
                }
                svc.startAutoCompare(taskJson);
            });
        }

        @JavascriptInterface
        public void pickScreenshots() {
            mainHandler.post(() -> {
                try {
                    Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                    intent.setType("image/*");
                    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(Intent.createChooser(intent, "选择 2~4 张结算页比价截图"), REQ_PICK_IMAGES);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "打开相册失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void httpRequest(final String reqId, final String method, final String urlStr,
                                final String headersJson, final String bodyStr) {
            executor.execute(() -> {
                HttpURLConnection conn = null;
                try {
                    URL url = new URL(urlStr);
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod(method != null ? method.toUpperCase() : "GET");
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(75000);

                    if (headersJson != null && !headersJson.trim().isEmpty()) {
                        JSONObject headers = new JSONObject(headersJson);
                        Iterator<String> keys = headers.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            conn.setRequestProperty(k, headers.optString(k, ""));
                        }
                    }

                    if ("POST".equalsIgnoreCase(method) && bodyStr != null && !bodyStr.isEmpty()) {
                        conn.setDoOutput(true);
                        byte[] bytes = bodyStr.getBytes(StandardCharsets.UTF_8);
                        conn.setFixedLengthStreamingMode(bytes.length);
                        try (OutputStream os = conn.getOutputStream()) {
                            os.write(bytes);
                        }
                    }

                    int status = conn.getResponseCode();
                    InputStream is = (status >= 200 && status < 400) ? conn.getInputStream() : conn.getErrorStream();
                    StringBuilder sb = new StringBuilder();
                    if (is != null) {
                        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                            String line;
                            while ((line = br.readLine()) != null) {
                                sb.append(line).append('\n');
                            }
                        }
                    }
                    evalJs("window.__onNativeHttpResult("
                            + JSONObject.quote(reqId) + ","
                            + status + ","
                            + JSONObject.quote(sb.toString()) + ")");
                } catch (Exception e) {
                    String err = e.getClass().getSimpleName() + ": " + (e.getMessage() != null ? e.getMessage() : "网络请求异常");
                    evalJs("window.__onNativeHttpResult("
                            + JSONObject.quote(reqId) + ",0,"
                            + JSONObject.quote(err) + ")");
                } finally {
                    if (conn != null) conn.disconnect();
                }
            });
        }
    }
}
