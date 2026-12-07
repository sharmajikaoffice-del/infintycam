const params = new URLSearchParams(location.search);
const deviceId = params.get("id");
const deviceName = params.get("name") || "Device";

document.getElementById("title").textContent = `📷 ${deviceName}`;
const videoEl = document.getElementById("video");
const stateEl = document.getElementById("state");

const CFG = window.__WEBCAM_BRIDGE_CONFIG__;
let conn = null;

if (deviceId) {
  conn = wbConnectToDevice(CFG, deviceId, {
    onTrack(stream) {
      videoEl.srcObject = stream;
      stateEl.textContent = "Live ✅ (ye sirf preview hai, webcam nahi badla)";
    },
    onStatus(status) {
      if (status === "connecting") stateEl.textContent = "Connecting…";
      if (status === "disconnected") stateEl.textContent = "Connection toot gaya";
    }
  });
} else {
  stateEl.textContent = "Device id nahi mila";
}

window.addEventListener("beforeunload", () => conn?.close());
