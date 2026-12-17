#!/usr/bin/env python3
"""
Local zero-dependency server for testing the Personal Mobile Desktop Web App (PWA)
on your computer or your Android phone over home Wi-Fi!

Usage:
  python local_server.py --port 8765

Optional environment variables (or configure directly in the Web App's top-right ⚙️ drawer):
  APP_PIN       : Private password
  AI_PROVIDER   : zhipu (default) | dashscope | gemini
  AI_API_KEY    : AI API key
  AMAP_WEB_KEY  : Free Amap Web Service API Key
"""

import argparse
import json
import os
import re
import socket
import urllib.error
import urllib.parse
import urllib.request
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

PUBLIC_DIR = Path(__file__).resolve().parent / "public"


def extract_json_object(raw_text: str) -> dict:
    if not raw_text:
        raise ValueError("大模型返回内容为空")
    m = re.search(r"```(?:json)?\s*([\s\S]*?)```", raw_text, re.IGNORECASE)
    candidate = m.group(1).strip() if m else raw_text.strip()
    start = candidate.find("{")
    end = candidate.rfind("}")
    if start == -1 or end == -1 or end <= start:
        raise ValueError("未能解析出有效的 JSON 结构，请重试")
    return json.loads(candidate[start : end + 1])


def http_json(url: str, method: str = "GET", headers: dict | None = None, payload: dict | None = None) -> tuple[int, dict]:
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers=headers or {})
    try:
        with urllib.request.urlopen(req, timeout=45) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="replace")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"error": {"message": raw}}


def amap_search_pois(city: str, keywords: str, types: str, offset: int, amap_key: str) -> list[dict]:
    if not amap_key:
        return []
    params = {
        "key": amap_key,
        "keywords": keywords or "酒店",
        "city": city or "",
        "citylimit": "true",
        "offset": str(offset),
        "page": "1",
        "extensions": "all",
    }
    if types:
        params["types"] = types
    url = "https://restapi.amap.com/v3/place/text?" + urllib.parse.urlencode(params)
    status, data = http_json(url)
    if status != 200 or data.get("status") != "1" or not isinstance(data.get("pois"), list):
        return []
    out = []
    for p in data["pois"]:
        loc = str(p.get("location") or "")
        lon, lat = (loc.split(",", 1) + [""])[:2] if "," in loc else ("", "")
        biz = p.get("biz_ext") if isinstance(p.get("biz_ext"), dict) else {}
        rating = biz.get("rating") if isinstance(biz.get("rating"), str) else ""
        price_raw = biz.get("lowest_price") or biz.get("cost") or ""
        lowest_price = price_raw if isinstance(price_raw, str) else ""
        out.append(
            {
                "name": p.get("name") or "",
                "address": p.get("address") if isinstance(p.get("address"), str) else "",
                "tel": p.get("tel") if isinstance(p.get("tel"), str) else "",
                "lon": lon.strip(),
                "lat": lat.strip(),
                "rating": rating,
                "lowestPrice": lowest_price,
            }
        )
    return out


def amap_leg_summary(origin_ll: str, dest_ll: str, mode: str, amap_key: str) -> str:
    if not amap_key or not origin_ll or not dest_ll:
        return ""
    try:
        qs = urllib.parse.urlencode({"key": amap_key, "origin": origin_ll, "destination": dest_ll})
        if mode == "ride":
            st, d = http_json(f"https://restapi.amap.com/v4/direction/bicycling?{qs}")
            paths = (d.get("data") or {}).get("paths") or []
        else:
            ep = "driving" if mode == "car" else "walking"
            st, d = http_json(f"https://restapi.amap.com/v3/direction/{ep}?{qs}")
            paths = (d.get("route") or {}).get("paths") or []
        if st == 200 and paths:
            km = round(float(paths[0].get("distance") or 0) / 1000.0, 1)
            mins = max(1, round(float(paths[0].get("duration") or 0) / 60.0))
            return f"{km} km · 约 {mins} 分钟"
    except Exception:
        pass
    return ""


def call_ai_text(provider: str, api_key: str, sys_prompt: str, user_prompt: str, enable_search: bool = True) -> str:
    if provider == "gemini":
        model = os.environ.get("AI_TEXT_MODEL") or "gemini-2.5-flash"
        url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent?key={urllib.parse.quote(api_key)}"
        body = {
            "systemInstruction": {"parts": [{"text": sys_prompt}]},
            "contents": [{"role": "user", "parts": [{"text": user_prompt}]}],
            "generationConfig": {"temperature": 0.2},
        }
        if enable_search:
            body["tools"] = [{"googleSearch": {}}]
        st, d = http_json(url, "POST", {"Content-Type": "application/json"}, body)
        if st >= 400 and enable_search:
            body.pop("tools", None)
            st, d = http_json(url, "POST", {"Content-Type": "application/json"}, body)
        if st >= 400:
            raise RuntimeError((d.get("error") or {}).get("message") or "Gemini 调用失败")
        parts = (((d.get("candidates") or [{}])[0].get("content") or {}).get("parts")) or []
        return "\n".join(p.get("text", "") for p in parts)

    is_dash = provider == "dashscope"
    endpoint = (
        "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"
        if is_dash
        else "https://open.bigmodel.cn/api/paas/v4/chat/completions"
    )
    model = os.environ.get("AI_TEXT_MODEL") or ("qwen-plus" if is_dash else "glm-4-flash")
    headers = {"Content-Type": "application/json", "Authorization": f"Bearer {api_key}"}
    payload = {
        "model": model,
        "temperature": 0.2,
        "messages": [
            {"role": "system", "content": sys_prompt},
            {"role": "user", "content": user_prompt},
        ],
    }
    if enable_search:
        if is_dash:
            payload["enable_search"] = True
        else:
            payload["tools"] = [{"type": "web_search", "web_search": {"enable": True}}]

    st, d = http_json(endpoint, "POST", headers, payload)
    if st >= 400 and enable_search:
        payload.pop("tools", None)
        payload.pop("enable_search", None)
        st, d = http_json(endpoint, "POST", headers, payload)
    if st >= 400:
        raise RuntimeError((d.get("error") or {}).get("message") or "大模型接口调用失败，请检查 API Key")
    return (((d.get("choices") or [{}])[0].get("message")) or {}).get("content") or ""


def call_ai_vision(provider: str, api_key: str, prompt: str, image_data_url: str) -> str:
    if provider == "gemini":
        model = os.environ.get("AI_VISION_MODEL") or "gemini-2.5-flash"
        url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent?key={urllib.parse.quote(api_key)}"
        b64 = image_data_url.split(",", 1)[1] if "," in image_data_url else image_data_url
        body = {
            "contents": [
                {
                    "role": "user",
                    "parts": [
                        {"inlineData": {"mimeType": "image/jpeg", "data": b64}},
                        {"text": prompt},
                    ],
                }
            ],
            "generationConfig": {"temperature": 0.1},
        }
        st, d = http_json(url, "POST", {"Content-Type": "application/json"}, body)
        if st >= 400:
            raise RuntimeError((d.get("error") or {}).get("message") or "Gemini 识图失败")
        parts = (((d.get("candidates") or [{}])[0].get("content") or {}).get("parts")) or []
        return "\n".join(p.get("text", "") for p in parts)

    is_dash = provider == "dashscope"
    endpoint = (
        "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"
        if is_dash
        else "https://open.bigmodel.cn/api/paas/v4/chat/completions"
    )
    model = os.environ.get("AI_VISION_MODEL") or ("qwen-vl-plus" if is_dash else "glm-4v-flash")
    headers = {"Content-Type": "application/json", "Authorization": f"Bearer {api_key}"}
    payload = {
        "model": model,
        "temperature": 0.1,
        "messages": [
            {
                "role": "user",
                "content": [
                    {"type": "image_url", "image_url": {"url": image_data_url}},
                    {"type": "text", "text": prompt},
                ],
            }
        ],
    }
    st, d = http_json(endpoint, "POST", headers, payload)
    if st >= 400:
        raise RuntimeError((d.get("error") or {}).get("message") or "视觉识图调用失败，请检查 API Key")
    return (((d.get("choices") or [{}])[0].get("message")) or {}).get("content") or ""


class AppHandler(SimpleHTTPRequestHandler):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, directory=str(PUBLIC_DIR), **kwargs)

    def send_json(self, obj: dict, status: int = 200) -> None:
        raw = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(raw)

    def do_POST(self) -> None:
        if self.path.split("?")[0] != "/api/assistant":
            self.send_json({"error": "Not found"}, 404)
            return

        server_pin = os.environ.get("APP_PIN", "").strip()
        client_pin = (self.headers.get("X-App-Pin") or "").strip()
        if server_pin and client_pin != server_pin:
            self.send_json({"error": "私人访问口令错误或未填写"}, 401)
            return

        length = int(self.headers.get("Content-Length") or "0")
        try:
            body = json.loads(self.rfile.read(length).decode("utf-8")) if length else {}
        except Exception:
            self.send_json({"error": "无效的 JSON 请求"}, 400)
            return

        action = body.get("action", "")
        if action == "status":
            self.send_json(
                {
                    "ok": True,
                    "pinProtected": bool(server_pin),
                    "hasServerAiKey": bool(os.environ.get("AI_API_KEY")),
                    "hasServerAmapKey": bool(os.environ.get("AMAP_WEB_KEY")),
                    "provider": os.environ.get("AI_PROVIDER") or "zhipu",
                }
            )
            return

        cfg = body.get("clientConfig") or {}
        provider = os.environ.get("AI_PROVIDER") or cfg.get("provider") or "zhipu"
        ai_key = (os.environ.get("AI_API_KEY") or cfg.get("aiKey") or "").strip()
        amap_key = (os.environ.get("AMAP_WEB_KEY") or cfg.get("amapKey") or "").strip()

        if not ai_key:
            self.send_json(
                {
                    "error": "尚未配置大模型 API Key（请在右上角「口令/配置」填入免费智谱/百炼 Key）",
                    "needConfig": True,
                },
                400,
            )
            return

        try:
            if action == "hotel_search":
                city = str(body.get("city") or "").strip()
                keyword = str(body.get("keyword") or "").strip()
                features = [str(f).strip() for f in (body.get("features") or []) if str(f).strip()]
                sq = " ".join([keyword] + features).strip() or "酒店"
                pois = amap_search_pois(city, sq, "100000", 7, amap_key)
                if not pois and keyword and amap_key:
                    pois = amap_search_pois(city, keyword, "100000", 7, amap_key)

                sys_p = "你是严谨的酒店设施核验与跨平台比价助手。核心铁律：没有就是没有，查不到明确证据就标为 ❓，严禁编造酒店或虚假设施！只输出合法 JSON。"
                poi_ctx = (
                    "高德官方实时检索到的候选酒店列表如下（仅从中挑选最匹配的 3~5 家，保持 name 原样不变）：\n"
                    + json.dumps(pois, ensure_ascii=False, indent=2)
                    if pois
                    else "当前未接入高德实时库，请结合真实公开信息给出 3~4 家真实存在的标准全称酒店（不确定某设施必须标 ❓）。"
                )
                user_p = f"""用户需求：城市={city}，商圈/品牌={keyword or '不限'}，硬性条件={'、'.join(features) or '性价比高'}。
{poi_ctx}
严格区分：洗衣机(客房独立 vs 公区洗衣房)、棋牌室(房内麻将房 vs 公区收费棋牌室)、海景房(一线正海景 vs 侧海景)。
只输出以下 JSON：
{{
  "summary": "一句话总结筛选情况与比价建议",
  "hotels": [
    {{
      "name": "酒店精准名称",
      "facilityChecks": [{{"feature": "条件名", "status": "✅ 或 ⚠️ 或 ❌ 或 ❓", "detail": "核验说明"}}],
      "pitfallTip": "预订避坑与跨平台比价提醒"
    }}
  ]
}}"""
                raw = call_ai_text(provider, ai_key, sys_p, user_p, True)
                parsed = extract_json_object(raw)
                poi_map = {p["name"]: p for p in pois}
                merged = []
                for h in parsed.get("hotels") or []:
                    nm = h.get("name") or ""
                    ex = poi_map.get(nm) or next((p for p in pois if nm in p["name"] or p["name"] in nm), None)
                    merged.append(
                        {
                            "name": ex["name"] if ex else nm,
                            "address": ex["address"] if ex else "",
                            "tel": ex["tel"] if ex else "",
                            "lon": ex["lon"] if ex else "",
                            "lat": ex["lat"] if ex else "",
                            "rating": ex["rating"] if ex else "",
                            "lowestPrice": ex["lowestPrice"] if ex else "",
                            "facilityChecks": h.get("facilityChecks") or [],
                            "pitfallTip": h.get("pitfallTip") or "",
                        }
                    )
                self.send_json({"amapVerified": len(pois) > 0, "summary": parsed.get("summary") or "", "hotels": merged})
                return

            if action == "screenshot_compare":
                img_url = str(body.get("imageDataUrl") or "")
                cnt = int(body.get("imageCount") or 2)
                note = str(body.get("note") or "").strip()
                prompt = f"""这是一张拼接了 {cnt} 张不同平台结算页/价格页的对比图，顶部标有【截图 #1】【截图 #2】等。补充说明：{note or '无'}。
逐块识别真实数字，拆解原价、打包费、配送费/税费、满减神券、默认搭售（准时宝/航意险/抢票包），核对规格是否一致。只输出以下 JSON：
{{
  "winnerHeadline": "推荐哪家平台（对应截图#几），最终实付 ¥XX，比最贵省 ¥XX",
  "savingNote": "补充说明规格差异或取消什么附加项还能再省",
  "items": [
    {{
      "shotRef": "截图 #1",
      "platform": "平台名",
      "specSummary": "店名+商品/房型/含早/取消政策摘要",
      "feeBreakdown": "费用拆解算式",
      "finalPay": "¥XX",
      "trapAlert": "隐藏坑点提醒，无则空字符串"
    }}
  ]
}}"""
                raw = call_ai_vision(provider, ai_key, prompt, img_url)
                self.send_json(extract_json_object(raw))
                return

            if action == "route_plan":
                city = str(body.get("city") or "").strip()
                days = min(5, max(1, int(body.get("days") or 2)))
                mode = body.get("mode") if body.get("mode") in ("walk", "ride", "car") else "walk"
                pref = str(body.get("preference") or "").strip()
                mode_desc = {
                    "walk": "步行 Citywalk（单段 0.5~2 km，穿插歇脚点）",
                    "ride": "骑车（单段 1.5~5 km，标出禁骑断点）",
                    "car": "开车自驾（标出限行政策与推荐停车场）",
                }[mode]
                sys_p = "你是小红书热门路线去水排雷与高德顺路动线专家。绝不走回头路，每个点使用高德官方标准 POI 全称。只输出合法 JSON。"
                user_p = f"""为「{city}」规划 {days} 天顺路行程，出行方式：{mode_desc}，偏好：{pref or '经典高口碑去水'}。
只输出以下 JSON：
{{
  "title": "{days}日顺路去水路线",
  "overviewTip": "交通/限行/预约核心提醒",
  "stayDistrict": "最顺路住宿商圈名",
  "days": [
    {{
      "day": 1,
      "dayTitle": "Day 1：片区主题",
      "stops": [
        {{"time": "09:30", "name": "高德标准POI名", "highlight": "核心看点", "avoidPitfall": "预约/避雷提醒"}}
      ]
    }}
  ]
}}"""
                raw = call_ai_text(provider, ai_key, sys_p, user_p, True)
                parsed = extract_json_object(raw)
                if amap_key and isinstance(parsed.get("days"), list):
                    for day in parsed["days"]:
                        stops = day.get("stops") or []
                        for st in stops:
                            m = amap_search_pois(city, st.get("name", ""), "", 1, amap_key)
                            if m:
                                st["officialName"] = m[0]["name"]
                                st["lon"] = m[0]["lon"]
                                st["lat"] = m[0]["lat"]
                        for i in range(len(stops) - 1):
                            a, b = stops[i], stops[i + 1]
                            if a.get("lon") and b.get("lon"):
                                a["nextLegText"] = amap_leg_summary(
                                    f"{a['lon']},{a['lat']}", f"{b['lon']},{b['lat']}", mode, amap_key
                                )
                self.send_json(parsed)
                return

            self.send_json({"error": "未知的操作类型"}, 400)
        except Exception as e:
            self.send_json({"error": str(e)}, 500)


def get_lan_ip() -> str:
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("223.5.5.5", 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


def main() -> None:
    parser = argparse.ArgumentParser(description="Run local PWA server for Price & Amap Guardian.")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--host", default="0.0.0.0")
    args = parser.parse_args()

    lan_ip = get_lan_ip()
    server = ThreadingHTTPServer((args.host, args.port), AppHandler)
    print(f"✅ 随身比价与高德攻略管家 Web App 已启动！")
    print(f"   电脑浏览器访问: http://127.0.0.1:{args.port}")
    print(f"   同一 Wi-Fi 手机浏览器访问: http://{lan_ip}:{args.port}")
    server.serve_forever()


if __name__ == "__main__":
    main()
