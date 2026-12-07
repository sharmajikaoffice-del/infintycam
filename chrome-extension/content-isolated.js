// Isolated world content script: ye chrome.* APIs use kar sakta hai,
// lekin page ke JS (getUserMedia override) ko seedha chhoo nahi sakta.
// Isliye window.postMessage se MAIN world (inject.js) ko state bhejta hai.

function sendSelectionToPage() {
  chrome.storage.local.get(["selectedDevice", "mode"], (data) => {
    window.postMessage(
      {
        source: "webcam-bridge-isolated",
        type: "WB_SELECTION",
        device: data.selectedDevice || null,
        mode: data.mode || null
      },
      "*"
    );
  });
}

// Shuru me ek baar bhej do
sendSelectionToPage();

// Jab popup se selection badle, turant page ko bata do
chrome.storage.onChanged.addListener((changes, area) => {
  if (area === "local" && (changes.selectedDevice || changes.mode)) {
    sendSelectionToPage();
  }
});

// inject.js (MAIN world) se page status wapas aaye to popup ke liye store kar do
window.addEventListener("message", (event) => {
  if (event.source !== window) return;
  if (event.data?.source !== "webcam-bridge-main") return;

  if (event.data.type === "WB_STATUS") {
    chrome.storage.local.set({ lastStatus: event.data.status });
  }
});
