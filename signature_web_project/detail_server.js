const { chromium } = require("playwright-core");
const fs = require("fs");
const readline = require("readline");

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

function detailResponse(response) {
  return response.url().includes("/aweme/v1/web/aweme/detail/")
    && response.status() === 200;
}

async function readDetail(page, workUrl) {
  let lastError = null;
  const workUrls = [workUrl];
  if (workUrl.includes("/note/")) {
    workUrls.push(workUrl.replace("/note/", "/video/"));
  }

  for (const currentUrl of workUrls) {
    for (let attempt = 1; attempt <= 3; attempt++) {
      let captured = null;
      const responsePromise = page.waitForResponse(async response => {
        if (!detailResponse(response)) return false;
        try {
          const body = await response.text();
          if (body && body.trim().startsWith("{")) {
            captured = body;
            return true;
          }
        } catch (error) {
          lastError = error;
        }
        return false;
      }, { timeout: 15000 });

      try {
        if (attempt === 1 || currentUrl !== workUrl) {
          await page.goto(currentUrl, { waitUntil: "domcontentloaded", timeout: 30000 });
        } else {
          await page.reload({ waitUntil: "domcontentloaded", timeout: 30000 });
        }
        await responsePromise;
      } catch (error) {
        lastError = error;
      }
      if (captured) return captured;
      if (attempt < 3) {
        await new Promise(resolve => setTimeout(resolve, 500 * attempt));
      }
    }
  }
  throw new Error(`Douyin detail response was not captured after retries${lastError ? `: ${lastError.message}` : ""}`);
}

let browser;
let context;
let page;

async function ensureBrowser() {
  if (!browser) {
    browser = await chromium.launch({
      headless: true,
      executablePath,
      args: ["--no-sandbox", "--disable-dev-shm-usage", "--disable-gpu", "--lang=zh-CN"]
    });
    context = await browser.newContext({
      locale: "zh-CN",
      userAgent: USER_AGENT,
      viewport: { width: 1280, height: 720 },
      colorScheme: "light",
      extraHTTPHeaders: { "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8" }
    });
    page = await context.newPage();
  }
  return page;
}

async function handle(request) {
  if (!request.awemeId) throw new Error("awemeId is required");
  const currentPage = await ensureBrowser();
  const cookies = parseCookieHeader(request.cookie);
  if (cookies.length) await context.addCookies(cookies);
  const workUrl = `https://www.douyin.com/${request.note ? "note" : "video"}/${encodeURIComponent(request.awemeId)}`;
  return readDetail(currentPage, workUrl);
}

const input = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
input.on("line", async line => {
  if (!line.trim()) return;
  try {
    const body = await handle(JSON.parse(line));
    process.stdout.write(JSON.stringify({ ok: true, body }) + "\n");
  } catch (error) {
    process.stdout.write(JSON.stringify({
      ok: false,
      error: String(error && error.stack ? error.stack : error)
    }) + "\n");
  }
});

async function shutdown() {
  if (browser) await browser.close().catch(() => {});
}

process.on("SIGTERM", shutdown);
process.on("SIGINT", shutdown);
