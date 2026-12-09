import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { App } from "./App";
import "./styles.css";
import type { Transport } from "./lib/transport";

// The device build is served from the ESP32's flash, so it keeps the system font; the cloud build
// self-hosts Mulish. __TARGET__ is a build-time constant, so this import vanishes from the device build.
if (__TARGET__ === "cloud") void import("./fonts.css");

const root = createRoot(document.getElementById("root")!);
const render = (demo?: Transport) => root.render(
  <StrictMode>
    <App demo={demo} />
  </StrictMode>,
);

// DEV ONLY: /?demo shows the UI against a fake feeder. Dropped from production builds.
const demo = import.meta.env.DEV ? new URLSearchParams(location.search).get("demo") : null;
if (import.meta.env.DEV && demo !== null) void import("./lib/demo").then((m) => render(m.demoTransport(demo === "setup")));
else render();
