const CFG = window.__WEBCAM_BRIDGE_CONFIG__;
const REST = `${CFG.SUPABASE_URL}/rest/v1`;
const AUTH = `${CFG.SUPABASE_URL}/auth/v1`;

const el = (id) => document.getElementById(id);
let session = null;
let pollTimer = null;
let pcId = null; // is PC/browser-profile ki apni unique id — locking ke liye

// ---------- Boot ----------
chrome.storage.local.get(["wb_session", "wb_pc_id"], ({ wb_session, wb_pc_id }) => {
  pcId = wb_pc_id || crypto.randomUUID();
  if (!wb_pc_id) chrome.storage.local.set({ wb_pc_id: pcId });

  if (wb_session) {
    session = wb_session;
    showDevices();
  }
});

el("login-btn").addEventListener("click", login);

async function login() {
  el("error").textContent = "";
  const email = el("email").value.trim();
  const password = el("password").value;
  try {
    const res = await fetch(`${AUTH}/token?grant_type=password`, {
      method: "POST",
      headers: { "Content-Type": "application/json", apikey: CFG.SUPABASE_ANON_KEY },
      body: JSON.stringify({ email, password })
    });
    const data = await res.json();
    if (!res.ok) throw new Error(data.error_description || data.msg || "Login fail ho gaya");

    session = { access_token: data.access_token, user_id: data.user.id };
    chrome.storage.local.set({ wb_session: session });
    showDevices();
  } catch (e) {
    el("error").textContent = e.message;
  }
}

el("logout").addEventListener("click", async () => {
  await releaseCurrentSelection();
  chrome.storage.local.remove(["wb_session"]);
  clearInterval(pollTimer);
  session = null;
  el("login-view").style.display = "block";
  el("devices-view").style.display = "none";
});

function showDevices() {
  el("login-view").style.display = "none";
  el("devices-view").style.display = "block";
  loadDevices();
  pollTimer = setInterval(loadDevices, 4000);
}

// ---------- Device list ----------
async function loadDevices() {
  const res = await fetch(
    `${REST}/devices?select=id,name,status,in_use_by&order=name.asc`,
    { headers: authHeaders() }
  );
  if (res.status === 401) { // token expire ho gaya
    chrome.storage.local.remove(["wb_session"]);
    location.reload();
    return;
  }
  const devices = await res.json();
  renderDevices(devices);
}

function authHeaders(extra = {}) {
  return {
    apikey: CFG.SUPABASE_ANON_KEY,
    Authorization: `Bearer ${session.access_token}`,
    ...extra
  };
}

chrome.storage.local.get(["selectedDevice", "mode"], (d) => {
  window.__wb_current = { id: d.selectedDevice?.id, mode: d.mode };
});

function renderDevices(devices) {
  const cur = window.__wb_current || {};
  const list = el("devices-list");
  if (!devices.length) {
    list.innerHTML = `<p style="font-size:12px;color:#999;">Koi device save nahi hai. Mobile app me login karke Start dabayein.</p>`;
    return;
  }

  list.innerHTML = devices.map((d) => {
    const isSelectedHere = cur.id === d.id && cur.mode === "webcam";
    const lockedByMe = d.in_use_by === pcId;
    const lockedByOther = d.status === "in_use" && !lockedByMe;
    const statusClass = d.status === "online" ? "online" : d.status === "in_use" ? "in_use" : "offline";
    const previewDisabled = d.status === "offline";
    const webcamDisabled = d.status === "offline" || lockedByOther;

    let statusLabel = d.status;
    if (lockedByOther) statusLabel = "in use (dusre PC par)";

    return `
      <div class="device" data-id="${d.id}" data-name="${d.name}">
        <div class="device-row">
          <span><span class="dot ${statusClass}"></span>${d.name}</span>
          <span style="font-size:11px;color:#999;">${statusLabel}</span>
        </div>
        <div class="btn-row">
          <button class="secondary" data-action="preview" ${previewDisabled ? "disabled" : ""}>👁 Preview</button>
          <button data-action="webcam" ${webcamDisabled ? "disabled" : ""}>
            ${isSelectedHere ? "✓ Webcam" : "Set as Webcam"}
          </button>
        </div>
        ${isSelectedHere ? `<button class="danger" data-action="stop">Stop</button>` : ""}
      </div>`;
  }).join("");

  list.querySelectorAll("button[data-action]").forEach((btn) => {
    btn.addEventListener("click", (e) => {
      const card = e.target.closest(".device");
      const device = { id: card.dataset.id, name: card.dataset.name };
      const action = btn.dataset.action;

      if (action === "preview") {
        openPreviewWindow(device);
      } else if (action === "stop") {
        stopWebcam(device);
      } else if (action === "webcam") {
        setAsWebcam(device);
      }
    });
  });
}

// ---------- Preview — alag chhota window, popup band hone par bhi chalta rehta hai ----------
function openPreviewWindow(device) {
  const url = chrome.runtime.getURL(
    `preview.html?id=${encodeURIComponent(device.id)}&name=${encodeURIComponent(device.name)}`
  );
  chrome.windows.create({ url, type: "popup", width: 340, height: 300 });
}

// ---------- Set as Webcam — atomic claim (compare-and-swap) ----------
async function setAsWebcam(device) {
  // Purani selection (agar koi aur device thi) release karo
  await releaseCurrentSelection();

  // Sirf tabhi claim karo jab device abhi "online" ho (not already in_use)
  const claimRes = await fetch(
    `${REST}/devices?id=eq.${device.id}&status=eq.online`,
    {
      method: "PATCH",
      headers: authHeaders({
        "Content-Type": "application/json",
        Prefer: "return=representation"
      }),
      body: JSON.stringify({ status: "in_use", in_use_by: pcId })
    }
  );
  const claimed = await claimRes.json();

  if (!claimRes.ok || claimed.length === 0) {
    alert("Ye phone abhi dusre PC se use ho raha hai, ya offline ho gaya.");
    loadDevices();
    return;
  }

  window.__wb_current = { id: device.id, mode: "webcam" };
  chrome.runtime.sendMessage({ type: "WB_SET_SELECTION", device, mode: "webcam" }, () => loadDevices());
}

async function stopWebcam(device) {
  await releaseCurrentSelection();
  loadDevices();
}

async function releaseCurrentSelection() {
  const cur = window.__wb_current;
  window.__wb_current = { id: null, mode: null };
  chrome.runtime.sendMessage({ type: "WB_SET_SELECTION", device: null, mode: null });

  if (!cur?.id || !session) return;
  // Sirf apna hi claim release karo (in_use_by=eq.<pcId>), taaki kisi aur
  // PC ka active claim galti se na hat jaye.
  await fetch(`${REST}/devices?id=eq.${cur.id}&in_use_by=eq.${pcId}`, {
    method: "PATCH",
    headers: authHeaders({ "Content-Type": "application/json" }),
    body: JSON.stringify({ status: "online", in_use_by: null })
  }).catch(() => {});
}
