#!/usr/bin/env python3
"""
Generate standardized multi-platform comparison search URLs and checklists
for hotels, flights, trains, and food delivery.
Zero external dependencies (Python 3 standard library only).
"""

import argparse
import json
from urllib.parse import quote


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
    q = quote(f"{city} {search_kw}".strip())
    kw = quote(search_kw or city.strip())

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
        "platforms": [
            {
                "name": "携程",
                "url": f"https://hotels.ctrip.com/hotels/list?keyword={kw}",
                "check_tip": "可在携程筛选栏直接勾选设施标签（如洗衣房/棋牌室/海景）；核对含早与免费取消",
            },
            {
                "name": "飞猪（淘宝）",
                "url": f"https://hotel.fliggy.com/hotel_list3.htm?keywords={q}",
                "check_tip": "点进酒店设施栏核实硬条件，点到结算页查看 88VIP 券与里程抵扣",
            },
            {
                "name": "美团",
                "url": f"https://hotel.meituan.com/search/?q={q}",
                "check_tip": "重点核对房型图与设施标签（区分客房独立洗衣机 vs 公区洗衣房），对比团购加价日历",
            },
            {
                "name": "去哪儿",
                "url": f"https://hotel.qunar.com/cn/search/?q={q}",
                "check_tip": "核实硬条件设施栏，并留意低价代理商是否立即确认和可免费取消",
            },
            {
                "name": "同程旅行",
                "url": f"https://www.ly.com/hotel/search?q={q}",
                "check_tip": "核实设施标签、黑鲸/新客立减与退改规则",
            },
            {
                "name": "智行出行",
                "url": "https://www.suanya.com/",
                "check_tip": "手机智行出行 App 内核对车票联订酒店券与满减，务必取消默认勾选的保障险/会员包",
            },
            {
                "name": "高德酒店",
                "url": f"https://www.amap.com/search?query={q}",
                "check_tip": "手机高德 App 搜索后看聚合比价与实拍点评，核实海景/停车/洗衣等真实评价",
            },
        ],
        "checklist": checklist,
    }


def build_flight_links(origin: str, dest: str, date: str = "") -> dict:
    q = quote(f"{origin} {dest} {date}".strip())
    return {
        "category": "flight",
        "query": {"origin": origin, "dest": dest, "date": date},
        "platforms": [
            {
                "name": "携程机票",
                "url": f"https://flights.ctrip.com/online/channel/domestic?q={q}",
                "check_tip": "核对含机建燃油总价，关闭默认搭售保险/接送机券",
            },
            {
                "name": "飞猪机票",
                "url": f"https://sjipiao.fliggy.com/flight_search_result.htm?q={q}",
                "check_tip": "核对航司旗舰店直营价与 88VIP/淘金币优惠",
            },
            {
                "name": "去哪儿机票",
                "url": f"https://flight.qunar.com/?q={q}",
                "check_tip": "低价特惠票重点看免费托运行李额与退改费用",
            },
            {
                "name": "同程旅行机票",
                "url": f"https://www.ly.com/flights/home?q={q}",
                "check_tip": "关闭默认勾选的航意险/延误险/权益包",
            },
            {
                "name": "智行出行",
                "url": f"https://www.suanya.com/",
                "check_tip": "手机 App 内比价时务必取消所有默认勾选的保障包/券包",
            },
        ],
        "checklist": [
            "核对精确航班号与起降机场（如虹桥 vs 浦东）",
            "统一按「裸票价 + 机建燃油 + 托运行李」含税总价对比",
            "核对退改签费率与是否支持正规行程单报销",
        ],
    }


def build_train_links(origin: str, dest: str, date: str = "") -> dict:
    return {
        "category": "train",
        "query": {"origin": origin, "dest": dest, "date": date},
        "platforms": [
            {
                "name": "12306 官方（基准价）",
                "url": "https://kyfw.12306.cn/otn/leftTicket/init",
                "check_tip": "全网统一官方票价基准，无票直接用官方候补（优先级最高）",
            },
            {
                "name": "智行出行 / 同程旅行 / 携程 / 飞猪 / 去哪儿",
                "url": "https://www.12306.cn/index/",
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
        "platforms": [
            {"name": "美团外卖", "check_tip": "领神券并点到结算页截图，留意打包费与默认勾选的准时宝"},
            {"name": "饿了么", "check_tip": "领吃货卡/大额红包并点到结算页截图，核对菜品原价是否一致"},
            {"name": "京东外卖", "check_tip": "领取平台补贴券并点到结算页截图，对比免配送费与最终实付"},
        ],
        "formula": "真实到手价 = 菜品折后价 + 打包费 + 配送费 - 满减 - 神券/红包",
        "recommended_workflow": "外卖强依赖手机 App 实时账号神券，建议在各平台选好同款菜品点到结算页分别截图，一次性发给智能体自动核对实付价。",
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
