# Anime Fire — تطبيق أندرويد (Kotlin + Jetpack Compose)

`com.animefire.km` · MVVM + طبقات نظيفة · Gradle Kotlin DSL · minSdk 24 · targetSdk 35

## البناء

**Android Studio:** افتح المجلد → انتظر المزامنة (ينزّل Gradle 8.9 والمكتبات) → Run أو `Build > Build APK(s)`.

**سطر الأوامر (JDK 17 + Android SDK):**
```
gradle assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
gradle assembleRelease    # app/build/outputs/apk/release/app-release.apk
gradle bundleRelease      # app/build/outputs/bundle/release/app-release.aab
```
إذا كان `local.properties` غير موجود، أنشئه بسطر واحد:
```
sdk.dir=/path/to/Android/Sdk
```

## البناء على GitHub (GitHub Actions)

السكربت جاهز في `.github/workflows/build-apk.yml` — ما تحتاج حاسوب فيه Android Studio.

1. أنشئ مستودعاً جديداً على GitHub وارفع محتويات المجلد `Anime-fire/` إلى الفرع `main` (أو `master`).
2. افتح تبويب **Actions** → **Build APK** → **Run workflow** (ويشتغل تلقائياً مع كل push أيضاً).
3. بعد ما يخلص، نزّل الملف `AnimeFire-APK` من قسم **Artifacts** في صفحة التشغيل.

- يبني `assembleRelease`، وإذا ما ضبطت مفتاح توقيع يوقّع بمفتاح التصحيح (قابل للتثبيت).
- مفتاح توقيع دائم (اختياري): أضف في **Settings → Secrets and variables → Actions**:
  `AF_KEYSTORE_B64` (ملف `.jks` بصيغة base64: `base64 -w0 release.jks`)،
  `AF_KEYSTORE_PASSWORD`، `AF_KEY_ALIAS`، `AF_KEY_PASSWORD`.
- عند عمل **Release** في GitHub يتعلّق ملف APK تلقائياً بصفحة الـ Release.

## الإعداد (اختياري)

- `AF_DB_URL`: عنوان قاعدة بيانات Firebase Realtime Database
  (`https://<project>-default-rtdb.firebaseio.com`) للإعدادات والبنرات والعناوين المضافة من لوحة الإدارة.
  يُقرأ من متغير بيئة وقت البناء، وإن لم يوجد يُبنى التطبيق بدونه.
- توقيع نسخة الإصدار: متغيرات `AF_KEYSTORE_PATH` و`AF_KEYSTORE_PASSWORD` و`AF_KEY_ALIAS` و`AF_KEY_PASSWORD`.
  بدونها تُوقَّع النسخة بمفتاح التصحيح (قابلة للتثبيت، لكن لا تُحدَّث فوق نسخة بمفتاح مختلف).
  لإنشاء مفتاح دائم مرة واحدة:
  `keytool -genkeypair -keystore release.jks -alias animefire -keyalg RSA -keysize 2048 -validity 10000`

## الأقسام

- `data/` مستودع Firebase REST + ذاكرة تخزين مؤقت على القرص + DataStore لبيانات المستخدم
- `domain/` الفرز والأقسام والمواسم والخلاصات
- `presentation/` `AppViewModel` (الإعدادات، المفضلة، السجل، التقدّم، الإشعارات)
- `ui/` شاشات Compose: الرئيسية، التصنيفات، القوائم والفلاتر، التفاصيل، الحلقات، المشاهدة (Media3)،
  المفضلة/السجل/التحميلات، النوافذ المنبثقة
- `work/` إشعارات الحلقات الجديدة عبر WorkManager

## المشغّل

- **Chromecast** (Default Media Receiver بدون تسجيل): أيقونة البث في شريط المشغّل؛ يُخفى إذا لم تتوفر خدمات Google Play.
- اختيار مسارات الصوت والترجمات المدمجة، حجم/حدود الترجمة، قفل الشاشة، ضغط مطوّل = سرعة 2x،
  أنماط العرض (ملاءمة/تكبير/تمديد)، إعادة محاولة تلقائية، بديل فك الترميز، ترويسات المتصفح،
  مخزن مؤقت أكبر، إيقاف عند فصل السمّاعات.
- **MEGA**: روابط `mega.nz/file/ID#KEY` (و`/embed/` والصيغة القديمة `#!ID!KEY`) تُشغَّل داخل التطبيق
  بفك التشفير أثناء البث (AES-CTR) مع إمكانية التقديم. بدون Chromecast أو تحميل داخلي، والمجلدات غير مدعومة.

## التحميل

- **خارجي:** تُفتح الصفحة في تطبيق تختاره (ADM / IDM أولاً ثم كل المتصفحات).
- **داخلي:** تُفتح الصفحة في متصفح داخل التطبيق، وبمجرد أن يبدأ زر التحميل في الصفحة ملفاً
  يتولّاه المحمّل الداخلي (مع الكوكيز وReferer، إيقاف مؤقت واستئناف) ويظهر في «تحميلاتي».

## الاستضافة والاستخراج

- MEGA (فك تشفير أثناء التشغيل)، Gofile، Uqload / mp4upload / Streamtape / Dood / Ok.ru /
  Google Drive / MediaFire وصفحات المشغّلات المحزومة (StreamWish / FileMoon / MixDrop ...).
- المضيفات المحمية بفحص بوت أو التي تولّد الرابط بـ JS تُفتح في متصفح التطبيق أو مدير تحميل خارجي.

## anime3rb.com

أي صفحة من anime3rb (حلقة، فيلم ... ما عدا الرئيسية وقوائم الأنواع والحساب) تُضاف كسيرفر وتُستخرج وقت
التشغيل/التحميل (`Extractors.parseAnime3rb`): روابط `/download/<uuid>?expires=..&signature=..` مع الجودة
والحجم. المشغّل يعرض كل الجودات (1080p, 1080p HEVC, 720p, 480p) مع حفظ الموضع عند التبديل، وزر «تحميل»
يعرض الجودات بالأحجام ثم التحميل الداخلي/الخارجي. الروابط تنتهي صلاحيتها خلال ساعات، لذلك يُحفظ عنوان
الصفحة فقط ويُعاد جلب الروابط عند كل تشغيل أو تحميل.

## Anime4up (animee4up.com)

`data/Anime4up.kt` — قارئ كامل للموقع:

- **البحث** (`search`) وتفاصيل الأنمي (`anime`: الاسم، القصة، التصنيفات، المعلومات، الصورة، كل الحلقات
  مع الصفحات) وأحدث الحلقات (`latest`).
- **روابط الحلقة بعد الضغط عليها**: صفحة الحلقة تحمل توكنات موقّعة فقط، والرابط الحقيقي يُطلب بـ POST
  إلى نفس الصفحة مع `?a4sl_media=1` والجسم `ep` و`kind` و`id`:
  - `kind=watch` → JSON فيه `play` (رابط المشغّل) و`embed`
  - `kind=download` → تحويل 303 والـ `Location` هو رابط التحميل
- **الدمج مع التطبيق:** عند فتح حلقة (`WatchScreen`) يُبحث عن الأنمي بالاسم (بما فيه الأسماء البديلة من
  anime3rb)، ثم عن رقم الحلقة، ثم تُجلب سيرفرات المشاهدة وتُضاف لقائمة السيرفرات (الأفضل جودة أولاً،
  وما يُشغَّل داخل التطبيق قبل الذي يُفتح في المتصفح). ونافذة التحميل (`DownloadSheet`) تجلب روابط
  التحميل لنفس الحلقة وتعرض الجودة واسم السيرفر لكل رابط.
- السيرفرات المدعومة داخل التطبيق (MEGA / mp4upload ...) تُشغَّل مباشرة، والباقي يُفتح في المتصفح.

## المصادر

- `SiteSources.find(titles, episode)` يشغّل WitAnime وAnime4up بالتوازي ويُخزّن النتيجة 10 دقائق.
- `Anime4up.linksFor(titles, episode)` يُرجع `Links(watch, downloads)` جاهزين للاستخدام.
