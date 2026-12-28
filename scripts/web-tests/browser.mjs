// Runs one linked wasmJs test module in a browser and reports every test: headless Chrome by
// default, headless Firefox, or Safari through safaridriver.
//
// The toolchain runs wasmJs tests in Chrome too, but its page serves no other files. Some tests need
// the codec modules and a Worker program, so this script serves them and tells the tests where they
// are, in `__karma__.config`, the object that karma filled under the Gradle build.
//
// Usage: node browser.mjs <module>_test.mjs <config.json> [<url path>=<directory> ...]
// KITE_BROWSER picks chrome (the default), firefox or safari. CHROME and FIREFOX name the
// executable; without them, the script looks in the usual places. Safari runs through safaridriver,
// which needs `safaridriver --enable` once on the machine. KITE_WORKER_TIMERS=1 gives another browser
// the timers that Safari gets.
import { spawn } from "node:child_process";
import fs from "node:fs";
import http from "node:http";
import os from "node:os";
import path from "node:path";

const [entry, configFile, ...mountArgs] = process.argv.slice(2);
if (!entry || !configFile) {
  console.error("usage: node browser.mjs <module>_test.mjs <config.json> [<url path>=<directory> ...]");
  process.exit(2);
}
const config = JSON.parse(fs.readFileSync(configFile, "utf8"));
const mounts = mountArgs.map((arg) => {
  const at = arg.indexOf("=");
  return [arg.slice(0, at), arg.slice(at + 1)];
});
mounts.push(["/test/", path.dirname(path.resolve(entry))]);

const types = {
  ".mjs": "text/javascript", ".js": "text/javascript", ".wasm": "application/wasm",
  ".json": "application/json", ".html": "text/html", ".map": "application/json",
};

// The page defines Mocha-style describe and it, because kotlin-test reports tests to them when they
// exist. It sends each result back to this script.
//
// Safari can fire the timers of a visible page once a second, and that ran tests into their time limits.
// An element that repaints did not always prevent it. The timers of a Worker are not held back, so in
// Safari a Worker keeps the time for setTimeout and setInterval of the page. The heartbeat below still
// uses the timers of the page, so a report of a slow test says when Safari holds them back.
const page = `<!doctype html><meta charset="utf-8"><title>tests</title><script type="module">
globalThis.__karma__ = { config: ${JSON.stringify(config)} };
const report = (line) => fetch("/report", { method: "POST", body: line });
const pageInterval = globalThis.setInterval.bind(globalThis);
if (${process.env.KITE_WORKER_TIMERS === "1" || process.env.KITE_BROWSER === "safari"}) {
  const program = \`const timers = new Map();
    onmessage = ({ data: [id, delay, repeats] }) => {
      if (delay === undefined) { (timers.get(id) ?? (() => {}))(); timers.delete(id); return; }
      const fire = () => { if (!repeats) timers.delete(id); postMessage(id); };
      const own = repeats ? setInterval(fire, delay) : setTimeout(fire, delay);
      timers.set(id, () => repeats ? clearInterval(own) : clearTimeout(own));
    };\`;
  const clock = new Worker(URL.createObjectURL(new Blob([program], { type: "text/javascript" })));
  const waiting = new Map();
  // Far from the numbers that the page gave out before.
  let last = 1_000_000_000;
  clock.onmessage = ({ data: id }) => {
    const timer = waiting.get(id);
    if (!timer) return;
    if (!timer.repeats) waiting.delete(id);
    timer.run();
  };
  const start = (repeats) => (run, delay = 0, ...args) => {
    const id = ++last;
    waiting.set(id, { repeats, run: () => run(...args) });
    clock.postMessage([id, Math.max(0, Number(delay) || 0), repeats]);
    return id;
  };
  const stop = (id) => { if (waiting.delete(id)) clock.postMessage([id]); };
  globalThis.setTimeout = start(false);
  globalThis.setInterval = start(true);
  globalThis.clearTimeout = stop;
  globalThis.clearInterval = stop;
}
// A hidden page gets throttled timers, so the script says when the browser hides the page.
const visibility = () => report("VISIBILITY " + document.visibilityState);
if (document.visibilityState !== "visible") visibility();
document.addEventListener("visibilitychange", visibility);
// A 100 ms heartbeat measures how late the browser fires timers, which a throttled page or app shows.
let lateMax = 0;
let beat = performance.now();
pageInterval(() => {
  const now = performance.now();
  lateMax = Math.max(lateMax, now - beat - 100);
  beat = now;
}, 100);
// The console lines of the running test, with their time, for the report of a slow or failed test.
let testStart = performance.now();
let lines = [];
const log = console.log.bind(console);
console.log = (...args) => {
  if (lines.length < 200) lines.push(((performance.now() - testStart) / 1000).toFixed(1) + " s " + args.join(" "));
  log(...args);
};
const root = { name: "", children: [], skipped: false };
let current = root;
function suite(name, body, skipped) {
  const node = { name, children: [], skipped: skipped || current.skipped };
  current.children.push(node);
  const parent = current;
  current = node;
  try { body(); } finally { current = parent; }
}
globalThis.describe = (name, body) => suite(name, body, false);
globalThis.xdescribe = (name, body) => suite(name, body, true);
globalThis.it = (name, body) => current.children.push({ name, body, skipped: current.skipped });
globalThis.xit = (name, body) => current.children.push({ name, body, skipped: true });
globalThis.kotlinTest ??= { adapterTransformer: (adapter) => adapter };
const counts = { passed: 0, failed: 0, ignored: 0 };
async function run(node, prefix) {
  for (const child of node.children) {
    const name = prefix ? prefix + "." + child.name : child.name;
    if (child.children) { await run(child, name); continue; }
    if (child.skipped) { counts.ignored++; continue; }
    testStart = performance.now();
    lateMax = 0;
    lines = [];
    let failed = false;
    try { await child.body(); counts.passed++; }
    catch (error) { failed = true; counts.failed++; await report("Failed " + name + ": " + (error?.stack ?? error)); }
    // A slow test is the first thing to read when a browser on a busy machine hits a timeout.
    const seconds = (performance.now() - testStart) / 1000;
    if (seconds >= 5) {
      await report("Slow " + name + ": " + seconds.toFixed(1) + " s, a 100 ms timer came up to " +
        (lateMax / 1000).toFixed(1) + " s late");
    }
    if ((failed || seconds >= 5) && lines.length > 0) await report("  " + lines.join("\\n  "));
  }
}
try {
  const tests = await import("/test/${path.basename(entry)}");
  if (typeof tests.startUnitTests === "function") tests.startUnitTests();
  await run(root, "");
} catch (error) {
  counts.failed++;
  await report("The test module failed to load: " + (error?.stack ?? error));
}
await report("DONE " + JSON.stringify(counts));
</script>`;

const kind = process.env.KITE_BROWSER ?? "chrome";
if (!["chrome", "firefox", "safari"].includes(kind)) {
  console.error(`KITE_BROWSER must be chrome, firefox or safari, not ${kind}`);
  process.exit(2);
}
const label = { chrome: "Chrome", firefox: "Firefox", safari: "Safari" }[kind];

let browserProcess;
let stopSession = async () => {};
let finished = false;
let pageWasHidden = false;
const missedOnce = new Set();
const server = http.createServer((request, response) => {
  let url = decodeURIComponent(new URL(request.url, "http://localhost").pathname);
  if (request.method === "POST" && url === "/report") {
    let body = "";
    request.on("data", (chunk) => { body += chunk; });
    request.on("end", () => {
      response.end();
      if (body.startsWith("DONE ")) {
        const counts = JSON.parse(body.slice(5));
        console.log(`${counts.passed} passed, ${counts.failed} failed, ${counts.ignored} ignored`);
        if (counts.failed > 0 && pageWasHidden) {
          console.log(`${label} hid the test page during the run. A timeout above can come from the throttled timers of the hidden page.`);
        }
        finish(counts.failed > 0 || counts.passed === 0 ? 1 : 0);
      } else if (body.startsWith("VISIBILITY ")) {
        // The page also goes hidden when the session closes, which says nothing about the tests.
        if (finished) return;
        const state = body.slice(11);
        if (state !== "visible") pageWasHidden = true;
        console.log(state === "visible"
          ? `${label} shows the test page again.`
          : `${label} hid the test page (${state}). Its timers are throttled until it shows the page again.`);
      } else {
        console.log(body);
      }
    });
    return;
  }
  if (url === "/" || url === "/index.html") {
    response.writeHead(200, { "content-type": "text/html" });
    response.end(page);
    return;
  }
  // An address under /404-first/ answers 404 to the first request of a script and then the file.
  if (url.startsWith("/404-first/")) {
    if (url.endsWith(".mjs") && !missedOnce.has(url)) {
      missedOnce.add(url);
      response.writeHead(404);
      response.end();
      return;
    }
    url = url.slice("/404-first".length);
  }
  const mount = mounts.find(([prefix]) => url.startsWith(prefix) || url === prefix.replace(/\/$/, ""));
  const file = mount && (mount[0].endsWith("/") ? path.join(mount[1], url.slice(mount[0].length)) : mount[1]);
  if (!file || !fs.existsSync(file) || !fs.statSync(file).isFile()) {
    response.writeHead(404);
    response.end();
    return;
  }
  response.writeHead(200, { "content-type": types[path.extname(file)] ?? "application/octet-stream" });
  fs.createReadStream(file).pipe(response);
});

function findChrome() {
  if (process.env.CHROME) return process.env.CHROME;
  const candidates = [
    "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
    "/usr/bin/google-chrome", "/usr/bin/google-chrome-stable", "/usr/bin/chromium", "/usr/bin/chromium-browser",
  ];
  const found = candidates.find((candidate) => fs.existsSync(candidate));
  if (!found) throw new Error("No Chrome found. Set CHROME to the Chrome executable.");
  return found;
}

function findFirefox() {
  if (process.env.FIREFOX) return process.env.FIREFOX;
  const candidates = ["/Applications/Firefox.app/Contents/MacOS/firefox", "/usr/bin/firefox", "/snap/bin/firefox"];
  const found = candidates.find((candidate) => fs.existsSync(candidate));
  if (!found) throw new Error("No Firefox found. Set FIREFOX to the Firefox executable.");
  return found;
}

function finish(code) {
  if (finished) return;
  finished = true;
  stopSession().finally(() => {
    browserProcess?.kill();
    server.close();
    process.exitCode = code;
  });
}

function onBrowserExit() {
  try {
    fs.rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 });
  } catch {
    // The browser's helper processes can still hold a file. The folder is in the temporary directory.
  }
  if (!finished) {
    console.log(`${label} stopped before the tests finished.`);
    finish(1);
  }
}

// Safari has no headless mode and no command line to open a page, so a WebDriver session opens it.
async function openInSafari(url) {
  const driverPort = 4444 + Math.floor(Math.random() * 1000);
  browserProcess = spawn("safaridriver", ["-p", String(driverPort)], { stdio: "ignore" });
  browserProcess.on("exit", onBrowserExit);
  const base = `http://127.0.0.1:${driverPort}`;
  let session;
  for (let attempt = 0; attempt < 50 && !session; attempt++) {
    try {
      const response = await fetch(`${base}/session`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ capabilities: { alwaysMatch: { browserName: "safari" } } }),
      });
      const answer = await response.json();
      if (!response.ok) throw new Error(JSON.stringify(answer.value));
      session = answer.value.sessionId;
    } catch (error) {
      if (attempt === 49) throw error;
      await new Promise((done) => setTimeout(done, 200));
    }
  }
  stopSession = () => fetch(`${base}/session/${session}`, { method: "DELETE" }).then(() => {}, () => {});
  const opened = await fetch(`${base}/session/${session}/url`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ url }),
  });
  if (!opened.ok) throw new Error(`safaridriver could not open the page: ${await opened.text()}`);
}

const profile = fs.mkdtempSync(path.join(os.tmpdir(), "kite-web-tests-"));
server.listen(0, "127.0.0.1", () => {
  const { port } = server.address();
  const url = `http://127.0.0.1:${port}/`;
  if (kind === "safari") {
    openInSafari(url).catch((error) => {
      console.log(`Safari did not open the page: ${error.message}`);
      finish(1);
    });
    return;
  }
  browserProcess = kind === "chrome"
    ? spawn(findChrome(), [
      "--headless=new", "--no-first-run", "--no-default-browser-check", "--disable-gpu",
      // WebReaperTest forces a collection to watch the registry free a dropped frame.
      "--js-flags=--expose-gc",
      `--user-data-dir=${profile}`, url,
    ], { stdio: "ignore" })
    : spawn(findFirefox(), ["-headless", "-no-remote", "-profile", profile, url], { stdio: "ignore" });
  browserProcess.on("exit", onBrowserExit);
});
// The worker test allows 90 seconds per strategy. Nothing here takes 15 minutes.
setTimeout(() => {
  console.log("The tests did not finish in 15 minutes.");
  finish(1);
}, 15 * 60 * 1000).unref();
