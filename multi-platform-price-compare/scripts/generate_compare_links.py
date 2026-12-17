#!/usr/bin/env python3
"""
Generate verified multi-platform comparison jump links, native Android App schemes,
and checklists for hotels, flights, trains, and food delivery.

Audit note:
- Avoids fragile SPA H5 internal search paths (which often 404 or drop query params
  without internal cityId/lat/lng).
- Uses official Amap URI API (1-page 5-OTA price aggregator), the static H5 native-app
  launcher bridge (index.html on GitHub Pages), 12306 official portal, verified native
  Android URL schemes, and non-404 targeted search links.
Zero external dependencies (Python 3 standard library only).
"""

import argparse
import json
from urllib.parse import quote

BRIDGE_BASE = "https://johnjiahao.github.io/multi-platform-price-compare-skill/"


def targeted_web_search(query: str, platform_name: str) -> str:
    return f"https://m.baidu.com/s?word={quote((query + ' ' + platform_name).strip())}"


def build_hotel_links(
    city: str,
    keyword: str,
    checkin: str = "",
    checkout: str = "",
    features: list[str] | None = None,
) -> dict:
    feats = [f.strip() for f in (features or []) if f.strip()]
    feat_str = " ".join(feats)
    search_kw = f"{keyword} {feat_str}".strip()
    full_q = f"{city} {search_kw}".strip()

    checklist = [
        "确认分店名称与地址完全一致",
        "拉齐房型面积、床型、有无窗",
        "拉齐早餐份数（无早/单早/双早）与取消政策",
        "按最终结算页含税总价对比，而非列表起价",
    ]
    if feats:
        checklist.append(
            f"逐项核实硬性设施/房型条件（{', '.join(feats)}）：仅以平台官方设施栏/房型详情为准，没有或未查到明确标注一律如实标注，绝不编造"
        )

    return {
        "category": "hotel",
        "query": {
            "city": city,
            "keyword": keyword,
            "features": feats,
            "checkin": checkin,
            "checkout": checkout,
        },
        "bridge_all_in_one_url": f"{BRIDGE_BASE}?type=hotel&city={quote(city.strip())}&q={quote(search_kw or city.strip())}",
        "platforms": [
            {
                "name": "高德酒店（一页 5 台聚合比价）",
                "official_url": f"https://uri.amap.com/search?keyword={quote(search_kw or city.strip())}&city={quote(city.strip())}&callnative=1&src=travel-skill",
                "android_scheme": "",
                "check_tip": "手机直接唤起高德 App，一页并排看携程/飞猪/美团/同程/去哪儿报价与实拍点评",
            },
            {
                "name": "携程",
                "official_url": targeted_web_search(full_q, "携程酒店"),
                "android_scheme": "ctrip://",
                "check_tip": "可在携程筛选栏直接勾选设施标签（如洗衣房/棋牌室/海景）；核对含早与免费取消",
            },
            {
                "name": "飞猪（淘宝）",
                "official_url": targeted_web_search(full_q, "飞猪酒店"),
                "android_scheme": f"taobao://s.taobao.com?q={quote(full_q)}",
                "check_tip": "点进酒店设施栏核实硬条件，点到结算页查看 88VIP 券与里程抵扣",
            },
            {
                "name": "美团",
                "official_url": targeted_web_search(full_q, "美团酒店"),
                "android_scheme": f"imeituan://www.meituan.com/hotel/search?q={quote(search_kw or full_q)}",
                "check_tip": "重点核对房型图与设施标签（区分客房独立洗衣机 vs 公区洗衣房），对比团购加价日历",
            },
            {
                "name": "智行出行",
                "official_url": "https://www.suanya.com/",
                "android_scheme": "suanya://",
                "check_tip": "手机智行出行 App 内核对车票联订酒店券与满减，务必取消默认勾选的保障险/会员包",
            },
            {
                "name": "同程旅行",
                "official_url": targeted_web_search(full_q, "同程旅行酒店"),
                "android_scheme": "tongcheng://",
                "check_tip": "核实设施标签、黑鲸/新客立减与退改规则",
            },
            {
                "name": "去哪儿",
                "official_url": targeted_web_search(full_q, "去哪儿酒店"),
                "android_scheme": "qunarphone://",
                "check_tip": "核实硬条件设施栏，并留意低价代理商是否立即确认和可免费取消",
            },
        ],
        "checklist": checklist,
    }


def build_flight_links(origin: str, dest: str, date: str = "") -> dict:
    trip_q = f"{origin}到{dest} {date}".strip()
    return {
        "category": "flight",
        "query": {"origin": origin, "dest": dest, "date": date},
        "bridge_all_in_one_url": f"{BRIDGE_BASE}?type=trip&city={quote(origin.strip())}&q={quote(trip_q)}",
        "platforms": [
            {
                "name": "携程机票",
                "official_url": targeted_web_search(trip_q, "携程机票"),
                "android_scheme": "ctrip://",
                "check_tip": "核对含机建燃油总价，关闭默认搭售保险/接送机券",
            },
            {
                "name": "飞猪机票",
                "official_url": targeted_web_search(trip_q, "飞猪机票"),
                "android_scheme": "flypigtravels://",
                "check_tip": "核对航司旗舰店直营价与 88VIP/淘金币优惠",
            },
            {
                "name": "智行出行",
                "official_url": "https://www.suanya.com/",
                "android_scheme": "suanya://",
                "check_tip": "手机 App 内比价时务必取消所有默认勾选的保障包/券包",
            },
            {
                "name": "同程旅行机票",
                "official_url": targeted_web_search(trip_q, "同程机票"),
                "android_scheme": "tongcheng://",
                "check_tip": "关闭默认勾选的航意险/延误险/权益包",
            },
            {
                "name": "去哪儿机票",
                "official_url": targeted_web_search(trip_q, "去哪儿机票"),
                "android_scheme": "qunarphone://",
                "check_tip": "低价特惠票重点看免费托运行李额与退改费用",
            },
        ],
        "checklist": [
            "核对精确航班号与起降机场（如虹桥 vs 浦东）",
            "统一按「裸票价 + 机建燃油 + 托运行李」含税总价对比",
            "核对退改签费率与是否支持正规行程单报销",
        ],
    }


def build_train_links(origin: str, dest: str, date: str = "") -> dict:
    trip_q = f"{origin}到{dest} {date}".strip()
    return {
        "category": "train",
        "query": {"origin": origin, "dest": dest, "date": date},
        "bridge_all_in_one_url": f"{BRIDGE_BASE}?type=trip&city={quote(origin.strip())}&q={quote(trip_q)}",
        "platforms": [
            {
                "name": "12306 官方（基准价）",
                "official_url": "https://kyfw.12306.cn/otn/leftTicket/init",
                "android_scheme": "cn.12306://",
                "check_tip": "全网统一官方票价基准，无票直接用官方候补（优先级最高）",
            },
            {
                "name": "智行出行 / 同程旅行 / 携程 / 飞猪 / 去哪儿",
                "official_url": f"{BRIDGE_BASE}?type=trip&city={quote(origin.strip())}&q={quote(trip_q)}",
                "android_scheme": "suanya://",
                "check_tip": "仅当领到真实无门槛立减券且手动取消所有加速包/保险后低于 12306 才值得买",
            },
        ],
        "checklist": [
            "以 12306 票面价为唯一基准，绝不花钱买第三方加速包",
            "第三方付款前逐项取消「VIP 抢票 / 安心险 / 付费券包」",
        ],
    }


def build_food_checklist(shop: str) -> dict:
    return {
        "category": "food",
        "query": {"shop": shop},
        "bridge_all_in_one_url": f"{BRIDGE_BASE}?type=food&q={quote(shop.strip())}",
        "platforms": [
            {
                "name": "美团外卖",
                "android_scheme": f"meituanwaimai://waimai.meituan.com/search?query={quote(shop.strip())}",
                "check_tip": "直接带词拉起美团外卖搜索 → 领神券点到结算页截图，留意打包费与默认准时宝",
            },
            {
                "name": "饿了么",
                "android_scheme": "eleme://",
                "check_tip": "自动复制店名拉起饿了么 → 领红包点到结算页截图，核对菜品原价是否一致",
            },
            {
                "name": "京东外卖",
                "android_scheme": "openapp.jdmobile://",
                "check_tip": "自动复制店名拉起京东 App → 领补贴券点到结算页截图，对比免配送费与最终实付",
            },
        ],
        "formula": "真实到手价 = 菜品折后价 + 打包费 + 配送费 - 满减 - 神券/红包",
        "recommended_workflow": "点上方 bridge_all_in_one_url 一键依次拉起 3 个外卖 App 到结算页截图，一次性发回给 AI 自动核对实付最低价。",
    }


def main() -> None:
    parser = argparse.ArgumentParser(description="Generate multi-platform comparison URLs and checklists.")
    sub = parser.add_subparsers(dest="category", required=True)

    p_hotel = sub.add_parser("hotel")
    p_hotel.add_argument("--city", required=True)
    p_hotel.add_argument("--keyword", default="")
    p_hotel.add_argument("--features", default="", help="硬性设施/房型条件，逗号或顿号分隔，如：洗衣机,棋牌室,海景房")
    p_hotel.add_argument("--checkin", default="")
    p_hotel.add_argument("--checkout", default="")

    p_flight = sub.add_parser("flight")
    p_flight.add_argument("--origin", required=True)
    p_flight.add_argument("--dest", required=True)
    p_flight.add_argument("--date", default="")

    p_train = sub.add_parser("train")
    p_train.add_argument("--origin", required=True)
    p_train.add_argument("--dest", required=True)
    p_train.add_argument("--date", default="")

    p_food = sub.add_parser("food")
    p_food.add_argument("--shop", required=True)

    args = parser.parse_args()
    if args.category == "hotel":
        raw_feats = args.features.replace("、", ",").replace("，", ",").split(",") if args.features else []
        result = build_hotel_links(args.city, args.keyword, args.checkin, args.checkout, raw_feats)
    elif args.category == "flight":
        result = build_flight_links(args.origin, args.dest, args.date)
    elif args.category == "train":
        result = build_train_links(args.origin, args.dest, args.date)
    else:
        result = build_food_checklist(args.shop)

    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
