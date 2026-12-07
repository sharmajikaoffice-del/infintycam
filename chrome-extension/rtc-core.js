// Shared helper: Supabase Realtime (broadcast) signaling + WebRTC offerer.
// inject.js (page ke MAIN world me) aur preview.js (extension page me)
// dono isi function ko use karte hain, taaki connection logic ek hi jagah ho.

function wbWsUrl(cfg) {
  const base = cfg.SUPABASE_URL.replace("https://", "wss://");
  return `${base}/realtime/v1/websocket?apikey=${cfg.SUPABASE_ANON_KEY}&vsn=1.0.0`;
}

function wbOpenSignaling(cfg, deviceId) {
  const topic = `realtime:device:${deviceId}`;
  let ref = 1;
  let onSignalCb = () => {};
  const ws = new WebSocket(wbWsUrl(cfg));
  let heartbeat = null;

  ws.onopen = () => {
    ws.send(JSON.stringify({
      topic, event: "phx_join",
      payload: { config: { broadcast: { self: false, ack: false } } },
      ref: ref++
    }));
    heartbeat = setInterval(() => {
      ws.send(JSON.stringify({ topic: "phoenix", event: "heartbeat", payload: {}, ref: ref++ }));
    }, 25000);
  };

  ws.onmessage = (evt) => {
    const msg = JSON.parse(evt.data);
    if (msg.event === "broadcast" && msg.payload?.event === "signal") {
      onSignalCb(msg.payload.payload);
    }
  };

  return {
    onSignal(cb) { onSignalCb = cb; },
    send(payload) {
      if (ws.readyState !== WebSocket.OPEN) return;
      ws.send(JSON.stringify({
        topic, event: "broadcast",
        payload: { type: "broadcast", event: "signal", payload },
        ref: ref++
      }));
    },
    close() { clearInterval(heartbeat); try { ws.close(); } catch (e) {} }
  };
}

/**
 * PC side offerer connection banata hai.
 * cfg: { SUPABASE_URL, SUPABASE_ANON_KEY, ICE_SERVERS }
 * callbacks: { onTrack(stream), onStatus(status) }
 * Returns { close() }
 */
function wbConnectToDevice(cfg, deviceId, callbacks) {
  const pc = new RTCPeerConnection({ iceServers: cfg.ICE_SERVERS || [] });
  pc.addTransceiver("video", { direction: "recvonly" });

  const channel = wbOpenSignaling(cfg, deviceId);

  pc.ontrack = (event) => {
    callbacks.onStatus?.("connected");
    callbacks.onTrack?.(event.streams[0]);
  };

  pc.onicecandidate = (event) => {
    if (event.candidate) channel.send({ type: "candidate", from: "pc", candidate: event.candidate });
  };

  pc.oniceconnectionstatechange = () => {
    if (pc.iceConnectionState === "failed" || pc.iceConnectionState === "disconnected") {
      callbacks.onStatus?.("disconnected");
    }
  };

  channel.onSignal(async (payload) => {
    if (payload.from !== "phone") return;
    if (payload.type === "answer") {
      await pc.setRemoteDescription(new RTCSessionDescription(payload.sdp));
    } else if (payload.type === "candidate") {
      try { await pc.addIceCandidate(payload.candidate); } catch (e) {}
    }
  });

  callbacks.onStatus?.("connecting");

  (async () => {
    const offer = await pc.createOffer();
    await pc.setLocalDescription(offer);
    setTimeout(() => channel.send({ type: "offer", from: "pc", sdp: offer }), 400);
  })();

  return {
    close() {
      pc.getReceivers().forEach((r) => r.track?.stop());
      pc.close();
      channel.close();
    }
  };
}
