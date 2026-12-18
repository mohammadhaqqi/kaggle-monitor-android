# Kaggle Monitor لأندرويد: التثبيت لاسلكياً عبر adb

الملف الجاهز: `KaggleMonitor.apk` (في هذا المجلد). تُبنى النسخة الجديدة بتشغيل `build_apk.ps1`.

## 1) على الهاتف (أندرويد 11 أو أحدث)
1. Settings ← About phone ← اضغط **Build number** سبع مرات لتفعيل خيارات المطور.
2. Settings ← System ← **Developer options** ← فعّل **Wireless debugging** (والهاتف والكمبيوتر على نفس شبكة Wi-Fi).
3. اضغط على **Wireless debugging** نفسه (ليس المفتاح فقط). ستجد:
   - **IP address & Port** للاتصال، مثل `192.168.0.50:37123`.
   - **Pair device with pairing code**: يعطيك `IP:المنفذ` خاصاً بالاقتران ورمزاً من 6 أرقام. تنتهي صلاحيته بسرعة.

## 2) الاقتران ثم التثبيت (على الكمبيوتر، PowerShell)
```powershell
$adb = "E:\android_toolchain\sdk\platform-tools\adb.exe"
& $adb pair 192.168.0.50:41234        # منفذ الاقتران، ثم اكتب الرمز المكوّن من 6 أرقام
& $adb connect 192.168.0.50:37123     # المنفذ الرئيسي (يتغير في كل مرة تفعّل فيها Wireless debugging)
& $adb install -r C:\Users\LENOVO\Documents\kaggle-monitor\android-app\KaggleMonitor.apk
```
الاقتران مرة واحدة فقط. بعدها يكفي `connect` (والمنفذ الرئيسي قد يتغير).

## 3) أول تشغيل
1. افتح **Kaggle Monitor** واسمح بالإشعارات.
2. 👤 ← **Add or replace a token**: ولّد التوكن من kaggle.com على هاتفك (Settings ← API ← Generate New Token)
   والصقه. يُفحص مع Kaggle أولاً ثم يُحفظ مشفّراً بمفتاح لا يخرج من الهاتف.
3. ضع ☑ على الحسابات التي تريد فحصها. ⚙ الإعدادات: كل كم دقيقة (5 افتراضياً)، والفاصل بين الحسابات.

## 4) ليستمر الفحص والشاشة مطفأة
- التطبيق يشغّل **خدمة في الخلفية** (إشعار دائم صغير). هذا ما يسمح بفحص كل 5 دقائق بالضبط.
- ⚙ ← **Allow in background (battery)** ← اسمح. بدونه قد توقف بعض الهواتف (Xiaomi وHuawei وSamsung
  وغيرها) التطبيق بعد فترة. وإذا بقي يتوقف: افتح إعدادات البطارية للتطبيق وأزل أي تقييد.
- **Keep the phone awake for exact timing** يبقي المعالج مستيقظاً لتبقى المواعيد دقيقة (يستهلك بطارية أكثر).
  أوقفه إذا فضّلت بطارية أطول مع احتمال تأخر الفحص قليلاً.
- بعد إعادة تشغيل الهاتف: فعّل **Start again after the phone restarts**.

## الألوان
أخضر **▶ RUN** · برتقالي **⏸ QUEUE** (لا يُحسب running) · أزرق **✓ DONE** · أحمر **✕ ERROR / ■ STOP**.
علامتا DONE وSTOP تبقيان حتى تضغط الحساب. notebook في الـ queue أكثر من 24 ساعة يُتجاهل.
