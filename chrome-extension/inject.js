// ============================================================
// Ye script page ke MAIN world me chalta hai (document_start par),
// isliye isko page ke asli WebRTC/MediaDevices APIs seedhe milte hain,
// aur yahi webcam override + remote phone se WebRTC connection dono
// sambhaalta hai.
// ============================================================

(() => {
  const CFG = window.__WEBCAM_BRIDGE_CONFIG__ || {};
  const FAKE_DEVICE_ID = "webcam-bridge-virtual-camera";

  const origGetUserMedia = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
  const origEnumerateDevices = navigator.mediaDevices.enumerateDevices.bind(navigator.mediaDevices);

  let currentDevice = null;   // { id, name }
  let currentMode = null;     // 'webcam' | null  (preview ab is file me handle nahi hota)
  let connection = null;      // wbConnectToDevice() ka handle
  let remoteStream = null;    // phone se aaya hua live MediaStream
  let overrideEnabled = false;

  // ---------- WebRTC: PC side (offerer), rtc-core.js ke zariye ----------

  function connectToDevice(device) {
    disconnect(); // purana connection saaf karo
    connection = wbConnectToDevice(CFG, device.id, {
      onTrack(stream) {
        remoteStream = stream;
        if (currentMode === "webcam") overrideEnabled = true;
      },
      onStatus(status) { postStatus(status); }
    });
  }

  function disconnect() {
    overrideEnabled = false;
    remoteStream = null;
    connection?.close();
    connection = null;
  }

  function postStatus(status) {
    window.postMessage({ source: "webcam-bridge-main", type: "WB_STATUS", status }, "*");
  }

  // ---------- getUserMedia / enumerateDevices override ----------

  navigator.mediaDevices.enumerateDevices = async function () {
    const real = await origEnumerateDevices();
    if (!overrideEnabled || !currentDevice) return real;
    const fake = {
      deviceId: FAKE_DEVICE_ID,
      kind: "videoinput",
      label: `Webcam Bridge: ${currentDevice.name}`,
      groupId: "webcam-bridge",
      toJSON() { return this; }
    };
    return [fake, ...real.filter((d) => d.kind !== "videoinput")];
  };

  navigator.mediaDevices.getUserMedia = async function (constraints) {
    const wantsVideo = constraints && constraints.video;
    if (!wantsVideo || !overrideEnabled || !remoteStream) {
      return origGetUserMedia(constraints);
    }

    const out = new MediaStream();
    remoteStream.getVideoTracks().forEach((t) => out.addTrack(t.clone()));

    if (constraints.audio) {
      try {
        const audioOnly = await origGetUserMedia({ audio: constraints.audio });
        audioOnly.getAudioTracks().forEach((t) => out.addTrack(t));
      } catch (e) { /* audio na mile to bhi video de do */ }
    }
    return out;
  };

  // ---------- Isolated content script se selection sunna ----------

  window.addEventListener("message", async (event) => {
    if (event.source !== window) return;
    if (event.data?.source !== "webcam-bridge-isolated") return;
    if (event.data.type !== "WB_SELECTION") return;

    const { device, mode } = event.data;

    // Is file (page ka MAIN world) me sirf "webcam" mode handle hota hai.
    // "preview" ab alag se preview.html (extension window) me chalta hai.
    if (!device || mode !== "webcam") {
      currentDevice = null;
      currentMode = null;
      disconnect();
      return;
    }

    const changed = !currentDevice || currentDevice.id !== device.id || currentMode !== mode;
    currentDevice = device;
    currentMode = mode;

    if (changed) {
      connectToDevice(device);
    }
  });
})();
