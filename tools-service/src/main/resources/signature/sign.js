const crypto = require("crypto");
const { sign_x_bogus } = require("./xbogus.js");
const { sign_a_bogus } = require("./abogus.js");

function randomToken(length) {
    const chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
    const bytes = crypto.randomBytes(length);
    return Array.from(bytes, value => chars[value % chars.length]).join("");
}

function appendParam(url, key, value) {
    const separator = url.includes("?") ? (url.endsWith("?") || url.endsWith("&") ? "" : "&") : "?";
    return url + separator + key + "=" + value;
}

function encodeComponent(value) {
    return encodeURIComponent(value).replace(/[!'()*]/g, ch => "%" + ch.charCodeAt(0).toString(16).toUpperCase());
}

function normalizeUrl(url) {
    const questionMark = url.indexOf("?");
    if (questionMark < 0) return url;
    const base = url.substring(0, questionMark);
    const pairs = [];
    for (const pair of url.substring(questionMark + 1).split("&")) {
        if (!pair) continue;
        const equals = pair.indexOf("=");
        const rawKey = equals >= 0 ? pair.substring(0, equals) : pair;
        const rawValue = equals >= 0 ? pair.substring(equals + 1) : "";
        pairs.push(encodeComponent(decodeURIComponent(rawKey)) + "="
            + encodeComponent(decodeURIComponent(rawValue)));
    }
    return base + "?" + pairs.join("&");
}

function webSign(url, uifid) {
    const questionMark = url.indexOf("?");
    if (questionMark < 0) return url;
    const base = url.substring(0, questionMark);
    // Douyin signs the browser-normalized query, not the raw Java URL text.
    // Decode each component first, then encode it exactly as encodeURIComponent
    // does in the web page. This also makes the bytes used for MD5 identical to
    // the bytes sent on the wire.
    const pairs = [];
    for (const pair of url.substring(questionMark + 1).split("&")) {
        if (!pair) continue;

        const equals = pair.indexOf("=");
        const rawKey = equals >= 0 ? pair.substring(0, equals) : pair;
        const rawValue = equals >= 0 ? pair.substring(equals + 1) : "";
        const key = decodeURIComponent(rawKey);
        if (key !== "timestamp" && key !== "x-secsdk-web-signature") {
            pairs.push(key + "=" + encodeComponent(decodeURIComponent(rawValue)));
        }
    }
    if (uifid && !pairs.some(pair => pair.startsWith("uifid="))) {
        pairs.push("uifid=" + encodeComponent(uifid));
    }
    const timestamp = Math.floor(Date.now() / 1000);
    const signedQuery = (pairs.length ? pairs.join("&") + "&" : "") + "timestamp=" + timestamp;
    const signedUifid =
        (signedQuery.split("&").find(pair => pair.startsWith("uifid=")) || "").substring(6);
    const plainText = signedUifid + "_" + timestamp + "_A96D855A08C0A9707F8BEF0D9A527E4E_" + signedQuery;
    return base + "?" + signedQuery + "&x-secsdk-web-signature=" +
        crypto.createHash("md5").update(plainText).digest("hex");
}

function detailSign(url, userAgent, uifid) {
    const normalized = normalizeUrl(url);
    const questionMark = normalized.indexOf("?");
    const query = questionMark >= 0 ? normalized.substring(questionMark + 1) : "";
    const bogus = sign_a_bogus(query, userAgent);
    const withBogus = normalized + (query ? "&" : "?")
        + "a_bogus=" + encodeComponent(bogus);
    return webSign(withBogus, uifid);
}

process.stdin.setEncoding("utf8");
let input = "";
process.stdin.on("data", chunk => input += chunk);
process.stdin.on("end", () => {
    try {
        const request = JSON.parse(input);
        if (!request.url || !request.type) {
            throw new Error("url and type are required");
        }
        if (request.type === "web") {
            process.stdout.write(JSON.stringify({
                url: webSign(request.url, request.uifid || "")
            }));
            return;
        }
        if (request.type === "detail") {
            process.stdout.write(JSON.stringify({
                url: detailSign(request.url, request.userAgent, request.uifid || "")
            }));
            return;
        }
        if (!request.userAgent) {
            throw new Error("userAgent is required");
        }
        const query = request.url.includes("?") ? request.url.substring(request.url.indexOf("?") + 1) : "";
        const value = request.type === "x"
            ? sign_x_bogus(query, request.userAgent)
            : sign_a_bogus(query, request.userAgent);
        const key = request.type === "x" ? "X-Bogus" : "a_bogus";
        process.stdout.write(JSON.stringify({
            value,
            url: appendParam(request.url, key, value),
            mstoken: randomToken(156),
            ttwid: ""
        }));
    } catch (error) {
        process.stderr.write(String(error && error.stack ? error.stack : error));
        process.exitCode = 1;
    }
});
