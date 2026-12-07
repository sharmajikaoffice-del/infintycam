# Webcam Bridge — Mobile Camera as Chrome Webcam

Kisi bhi saved mobile phone (Office/Home/Shop...) ka live camera Chrome ke
andar webcam ki tarah use karne ka poora setup.

## Architecture

```
┌─────────────┐      Supabase Auth/DB         ┌──────────────┐
│  Android app │◄──────────────────────────────►│Chrome extension│
│ (Start/Stop) │                                 │ (popup + inject)│
└──────┬───────┘                                 └───────┬────────┘
       │        Supabase Realtime (signaling: offer/answer/ICE)      │
       └───────────────────────► relay ◄──────────────────────────────┘
                     │
                     ▼ (connect hone ke baad)
        Direct WebRTC peer-to-peer video (TURN se hote hue agar
        alag networks hain — Jio 5G <-> Office Wi-Fi)
```

- **Supabase**: Auth (login), `devices` table (naam + status), Realtime
  (broadcast se signaling).
- **GitHub**: Isi code ko repo bana kar rakhein; Android Studio aur Chrome
  dono isi repo se build honge.
- **Vercel**: Is MVP ke core flow ke liye zaroori NAHI hai (sab kuch
  client-side + Supabase se ho raha hai). Agar baad me ek web dashboard
  chahiye (jaise browser se bhi devices manage karna), tab Vercel par ek
  Next.js app deploy kiya ja sakta hai — abhi ke liye skip kar sakte hain.
- **TURN server**: Supabase/Vercel ye provide nahi karte. Free tier ke liye
  [metered.ca](https://www.metered.ca/tools/openrelay/) ya Twilio Network
  Traversal Service use karein — alag internet connections (Jio 5G vs
  office Wi-Fi) ke beech bina TURN ke connect hona mushkil hota hai.

## Changelog (review ke baad fix kiya gaya)

- **Preview** ab popup ke andar nahi, ek alag chhota extension window me khulta
  hai (`chrome.windows.create`) — popup band hone se ye disconnect nahi hota,
  aur asli webcam ko touch nahi karta.
- **Device locking**: "Set as Webcam" ab ek atomic compare-and-swap PATCH
  karta hai (`status=eq.online` filter ke saath). Agar koi doosra PC usi
  second me select kar chuka ho, to claim fail ho jata hai aur user ko
  turant bataya jata hai — ek phone do PC se simultaneously use nahi ho
  sakta.
- **Android token persistence**: access token ke saath refresh token aur
  user id bhi save hote hain; app restart hone par `restoreSession()` se
  naya access token mil jata hai, Start button tab tak disabled rehta hai.
- **Heartbeat**: Android app har 20 second me `last_seen` update karta hai,
  isliye stale-cleanup (60s wala) ab galti se active phone ko offline nahi
  karega.

**Abhi bhi open hai** (environment limitation, khud test karke confirm
karna hoga):
- TURN/Supabase credentials placeholder hain — apni values daalni hongi.
- Is sandbox me Android SDK/Gradle nahi hai, isliye build khud verify nahi
  ho saka — Android Studio me pehli baar build karte waqt chhote errors
  (missing resource, version mismatch) aa sakte hain.
- Chrome ka asli OS-level camera list (jaise desktop Zoom/Teams app) me ye
  nahi dikhega — sirf website ke andar ka camera picker (Meet, Zoom web,
  Teams web) isko dikhayega.

## 1) Supabase setup

1. [supabase.com](https://supabase.com) par naya project banayein.
2. SQL Editor me `supabase/schema.sql` ki poori file run karein.
3. Project Settings → API se `Project URL` aur `anon public` key copy karein.
4. Authentication → Providers me Email/Password enabled hai, ye check kar
   lein. Authentication → Users me apna ek user bana lein (ya sign-up flow
   alag se bana sakte hain) — yahi Id/password sab jagah use hoga.
5. Realtime: `schema.sql` already `devices` table ko realtime publication
   me daal deta hai.

## 2) Chrome extension

1. `chrome-extension/config.js` kholein, `SUPABASE_URL`,
   `SUPABASE_ANON_KEY`, aur TURN server ki details bharein.
2. Chrome me `chrome://extensions` kholein → "Developer mode" ON karein →
   "Load unpacked" → `chrome-extension` folder select karein.
3. Extension icon par click karein → apne Id/password se login karein.
4. Jo devices "online" honge wahi list me dikhenge. **Preview** se check
   karein, **Set as Webcam** dabayein — fir Google Meet/Zoom web/Teams web
   kholen aur camera list me "Webcam Bridge: <naam>" select karein.

## 3) Android app

1. `android-app` folder Android Studio me kholein (File → Open).
2. `app/src/main/java/com/webcambridge/app/Config.kt` me wahi
   `SUPABASE_URL`, `SUPABASE_ANON_KEY` aur TURN details bharein jo extension
   me daali thi.
3. Gradle sync hone dein (pehli baar internet chahiye, dependencies download
   hongi — WebRTC, OkHttp).
4. Phone ko USB se connect karein ya emulator use karein, Run dabayein.
5. App khulegi → Id/password + is phone ka naam (Office/Home/Shop) bharein
   → Login.
6. Camera aur "Notification access" (DND ke liye) permission allow karein.
7. **Start** dabayein — camera ready ho jayega, DND on ho jayega, Supabase
   me status "online" ho jayega.
8. Jab PC (Chrome extension) isko select karega, video turant connect ho
   jayega aur status "in_use" dikhega.
9. **Stop** dabane par camera band, DND off, status "offline".

## Multiple phones aur multiple PCs

- Har phone par app alag se install karein, same Id/password se login
  karein, bas naam alag rakhein (Office / Home / Shop / ...).
- Jitne chahen utne PC par Chrome extension install karke same Id/password
  se login karein — sab ek hi device list dekhenge.
- Ek PC "Office" select kare aur dusra "Home" — dono independent chalte
  hain. Ek hi phone do PC ek saath "Set as Webcam" nahi kar sakte (status
  "in_use" dikhte hi doosra PC select nahi kar payega).

## Known limitations

- Ye sirf **Chrome ke andar** (website getUserMedia) kaam karta hai — OS
  level camera list (desktop Zoom/Teams app, OBS) me nahi dikhega. Uske
  liye ek virtual-camera driver wala desktop app alag se chahiye hota hai.
- Kuch websites ka strict Content-Security-Policy signaling WebSocket ko
  block kar sakta hai (bahut rare case).
- iPhone par background camera aur DND control bahut limited hai — Android
  recommend kiya gaya hai.
