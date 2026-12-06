const { chromium } = require("playwright-core");
const fs = require("fs");

const url = process.env.DOUYIN_PREHEAT_URL || "https://www.douyin.com/";
const browserCandidates = [
  process.env.DOUYIN_BROWSER_PATH,
  "/opt/homebrew/bin/chromium",
  "/opt/homebrew/bin/chromium-browser",
  "/Applications/Chromium.app/Contents/MacOS/Chromium",
  "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
  "/usr/bin/chromium",
  "/usr/bin/chromium-browser"
].filter(Boolean);
const executablePath = browserCandidates.find(path => fs.existsSync(path));

(async () => {
  const browser = await chromium.launch({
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
  try {
    const context = await browser.newContext({
      locale: "zh-CN",
      userAgent: "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
        + "(KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36"
    });
    const page = await context.newPage();
    await page.addInitScript(() => {
      Object.defineProperty(navigator, "webdriver", { get: () => undefined });
      Object.defineProperty(navigator, "platform", { get: () => "Win32" });
      Object.defineProperty(navigator, "oscpu", { get: () => "Windows NT 10.0; Win64; x64" });
      Object.defineProperty(navigator, "hardwareConcurrency", { get: () => 16 });
      Object.defineProperty(navigator, "deviceMemory", { get: () => 8 });
      Object.defineProperty(navigator, "language", { get: () => "zh-CN" });
      Object.defineProperty(navigator, "languages", { get: () => ["zh-CN", "zh", "en"] });
    });
    await page.goto(url, { waitUntil: "domcontentloaded", timeout: 30000 });
    await page.waitForTimeout(5000);
    const cookies = await context.cookies("https://www.douyin.com/");
    const selected = cookies.filter(cookie =>
      ["UIFID", "UIFID_TEMP", "s_v_web_id", "msToken", "ttwid", "odin_tt",
        "passport_csrf_token"].includes(cookie.name)
    );
    if (!selected.some(cookie => cookie.name === "UIFID" || cookie.name === "UIFID_TEMP")
        || !selected.some(cookie => cookie.name === "s_v_web_id")) {
      throw new Error("Douyin preheat did not issue UIFID/UIFID_TEMP and s_v_web_id");
    }
    process.stdout.write(selected.map(cookie => `${cookie.name}=${cookie.value}`).join("; "));
  } finally {
    await browser.close();
  }
})().catch(error => {
  process.stderr.write(`${error && error.stack ? error.stack : error}\n`);
  process.exitCode = 1;
});
