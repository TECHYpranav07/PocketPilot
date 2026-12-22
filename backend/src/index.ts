import http from "node:http";
import { createBackendApp } from "./app.js";
import { loadConfig } from "./config.js";

const config = loadConfig();
const backend = createBackendApp({ config });

const server = http.createServer(backend.app);
// Connection reuse optimization for rapid multi-step Android visual loops
server.keepAliveTimeout = 65_000;
server.headersTimeout = 66_000;

server.listen(config.port, process.env.HOST ?? "127.0.0.1", () => {
  const providerInfo = backend.router.describeStatus();
  // Safe startup log: never prints API keys, secrets, or user content
  console.log(
    JSON.stringify({
      event: "pocketpilot_backend_started",
      port: config.port,
      env: config.nodeEnv,
      reasoning_mode: providerInfo.mode,
      primary_ai: providerInfo.primaryAi,
      external_screenshots_allowed: providerInfo.externalScreenshotsAllowed,
    }),
  );
});

function shutdown(signal: string): void {
  console.log(JSON.stringify({ event: "pocketpilot_backend_stopping", signal }));
  server.close(() => {
    backend.close();
    process.exit(0);
  });
  setTimeout(() => {
    backend.close();
    process.exit(1);
  }, 5_000).unref();
}

process.on("SIGINT", () => shutdown("SIGINT"));
process.on("SIGTERM", () => shutdown("SIGTERM"));
