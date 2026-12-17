#!/usr/bin/env python3
"""
Generate Amap (高德地图) trip planning links and copy-paste itinerary blocks
for walking (walk), driving (car), cycling (ride), or transit (bus).

Behavior:
- If an Amap Web Service API Key is provided (--amap-key or env AMAP_WEB_KEY),
  resolves verified GCJ-02 coordinates via Amap official POI Search API and
  generates exact point-to-point navigation links (uri.amap.com/navigation and
  amapuri://route/plan) with callnative=1.
- If no API key is set (or a stop cannot be resolved), NEVER fabricates
  coordinates; gracefully falls back to verified uri.amap.com/search links
  plus a clean copy-paste itinerary block for Amap App route import.

Zero external dependencies (Python 3 standard library only).
"""

import argparse
import json
import os
import urllib.parse
import urllib.request

MODE_MAP = {
    "walk": {"label": "步行", "amap_mode": "walk", "android_t": "2"},
    "car": {"label": "开车（驾车）", "amap_mode": "car", "android_t": "0"},
    "ride": {"label": "骑车（骑行）", "amap_mode": "ride", "android_t": "3"},
    "bus": {"label": "公交地铁", "amap_mode": "bus", "android_t": "1"},
}


def geocode_poi_amap(city: str, keyword: str, api_key: str) -> dict | None:
    """Resolve official GCJ-02 coordinates using Amap Web Service API v3/place/text."""
    params = urllib.parse.urlencode(
        {
            "key": api_key,
            "keywords": keyword,
            "city": city,
            "citylimit": "true",
            "offset": "1",
            "page": "1",
            "extensions": "base",
        }
    )
    url = f"https://restapi.amap.com/v3/place/text?{params}"
    try:
        with urllib.request.urlopen(url, timeout=8) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        if data.get("status") == "1" and data.get("pois"):
            poi = data["pois"][0]
            loc = poi.get("location", "")
            if "," in loc:
                lon, lat = loc.split(",", 1)
                return {
                    "name": poi.get("name") or keyword,
                    "address": poi.get("address") or "",
                    "lon": lon.strip(),
                    "lat": lat.strip(),
                }
    except Exception:
        return None
    return None


def make_search_url(city: str, keyword: str) -> str:
    q = urllib.parse.urlencode(
        {
            "keyword": keyword,
            "city": city,
            "callnative": "1",
            "src": "travel-skill",
        }
    )
    return f"https://uri.amap.com/search?{q}"


def make_marker_url(lon: str, lat: str, name: str) -> str:
    q = urllib.parse.urlencode(
        {
            "position": f"{lon},{lat}",
            "name": name,
            "coordinate": "gaode",
            "callnative": "1",
            "src": "travel-skill",
        }
    )
    return f"https://uri.amap.com/marker?{q}"


def make_navigation_urls(origin: dict, dest: dict, mode_key: str) -> dict:
    m = MODE_MAP[mode_key]
    web_q = urllib.parse.urlencode(
        {
            "from": f"{origin['lon']},{origin['lat']},{origin['name']}",
            "to": f"{dest['lon']},{dest['lat']},{dest['name']}",
            "mode": m["amap_mode"],
            "callnative": "1",
            "src": "travel-skill",
        }
    )
    app_q = urllib.parse.urlencode(
        {
            "slat": origin["lat"],
            "slon": origin["lon"],
            "sname": origin["name"],
            "dlat": dest["lat"],
            "dlon": dest["lon"],
            "dname": dest["name"],
            "t": m["android_t"],
            "sourceApplication": "travel-skill",
        }
    )
    return {
        "web_callnative_url": f"https://uri.amap.com/navigation?{web_q}",
        "android_scheme_url": f"amapuri://route/plan/?{app_q}",
    }


def plan_amap_route(city: str, stops: list[str], mode_key: str, api_key: str = "") -> dict:
    mode_info = MODE_MAP[mode_key]
    resolved_stops = []
    has_all_coords = bool(api_key)

    for idx, raw_stop in enumerate(stops, start=1):
        name = raw_stop.strip()
        if not name:
            continue
        poi = geocode_poi_amap(city, name, api_key) if api_key else None
        if poi:
            resolved_stops.append(
                {
                    "order": idx,
                    "input_name": name,
                    "official_name": poi["name"],
                    "address": poi["address"],
                    "lon": poi["lon"],
                    "lat": poi["lat"],
                    "coord_verified": True,
                    "amap_open_url": make_marker_url(poi["lon"], poi["lat"], poi["name"]),
                }
            )
        else:
            has_all_coords = False
            resolved_stops.append(
                {
                    "order": idx,
                    "input_name": name,
                    "official_name": name,
                    "coord_verified": False,
                    "amap_open_url": make_search_url(city, name),
                }
            )

    legs = []
    for i in range(len(resolved_stops) - 1):
        a = resolved_stops[i]
        b = resolved_stops[i + 1]
        leg = {
            "leg_index": i + 1,
            "from": a["official_name"],
            "to": b["official_name"],
            "mode": mode_key,
            "mode_label": mode_info["label"],
        }
        if a["coord_verified"] and b["coord_verified"]:
            leg.update(make_navigation_urls(a, b, mode_key))
            leg["type"] = "exact_navigation"
        else:
            leg["destination_search_url"] = b["amap_open_url"]
            leg["type"] = "search_fallback"
        legs.append(leg)

    chain_text = " -> ".join(s["official_name"] for s in resolved_stops)
    import_text = f"{city}打卡行程（{mode_info['label']}）：\n{chain_text}"

    return {
        "city": city,
        "mode": mode_key,
        "mode_label": mode_info["label"],
        "coordinates_resolved": has_all_coords and len(resolved_stops) > 0,
        "note": (
            "已通过高德官方 POI 接口校验 GCJ-02 坐标，可点击分段导航链接直接唤起手机高德地图 App。"
            if (has_all_coords and resolved_stops)
            else "未配置 AMAP_WEB_KEY，已安全降级为高德官方搜索唤端链接（绝不编造坐标）+ 高德行程导入文本。"
        ),
        "amap_import_text": import_text,
        "stops": resolved_stops,
        "legs": legs,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description="Generate Amap route planning links (walk/car/ride/bus).")
    parser.add_argument("--city", required=True, help="城市名，例如：上海")
    parser.add_argument(
        "--mode",
        choices=list(MODE_MAP.keys()),
        default="walk",
        help="出行方式：walk(步行) | car(开车) | ride(骑车) | bus(公交地铁)",
    )
    parser.add_argument(
        "--stops",
        required=True,
        help="按顺路排好的打卡点列表，用英文逗号或中文顿号分隔，例如：武康大楼,安福路,静安寺,外滩观景平台",
    )
    parser.add_argument(
        "--amap-key",
        default=os.environ.get("AMAP_WEB_KEY", ""),
        help="可选：高德 Web 服务 API Key（也可通过环境变量 AMAP_WEB_KEY 传入）",
    )
    args = parser.parse_args()

    raw_stops = args.stops.replace("、", ",").replace("，", ",").split(",")
    stops = [s.strip() for s in raw_stops if s.strip()]
    result = plan_amap_route(args.city, stops, args.mode, args.amap_key.strip())
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
