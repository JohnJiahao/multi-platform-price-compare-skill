/**
 * Cloudflare Pages Serverless Function: /api/assistant
 *
 * Environment Variables (set in Cloudflare Pages -> Settings -> Environment variables):
 * - APP_PIN       : Your private access password (e.g. "886699")
 * - AI_PROVIDER   : "zhipu" (default, free glm-4-flash + glm-4v-flash) | "dashscope" | "gemini"
 * - AI_API_KEY    : Your AI provider API key
 * - AMAP_WEB_KEY  : Your free Amap Web Service API Key (restapi.amap.com)
 * - AI_TEXT_MODEL : Optional custom text model override
 * - AI_VISION_MODEL: Optional custom vision model override
 */

function jsonResponse(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
    },
  });
}

function extractJsonObject(rawText) {
  if (!rawText) throw new Error("大模型返回内容为空");
  const fenced = rawText.match(/```(?:json)?\s*([\s\S]*?)```/i);
  const candidate = fenced ? fenced[1].trim() : rawText.trim();
  const firstBrace = candidate.indexOf("{");
  const lastBrace = candidate.lastIndexOf("}");
  if (firstBrace === -1 || lastBrace === -1 || lastBrace <= firstBrace) {
    throw new Error("未能解析结构化结果，请重试");
  }
  return JSON.parse(candidate.slice(firstBrace, lastBrace + 1));
}

async function amapSearchPois(city, keywords, types, offset, amapKey) {
  if (!amapKey) return [];
  const qs = new URLSearchParams({
    key: amapKey,
    keywords: keywords || "酒店",
    city: city || "",
    citylimit: "true",
    offset: String(offset || 6),
    page: "1",
    extensions: "all",
  });
  if (types) qs.set("types", types);
  const url = `https://restapi.amap.com/v3/place/text?${qs.toString()}`;
  const res = await fetch(url);
  const data = await res.json();
  if (data.status !== "1" || !Array.isArray(data.pois)) return [];
  return data.pois.map((p) => {
    const [lon = "", lat = ""] = String(p.location || "").split(",");
    const biz = p.biz_ext || {};
    const rating = typeof biz.rating === "string" && biz.rating.length ? biz.rating : "";
    const priceRaw = biz.lowest_price || biz.cost || "";
    const lowestPrice = typeof priceRaw === "string" && priceRaw.length ? priceRaw : "";
    return {
      name: p.name || "",
      address: typeof p.address === "string" ? p.address : "",
      tel: typeof p.tel === "string" ? p.tel : "",
      type: p.type || "",
      lon: lon.trim(),
      lat: lat.trim(),
      rating,
      lowestPrice,
    };
  });
}

async function amapLegSummary(originLonLat, destLonLat, mode, amapKey) {
  if (!amapKey || !originLonLat || !destLonLat) return "";
  try {
    if (mode === "ride") {
      const qs = new URLSearchParams({ key: amapKey, origin: originLonLat, destination: destLonLat });
      const r = await fetch(`https://restapi.amap.com/v4/direction/bicycling?${qs.toString()}`);
      const d = await r.json();
      const path = d?.data?.paths?.[0];
      if (path) {
        const km = (Number(path.distance || 0) / 1000).toFixed(1);
        const min = Math.max(1, Math.round(Number(path.duration || 0) / 60));
        return `${km} km · 约 ${min} 分钟`;
      }
      return "";
    }
    const endpoint = mode === "car" ? "driving" : "walking";
    const qs = new URLSearchParams({ key: amapKey, origin: originLonLat, destination: destLonLat });
    const r = await fetch(`https://restapi.amap.com/v3/direction/${endpoint}?${qs.toString()}`);
    const d = await r.json();
    const path = d?.route?.paths?.[0];
    if (path) {
      const km = (Number(path.distance || 0) / 1000).toFixed(1);
      const min = Math.max(1, Math.round(Number(path.duration || 0) / 60));
      return `${km} km · 约 ${min} 分钟`;
    }
  } catch (_) {}
  return "";
}

async function callAiText({ provider, apiKey, systemPrompt, userPrompt, env, enableSearch = true }) {
  if (provider === "gemini") {
    const model = env.AI_TEXT_MODEL || "gemini-2.5-flash";
    const url = `https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent?key=${encodeURIComponent(apiKey)}`;
    const body = {
      systemInstruction: { parts: [{ text: systemPrompt }] },
      contents: [{ role: "user", parts: [{ text: userPrompt }] }],
      generationConfig: { temperature: 0.2 },
    };
    if (enableSearch) body.tools = [{ googleSearch: {} }];
    let res = await fetch(url, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
    if (!res.ok && enableSearch) {
      delete body.tools;
      res = await fetch(url, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
    }
    const data = await res.json();
    if (!res.ok) throw new Error(data?.error?.message || "Gemini 调用失败");
    return (data?.candidates?.[0]?.content?.parts || []).map((p) => p.text || "").join("\n");
  }

  const isDash = provider === "dashscope";
  const endpoint = isDash
    ? "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"
    : "https://open.bigmodel.cn/api/paas/v4/chat/completions";
  const model = env.AI_TEXT_MODEL || (isDash ? "qwen-plus" : "glm-4-flash");

  const payload = {
    model,
    temperature: 0.2,
    messages: [
      { role: "system", content: systemPrompt },
      { role: "user", content: userPrompt },
    ],
  };
  if (enableSearch) {
    if (isDash) payload.enable_search = true;
    else payload.tools = [{ type: "web_search", web_search: { enable: true } }];
  }

  let res = await fetch(endpoint, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${apiKey}`,
    },
    body: JSON.stringify(payload),
  });

  if (!res.ok && enableSearch) {
    delete payload.tools;
    delete payload.enable_search;
    res = await fetch(endpoint, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${apiKey}`,
      },
      body: JSON.stringify(payload),
    });
  }

  const data = await res.json();
  if (!res.ok) {
    throw new Error(data?.error?.message || "大模型接口调用失败，请检查 API Key 是否有效");
  }
  return data?.choices?.[0]?.message?.content || "";
}

async function callAiVision({ provider, apiKey, prompt, imageDataUrl, env }) {
  if (provider === "gemini") {
    const model = env.AI_VISION_MODEL || "gemini-2.5-flash";
    const url = `https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent?key=${encodeURIComponent(apiKey)}`;
    const commaIdx = imageDataUrl.indexOf(",");
    const base64Data = commaIdx !== -1 ? imageDataUrl.slice(commaIdx + 1) : imageDataUrl;
    const res = await fetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        contents: [
          {
            role: "user",
            parts: [
              { inlineData: { mimeType: "image/jpeg", data: base64Data } },
              { text: prompt },
            ],
          },
        ],
        generationConfig: { temperature: 0.1 },
      }),
    });
    const data = await res.json();
    if (!res.ok) throw new Error(data?.error?.message || "Gemini 识图调用失败");
    return (data?.candidates?.[0]?.content?.parts || []).map((p) => p.text || "").join("\n");
  }

  const isDash = provider === "dashscope";
  const endpoint = isDash
    ? "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"
    : "https://open.bigmodel.cn/api/paas/v4/chat/completions";
  const model = env.AI_VISION_MODEL || (isDash ? "qwen-vl-plus" : "glm-4v-flash");

  const res = await fetch(endpoint, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${apiKey}`,
    },
    body: JSON.stringify({
      model,
      temperature: 0.1,
      messages: [
        {
          role: "user",
          content: [
            { type: "image_url", image_url: { url: imageDataUrl } },
            { type: "text", text: prompt },
          ],
        },
      ],
    }),
  });
  const data = await res.json();
  if (!res.ok) {
    throw new Error(data?.error?.message || "视觉识图接口调用失败，请检查模型权限或 API Key");
  }
  return data?.choices?.[0]?.message?.content || "";
}

export async function onRequestPost(context) {
  const { request, env } = context;
  const serverPin = String(env.APP_PIN || "").trim();
  const clientPin = String(request.headers.get("X-App-Pin") || "").trim();

  if (serverPin && clientPin !== serverPin) {
    return jsonResponse({ error: "私人访问口令错误或未填写" }, 401);
  }

  let body;
  try {
    body = await request.json();
  } catch (_) {
    return jsonResponse({ error: "无效的 JSON 请求" }, 400);
  }

  const action = body.action || "";
  if (action === "status") {
    return jsonResponse({
      ok: true,
      pinProtected: Boolean(serverPin),
      hasServerAiKey: Boolean(env.AI_API_KEY),
      hasServerAmapKey: Boolean(env.AMAP_WEB_KEY),
      provider: env.AI_PROVIDER || "zhipu",
    });
  }

  const clientCfg = body.clientConfig || {};
  const provider = env.AI_PROVIDER || clientCfg.provider || "zhipu";
  const aiKey = String(env.AI_API_KEY || clientCfg.aiKey || "").trim();
  const amapKey = String(env.AMAP_WEB_KEY || clientCfg.amapKey || "").trim();

  if (!aiKey) {
    return jsonResponse(
      {
        error: "尚未配置大模型 API Key（请在右上角「口令/配置」填入免费智谱/百炼 Key，或在云端配置 AI_API_KEY）",
        needConfig: true,
      },
      400
    );
  }

  try {
    if (action === "hotel_search") {
      const city = String(body.city || "").trim();
      const keyword = String(body.keyword || "").trim();
      const features = Array.isArray(body.features) ? body.features.filter(Boolean) : [];
      const searchQ = [keyword, ...features].join(" ").trim() || "酒店";

      let pois = await amapSearchPois(city, searchQ, "100000", 7, amapKey);
      if (!pois.length && keyword && amapKey) {
        pois = await amapSearchPois(city, keyword, "100000", 7, amapKey);
      }

      const systemPrompt =
        "你是严谨的酒店设施核验与跨平台比价助手。核心铁律：没有就是没有，查不到明确证据就标为 ❓未查到明确标注，严禁编造酒店或虚假设施！只输出合法 JSON，不要任何多余解释。";

      const userPrompt = `用户需求：城市=${city}，商圈/品牌=${keyword || "不限"}，硬性条件=${features.join("、") || "性价比高"}。
${
  pois.length
    ? "高德官方实时检索到的候选酒店列表如下（请仅从这些真实酒店中挑选最匹配的 3~5 家，保持 name 原样不变）：\n" +
      JSON.stringify(pois, null, 2)
    : "当前未接入高德实时库，请结合你掌握的真实公开信息给出 3~4 家真实存在的标准全称酒店（若不确定某设施必须标 ❓）。"
}

请严格注意硬条件区分：
- 带洗衣机：区分「客房独立洗衣机」vs「公区自助洗衣房（亚朵/全季/汉庭等连锁多为公区免费洗烘）」；
- 带棋牌室：区分「房内麻将房」vs「公区收费棋牌室」；
- 海景房：区分「一线正海景」vs「侧海景/部分海景」。
若无明确证据，status 必须写 "❓"，detail 写 "公开信息未明确标注，建议点下方电话或高德设施栏核实"。

请严格按以下 JSON 格式返回：
{
  "summary": "一句话总结筛选情况与省钱比价建议（若有条件未完全确认请坦诚说明）",
  "hotels": [
    {
      "name": "酒店精准名称",
      "facilityChecks": [
        { "feature": "条件名", "status": "✅ 或 ⚠️ 或 ❌ 或 ❓", "detail": "简短核验说明" }
      ],
      "pitfallTip": "预订避坑与跨平台比价提醒（如88VIP/高德聚合/含早退改注意）"
    }
  ]
}`;

      const raw = await callAiText({ provider, apiKey, systemPrompt, userPrompt, env, enableSearch: true });
      const parsed = extractJsonObject(raw);
      const poiMap = new Map(pois.map((p) => [p.name, p]));

      const mergedHotels = (Array.isArray(parsed.hotels) ? parsed.hotels : []).map((h) => {
        const exact = poiMap.get(h.name) || pois.find((p) => p.name.includes(h.name) || h.name.includes(p.name));
        return {
          name: exact ? exact.name : h.name,
          address: exact ? exact.address : "",
          tel: exact ? exact.tel : "",
          lon: exact ? exact.lon : "",
          lat: exact ? exact.lat : "",
          rating: exact ? exact.rating : "",
          lowestPrice: exact ? exact.lowestPrice : "",
          facilityChecks: Array.isArray(h.facilityChecks) ? h.facilityChecks : [],
          pitfallTip: h.pitfallTip || "",
        };
      });

      return jsonResponse({
        amapVerified: pois.length > 0,
        summary: parsed.summary || "",
        hotels: mergedHotels,
      });
    }

    if (action === "screenshot_compare") {
      const imageDataUrl = String(body.imageDataUrl || "");
      const count = Number(body.imageCount) || 2;
      const note = String(body.note || "").trim();
      if (!imageDataUrl.startsWith("data:image/")) {
        return jsonResponse({ error: "未收到有效的截图数据" }, 400);
      }

      const prompt = `这是一张拼接了 ${count} 张不同平台（美团/饿了么/京东外卖/携程/飞猪/智行出行/同程旅行/高德等）结算页或价格页的对比图，每块顶部标有【截图 #1】【截图 #2】等编号。
用户补充说明：${note || "无"}。

请逐块仔细识别真实数字，严格遵守：
1. 外卖实付公式 = 菜品折后价 + 打包费 + 配送费 + 附加费 - 满减/神券/红包；
2. 酒店/机票/火车票：核对房型、含早份数、能否免费取消、机建燃油、托运行李额；重点揪出默认勾选的「准时宝、航意险、延误险、抢票加速包、VIP券包」；
3. 若各截图的商品规格/分量/含早/取消政策不一致，必须在 trapAlert 中高亮警告！看清多少写多少，严禁编造看不清的数字。

请只输出以下合法 JSON（不要多余文字）：
{
  "winnerHeadline": "直接给出结论：推荐哪家平台（对应截图#几），最终实付 ¥XX，比最贵省 ¥XX",
  "savingNote": "一句话补充说明规格是否完全一致或下单前取消什么勾选项还能再省",
  "items": [
    {
      "shotRef": "截图 #1",
      "platform": "识别出的平台名",
      "specSummary": "店名 + 商品/房型/含早/取消政策摘要",
      "feeBreakdown": "例如：原价¥36 + 打包¥2.5 + 配送¥1 - 神券¥12 = 实付¥27.5",
      "finalPay": "¥27.5",
      "trapAlert": "如有默认勾选准时宝/保险/不可退/少配菜等坑点在此指出，无则写空字符串"
    }
  ]
}`;

      const raw = await callAiVision({ provider, apiKey, prompt, imageDataUrl, env });
      const parsed = extractJsonObject(raw);
      return jsonResponse(parsed);
    }

    if (action === "route_plan") {
      const city = String(body.city || "").trim();
      const days = Math.min(5, Math.max(1, Number(body.days) || 2));
      const mode = ["walk", "ride", "car"].includes(body.mode) ? body.mode : "walk";
      const preference = String(body.preference || "").trim();
      const modeDesc = {
        walk: "步行 Citywalk（相邻每站严格控制在 0.5~2 km，单日总计 6~12 km，穿插咖啡/正餐歇脚点）",
        ride: "骑车/共享单车（相邻每站 1.5~5 km，优先滨江/林荫道，必须标出步行街禁骑、隧道/高架不可骑行断点）",
        car: "开车自驾（按片区集中停车，必须标出市中心限行/外牌高架政策及每站周边推荐停车场）",
      }[mode];

      const systemPrompt =
        "你是小红书/大众点评热门旅游路线去水排雷与高德地图顺路动线专家。坚决不走回头路，每个打卡点必须使用高德地图能一搜即准的官方标准 POI 全称。只输出合法 JSON。";

      const userPrompt = `请为「${city}」规划 ${days} 天热门去水打卡行程。
出行方式：${modeDesc}
用户偏好：${preference || "最经典高口碑热门打卡，过滤纯软广照骗"}

要求：
1. 每天安排 4~6 个顺路点位（按地理单向串联，绝不折返跑）；
2. 明确标出需提前预约、周一闭馆、最佳光线/日落亮灯时段、排队避雷；
3. 推荐 1 个最顺路的住宿商圈名称（stayDistrict，纯商圈名如“静安寺”或“五四广场”）。

只输出以下 JSON：
{
  "title": "${days}日顺路去水路线",
  "overviewTip": "整趟行程的交通/限行/预约核心提醒（1~2句话）",
  "stayDistrict": "最顺路的住宿商圈名",
  "days": [
    {
      "day": 1,
      "dayTitle": "Day 1：片区主题名",
      "stops": [
        {
          "time": "09:30",
          "name": "高德官方标准POI名称",
          "highlight": "玩什么/拍什么机位（精炼1句话）",
          "avoidPitfall": "预约/闭馆/禁骑/停车/避雷提醒（无则留空）"
        }
      ]
    }
  ]
}`;

      const raw = await callAiText({ provider, apiKey, systemPrompt, userPrompt, env, enableSearch: true });
      const parsed = extractJsonObject(raw);

      if (amapKey && Array.isArray(parsed.days)) {
        for (const day of parsed.days) {
          if (!Array.isArray(day.stops)) continue;
          for (const st of day.stops) {
            const matches = await amapSearchPois(city, st.name, "", 1, amapKey);
            if (matches[0]) {
              st.officialName = matches[0].name;
              st.lon = matches[0].lon;
              st.lat = matches[0].lat;
              st.address = matches[0].address;
            }
          }
          for (let i = 0; i < day.stops.length - 1; i++) {
            const a = day.stops[i];
            const b = day.stops[i + 1];
            if (a.lon && a.lat && b.lon && b.lat) {
              a.nextLegText = await amapLegSummary(`${a.lon},${a.lat}`, `${b.lon},${b.lat}`, mode, amapKey);
            }
          }
        }
      }

      return jsonResponse(parsed);
    }

    return jsonResponse({ error: "未知的操作类型: " + action }, 400);
  } catch (err) {
    return jsonResponse({ error: err.message || "服务器内部处理异常" }, 500);
  }
}
