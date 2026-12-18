package com.personal.travelcompare;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.List;

/**
 * 稳健识别手机已安装的 App：先按包名精确匹配，失败再按桌面图标名称关键词兜底
 * （解决部分机型/新版本「智行」「高德」包名或可见性导致识别不到的问题）。
 */
public class AppResolver {

    public static String resolve(Context ctx, String pkgSpec, String labelSpec) {
        PackageManager pm = ctx.getPackageManager();
        if (pkgSpec != null) {
            for (String p : pkgSpec.split("\\|")) {
                String pkg = p.trim();
                if (pkg.isEmpty()) continue;
                try {
                    if (pm.getLaunchIntentForPackage(pkg) != null) return pkg;
                } catch (Exception ignored) {
                }
            }
        }
        if (labelSpec == null || labelSpec.trim().isEmpty()) return null;
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(i, 0);
            for (String k : labelSpec.split("\\|")) {
                String kw = k.trim();
                if (kw.isEmpty()) continue;
                for (ResolveInfo ri : list) {
                    CharSequence lb = ri.loadLabel(pm);
                    if (lb != null && lb.toString().contains(kw)
                            && !ri.activityInfo.packageName.equals(ctx.getPackageName())) {
                        return ri.activityInfo.packageName;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
