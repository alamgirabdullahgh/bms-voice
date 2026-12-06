# BMS – notes
অ্যাপের নাম সবসময় বড় হাতের **BMS** (applicationId `com.alamgir.bmsclearvoice` অপরিবর্তিত, নাহলে আগের ইনস্টলের ওপর আপডেট হবে না)।
Native Android (Kotlin, no dependencies). Audio engine: app/src/main/java/com/alamgir/bmsclearvoice/AudioEngine.kt.

## আপডেট ও সাইনিং (daily-ruqyah থেকে হুবহু কপি; বাধ্যতামূলক, ভাঙা যাবে না)
- **সাইনিং:** কী ও পাসওয়ার্ড রিপোতে নেই, GitHub Secrets-এ আছে (`KEYSTORE_B64`, `KS_PASS`, `KEY_ALIAS`, `KEY_PASS`); বিল্ডের সময় workflow কী নামিয়ে নেয়। `app/build.gradle.kts`-এর `signingConfigs.fixed` সবসময় থাকবে (debug ও release দুটোই এই কী দিয়ে সই)। কী বদলালে বা সাইনিং সরালে ইনস্টল করা অ্যাপে আপডেট বসবে না।
- **সংস্করণ:** `versionCode = 100 + GITHUB_RUN_NUMBER`, `versionName = 1.0.<run>`; রিলিজ ট্যাগ `v1.0.<run>`, ফাইল `BMS.apk` (`.github/workflows/build.yml`)। অ্যাপের আপডেটার ট্যাগের শেষ সংখ্যা + `BgUpdater.BASE`(100) দিয়ে নতুন সংস্করণ চেনে, তাই এই নিয়ম বদলাবে না।
- **আপডেট কোড** (`app/src/main/java/.../`): `BgUpdater` (~১০ মিনিট পরপর ব্যাকগ্রাউন্ড খোঁজা, নীরব ইনস্টল Android 12+, না পারলে নোটিফিকেশন, আপডেটের পর অ্যাপ নিজে খোলে), `UpdateJobService`, `UpdateService` (ফোরগ্রাউন্ড ডাউনলোড), `UpdateResultReceiver`, `BootReceiver`, `ApkShareProvider`; `MainActivity`-তে Update/Allow update বোতাম, প্রগ্রেস ও Share app।
- রিপো নাম বদলালে `BgUpdater.REPO` ঠিক করতে হবে।

## কাজের নিয়ম (মালিকের নির্দেশ)
- নির্দেশনা এখানে স্পষ্ট থাকলে সরাসরি কাজ; অবস্থা বর্ণনা বা লম্বা ব্যাখ্যা নয়। উত্তর ছোট। যতটুকু কাজ ততটুকু পুরো করো, যেন আবার করতে না হয়।
- নতুন ওয়ার্কস্পেসে: `GH_TOKEN=... tools/handoff/start.sh`, প্রতিটি ধাপ শেষে `tools/handoff/log.sh "<কাজ>" <done|doing|todo|blocked> "<অবস্থা>"`, শেষে যাচাই করে main-এ পুশ।
- টোকেন/পাসওয়ার্ড কোনো ফাইল, কমিট, লগ বা remote URL-এ লিখবে না।
