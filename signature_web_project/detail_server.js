const { chromium } = require("playwright-core");
const fs = require("fs");
const readline = require("readline");
const crypto = require("crypto");
const { sign_a_bogus } = require("./lib/js/abogus.js");

const browserCandidates = [
  process.env.DOUYIN_BROWSER_PATH,
  "/opt/homebrew/bin/chromium",
  "/opt/homebrew/bin/chromium-browser",
  "/Applications/Chromium.app/Contents/MacOS/Chromium",
  "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
  "/usr/bin/chromium",
  "/usr/bin/chromium-browser",
  "/usr/bin/google-chrome"
].filter(Boolean);

const executablePath = browserCandidates.find(path => fs.existsSync(path));
const USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
  + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36";

process.stderr.write(`[douyin-detail] script=${__filename}\n`);

function parseCookieHeader(cookieHeader) {
  if (!cookieHeader) return [];
  return cookieHeader.split(";")
    .map(value => value.trim())
    .filter(Boolean)
    .map(value => {
      const separator = value.indexOf("=");
      if (separator <= 0) return null;
      return {
        name: value.substring(0, separator).trim(),
        value: value.substring(separator + 1).trim(),
        domain: ".douyin.com",
        path: "/"
      };
    })
    .filter(Boolean);
}

function encode(value) {
  return encodeURIComponent(value == null ? "" : String(value))
    .replace(/[!'()*]/g, ch => "%" + ch.charCodeAt(0).toString(16).toUpperCase());
}

function getCookie(cookies, ...names) {
  const wanted = new Set(names);
  const item = cookies.find(cookie => wanted.has(cookie.name));
  return item ? item.value : "";
}

function signWebUrl(url, uifid) {
  const parsed = new URL(url);
  const pairs = [];
  for (const [key, value] of parsed.searchParams) {
    if (key !== "timestamp" && key !== "x-secsdk-web-signature") {
      pairs.push(`${key}=${encode(value)}`);
    }
  }
  if (uifid && !pairs.some(pair => pair.startsWith("uifid="))) {
    pairs.push(`uifid=${encode(uifid)}`);
  }
  const timestamp = Math.floor(Date.now() / 1000);
  const query = `${pairs.join("&")}&timestamp=${timestamp}`;
  const signedUifid = (query.split("&").find(pair => pair.startsWith("uifid=")) || "").substring(6);
  const plainText = `${signedUifid}_${timestamp}_A96D855A08C0A9707F8BEF0D9A527E4E_${query}`;
  parsed.search = `${query}&x-secsdk-web-signature=${
    crypto.createHash("md5").update(plainText).digest("hex")
  }`;
  return parsed.toString();
}

function buildDetailUrl(awemeId, cookies) {
  const uifid = getCookie(cookies, "UIFID_TEMP", "UIFID");
  const verifyFp = getCookie(cookies, "s_v_web_id");
  const webId = getCookie(cookies, "webid", "tt_webid") || "0";
  const msToken = getCookie(cookies, "msToken");
  const params = new URLSearchParams({
    device_platform: "webapp",
    aid: "6383",
    channel: "channel_pc_web",
    aweme_id: awemeId,
    request_source: "600",
    origin_type: "video_page",
    update_version_code: "170400",
    pc_client_type: "1",
    pc_libra_divert: "Windows",
    support_h265: "0",
    support_dash: "0",
    version_code: "190500",
    version_name: "19.5.0",
    cookie_enabled: "true",
    screen_width: "1280",
    screen_height: "720",
    browser_language: "zh-CN",
    browser_platform: "Win32",
    browser_name: "Chrome",
    browser_version: "139.0.0.0",
    browser_online: "true",
    engine_name: "Blink",
    engine_version: "139.0.0.0",
    os_name: "Windows",
    os_version: "10",
    cpu_core_num: "16",
    device_memory: "8",
    platform: "PC",
    downlink: "10",
    effective_type: "4g",
    round_trip_time: "250",
    webid: webId
  });
  if (msToken) params.set("msToken", msToken);
  if (uifid) params.set("uifid", uifid);
  if (verifyFp) {
    params.set("verifyFp", verifyFp);
    params.set("fp", verifyFp);
  }
  const base = `https://www.douyin.com/aweme/v1/web/aweme/detail/?${params}`;
  const withAbogus = `${base}&a_bogus=${encode(sign_a_bogus(params.toString(), USER_AGENT))}`;
  return signWebUrl(withAbogus, uifid);
}

function isDetailUrl(url) {
  const normalized = String(url || "").toLowerCase();
  return normalized.includes("/aweme/v1/web/aweme/detail")
    || (normalized.includes("aweme") && normalized.includes("detail"));
}

function logUrl(url) {
  try {
    const parsed = new URL(url);
    const keys = [...new Set([...parsed.searchParams.keys()])].join(",");
    return `${parsed.origin}${parsed.pathname}?keys=${keys}`;
  } catch (error) {
    return String(url || "");
  }
}

function detailResponse(response) {
  return isDetailUrl(response.url());
}

function waitForDetailBody(page, timeout) {
  return new Promise((resolve, reject) => {
    let finished = false;
    let lastJson = null;
    let lastMeta = null;
    const detailRequests = new Set();
    const timer = setTimeout(() => {
      cleanup();
      if (lastJson) {
        resolve({ body: lastJson, meta: lastMeta });
      } else {
        const suffix = detailRequests.size
          ? `; observed ${detailRequests.size} detail request(s) without JSON body`
          : "; no detail request was observed";
        reject(new Error(`timed out waiting for Douyin detail response${suffix}`));
      }
    }, timeout);

    const cleanup = () => {
      if (finished) return;
      finished = true;
      clearTimeout(timer);
      page.off("request", onRequest);
      page.off("requestfailed", onRequestFailed);
      page.off("response", onResponse);
    };

    const onRequest = request => {
      if (!isDetailUrl(request.url())) return;
      detailRequests.add(request.url());
      process.stderr.write(
        `[douyin-detail] request method=${request.method()} url=${logUrl(request.url())}\n`
      );
    };

    const onRequestFailed = request => {
      if (!isDetailUrl(request.url())) return;
      process.stderr.write(
        `[douyin-detail] requestfailed url=${logUrl(request.url())} ` +
        `error=${request.failure() ? request.failure().errorText : "unknown"}\n`
      );
    };

    const onResponse = async response => {
      if (!detailResponse(response)) return;
      try {
        const body = await response.text();
        const meta = {
          url: response.url(),
          status: response.status(),
          contentType: response.headers()["content-type"] || "",
          bodyLength: body.length
        };
        process.stderr.write(
          `[douyin-detail] url=${logUrl(meta.url)} status=${meta.status} ` +
          `contentType=${meta.contentType} bodyLength=${meta.bodyLength}\n`
        );
        let payload = null;
        try {
          payload = JSON.parse(body);
        } catch (error) {
          // Ignore non-JSON detail responses and keep listening.
        }
        if (payload) {
          lastJson = body;
          lastMeta = meta;
          // A filtered response such as {"aweme_detail":null} is still a
          // valid Douyin response. Return it immediately so Java can expose
          // filter_reason instead of retrying the browser for 45 seconds.
          cleanup();
          resolve({ body, meta });
        }
      } catch (error) {
        process.stderr.write(
          `[douyin-detail] response body read failed url=${logUrl(response.url())} ` +
          `error=${error && error.message ? error.message : error}\n`
        );
      }
    };

    page.on("request", onRequest);
    page.on("requestfailed", onRequestFailed);
    page.on("response", onResponse);
  });
}

async function readDetail(page, workUrl) {
  let lastError = null;
  const workUrls = [workUrl];
  if (workUrl.includes("/note/")) {
    workUrls.push(workUrl.replace("/note/", "/video/"));
  }

  for (const currentUrl of workUrls) {
    for (let attempt = 1; attempt <= 2; attempt++) {
      let captured = null;
      let responseMeta = null;
      const responsePromise = waitForDetailBody(page, 10000);

      try {
        if (attempt === 1 || currentUrl !== workUrl) {
          // The page keeps long-lived analytics/media requests open. Waiting
          // for DOMContentLoaded adds an unrelated 30s delay before the API
          // response listener can finish.
          await page.goto(currentUrl, { waitUntil: "commit", timeout: 15000 });
        } else {
          await page.reload({ waitUntil: "commit", timeout: 15000 });
        }
        const result = await responsePromise;
        captured = result.body;
        responseMeta = result.meta;
        process.stderr.write(
          `[douyin-detail] captured pageUrl=${page.url()} ` +
          `responseUrl=${logUrl(responseMeta.url)}\n`
        );
      } catch (error) {
        lastError = error;
        process.stderr.write(
          `[douyin-detail] attempt=${attempt} pageUrl=${page.url()} ` +
          `error=${error && error.message ? error.message : error}\n`
        );
      }
      if (captured) return captured;
      if (attempt < 2) {
        await new Promise(resolve => setTimeout(resolve, 500 * attempt));
      }
    }
  }
  throw new Error(`Douyin detail response was not captured after retries${lastError ? `: ${lastError.message}` : ""}`);
}

async function readDetailApi(page, awemeId, cookies) {
  const detailUrl = buildDetailUrl(awemeId, cookies);
  const result = await page.evaluate(async url => {
    const response = await fetch(url, {
      credentials: "include",
      headers: { "Accept": "application/json, text/plain, */*" }
    });
    return {
      status: response.status,
      contentType: response.headers.get("content-type") || "",
      body: await response.text()
    };
  }, detailUrl);
  process.stderr.write(
    `[douyin-detail] direct browser api status=${result.status} ` +
    `contentType=${result.contentType} bodyLength=${result.body.length}\n`
  );
  if (result.body && result.body.trim().startsWith("{")) return result.body;
  throw new Error(`browser detail API returned empty body status=${result.status}`);
}

let browser;
let context;
let page;
let pageWarmed = false;

async function ensureBrowser() {
  if (!browser) {
    browser = await chromium.launch({
      headless: true,
      executablePath,
      args: [
        "--no-sandbox",
        "--disable-dev-shm-usage",
        "--disable-gpu",
        "--disable-blink-features=AutomationControlled",
        "--lang=zh-CN"
      ]
    });
    context = await browser.newContext({
      locale: "zh-CN",
      userAgent: USER_AGENT,
      viewport: { width: 1280, height: 720 },
      colorScheme: "light",
      extraHTTPHeaders: { "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8" }
    });
    page = await context.newPage();
    await page.addInitScript(() => {
      Object.defineProperty(navigator, "webdriver", { get: () => undefined });
      Object.defineProperty(navigator, "platform", { get: () => "Win32" });
      Object.defineProperty(navigator, "oscpu", { get: () => "Windows NT 10.0; Win64; x64" });
      Object.defineProperty(navigator, "hardwareConcurrency", { get: () => 16 });
      Object.defineProperty(navigator, "deviceMemory", { get: () => 8 });
      Object.defineProperty(navigator, "language", { get: () => "zh-CN" });
      Object.defineProperty(navigator, "languages", { get: () => ["zh-CN", "zh", "en"] });
    });
  }
  return page;
}

async function handle(request) {
  if (!request.awemeId) throw new Error("awemeId is required");
  const currentPage = await ensureBrowser();
  const cookies = parseCookieHeader(request.cookie);
  if (cookies.length) await context.addCookies(cookies);
  if (!pageWarmed) {
    try {
      process.stderr.write("[douyin-detail] warming browser session on douyin home page\n");
      await currentPage.goto("https://www.douyin.com/", {
        waitUntil: "commit",
        timeout: 10000
      });
      await currentPage.waitForTimeout(3000);
      pageWarmed = true;
      process.stderr.write(
        `[douyin-detail] browser session warmed pageUrl=${currentPage.url()}\n`
      );
    } catch (error) {
      process.stderr.write(
        `[douyin-detail] browser warm-up failed pageUrl=${currentPage.url()} ` +
        `error=${error && error.message ? error.message : error}\n`
      );
      // A navigation timeout can occur because Douyin keeps analytics
      // connections open even after the page is usable. The following detail
      // request proves the context is still usable, so do not repeat the
      // expensive warm-up on every request.
      pageWarmed = true;
    }
  }
  try {
    // The PC work page is CSR and can redirect/render without issuing the
    // detail request. Ask the already warmed browser context to fetch the
    // signed detail API directly; cookies and browser fingerprint stay in the
    // same session.
    return await readDetailApi(currentPage, request.awemeId, cookies);
  } catch (directError) {
    process.stderr.write(
      `[douyin-detail] direct browser api failed: ${directError.message}; ` +
      `falling back to page capture\n`
    );
    const workUrl = `https://www.douyin.com/${request.note ? "note" : "video"}/${encodeURIComponent(request.awemeId)}`;
    return readDetail(currentPage, workUrl);
  }
}

const input = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
let requestQueue = Promise.resolve();
input.on("line", line => {
  if (!line.trim()) return;
  requestQueue = requestQueue
    .then(async () => {
      try {
        const body = await handle(JSON.parse(line));
        process.stdout.write(JSON.stringify({ ok: true, body }) + "\n");
      } catch (error) {
        process.stdout.write(JSON.stringify({
          ok: false,
          error: String(error && error.stack ? error.stack : error)
        }) + "\n");
      }
    })
    .catch(error => {
      process.stdout.write(JSON.stringify({
        ok: false,
        error: String(error && error.stack ? error.stack : error)
      }) + "\n");
    });
});

async function shutdown() {
  if (browser) await browser.close().catch(() => {});
}

process.on("SIGTERM", shutdown);
process.on("SIGINT", shutdown);
