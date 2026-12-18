package com.personal.travelcompare;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class CompareAccessibilityService extends AccessibilityService {

    public static volatile CompareAccessibilityService sInstance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService screenshotExec = Executors.newSingleThreadExecutor();

    private WindowManager windowManager;
    private LinearLayout overlayBar;
    private TextView overlayStatusText;
    private TextView overlayPauseBtn;

    private volatile boolean running = false;
    private volatile boolean paused = false;
    private volatile boolean cancelled = false;

    private static class NodeEntry {
        int id;
        int cx;
        int cy;
        boolean clickable;
        boolean editable;
        String cls;
        String label;
        Rect bounds;
    }

    private static class AppCapture {
        String platform;
        String pkg;
        String status;
        String hotelFound;
        String roomMatched;
        String price;
        String notes;
        Bitmap screenshot;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Driven on-demand only when user starts an AutoCompare task; zero background snooping.
    }

    @Override
    public void onInterrupt() {
        cancelled = true;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        sInstance = null;
        hideOverlay();
        return super.onUnbind(intent);
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private GradientDrawable pillBg(int color, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private void showOrUpdateOverlay(final String text, final boolean isPausedState) {
        mainHandler.post(() -> {
            try {
                if (windowManager == null) return;
                if (overlayBar == null) {
                    overlayBar = new LinearLayout(this);
                    overlayBar.setOrientation(LinearLayout.HORIZONTAL);
                    overlayBar.setGravity(Gravity.CENTER_VERTICAL);
                    overlayBar.setPadding(dp(12), dp(7), dp(10), dp(7));

                    overlayStatusText = new TextView(this);
                    overlayStatusText.setTextColor(Color.WHITE);
                    overlayStatusText.setTextSize(12);
                    overlayStatusText.setTypeface(Typeface.DEFAULT_BOLD);
                    overlayStatusText.setMaxWidth(dp(220));
                    overlayBar.addView(overlayStatusText);

                    overlayPauseBtn = new TextView(this);
                    overlayPauseBtn.setTextColor(Color.WHITE);
                    overlayPauseBtn.setTextSize(12);
                    overlayPauseBtn.setTypeface(Typeface.DEFAULT_BOLD);
                    overlayPauseBtn.setPadding(dp(9), dp(4), dp(9), dp(4));
                    LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    pLp.setMargins(dp(8), 0, dp(6), 0);
                    overlayPauseBtn.setBackground(pillBg(Color.parseColor("#33FFFFFF"), 8));
                    overlayPauseBtn.setOnClickListener(v -> {
                        paused = !paused;
                        showOrUpdateOverlay(paused ? "⏸ 已暂停，手动操作后点继续" : "▶ 继续自动查价…", paused);
                    });
                    overlayBar.addView(overlayPauseBtn, pLp);

                    TextView stopBtn = new TextView(this);
                    stopBtn.setText("✖结束");
                    stopBtn.setTextColor(Color.WHITE);
                    stopBtn.setTextSize(12);
                    stopBtn.setTypeface(Typeface.DEFAULT_BOLD);
                    stopBtn.setPadding(dp(8), dp(4), dp(8), dp(4));
                    stopBtn.setBackground(pillBg(Color.parseColor("#CCFF3141"), 8));
                    stopBtn.setOnClickListener(v -> {
                        cancelled = true;
                        paused = false;
                        showOrUpdateOverlay("正在汇总已查到的价格返回…", false);
                    });
                    overlayBar.addView(stopBtn);

                    WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                            WindowManager.LayoutParams.WRAP_CONTENT,
                            WindowManager.LayoutParams.WRAP_CONTENT,
                            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                            PixelFormat.TRANSLUCENT);
                    lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                    lp.y = dp(36);
                    windowManager.addView(overlayBar, lp);
                }

                overlayBar.setBackground(pillBg(
                        isPausedState ? Color.parseColor("#EEFA8C16") : Color.parseColor("#E61677FF"), 99));
                overlayStatusText.setText(text);
                overlayPauseBtn.setText(isPausedState ? "▶继续" : "⏸暂停");
                overlayBar.setVisibility(View.VISIBLE);
            } catch (Exception ignored) {
            }
        });
    }

    private void hideOverlay() {
        mainHandler.post(() -> {
            if (overlayBar != null && windowManager != null) {
                try {
                    windowManager.removeView(overlayBar);
                } catch (Exception ignored) {
                }
                overlayBar = null;
            }
        });
    }

    public boolean isTaskRunning() {
        return running;
    }

    public void startAutoCompare(final String taskJsonStr) {
        if (running) {
            mainHandler.post(() -> Toast.makeText(this, "正在执行自动查价任务，请先等待完成或点击顶部结束", Toast.LENGTH_SHORT).show());
            return;
        }
        running = true;
        paused = false;
        cancelled = false;

        worker.execute(() -> {
            List<AppCapture> captures = new ArrayList<>();
            SharedPreferences prefs = getSharedPreferences("travel_compare_prefs", Context.MODE_PRIVATE);
            String city = "";
            String hotel = "";
            String roomType = "双人间/双床房";
            String checkIn = "";
            String checkOut = "";
            String features = "";

            try {
                JSONObject task = new JSONObject(taskJsonStr);
                city = task.optString("city", "").trim();
                hotel = task.optString("hotel", "").trim();
                roomType = task.optString("roomType", "双人间/双床房").trim();
                String windowReq = task.optString("windowReq", "不限").trim();
                if (!windowReq.isEmpty() && !"不限".equals(windowReq)) {
                    roomType = roomType + "·" + windowReq;
                }
                checkIn = task.optString("checkIn", "").trim();
                checkOut = task.optString("checkOut", "").trim();
                features = task.optString("features", "").trim();
                JSONArray apps = task.optJSONArray("apps");

                if (apps == null || apps.length() == 0) {
                    throw new Exception("未勾选任何要比价的平台 App");
                }

                DisplayMetrics dm = getResources().getDisplayMetrics();
                int screenW = Math.max(720, dm.widthPixels);
                int screenH = Math.max(1280, dm.heightPixels);
                String fullSearch = (city + " " + hotel).trim();
                copyToClipboard(hotel.isEmpty() ? fullSearch : hotel);

                for (int i = 0; i < apps.length(); i++) {
                    if (cancelled) break;
                    JSONObject appSpec = apps.getJSONObject(i);
                    String appName = appSpec.optString("name", "平台" + (i + 1));
                    String pkgSpec = appSpec.optString("pkg", "");
                    String schemeSpec = appSpec.optString("scheme", "");
                    String labelSpec = appSpec.optString("labels", "");
                    String appHint = appSpec.optString("hint", "");

                    String installedPkg = AppResolver.resolve(this, pkgSpec, labelSpec);
                    if (installedPkg == null) {
                        AppCapture skip = new AppCapture();
                        skip.platform = appName;
                        skip.pkg = pkgSpec;
                        skip.status = "skipped";
                        skip.hotelFound = "-";
                        skip.roomMatched = "手机未安装该App";
                        skip.price = "未安装";
                        skip.notes = "已自动跳过";
                        captures.add(skip);
                        continue;
                    }

                    showOrUpdateOverlay("🤖 (" + (i + 1) + "/" + apps.length() + ") 正在 " + appName + " 搜「" + roomType + "」", false);
                    boolean launched = launchTargetApp(schemeSpec, installedPkg);
                    if (!launched) {
                        AppCapture fail = new AppCapture();
                        fail.platform = appName;
                        fail.pkg = installedPkg;
                        fail.status = "error";
                        fail.hotelFound = "-";
                        fail.roomMatched = "无法拉起该App";
                        fail.price = "失败";
                        fail.notes = "";
                        captures.add(fail);
                        continue;
                    }

                    sleepInterruptible(3000);
                    AppCapture result = inspectSingleApp(
                            prefs, appName, installedPkg, city, hotel, roomType,
                            checkIn, checkOut, features, screenW, screenH, appHint);
                    captures.add(result);
                }

                // Build final report & return to MainActivity
                showOrUpdateOverlay("📊 查价完成，正在返回智比出行生成总对比表…", false);
                String stitchedDataUrl = stitchCaptures(captures);
                returnToMainAndDeliver(prefs, city, hotel, roomType, checkIn, checkOut, features, captures, stitchedDataUrl, "");
            } catch (Exception e) {
                returnToMainAndDeliver(prefs, city, hotel, roomType, checkIn, checkOut, features, captures, "", e.getMessage());
            } finally {
                for (AppCapture ac : captures) {
                    if (ac.screenshot != null && !ac.screenshot.isRecycled()) {
                        ac.screenshot.recycle();
                    }
                }
                hideOverlay();
                running = false;
            }
        });
    }

    private AppCapture inspectSingleApp(SharedPreferences prefs, String appName, String pkg,
                                        String city, String hotel, String roomType,
                                        String checkIn, String checkOut, String features,
                                        int screenW, int screenH, String appHint) {
        AppCapture cap = new AppCapture();
        cap.platform = appName;
        cap.pkg = pkg;
        cap.status = "partial";
        cap.hotelFound = hotel;
        cap.roomMatched = roomType;
        cap.price = "见截图";
        cap.notes = "";

        String searchWord = hotel.isEmpty() ? city : hotel;
        copyToClipboard(searchWord);
        Bitmap lastBmp = null;
        String historyLog = "";

        int maxSteps = 10;
        for (int step = 1; step <= maxSteps; step++) {
            waitIfPaused();
            if (cancelled) break;

            Map<Integer, NodeEntry> nodeMap = new HashMap<>();
            String uiTree = dumpActiveWindowTree(nodeMap, screenW, screenH);

            // Safety rule: NEVER solve or touch CAPTCHAs / anti-bot gates!
            if (containsVerificationGate(uiTree)) {
                paused = true;
                showOrUpdateOverlay("⚠️ " + appName + " 出现验证/登录，请手动完成后点 ▶继续", true);
                waitIfPaused();
                if (cancelled) break;
                sleepInterruptible(1200);
                nodeMap.clear();
                uiTree = dumpActiveWindowTree(nodeMap, screenW, screenH);
            }

            if (lastBmp != null && !lastBmp.isRecycled()) {
                lastBmp.recycle();
            }
            lastBmp = captureScreenBitmap(540);
            String imgUrl = bitmapToDataUrl(lastBmp, 78);

            showOrUpdateOverlay("🤖 " + appName + " 第" + step + "/" + maxSteps + "步: 定位" + roomType + "…", false);

            String sys = "你是安卓旅游App自动查价导航员。用户只查询酒店价格，绝不下订单付款，绝不触碰任何验证码！\n"
                    + "如果画面出现滑块验证码、图形验证码或强制登录阻断，必须返回 action=\"NEED_HUMAN\"。\n"
                    + "请结合当前屏幕截图与UI节点树，执行下一步以查到目标酒店指定房型的真实价格。\n"
                    + "窗户规则：若要求「必须有窗」，必须排除标注无窗/内窗/暗窗/走廊窗的房型；roomMatched 中务必写明窗户情况(有窗/无窗/内窗/未标注)。\n"
                    + "若当前停在首页/非酒店页面，请严格按「该App操作指引」逐步进入酒店频道再搜索。\n"
                    + "优先使用节点列表中的 nodeId 点击或输入；若目标元素不在节点树中（如内嵌网页/自绘卡片），使用 0~1000 归一化坐标 normX, normY。\n"
                    + "只输出一行合法JSON，格式任选其一：\n"
                    + "1. 点击元素(进入酒店频道/点搜索框/点目标酒店进入房型列表/切换单双人或家庭房标签/关广告弹窗)：\n"
                    + "   {\"action\":\"TAP\",\"nodeId\":12,\"normX\":500,\"normY\":320,\"reason\":\"简述动作\"}\n"
                    + "2. 在输入框输入酒店名并搜索：\n"
                    + "   {\"action\":\"TYPE\",\"nodeId\":8,\"normX\":450,\"normY\":150,\"text\":\"要输入的词\",\"submitNodeId\":9,\"submitNormX\":920,\"submitNormY\":150,\"reason\":\"输入酒店名并点搜索\"}\n"
                    + "3. 向下滑动查看单人间/双人间/家庭房具体房型与价格：\n"
                    + "   {\"action\":\"SCROLL_DOWN\",\"reason\":\"下滑看具体房型价格\"}\n"
                    + "4. 出现登录/验证码需人工处理：\n"
                    + "   {\"action\":\"NEED_HUMAN\",\"reason\":\"需手动完成登录或验证\"}\n"
                    + "5. 已在屏幕上清晰看到目标酒店及对应房型（或最接近房型）的价格（注意：如果是高德地图且已看到携程/美团/飞猪等多平台报价，请把看到的多家报价都写进 notes！）：\n"
                    + "   {\"action\":\"CAPTURED\",\"hotelFound\":\"实际看到的店名\",\"roomMatched\":\"匹配到的房型名称+含早/取消条件\",\"price\":\"¥最低匹配实价\",\"notes\":\"设施核实(洗衣机/棋牌室/海景等)或其他房型/多平台报价补充\"}\n"
                    + "6. 确认该平台无此酒店或该日期目标房型满房：\n"
                    + "   {\"action\":\"NOT_FOUND\",\"reason\":\"无此店或对应房型满房\"}";

            String usr = String.format(
                    "当前App：%s (第 %d/%d 步)\n该App操作指引：%s\n目标城市：%s\n目标酒店/商圈：%s\n要求房型：%s\n入住~离店：%s ~ %s\n附加设施要求：%s\n前序动作记录：%s\n\n当前屏幕UI节点列表(格式: [nodeId] 类型 \"文本\" 归一化坐标(normX,normY))：\n%s",
                    appName, step, maxSteps, appHint == null || appHint.isEmpty() ? "进入酒店频道搜索目标酒店并查看房型" : appHint,
                    city, searchWord, roomType,
                    checkIn.isEmpty() ? "近期默认" : checkIn,
                    checkOut.isEmpty() ? "次日" : checkOut,
                    features.isEmpty() ? "无特殊" : features,
                    historyLog.isEmpty() ? "刚打开App" : historyLog,
                    uiTree.isEmpty() ? "(当前页面为自绘/WebView视图，请直接根据截图使用 normX, normY 0~1000 坐标操作)" : uiTree
            );

            JSONObject decision = null;
            try {
                String raw = AiHttpClient.callVisionOrText(prefs, sys, usr, imgUrl, step >= 3 ? "high" : "auto");
                decision = AiHttpClient.extractFirstJsonObject(raw);
            } catch (Exception e) {
                cap.notes = "AI请求异常: " + e.getMessage();
                break;
            }

            if (decision == null) {
                performSwipeDown(screenW, screenH);
                historyLog += " -> 第" + step + "步:默认下滑";
                sleepInterruptible(2000);
                continue;
            }

            String action = decision.optString("action", "").toUpperCase();
            String reason = decision.optString("reason", "");
            historyLog += " -> 第" + step + "步:" + action + "(" + reason + ")";

            if ("CAPTURED".equals(action)) {
                cap.status = "ok";
                cap.hotelFound = decision.optString("hotelFound", searchWord);
                cap.roomMatched = decision.optString("roomMatched", roomType);
                cap.price = decision.optString("price", "见截图");
                cap.notes = decision.optString("notes", "");
                cap.screenshot = lastBmp;
                lastBmp = null; // keep for stitched proof!
                return cap;
            } else if ("NOT_FOUND".equals(action)) {
                cap.status = "not_found";
                cap.price = "无房/未找到";
                cap.notes = reason;
                cap.screenshot = lastBmp;
                lastBmp = null;
                return cap;
            } else if ("NEED_HUMAN".equals(action)) {
                paused = true;
                showOrUpdateOverlay("⚠️ " + reason + "，手动处理后点 ▶继续", true);
                waitIfPaused();
                sleepInterruptible(1200);
            } else if ("TYPE".equals(action)) {
                String txt = decision.optString("text", searchWord);
                int nid = decision.optInt("nodeId", -1);
                int px = normToPx(decision.optInt("normX", 500), screenW);
                int py = normToPx(decision.optInt("normY", 180), screenH);
                performTypeText(nid, px, py, txt, nodeMap);

                int subId = decision.optInt("submitNodeId", -1);
                int subNx = decision.optInt("submitNormX", -1);
                int subNy = decision.optInt("submitNormY", -1);
                sleepInterruptible(700);
                if (subId > 0 && nodeMap.containsKey(subId)) {
                    NodeEntry subNode = nodeMap.get(subId);
                    performTap(subNode.cx, subNode.cy);
                } else if (subNx > 0 && subNy > 0) {
                    performTap(normToPx(subNx, screenW), normToPx(subNy, screenH));
                } else {
                    tapSearchButtonFallback(screenW, screenH);
                }
                sleepInterruptible(2500);
            } else if ("SCROLL_DOWN".equals(action)) {
                performSwipeDown(screenW, screenH);
                sleepInterruptible(2000);
            } else {
                // TAP / CLOSE_POPUP
                int nid = decision.optInt("nodeId", -1);
                int tx;
                int ty;
                if (nid > 0 && nodeMap.containsKey(nid)) {
                    tx = nodeMap.get(nid).cx;
                    ty = nodeMap.get(nid).cy;
                } else {
                    tx = normToPx(decision.optInt("normX", 500), screenW);
                    ty = normToPx(decision.optInt("normY", 500), screenH);
                }
                performTap(tx, ty);
                sleepInterruptible(2400);
            }
        }

        // Keep final screenshot even if 6 steps ran out, and do 1 final read attempt
        if (lastBmp == null) {
            lastBmp = captureScreenBitmap(540);
        }
        if (lastBmp != null) {
            try {
                String finalImg = bitmapToDataUrl(lastBmp, 80);
                String extractRaw = AiHttpClient.callVisionOrText(prefs,
                        "请从这张手机截图中提取目标酒店【" + searchWord + "】与房型【" + roomType + "】相关的价格信息。看不清或不在房型页请如实写未到达价格页。只输出JSON：{\"hotelFound\":\"\",\"roomMatched\":\"\",\"price\":\"\",\"notes\":\"\"}",
                        "提取当前画面的价格", finalImg, "high");
                JSONObject ex = AiHttpClient.extractFirstJsonObject(extractRaw);
                if (ex != null) {
                    cap.hotelFound = ex.optString("hotelFound", cap.hotelFound);
                    cap.roomMatched = ex.optString("roomMatched", cap.roomMatched);
                    cap.price = ex.optString("price", cap.price);
                    cap.notes = ex.optString("notes", "已达步数上限，请参考现场截图");
                }
            } catch (Exception ignored) {
            }
            cap.screenshot = lastBmp;
        }
        return cap;
    }

    private int normToPx(int norm, int maxPx) {
        int clamped = Math.max(10, Math.min(990, norm));
        return clamped * maxPx / 1000;
    }

    private boolean containsVerificationGate(String treeText) {
        if (treeText == null || treeText.isEmpty()) return false;
        String[] gates = {"拖动滑块", "滑块验证", "安全验证", "人机验证", "请完成验证", "图形验证码", "向右滑动验证"};
        for (String g : gates) {
            if (treeText.contains(g)) return true;
        }
        return false;
    }

    private String dumpActiveWindowTree(Map<Integer, NodeEntry> outMap, int screenW, int screenH) {
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
        } catch (Exception ignored) {
        }
        if (root == null) return "";

        List<NodeEntry> list = new ArrayList<>();
        collectNodesRecursive(root, list, screenW, screenH);

        StringBuilder sb = new StringBuilder();
        int limit = Math.min(list.size(), 80);
        for (int i = 0; i < limit; i++) {
            NodeEntry ne = list.get(i);
            ne.id = i + 1;
            outMap.put(ne.id, ne);
            int nx = ne.cx * 1000 / Math.max(1, screenW);
            int ny = ne.cy * 1000 / Math.max(1, screenH);
            String tag = ne.editable ? "输入框" : (ne.clickable ? "可点" : "文本");
            sb.append("[").append(ne.id).append("] ")
              .append(tag).append(" \"")
              .append(ne.label.replace("\n", " ").trim())
              .append("\" (").append(nx).append(",").append(ny).append(")\n");
        }
        return sb.toString();
    }

    private void collectNodesRecursive(AccessibilityNodeInfo node, List<NodeEntry> out, int screenW, int screenH) {
        if (node == null || out.size() >= 110) return;
        try {
            if (!node.isVisibleToUser()) return;
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.width() > 12 && r.height() > 12 && r.bottom > 0 && r.top < screenH) {
                CharSequence t = node.getText();
                CharSequence d = node.getContentDescription();
                CharSequence h = Build.VERSION.SDK_INT >= 26 ? node.getHintText() : null;
                String cls = node.getClassName() != null ? node.getClassName().toString() : "";
                boolean editable = node.isEditable() || cls.contains("EditText");
                boolean clickable = node.isClickable();

                StringBuilder label = new StringBuilder();
                if (t != null && t.length() > 0) label.append(t);
                if (d != null && d.length() > 0 && (label.length() == 0 || !label.toString().contains(d))) {
                    if (label.length() > 0) label.append(" | ");
                    label.append(d);
                }
                if (label.length() == 0 && h != null && h.length() > 0) {
                    label.append("提示:").append(h);
                }

                if (editable || label.length() > 0) {
                    String s = label.toString().trim();
                    if (s.length() > 60) s = s.substring(0, 60) + "…";
                    if (editable && s.isEmpty()) s = "(空白搜索输入框)";
                    NodeEntry ne = new NodeEntry();
                    ne.cx = Math.max(5, Math.min(screenW - 5, r.centerX()));
                    ne.cy = Math.max(5, Math.min(screenH - 5, r.centerY()));
                    ne.clickable = clickable;
                    ne.editable = editable;
                    ne.cls = cls;
                    ne.label = s;
                    ne.bounds = r;
                    out.add(ne);
                }
            }
            int count = node.getChildCount();
            for (int i = 0; i < count; i++) {
                collectNodesRecursive(node.getChild(i), out, screenW, screenH);
            }
        } catch (Exception ignored) {
        }
    }

    /** 手势执行期间让悬浮状态条「不可触摸」，避免挡住目标 App 顶部搜索框导致点击失效 */
    private void setOverlayTouchable(final boolean touchable) {
        final CountDownLatch l = new CountDownLatch(1);
        mainHandler.post(() -> {
            try {
                if (overlayBar != null && windowManager != null) {
                    WindowManager.LayoutParams lp = (WindowManager.LayoutParams) overlayBar.getLayoutParams();
                    if (touchable) {
                        lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                    } else {
                        lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                    }
                    windowManager.updateViewLayout(overlayBar, lp);
                }
            } catch (Exception ignored) {
            }
            l.countDown();
        });
        try {
            l.await(600, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        }
    }

    private void dispatchAndWait(GestureDescription g, long extraMs) {
        setOverlayTouchable(false);
        dispatchGesture(g, null, null);
        sleepInterruptible(extraMs);
        setOverlayTouchable(true);
    }

    private void performTap(int x, int y) {
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0, 85);
        dispatchAndWait(new GestureDescription.Builder().addStroke(stroke).build(), 300);
    }

    private void performSwipeDown(int screenW, int screenH) {
        Path p = new Path();
        int cx = screenW / 2;
        p.moveTo(cx, (int) (screenH * 0.74f));
        p.lineTo(cx, (int) (screenH * 0.28f));
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0, 380);
        dispatchAndWait(new GestureDescription.Builder().addStroke(stroke).build(), 600);
    }

    private void performTypeText(int nodeId, int fallbackX, int fallbackY, String text, Map<Integer, NodeEntry> nodeMap) {
        copyToClipboard(text);
        int tapX = fallbackX;
        int tapY = fallbackY;
        if (nodeId > 0 && nodeMap.containsKey(nodeId)) {
            tapX = nodeMap.get(nodeId).cx;
            tapY = nodeMap.get(nodeId).cy;
        }

        // First try direct ACTION_SET_TEXT if an editable EditText is already present
        if (trySetTextOnEditableNode(text, tapX, tapY)) {
            return;
        }

        // Otherwise tap the search bar placeholder to open the real EditText page, then set text
        performTap(tapX, tapY);
        sleepInterruptible(1100);
        if (!trySetTextOnEditableNode(text, -1, -1)) {
            // Try focused node
            try {
                AccessibilityNodeInfo root = getRootInActiveWindow();
                if (root != null) {
                    AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                    if (focused != null) {
                        Bundle args = new Bundle();
                        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
                        focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    private boolean trySetTextOnEditableNode(String text, int nearX, int nearY) {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return false;
            List<AccessibilityNodeInfo> editables = new ArrayList<>();
            findEditablesRecursive(root, editables);
            if (editables.isEmpty()) return false;

            AccessibilityNodeInfo best = editables.get(0);
            if (nearX >= 0 && nearY >= 0) {
                long bestDist = Long.MAX_VALUE;
                for (AccessibilityNodeInfo info : editables) {
                    Rect r = new Rect();
                    info.getBoundsInScreen(r);
                    long dx = r.centerX() - nearX;
                    long dy = r.centerY() - nearY;
                    long d = dx * dx + dy * dy;
                    if (d < bestDist) {
                        bestDist = d;
                        best = info;
                    }
                }
            }
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            best.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            return best.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        } catch (Exception ignored) {
            return false;
        }
    }

    private void findEditablesRecursive(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> out) {
        if (node == null) return;
        if (node.isVisibleToUser()) {
            String cls = node.getClassName() != null ? node.getClassName().toString() : "";
            if (node.isEditable() || cls.contains("EditText")) {
                out.add(node);
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                findEditablesRecursive(node.getChild(i), out);
            }
        }
    }

    private void tapSearchButtonFallback(int screenW, int screenH) {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return;
            String[] labels = {"搜索", "查询", "查找", "搜酒店"};
            for (String lb : labels) {
                List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByText(lb);
                if (found != null) {
                    for (AccessibilityNodeInfo n : found) {
                        if (n.isVisibleToUser() && !n.isEditable()) {
                            Rect r = new Rect();
                            n.getBoundsInScreen(r);
                            if (r.width() > 10 && r.height() > 10) {
                                performTap(r.centerX(), r.centerY());
                                return;
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    @android.annotation.TargetApi(30)
    private Bitmap captureScreenBitmap(final int targetWidth) {
        if (Build.VERSION.SDK_INT < 30) {
            return null;
        }
        mainHandler.post(() -> {
            if (overlayBar != null) overlayBar.setVisibility(View.INVISIBLE);
        });
        sleepInterruptible(90);

        final Bitmap[] holder = new Bitmap[1];
        final CountDownLatch latch = new CountDownLatch(1);
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, screenshotExec, new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult screenshot) {
                    HardwareBuffer hb = null;
                    try {
                        hb = screenshot.getHardwareBuffer();
                        if (hb != null) {
                            Bitmap hw = Bitmap.wrapHardwareBuffer(hb, screenshot.getColorSpace());
                            if (hw != null) {
                                Bitmap sw = hw.copy(Bitmap.Config.RGB_565, false);
                                hw.recycle();
                                if (sw != null) {
                                    int th = Math.max(1, (int) ((long) sw.getHeight() * targetWidth / sw.getWidth()));
                                    Bitmap scaled = Bitmap.createScaledBitmap(sw, targetWidth, th, true);
                                    if (scaled != sw) sw.recycle();
                                    holder[0] = scaled;
                                }
                            }
                        }
                    } catch (Exception ignored) {
                    } finally {
                        if (hb != null) hb.close();
                        latch.countDown();
                    }
                }

                @Override
                public void onFailure(int errorCode) {
                    latch.countDown();
                }
            });
            latch.await(4, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        } finally {
            mainHandler.post(() -> {
                if (overlayBar != null) overlayBar.setVisibility(View.VISIBLE);
            });
        }
        return holder[0];
    }

    private String bitmapToDataUrl(Bitmap bmp, int quality) {
        if (bmp == null || bmp.isRecycled()) return "";
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos);
        return "data:image/jpeg;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
    }

    private String stitchCaptures(List<AppCapture> list) {
        List<AppCapture> withImg = new ArrayList<>();
        for (AppCapture ac : list) {
            if (ac.screenshot != null && !ac.screenshot.isRecycled()) {
                withImg.add(ac);
            }
        }
        if (withImg.isEmpty()) return "";
        try {
            int colW = 500;
            int gap = 10;
            int headH = 46;
            int maxH = 0;
            List<Bitmap> cols = new ArrayList<>();
            for (AppCapture ac : withImg) {
                int nh = Math.max(1, (int) ((long) ac.screenshot.getHeight() * colW / ac.screenshot.getWidth()));
                Bitmap b = Bitmap.createScaledBitmap(ac.screenshot, colW, nh, true);
                cols.add(b);
                if (nh > maxH) maxH = nh;
            }
            int totalW = cols.size() * colW + (cols.size() - 1) * gap;
            Bitmap out = Bitmap.createBitmap(totalW, maxH + headH, Bitmap.Config.RGB_565);
            Canvas c = new Canvas(out);
            c.drawColor(Color.parseColor("#F0F2F5"));

            Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
            bar.setColor(Color.parseColor("#1677FF"));
            Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
            txt.setColor(Color.WHITE);
            txt.setTextSize(24f);
            txt.setFakeBoldText(true);

            for (int i = 0; i < cols.size(); i++) {
                int left = i * (colW + gap);
                c.drawRect(left, 0, left + colW, headH, bar);
                c.drawText(withImg.get(i).platform + " " + withImg.get(i).price, left + 14, 32, txt);
                c.drawBitmap(cols.get(i), left, headH, null);
                cols.get(i).recycle();
            }
            String url = bitmapToDataUrl(out, 80);
            out.recycle();
            return url;
        } catch (Exception e) {
            return "";
        }
    }

    private String resolveInstalledPackage(String pkgSpec) {
        if (pkgSpec == null || pkgSpec.trim().isEmpty()) return null;
        for (String p : pkgSpec.split("\\|")) {
            String trimmed = p.trim();
            if (trimmed.isEmpty()) continue;
            try {
                if (getPackageManager().getLaunchIntentForPackage(trimmed) != null) {
                    return trimmed;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private boolean launchTargetApp(String schemeSpec, String installedPkg) {
        if (schemeSpec != null && !schemeSpec.trim().isEmpty()) {
            for (String sc : schemeSpec.split("\\|\\|")) {
                String trimmed = sc.trim();
                if (trimmed.isEmpty()) continue;
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(trimmed));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    i.setPackage(installedPkg); // 只在目标App里打开，防止被其他App抢走
                    startActivity(i);
                    return true;
                } catch (Exception ignored) {
                }
            }
        }
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(installedPkg);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(launch);
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private void copyToClipboard(final String text) {
        if (text == null || text.isEmpty()) return;
        mainHandler.post(() -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("auto_hotel", text));
            }
        });
    }

    private void returnToMainAndDeliver(SharedPreferences prefs, String city, String hotel,
                                        String roomType, String checkIn, String checkOut,
                                        String features, List<AppCapture> captures,
                                        String stitchedDataUrl, String fatalErr) {
        JSONObject report = new JSONObject();
        try {
            report.put("city", city);
            report.put("hotel", hotel);
            report.put("roomType", roomType);
            report.put("checkIn", checkIn);
            report.put("checkOut", checkOut);
            report.put("features", features);
            report.put("error", fatalErr != null ? fatalErr : "");
            report.put("stitchedImage", stitchedDataUrl != null ? stitchedDataUrl : "");

            JSONArray arr = new JSONArray();
            StringBuilder summarySeed = new StringBuilder();
            for (AppCapture ac : captures) {
                JSONObject row = new JSONObject();
                row.put("platform", ac.platform);
                row.put("pkg", ac.pkg);
                row.put("status", ac.status);
                row.put("hotelFound", ac.hotelFound);
                row.put("roomMatched", ac.roomMatched);
                row.put("price", ac.price);
                row.put("notes", ac.notes);
                arr.put(row);
                summarySeed.append(ac.platform).append(": 店=").append(ac.hotelFound)
                        .append(", 房型=").append(ac.roomMatched)
                        .append(", 价=").append(ac.price)
                        .append(", 备注=").append(ac.notes).append("\n");
            }
            report.put("rows", arr);

            String winnerSummary = "";
            if ((fatalErr == null || fatalErr.isEmpty()) && !captures.isEmpty()) {
                try {
                    winnerSummary = AiHttpClient.callVisionOrText(prefs,
                            "你是比价总结助手。请根据各App实测查到的【" + roomType + "】报价记录，用2~3句话直接给出：哪个平台最便宜、实付/报价多少、房型含早或退改差异提醒。严禁编造未查到的数字。",
                            "目标酒店：" + city + " " + hotel + " (" + roomType + ")\n实测各App结果：\n" + summarySeed,
                            null, null);
                } catch (Exception ignored) {
                }
            }
            report.put("summary", winnerSummary);
        } catch (Exception ignored) {
        }

        final String payloadStr = report.toString();
        mainHandler.post(() -> {
            try {
                Intent back = new Intent(this, MainActivity.class);
                back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(back);
            } catch (Exception ignored) {
            }
            MainActivity.deliverAutoCompareReport(payloadStr);
        });
    }

    private void waitIfPaused() {
        while (paused && !cancelled) {
            sleepInterruptible(400);
        }
    }

    private void sleepInterruptible(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
