// Run by browser.mjs for bundlers.py: opens the page that each bundler built and reads what it decoded.
for (const { name, url, expected } of globalThis.__karma__.config.pages) {
  it(`${name} serves the page`, async () => {
    const frame = document.createElement("iframe");
    frame.src = url;
    document.body.append(frame);
    let line = "loading";
    for (let tries = 0; tries < 600 && line === "loading"; tries++) {
      await new Promise((done) => setTimeout(done, 100));
      line = frame.contentDocument?.getElementById("result")?.textContent ?? "loading";
    }
    console.log(line);
    if (line !== expected) throw new Error(`the page says "${line}", not "${expected}"`);
  });
}
