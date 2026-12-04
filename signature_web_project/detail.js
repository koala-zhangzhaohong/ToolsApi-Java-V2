const { chromium } = require("playwright-core");
const fs = require("fs");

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

      // Douyin occasionally answers the first detail request with HTTP 200 and an
      // empty body while the browser is still establishing its web identity.
      // Reloading the same page lets its generated cookies/signatures settle.
      if (attempt < 3) {
        await new Promise(resolve => setTimeout(resolve, 500 * attempt));
      }
    }
  }
  throw new Error(`Douyin detail response was not captured after retries${lastError ? `: ${lastError.message}` : ""}`);
}

(async () => {
  let input = "";
  process.stdin.setEncoding("utf8");
  for await (const chunk of process.stdin) input += chunk;
  const request = JSON.parse(input);
  if (!request.awemeId) throw new Error("awemeId is required");

  const browser = await chromium.launch({
    headless: true,
    executablePath,
    args: ["--no-sandbox", "--disable-dev-shm-usage", "--disable-gpu", "--lang=zh-CN"]
  });
  try {
    const context = await browser.newContext({
      locale: "zh-CN",
      viewport: { width: 1280, height: 720 },
      colorScheme: "light",
      extraHTTPHeaders: { "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8" }
    });
    const cookies = parseCookieHeader(request.cookie);
    if (cookies.length) await context.addCookies(cookies);

    const page = await context.newPage();
    const workUrl = `https://www.douyin.com/${request.note ? "note" : "video"}/${encodeURIComponent(request.awemeId)}`;
    const body = await readDetail(page, workUrl);
    process.stdout.write(body);
  } finally {
    await browser.close();
  }
})().catch(error => {
  process.stderr.write(`${error && error.stack ? error.stack : error}\n`);
  process.exitCode = 1;
});
