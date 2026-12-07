// Background service worker: popup aur content scripts ke beech bas
// "selected device" aur "mode" (preview / webcam) ka state rakhta hai.
// Asli WebRTC/signaling kaam inject.js (page ke MAIN world) me hota hai,
// isliye yahan heavy logic nahi hai.

chrome.runtime.onInstalled.addListener(() => {
  chrome.storage.local.set({
    selectedDevice: null, // { id, name }
    mode: null            // 'preview' | 'webcam' | null
  });
});

// Popup se aane wale messages ko sab active tabs tak relay karna,
// taaki har tab ka inject.js state update kar le.
chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (msg?.type === "WB_SET_SELECTION") {
    chrome.storage.local.set({
      selectedDevice: msg.device || null,
      mode: msg.mode || null
    });
    sendResponse({ ok: true });
  }
  return true;
});
