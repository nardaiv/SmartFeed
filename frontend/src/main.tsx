import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { App } from "./App";
import "./styles.css";

// The device build is served from the ESP32's flash, so it keeps the system font; the cloud build
// self-hosts Mulish. __TARGET__ is a build-time constant, so this import vanishes from the device build.
if (__TARGET__ === "cloud") void import("./fonts.css");

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
