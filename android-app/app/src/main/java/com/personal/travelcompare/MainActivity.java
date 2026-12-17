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
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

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
    private WebView webView;
    private SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newCachedThreadPool();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.parseColor("#1677FF"));

        prefs = getSharedPreferences("travel_compare_prefs", Context.MODE_PRIVATE);

        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setTextZoom(100);

        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");

        setContentView(webView);
        webView.loadUrl("file:///android_asset/app.html");
    }

    private void evalJs(final String script) {
        mainHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript(script, null);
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

    private Bitmap decodeScaledBitmap(Uri uri, int targetWidth) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(is, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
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
        if (scaled != raw) {
            raw.recycle();
        }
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
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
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
            mainHandler.post(() -> {
                boolean hasKw = copyKeyword != null && !copyKeyword.trim().isEmpty();
                if (hasKw) {
                    copyInternal(copyKeyword.trim());
                }

                // 1. 优先尝试带参数的原生 DeepLink Scheme（如高德导航、美团带词直搜、淘宝飞猪带词直搜）
                if (schemeUrl != null && !schemeUrl.trim().isEmpty()) {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(schemeUrl.trim()));
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(intent);
                        Toast.makeText(MainActivity.this,
                                (hasKw ? "已带入/复制「" + copyKeyword.trim() + "」，" : "") + "正在打开" + appLabel,
                                Toast.LENGTH_SHORT).show();
                        return;
                    } catch (Exception ignored) {
                    }
                }

                // 2. 通过包名直接拉起手机中已安装的客户端（支持用 | 分隔多个备选包名，如飞猪未装则自动拉起手机淘宝）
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
                                        (hasKw ? "已自动复制「" + copyKeyword.trim() + "」，在" + appLabel + "搜索框直接粘贴即可" : "正在打开" + appLabel),
                                        Toast.LENGTH_LONG).show();
                                return;
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }

                // 3. 手机未安装该 App 时，平滑降级到网页端
                if (fallbackUrl != null && !fallbackUrl.trim().isEmpty()) {
                    try {
                        Intent web = new Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl.trim()));
                        web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(web);
                        Toast.makeText(MainActivity.this, "手机未安装" + appLabel + "，已为您打开网页版", Toast.LENGTH_SHORT).show();
                        return;
                    } catch (Exception ignored) {
                    }
                }

                Toast.makeText(MainActivity.this,
                        "手机未安装" + appLabel + (hasKw ? "（关键词已复制到剪贴板）" : ""),
                        Toast.LENGTH_SHORT).show();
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
