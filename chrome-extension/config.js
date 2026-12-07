// ============================================================
// Yahan apni Supabase project ki details aur TURN server bharein.
// Supabase Dashboard > Project Settings > API me ye milenge.
// TURN: metered.ca (free tier) ya Twilio se milega.
// ============================================================
window.__WEBCAM_BRIDGE_CONFIG__ = {
  SUPABASE_URL: "https://aglziwhigwzvbhtosnpo.supabase.co",
  SUPABASE_ANON_KEY: "sb_publishable_8DeE9BOMMJKeUb-I8KZZZQ_KmZLA84T",
  // WebRTC ko alag networks (Jio 5G <-> Office Wi-Fi) ke beech
  // connect karne ke liye STUN + TURN zaroori hai.
  ICE_SERVERS: [
    { urls: "stun:stun.l.google.com:19302" },
    {
      urls: "turn:YOUR-TURN-HOST:80",
      username: "YOUR-TURN-USERNAME",
      credential: "YOUR-TURN-PASSWORD"
    }
  ]
};
