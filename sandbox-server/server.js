import crypto from "node:crypto";
import { execFile } from "node:child_process";
import express from "express";

const app = express();
app.use(express.json({ limit: "64kb" }));

const PORT = Number(process.env.PORT || 8080);
const AUTH_TOKEN = process.env.SANDBOX_AUTH_TOKEN || "";

const RUNTIMES = {
  python: { image: "python:3.12-alpine", cmd: (code) => ["python3", "-c", code] },
  javascript: { image: "node:20-alpine", cmd: (code) => ["node", "-e", code] },
  ruby: { image: "ruby:3.3-alpine", cmd: (code) => ["ruby", "-e", code] },
  php: { image: "php:8.3-cli-alpine", cmd: (code) => ["php", "-r", code] }
};

function verifyBearer(req) {
  if (!AUTH_TOKEN) return false;
  const header = req.headers.authorization || "";
  if (!header.startsWith("Bearer ")) return false;
  const provided = Buffer.from(header.slice(7));
  const expected = Buffer.from(AUTH_TOKEN);
  return provided.length === expected.length && crypto.timingSafeEqual(provided, expected);
}

app.get("/health", (_req, res) => {
  res.json({ ok: true, languages: Object.keys(RUNTIMES) });
});

app.post("/execute", (req, res) => {
  if (!verifyBearer(req)) {
    return res.status(401).json({ error: "Unauthorized" });
  }

  const { language, code, testCode = "", timeoutMs = 5000 } = req.body || {};
  const runtime = RUNTIMES[String(language || "").toLowerCase()];
  if (!runtime) {
    return res.status(400).json({ error: `Unsupported language: ${language}` });
  }
  if (typeof code !== "string" || !code.trim() || code.length > 32768) {
    return res.status(400).json({ error: "Code must be a non-empty string <= 32768 chars." });
  }
  if (typeof testCode !== "string" || testCode.length > 16384) {
    return res.status(400).json({ error: "testCode must be a string <= 16384 chars." });
  }

  const combinedSource = testCode.trim() ? `${code}\n\n${testCode.trim()}` : code;
  const hasTests = Boolean(testCode.trim());
  const safeTimeout = Math.min(Math.max(Number(timeoutMs) || 5000, 500), 10000);
  const start = Date.now();
  const containerName = `alpha-sbx-${crypto.randomUUID()}`;

  const dockerArgs = [
    "run", "--rm",
    "--name", containerName,
    "--network=none",
    "--read-only",
    "--tmpfs", "/tmp:rw,noexec,nosuid,size=32m",
    "--cpus=0.5",
    "--memory=128m",
    "--pids-limit=64",
    "--cap-drop=ALL",
    "--security-opt=no-new-privileges",
    "--user", "65534:65534",
    runtime.image,
    ...runtime.cmd(combinedSource)
  ];

  execFile("docker", dockerArgs, { timeout: safeTimeout, maxBuffer: 256 * 1024 }, (err, stdout, stderr) => {
    const durationMs = Date.now() - start;
    if (err && err.killed) {
      execFile("docker", ["rm", "-f", containerName], () => {});
      return res.json({
        stdout: stdout || "",
        stderr: "Execution timed out.",
        exitCode: 124,
        timedOut: true,
        durationMs,
        hasTests,
        testsPassed: false
      });
    }
    const exitCode = typeof err?.code === "number" ? err.code : 0;
    return res.json({
      stdout: stdout || "",
      stderr: stderr || (err && !exitCode ? err.message : ""),
      exitCode,
      timedOut: false,
      durationMs,
      hasTests,
      testsPassed: hasTests ? exitCode === 0 : null
    });
  });
});

app.listen(PORT, () => {
  console.log(`Alpha AI isolated sandbox listening on :${PORT}`);
});
