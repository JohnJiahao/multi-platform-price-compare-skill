(function () {
  const LS_KEY = "price_guardian_cfg_v1";
  const isAndroid = /Android/i.test(navigator.userAgent || "");

  function loadCfg() {
    try {
      return JSON.parse(localStorage.getItem(LS_KEY) || "{}");
    } catch (_) {
      return {};
    }
  }

  function saveCfg(cfg) {
    localStorage.setItem(LS_KEY, JSON.stringify(cfg));
  }

  function el(tag, props, children) {
    const node = document.createElement(tag);
    if (props) {
      Object.entries(props).forEach(([k, v]) => {
        if (v === undefined || v === null) return;
        if (k === "className") node.className = v;
        else if (k === "text") node.textContent = v;
        else if (k === "style" && typeof v === "object") Object.assign(node.style, v);
        else if (k.startsWith("on") && typeof v === "function") {
          node.addEventListener(k.slice(2).toLowerCase(), v);
        } else {
          node.setAttribute(k, v);
        }
      });
    }
    if (Array.isArray(children)) {
      children.forEach((c) => {
        if (c === null || c === undefined) return;
        node.appendChild(typeof c === "string" ? document.createTextNode(c) : c);
      });
    }
    return node;
  }

  const toastEl = document.getElementById("toast");
  function showToast(msg) {
    toastEl.textContent = msg;
    toastEl.classList.add("show");
    clearTimeout(showToast._t);
    showToast._t = setTimeout(() => toastEl.classList.remove("show"), 2400);
  }

  async function copyText(str) {
    if (!str) return false;
    try {
      if (navigator.clipboard && navigator.clipboard.writeText) {
        await navigator.clipboard.writeText(str);
        return true;
      }
    } catch (_) {}
    const ta = document.createElement("textarea");
    ta.value = str;
    ta.style.position = "fixed";
    ta.style.opacity = "0";
    document.body.appendChild(ta);
    ta.select();
    let ok = false;
    try {
      ok = document.execCommand("copy");
    } catch (_) {}
    document.body.removeChild(ta);
    return ok;
  }

  function makeIntentUrl(hostPath, scheme, pkg, fallbackUrl) {
    if (!isAndroid) return fallbackUrl;
    const fb = fallbackUrl ? `S.browser_fallback_url=${encodeURIComponent(fallbackUrl)};` : "";
    return `intent://${hostPath}#Intent;scheme=${scheme};package=${pkg};${fb}end`;
  }

  function openNativeOrWeb({ hostPath = "", scheme, pkg, fallbackUrl, copyStr, label }) {
    copyText(copyStr).then((ok) => {
      showToast((ok && copyStr ? `已复制「${copyStr}」· ` : "") + `正在拉起${label}`);
    });
    if (isAndroid && scheme && pkg) {
      window.location.href = makeIntentUrl(hostPath, scheme, pkg, fallbackUrl);
    } else if (fallbackUrl) {
      window.location.href = fallbackUrl;
    }
  }

  function bdSearchUrl(q) {
    return "https://m.baidu.com/s?word=" + encodeURIComponent(q);
  }

  // PWA Service Worker & Install Prompt
  if ("serviceWorker" in navigator) {
    window.addEventListener("load", () => {
      navigator.serviceWorker.register("./sw.js").catch(() => {});
    });
  }

  let deferredPrompt = null;
  const installBtn = document.getElementById("installBtn");
  window.addEventListener("beforeinstallprompt", (e) => {
    e.preventDefault();
    deferredPrompt = e;
    installBtn.classList.remove("hidden");
  });
  installBtn.addEventListener("click", async () => {
    if (!deferredPrompt) return;
    deferredPrompt.prompt();
    await deferredPrompt.userChoice.catch(() => {});
    deferredPrompt = null;
    installBtn.classList.add("hidden");
  });

  // Bottom Tab Navigation
  document.querySelectorAll(".nav-item").forEach((btn) => {
    btn.addEventListener("click", () => {
      const target = btn.dataset.tab;
      document.querySelectorAll(".nav-item").forEach((b) => b.classList.toggle("active", b === btn));
      ["hotel", "shot", "route"].forEach((t) => {
        document.getElementById("tab-" + t).classList.toggle("hidden", t !== target);
      });
      window.scrollTo({ top: 0, behavior: "smooth" });
    });
  });

  // Chips setup
  document.querySelectorAll("#featureChips .chip").forEach((c) => {
    c.addEventListener("click", () => c.classList.toggle("active"));
  });
  let currentRouteMode = "walk";
  document.querySelectorAll("#modeChips .chip").forEach((c) => {
    c.addEventListener("click", () => {
      document.querySelectorAll("#modeChips .chip").forEach((x) => x.classList.remove("active"));
      c.classList.add("active");
      currentRouteMode = c.dataset.mode;
    });
  });

  // Settings & PIN Modal
  const settingsModal = document.getElementById("settingsModal");
  const pinInput = document.getElementById("pinInput");
  const providerSelect = document.getElementById("providerSelect");
  const aiKeyInput = document.getElementById("aiKeyInput");
  const amapKeyInput = document.getElementById("amapKeyInput");
  const serverStatusBadge = document.getElementById("serverStatusBadge");

  function populateSettingsForm() {
    const cfg = loadCfg();
    pinInput.value = cfg.pin || "";
    providerSelect.value = cfg.provider || "zhipu";
    aiKeyInput.value = cfg.aiKey || "";
    amapKeyInput.value = cfg.amapKey || "";
  }
  populateSettingsForm();

  async function checkServerStatus() {
    try {
      const cfg = loadCfg();
      const res = await fetch("/api/assistant", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-App-Pin": cfg.pin || "",
        },
        body: JSON.stringify({ action: "status" }),
      });
      const data = await res.json();
      if (res.status === 401) {
        serverStatusBadge.textContent = "🔒 服务端已开启私人密码保护，请先输入正确的访问口令。";
        serverStatusBadge.style.color = "#cf1322";
        settingsModal.classList.remove("hidden");
        return;
      }
      const parts = [];
      parts.push(data.hasServerAiKey ? "✅ 云端大模型已就绪" : "⚠️ 未配云端 AI_API_KEY（可在下方填临时 Key）");
      parts.push(data.hasServerAmapKey ? "✅ 高德真坐标接口已就绪" : "💡 未配云端 AMAP_WEB_KEY（可在下方填免费高德 Key）");
      serverStatusBadge.textContent = parts.join(" · ");
      serverStatusBadge.style.color = data.hasServerAiKey ? "#007a52" : "#d46b08";
      if (!data.hasServerAiKey && !cfg.aiKey) {
        document.getElementById("localKeysBox").open = true;
      }
    } catch (_) {
      serverStatusBadge.textContent = "⚠️ 当前为静态预览模式，请通过本地 local_server.py 或 Cloudflare Pages 启动后端。";
      serverStatusBadge.style.color = "#d46b08";
    }
  }
  checkServerStatus();

  document.getElementById("settingsBtn").addEventListener("click", () => {
    populateSettingsForm();
    checkServerStatus();
    settingsModal.classList.remove("hidden");
  });
  document.getElementById("closeModalBtn").addEventListener("click", () => {
    settingsModal.classList.add("hidden");
  });
  document.getElementById("saveSettingsBtn").addEventListener("click", () => {
    saveCfg({
      pin: pinInput.value.trim(),
      provider: providerSelect.value,
      aiKey: aiKeyInput.value.trim(),
      amapKey: amapKeyInput.value.trim(),
    });
    settingsModal.classList.add("hidden");
    showToast("配置已保存在本机");
    checkServerStatus();
  });

  async function callBackend(payload) {
    const cfg = loadCfg();
    const res = await fetch("/api/assistant", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-App-Pin": cfg.pin || "",
      },
      body: JSON.stringify({
        ...payload,
        clientConfig: {
          provider: cfg.provider || "zhipu",
          aiKey: cfg.aiKey || "",
          amapKey: cfg.amapKey || "",
        },
      }),
    });
    const data = await res.json().catch(() => ({}));
    if (res.status === 401) {
      settingsModal.classList.remove("hidden");
      throw new Error(data.error || "私人口令错误或未填写，请先输入口令");
    }
    if (!res.ok || data.error) {
      if (data.needConfig) {
        document.getElementById("localKeysBox").open = true;
        settingsModal.classList.remove("hidden");
      }
      throw new Error(data.error || "请求失败 (" + res.status + ")");
    }
    return data;
  }

  // Quick Trip & Quick Food Grids
  function renderQuickTripButtons() {
    const grid = document.getElementById("quickTripGrid");
    const items = [
      { label: "🚆 12306基准", scheme: "cn.12306", pkg: "com.MobileTicket", hostPath: "", web: "https://kyfw.12306.cn/otn/leftTicket/init" },
      { label: "🚄 智行出行", scheme: "suanya", pkg: "com.yipiao", hostPath: "", web: "https://www.suanya.com/" },
      { label: "🐬 携程", scheme: "ctrip", pkg: "ctrip.android.view", hostPath: "", web: "" },
      { label: "🐷 飞猪/淘宝", scheme: "flypigtravels", pkg: "com.taobao.trip", hostPath: "", web: "" },
      { label: "🐟 同程旅行", scheme: "tongcheng", pkg: "com.tongcheng.android", hostPath: "", web: "" },
      { label: "🐪 去哪儿", scheme: "qunarphone", pkg: "com.Qunar", hostPath: "", web: "" },
    ];
    grid.innerHTML = "";
    items.forEach((it) => {
      grid.appendChild(
        el("button", {
          className: "ota-btn",
          text: it.label,
          onClick: () => {
            const q = document.getElementById("tripQuery").value.trim() || "机票火车票";
            openNativeOrWeb({
              hostPath: it.hostPath,
              scheme: it.scheme,
              pkg: it.pkg,
              fallbackUrl: it.web || bdSearchUrl(q + " " + it.label.slice(2)),
              copyStr: q,
              label: it.label.slice(2),
            });
          },
        })
      );
    });
  }
  renderQuickTripButtons();

  function renderQuickFoodButtons() {
    const grid = document.getElementById("quickFoodGrid");
    const items = [
      { label: "🦘 美团外卖", type: "mt" },
      { label: "💙 饿了么", type: "ele" },
      { label: "🐶 京东外卖", type: "jd" },
    ];
    grid.innerHTML = "";
    items.forEach((it) => {
      grid.appendChild(
        el("button", {
          className: "ota-btn",
          text: it.label,
          onClick: () => {
            const q = document.getElementById("foodQuery").value.trim() || "外卖";
            if (it.type === "mt") {
              openNativeOrWeb({
                hostPath: "waimai.meituan.com/search?query=" + encodeURIComponent(q),
                scheme: "meituanwaimai",
                pkg: "com.sankuai.meituan.takeoutnew",
                fallbackUrl: bdSearchUrl(q + " 美团外卖"),
                copyStr: q,
                label: "美团外卖",
              });
            } else if (it.type === "ele") {
              openNativeOrWeb({
                hostPath: "",
                scheme: "eleme",
                pkg: "me.ele",
                fallbackUrl: bdSearchUrl(q + " 饿了么"),
                copyStr: q,
                label: "饿了么",
              });
            } else {
              openNativeOrWeb({
                hostPath: "",
                scheme: "openapp.jdmobile",
                pkg: "com.jingdong.app.mall",
                fallbackUrl: bdSearchUrl(q + " 京东外卖"),
                copyStr: q,
                label: "京东",
              });
            }
          },
        })
      );
    });
  }
  renderQuickFoodButtons();

  // ================= TAB 1: HOTEL SEARCH =================
  function statusClass(level) {
    if (!level) return "status-unknown";
    if (level.includes("✅") || level === "verified") return "status-ok";
    if (level.includes("⚠️") || level === "partial") return "status-warn";
    if (level.includes("❌") || level === "none") return "status-no";
    return "status-unknown";
  }

  function renderHotelResults(city, data) {
    const box = document.getElementById("hotelResultArea");
    box.innerHTML = "";

    const summaryCard = el("div", { className: "card" }, [
      el("div", { className: "card-title", text: "📋 核验结论（没有就是没有，绝不编造）" }),
      el("div", {
        style: { fontSize: "13.5px", color: "#181c25", marginTop: "6px" },
        text: data.summary || "已完成候选酒店筛选，请点击下方按钮查看各平台实时报价。",
      }),
      el("div", {
        style: { fontSize: "12px", color: "#646c7a", marginTop: "6px" },
        text: data.amapVerified
          ? "✅ 酒店名单、评分、电话与坐标均来自高德官方实时 POI 库"
          : "💡 当前未配高德 Key，名单由 AI 生成；配置免费高德 Key 后可获得官方实测底价、前台电话与精确坐标",
      }),
    ]);

    const hotels = Array.isArray(data.hotels) ? data.hotels : [];
    hotels.forEach((h) => {
      const name = h.name || "未知酒店";
      const amapUrl =
        h.lon && h.lat
          ? `https://uri.amap.com/marker?position=${encodeURIComponent(h.lon + "," + h.lat)}&name=${encodeURIComponent(name)}&coordinate=gaode&callnative=1&src=price-pwa`
          : `https://uri.amap.com/search?keyword=${encodeURIComponent(name)}&city=${encodeURIComponent(city)}&callnative=1&src=price-pwa`;

      const tagsWrap = el("div", { className: "tag-list" });
      (Array.isArray(h.facilityChecks) ? h.facilityChecks : []).forEach((fc) => {
        const txt = `${fc.status || "❓"} ${fc.feature || ""}${fc.detail ? "：" + fc.detail : ""}`;
        tagsWrap.appendChild(el("span", { className: "status-tag " + statusClass(fc.status), text: txt }));
      });

      const otaGrid = el("div", { className: "ota-grid" }, [
        el("button", {
          className: "ota-btn",
          text: "🦘 美团带词搜",
          onClick: () =>
            openNativeOrWeb({
              hostPath: "www.meituan.com/hotel/search?q=" + encodeURIComponent(name),
              scheme: "imeituan",
              pkg: "com.sankuai.meituan",
              fallbackUrl: bdSearchUrl(city + " " + name + " 美团酒店"),
              copyStr: name,
              label: "美团",
            }),
        }),
        el("button", {
          className: "ota-btn",
          text: "🐷 飞猪/淘宝搜",
          onClick: () =>
            openNativeOrWeb({
              hostPath: "s.taobao.com?q=" + encodeURIComponent(city + " " + name + " 飞猪酒店"),
              scheme: "taobao",
              pkg: "com.taobao.taobao",
              fallbackUrl: bdSearchUrl(city + " " + name + " 飞猪酒店"),
              copyStr: name,
              label: "淘宝/飞猪",
            }),
        }),
        el("button", {
          className: "ota-btn",
          text: "🐬 携程(复制拉起)",
          onClick: () =>
            openNativeOrWeb({
              hostPath: "",
              scheme: "ctrip",
              pkg: "ctrip.android.view",
              fallbackUrl: bdSearchUrl(city + " " + name + " 携程酒店"),
              copyStr: name,
              label: "携程",
            }),
        }),
        el("button", {
          className: "ota-btn",
          text: "🚄 智行出行",
          onClick: () =>
            openNativeOrWeb({
              hostPath: "",
              scheme: "suanya",
              pkg: "com.yipiao",
              fallbackUrl: "https://www.suanya.com/",
              copyStr: name,
              label: "智行出行",
            }),
        }),
        el("button", {
          className: "ota-btn",
          text: "🐟 同程旅行",
          onClick: () =>
            openNativeOrWeb({
              hostPath: "",
              scheme: "tongcheng",
              pkg: "com.tongcheng.android",
              fallbackUrl: bdSearchUrl(city + " " + name + " 同程酒店"),
              copyStr: name,
              label: "同程旅行",
            }),
        }),
        el("button", {
          className: "ota-btn",
          text: "🐪 去哪儿",
          onClick: () =>
            openNativeOrWeb({
              hostPath: "",
              scheme: "qunarphone",
              pkg: "com.Qunar",
              fallbackUrl: bdSearchUrl(city + " " + name + " 去哪儿酒店"),
              copyStr: name,
              label: "去哪儿",
            }),
        }),
      ]);

      const metaParts = [];
      if (h.rating) metaParts.push(`高德评分 ${h.rating}`);
      if (h.address) metaParts.push(h.address);

      const cardChildren = [
        el("div", { className: "hotel-head" }, [
          el("div", { className: "hotel-name", text: name }),
          el("div", {
            className: "price-pill",
            text: h.lowestPrice ? `参考 ¥${h.lowestPrice}起` : "实时查价",
          }),
        ]),
        metaParts.length ? el("div", { className: "meta-line", text: metaParts.join(" · ") }) : null,
        tagsWrap,
        h.pitfallTip
          ? el("div", {
              style: { fontSize: "12px", color: "#d46b08", marginTop: "7px" },
              text: "💡 避坑提醒：" + h.pitfallTip,
            })
          : null,
      ];

      if (h.tel) {
        const firstTel = String(h.tel).split(";")[0].split("/")[0].trim();
        if (firstTel) {
          cardChildren.push(
            el("div", { style: { marginTop: "6px" } }, [
              el("a", {
                href: "tel:" + firstTel,
                style: { fontSize: "12px", color: "#1677ff", textDecoration: "none", fontWeight: "600" },
                text: "📞 一键直拨前台核实设施：" + firstTel,
              }),
            ])
          );
        }
      }

      cardChildren.push(
        el("a", {
          className: "amap-hero-btn",
          href: amapUrl,
          text: "🗺️ 打开高德地图 · 一页并排看 5 家实时报价",
        })
      );
      cardChildren.push(otaGrid);

      summaryCard.appendChild(el("div", { className: "hotel-card", style: { marginTop: "12px" } }, cardChildren));
    });

    box.appendChild(summaryCard);
  }

  const searchHotelBtn = document.getElementById("searchHotelBtn");
  searchHotelBtn.addEventListener("click", async () => {
    const city = document.getElementById("hotelCity").value.trim();
    const keyword = document.getElementById("hotelKeyword").value.trim();
    const selectedFeats = Array.from(document.querySelectorAll("#featureChips .chip.active")).map(
      (c) => c.dataset.feat
    );
    const customFeat = document.getElementById("hotelCustomFeat").value.trim();
    if (customFeat) selectedFeats.push(customFeat);

    if (!city) {
      showToast("请先填写城市名称");
      return;
    }

    searchHotelBtn.disabled = true;
    searchHotelBtn.textContent = "⏳ 正在检索高德真酒店库并核验硬设施…";
    try {
      const data = await callBackend({
        action: "hotel_search",
        city,
        keyword,
        features: selectedFeats,
      });
      renderHotelResults(city, data);
    } catch (err) {
      showToast(err.message);
    } finally {
      searchHotelBtn.disabled = false;
      searchHotelBtn.textContent = "🔍 核实硬条件并生成跨平台比价卡";
    }
  });

  // ================= TAB 2: MULTI-SCREENSHOT COMPARE =================
  let selectedFiles = [];
  const shotInput = document.getElementById("shotInput");
  const uploadZone = document.getElementById("uploadZone");
  const thumbRow = document.getElementById("thumbRow");
  const analyzeShotBtn = document.getElementById("analyzeShotBtn");

  uploadZone.addEventListener("click", () => shotInput.click());
  shotInput.addEventListener("change", () => {
    const files = Array.from(shotInput.files || []).slice(0, 4);
    if (!files.length) return;
    selectedFiles = files;
    thumbRow.innerHTML = "";
    thumbRow.classList.remove("hidden");
    files.forEach((file, idx) => {
      const url = URL.createObjectURL(file);
      const box = el("div", { className: "thumb-box" }, [
        el("img", { src: url, alt: "shot" }),
        el("span", { className: "thumb-badge", text: "图 #" + (idx + 1) }),
      ]);
      thumbRow.appendChild(box);
    });
    analyzeShotBtn.disabled = false;
    showToast(`已载入 ${files.length} 张截图`);
  });

  function loadImageFromFile(file) {
    return new Promise((resolve, reject) => {
      const url = URL.createObjectURL(file);
      const img = new Image();
      img.onload = () => {
        URL.revokeObjectURL(url);
        resolve(img);
      };
      img.onerror = reject;
      img.src = url;
    });
  }

  async function stitchScreenshotsToDataUrl(files) {
    const imgs = await Promise.all(files.map(loadImageFromFile));
    const panelW = 680;
    const headerH = 46;
    const scaled = imgs.map((im) => {
      const ratio = panelW / im.width;
      const h = Math.min(1500, Math.round(im.height * ratio));
      return { im, w: panelW, h };
    });

    const cols = scaled.length === 1 ? 1 : 2;
    const rows = Math.ceil(scaled.length / cols);
    const rowHeights = [];
    for (let r = 0; r < rows; r++) {
      let maxH = 0;
      for (let c = 0; c < cols; c++) {
        const item = scaled[r * cols + c];
        if (item && item.h + headerH > maxH) maxH = item.h + headerH;
      }
      rowHeights.push(maxH);
    }

    const canvas = document.createElement("canvas");
    canvas.width = cols * panelW;
    canvas.height = rowHeights.reduce((a, b) => a + b, 0);
    const ctx = canvas.getContext("2d");
    ctx.fillStyle = "#f0f2f5";
    ctx.fillRect(0, 0, canvas.width, canvas.height);

    let yOffset = 0;
    for (let r = 0; r < rows; r++) {
      for (let c = 0; c < cols; c++) {
        const idx = r * cols + c;
        const item = scaled[idx];
        if (!item) continue;
        const x = c * panelW;
        ctx.fillStyle = "#1677ff";
        ctx.fillRect(x, yOffset, panelW, headerH);
        ctx.fillStyle = "#ffffff";
        ctx.font = "bold 24px sans-serif";
        ctx.fillText(`【截图 #${idx + 1}】`, x + 18, yOffset + 31);
        ctx.drawImage(item.im, 0, 0, item.im.width, item.im.height, x, yOffset + headerH, item.w, item.h);
        ctx.strokeStyle = "#d9d9d9";
        ctx.lineWidth = 2;
        ctx.strokeRect(x, yOffset, panelW, rowHeights[r]);
      }
      yOffset += rowHeights[r];
    }
    return canvas.toDataURL("image/jpeg", 0.82);
  }

  function renderShotResults(data) {
    const area = document.getElementById("shotResultArea");
    area.innerHTML = "";

    const card = el("div", { className: "card" }, [
      el("div", { className: "winner-banner" }, [
        el("div", { className: "winner-title", text: "🏆 " + (data.winnerHeadline || "已完成各平台实付拆解") }),
        data.savingNote ? el("div", { className: "winner-sub", text: data.savingNote }) : null,
      ]),
    ]);

    (Array.isArray(data.items) ? data.items : []).forEach((it) => {
      card.appendChild(
        el("div", { className: "hotel-card" }, [
          el("div", { className: "hotel-head" }, [
            el("div", { className: "hotel-name", text: `${it.platform || "平台"}（${it.shotRef || ""}）` }),
            el("div", { className: "price-pill", text: `实付 ${it.finalPay || "待确认"}` }),
          ]),
          el("div", { className: "meta-line", text: "商品/房型：" + (it.specSummary || "-") }),
          el("div", {
            style: { fontSize: "12.5px", color: "#181c25", marginTop: "6px" },
            text: "🧮 费用拆解：" + (it.feeBreakdown || "-"),
          }),
          it.trapAlert
            ? el("div", {
                style: { fontSize: "12px", color: "#cf1322", fontWeight: "600", marginTop: "5px" },
                text: "🚨 避坑提醒：" + it.trapAlert,
              })
            : null,
        ])
      );
    });

    area.appendChild(card);
  }

  analyzeShotBtn.addEventListener("click", async () => {
    if (!selectedFiles.length) return;
    analyzeShotBtn.disabled = true;
    analyzeShotBtn.textContent = "⏳ 正在拼图识别打包费、神券与隐藏保险…";
    try {
      const mergedDataUrl = await stitchScreenshotsToDataUrl(selectedFiles);
      const data = await callBackend({
        action: "screenshot_compare",
        imageDataUrl: mergedDataUrl,
        imageCount: selectedFiles.length,
        note: document.getElementById("shotNote").value.trim(),
      });
      renderShotResults(data);
    } catch (err) {
      showToast(err.message);
    } finally {
      analyzeShotBtn.disabled = false;
      analyzeShotBtn.textContent = "⚡ 开始拆解费用并对比谁最划算";
    }
  });

  // ================= TAB 3: TRAVEL ROUTE & AMAP =================
  function renderRouteResults(city, mode, data) {
    const area = document.getElementById("routeResultArea");
    area.innerHTML = "";

    const modeLabel = { walk: "步行", ride: "骑车", car: "开车" }[mode] || "步行";
    const card = el("div", { className: "card" }, [
      el("div", { className: "card-title", text: `🗺️ ${city} · ${data.title || "去水顺路行程规划"}` }),
      el("div", { className: "card-desc", text: data.overviewTip || "" }),
    ]);

    const allStopNames = [];
    (Array.isArray(data.days) ? data.days : []).forEach((day) => {
      card.appendChild(
        el("div", {
          style: { fontSize: "14.5px", fontWeight: "700", margin: "12px 0 8px", color: "#0958d9" },
          text: day.dayTitle || `Day ${day.day || 1}`,
        })
      );

      const stops = Array.isArray(day.stops) ? day.stops : [];
      stops.forEach((st, idx) => {
        const stopName = st.officialName || st.name || "打卡点";
        allStopNames.push(stopName);
        const nextStop = stops[idx + 1];

        const singleOpenUrl =
          st.lon && st.lat
            ? `https://uri.amap.com/marker?position=${encodeURIComponent(st.lon + "," + st.lat)}&name=${encodeURIComponent(stopName)}&coordinate=gaode&callnative=1&src=price-pwa`
            : `https://uri.amap.com/search?keyword=${encodeURIComponent(stopName)}&city=${encodeURIComponent(city)}&callnative=1&src=price-pwa`;

        let navBtn = null;
        if (nextStop) {
          const nextName = nextStop.officialName || nextStop.name || "下一站";
          const hasBothCoords = st.lon && st.lat && nextStop.lon && nextStop.lat;
          const navUrl = hasBothCoords
            ? `https://uri.amap.com/navigation?from=${encodeURIComponent(st.lon + "," + st.lat + "," + stopName)}&to=${encodeURIComponent(nextStop.lon + "," + nextStop.lat + "," + nextName)}&mode=${mode}&callnative=1&src=price-pwa`
            : `https://uri.amap.com/search?keyword=${encodeURIComponent(nextName)}&city=${encodeURIComponent(city)}&callnative=1&src=price-pwa`;

          const legInfo = st.nextLegText ? `（${st.nextLegText}）` : "";
          navBtn = el("a", {
            className: "stop-leg",
            href: navUrl,
            text: `🧭 高德${modeLabel}去下一站：${nextName}${legInfo}`,
          });
        }

        card.appendChild(
          el("div", { className: "stop-step" }, [
            el("div", { style: { display: "flex", justifyContent: "space-between", alignItems: "center", gap: "8px" } }, [
              el("div", { className: "stop-title", text: `${st.time || "#" + (idx + 1)} · ${stopName}` }),
              el("a", {
                href: singleOpenUrl,
                style: { fontSize: "12px", color: "#1677ff", fontWeight: "600", textDecoration: "none", whiteSpace: "nowrap" },
                text: "📍高德定位",
              }),
            ]),
            st.highlight ? el("div", { style: { fontSize: "13px", marginTop: "3px" }, text: st.highlight }) : null,
            st.avoidPitfall
              ? el("div", { style: { fontSize: "12px", color: "#d46b08", marginTop: "3px" }, text: "⚠️ 避雷/预约：" + st.avoidPitfall })
              : null,
            navBtn,
          ])
        );
      });
    });

    const importText = `${city}打卡行程（${modeLabel}）：\n` + allStopNames.join(" -> ");
    card.appendChild(
      el("button", {
        className: "secondary-btn",
        style: { width: "100%", marginTop: "6px" },
        text: "📋 一键复制高德地图路书导入文本",
        onClick: () => copyText(importText).then(() => showToast("已复制！打开高德地图行程规划粘贴即可")),
      })
    );

    if (data.stayDistrict) {
      card.appendChild(
        el("button", {
          className: "amap-hero-btn",
          text: `🏨 顺路住「${data.stayDistrict}」最省时 · 点此一键去筛酒店比价`,
          onClick: () => {
            document.getElementById("hotelCity").value = city;
            document.getElementById("hotelKeyword").value = data.stayDistrict;
            document.querySelector('.nav-item[data-tab="hotel"]').click();
            showToast(`已填入「${city} ${data.stayDistrict}」，勾选设施点击搜索即可！`);
          },
        })
      );
    }

    area.appendChild(card);
  }

  const planRouteBtn = document.getElementById("planRouteBtn");
  planRouteBtn.addEventListener("click", async () => {
    const city = document.getElementById("routeCity").value.trim();
    const days = Number(document.getElementById("routeDays").value) || 2;
    const pref = document.getElementById("routePref").value.trim();
    if (!city) {
      showToast("请先输入旅游目的地城市");
      return;
    }

    planRouteBtn.disabled = true;
    planRouteBtn.textContent = "⏳ 正在去水总结热门路线并校验高德真实坐标…";
    try {
      const data = await callBackend({
        action: "route_plan",
        city,
        days,
        mode: currentRouteMode,
        preference: pref,
      });
      renderRouteResults(city, currentRouteMode, data);
    } catch (err) {
      showToast(err.message);
    } finally {
      planRouteBtn.disabled = false;
      planRouteBtn.textContent = "✨ 生成顺路攻略 + 高德分段真导航";
    }
  });
})();
