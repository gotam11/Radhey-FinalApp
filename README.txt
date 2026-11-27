RADHEY ANDROID v3  -  APK kaise banaye (bina Android Studio)
=============================================================
1) github.com par free account -> New repository (naam: radhey) -> "uploading an existing file".
2) Is folder ki SAARI files/folders upload karo (.github folder zaroor, wo hidden hota hai).
   Easy tarika: zip extract karo, poora andar ka content drag-drop karo.
3) Repo ke "Actions" tab me "Build APK" chalega (3-6 min). Green tick aane par us run ko kholo.
4) Neeche "Artifacts" me Radhey-APK download karo -> zip extract -> app-debug.apk.
5) Phone me APK install karo ("Install unknown apps" allow).
6) Radhey kholo -> ACCESSIBILITY SETTINGS -> "Radhey Clicker" ON.
   Android 13+ me toggle grey ho to: APP INFO -> upar 3 dot -> "Allow restricted settings" -> phir ON.
7) Panel khud aa jayega. + MAIN -> target par TAP -> panel ko ON -> chip dabao.

Android Studio se bhi khul jata hai (Open -> is folder ko chuno), Gradle 8.7 + JDK 17 chahiye.

V3 - SPEED (TOTAL TIME) - kya badla
  - Speed slider ab "total time" hai: 0.1ms se 1 minute tak (ek hi slider, log scale). Baaki panel pehle jaisa.
  - Group ke saare targets (main + subs) is total time me barabar failkar click hote hain.
    Pehla target 0 par, aakhri target total time par.
        12s, 4 targets  ->  A: 0s,  a1: 4s,  a2: 8s,  a3: 12s
        1 min, 4 targets -> 0s, 20s, 40s, 60s
        0.1ms           ->  saare targets ek saath (ek hi multi-stroke gesture me)
  - Lambe run ko beech me rokna ho to panel ka ON/OFF button OFF kar do.
  - Android ki limit: exact timing ms me hoti hai (0.1ms = "sab ek saath"), aur ek gesture me device ke hisaab se
    max ~10 targets jate hain; usse zyada ho to agla batch pehle ke complete hone ke turant baad chalta hai.
  - Purani saved speed (v2 ki "gap") naye "total time" se alag cheez hai, isliye default 60ms se shuru hoga - ek baar slider set kar do.

V5 - EXPIRY DATE (APK ke andar baked) + HIDDEN ADMIN
  KAISE BANAYE (user ko bhejne wali APK):
    1) app/src/main/java/com/radhey/clicker/LicenseConfig.kt kholo -> EXPIRY_DATE badlo (yyyy-MM-dd), e.g. "2027-05-24".
    2) GitHub me wo file save/commit karo -> Actions me APK build hoti hai -> download -> WhatsApp par bhejo.
    3) Koi bhi us APK ko kisi bhi phone par install kare: wahi date lagegi. Date ke baad sab band + message
       (Gotam Kumar / Sortcore Technology IT Company / www.sortcore.in / +91 9478903677).
    4) Renew ke liye: date badlo -> nayi APK build -> bhejo. (GitHub har baar naye key se APK sign karta hai, isliye
       purani APK pehle uninstall karke nayi install karni padegi.)
  HIDDEN ADMIN (sirf aapke phone ke liye):
    - Main screen ki chhoti grey line "Real tap clicker + floating panel" par 10 baar jaldi-jaldi tap -> password
      -> "Set life time" (Minutes/Hours/Days/Years) -> SET.
    - Ye time SIRF usi phone par baked date ki jagah leta hai. Dusre phones par asar nahi padta.
    - Expire ke baad bhi wahi grey line se naya time set ho jata hai.
  Phone ki clock peeche karne par bhi lock rehta hai. App me bacha hua time kahin nahi dikhta.
