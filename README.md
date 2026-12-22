<div align="center">

<img src="assets/poster.png" alt="Album – معرض صورك.. أسرع وأقوى" width="100%">

<br>

# Album

**A fast, powerful and beautiful gallery for Android**<br>
**معرض صور وفيديو سريع وقوي وأنيق للأندرويد**

<br>

![Android](https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white&style=for-the-badge)
![Kotlin](https://img.shields.io/badge/Kotlin-100%25-7F52FF?logo=kotlin&logoColor=white&style=for-the-badge)
![Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white&style=for-the-badge)
![Media3](https://img.shields.io/badge/Media3-ExoPlayer-FF8A3D?style=for-the-badge)

[**English**](#english) &nbsp;•&nbsp; [**العربية**](#العربية) &nbsp;•&nbsp; [**⬇ Download · تحميل**](../../releases/latest)

</div>

---

<a id="english"></a>

## English

**Album** is a gallery app built for speed. It keeps your photos and videos in one place, opens them with fluid animations,
and comes with a full **photo editor** and **video editor** built right in. Everything stays on your phone: no account,
no ads and no analytics.

### Why Album

| | |
|---|---|
| ⚡ **Preloaded thumbnails** | Thumbnails are prepared in the background, even while the app is closed, and are kept in a persistent cache. Opening the app never starts from scratch. |
| 🚀 **Exceptional speed** | Smooth scrolling through thousands of photos and videos, with a fast-scroll handle that shows the date as you drag. |
| 🎞 **Fluid navigation** | Photos and videos open and close with a shared-element animation, and pinching changes the grid with animated thumbnails. |
| ✂ **Built-in editors** | Edit photos with filters, crop, drawing and text. Edit videos with trim, effects, speed and sound controls. |

### Features

#### 🖼 Browse and organize
- Tabs for **All**, **Videos**, **Folders** and **Favorites**.
- Group by **day, month or year**, sort newest / oldest / by folder.
- **Group and filter photos by place**, using the location stored in each photo.
- **Pinch in / out** to change the number of columns, with animated thumbnails.
- Folder badges show whether a folder lives on the **phone** or the **memory card**.
- Long-press to select: selected items show **numbers**, drag to select many. Long-press a folder to **move, copy, rename or delete** whole folders from a bottom action bar.
- **Trash** with restore, delete forever and "empty trash". Items are deleted automatically after 30 days.

#### 📂 Move and copy anywhere
- Move or copy to **any folder on the phone or the memory card**, create new folders on the way, with progress and original dates kept.

#### 👁 Media viewer
- Opens clean: **only the picture or video**. One tap brings the controls back.
- Pinch zoom, smooth **double-tap zoom**, and **two-finger rotation** that is saved automatically.
- Swipe up for **details**: phone, camera settings, lens, location (opens the map), resolution, size and folder.
- After deleting, the **next item** is shown automatically.
- Front-camera **mirrored photos** are displayed exactly like the camera preview.
- *More* menu: rename, copy / move, open with, set as, show on map, copy to clipboard.

#### 🎬 Video player
- Plays **inside the viewer**: seek bar, ±10 s, playback speed, touch lock, screen rotation and screenshot.
- Swipe on the left side for **brightness**, on the right side for **volume**, and swipe down in the middle to **close**.

#### 🎨 Photo editor
- **Filters** with live previews, brightness / contrast / saturation, drawing, text, crop with ratios (free, 1:1, 4:3, 3:4, 16:9, 9:16), rotate, flip and undo.
- Saves an edited **copy**, or hands the photo to any other editor app installed on your phone.

#### 🎞 Video editor
- **Trim**, rotate, mirror, crop and mute.
- Filters (Mono, Noir, Sepia, Vivid, Warm, Cool, Faded, Vintage, Dramatic), color adjustments, fade in / out and playback speed.
- Sound: **volume boost** and **noise reduction**.
- Saves a **new video**, or opens other video editors on your phone.

#### 🌍 Design
- **Material 3** with **Material You** dynamic colors and a themed app icon.
- **Arabic** and **English**, with full right-to-left support.
- A welcome screen explains the permissions the first time you open the app.

### Permissions

| Permission | Why | Required |
|---|---|---|
| Photos and videos | Show the media stored on your phone | Yes |
| Photo locations | Read where a photo was taken to group by place | Optional |
| All files access | Move, copy, rename and rotate in any folder, including the memory card | Optional |

### Tech stack
Kotlin · Jetpack Compose · Material 3 · Media3 (ExoPlayer, Transformer) · Coil · WorkManager · DataStore · `minSdk 30` / `targetSdk 35`.

### Build

```bash
./gradlew assembleRelease      # app/build/outputs/apk/release  (single APK)
```

### CI / CD (GitHub Actions)
`.github/workflows/android.yml` builds **one signed release APK** on every push and publishes it to the rolling **latest** release
(or to a tagged release for tags like `v1.0.0`).

- The APK is always signed with the same key (`app/album-release.jks`, committed on purpose) and `versionCode` grows with every run, so every new APK installs **directly over the previous one** as an update, with no uninstall.
- *Optional:* use your own private key with the repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`. Create the base64 value with `base64 -w0 release.jks`. Changing the signing key later forces a one-time uninstall.

---

<a id="العربية"></a>

<div dir="rtl" align="right">

## العربية

**Album** تطبيق معرض صور وفيديو مبني على السرعة. يجمع صورك وفيديوهاتك في مكان واحد، ويفتحها بحركات سلسة،
وفيه **محرر صور** و**محرر فيديو** كاملين داخل التطبيق. كل شيء يبقى على هاتفك: بدون حساب، وبدون إعلانات، وبدون أي أدوات تتبع.

### لماذا Album

| | |
|---|---|
| ⚡ **تحميل مسبق للصور** | تُجهَّز الصور المصغّرة في الخلفية حتى والتطبيق مغلق، وتُحفظ في ذاكرة دائمة، فلا يبدأ التطبيق من الصفر في كل مرة. |
| 🚀 **سرعة وأداء استثنائي** | تمرير سلس بين آلاف الصور والفيديوهات، مع مقبض تمرير سريع يعرض التاريخ أثناء السحب. |
| 🎞 **تنقل سلس بين الشاشات** | فتح الصور والفيديوهات وإغلاقها بحركة انتقال متصلة، وتغيير عدد الأعمدة بالقرص مع حركة للصور المصغّرة. |
| ✂ **محررات مدمجة** | عدّل الصور بالفلاتر والقص والرسم والنص، وحرّر الفيديو بالقص والمؤثرات والسرعة والتحكم في الصوت. |

### المميزات

#### 🖼 التصفح والتنظيم
- تبويبات **الكل** و**الفيديوهات** و**المجلدات** و**المفضلة**.
- التجميع حسب **اليوم أو الشهر أو السنة**، والترتيب من الأحدث أو الأقدم أو حسب المجلد.
- **تجميع الصور وتصفيتها حسب المكان** باستخدام الموقع المحفوظ في كل صورة.
- **القرص بإصبعين للداخل والخارج** لتغيير عدد الأعمدة مع حركة للصور المصغّرة.
- أيقونة صغيرة على كل مجلد توضح هل هو على **ذاكرة الهاتف** أم **كارت الذاكرة**.
- الضغط المطوّل للتحديد: العناصر المحددة تظهر عليها **أرقام**، والسحب يحدد عدة عناصر. والضغط المطوّل على مجلد يفتح شريطاً سفلياً لـ **نقل المجلد ونسخه وإعادة تسميته وحذفه**.
- **سلة محذوفات** مع الاستعادة والحذف النهائي وتفريغ السلة، وتُحذف العناصر تلقائياً بعد 30 يوماً.

#### 📂 نقل ونسخ إلى أي مجلد
- انقل أو انسخ إلى **أي مجلد على الهاتف أو كارت الذاكرة**، وأنشئ مجلدات جديدة أثناء الاختيار، مع شريط تقدم والحفاظ على التواريخ الأصلية.

#### 👁 عارض الوسائط
- يفتح نظيفاً: **الصورة أو الفيديو فقط**، ونقرة واحدة تُظهر الأزرار والمعلومات.
- تكبير بالقرص، و**تكبير سلس بالنقر المزدوج**، و**تدوير بإصبعين** يُحفظ تلقائياً.
- اسحب لأعلى لعرض **التفاصيل**: الهاتف وإعدادات الكاميرا والعدسة والموقع (يفتح الخريطة) والأبعاد والحجم والمجلد.
- بعد الحذف تظهر **الصورة التالية** تلقائياً.
- صور الكاميرا الأمامية **المعكوسة** تظهر تماماً كما في معاينة الكاميرا.
- قائمة *المزيد*: إعادة التسمية، النقل والنسخ، الفتح بتطبيق آخر، الضبط كخلفية، العرض على الخريطة، النسخ إلى الحافظة.

#### 🎬 مشغل الفيديو
- يعمل **داخل نافذة العارض**: شريط تقدم، تقديم وتأخير 10 ثوانٍ، سرعة التشغيل، قفل اللمس، تدوير الشاشة والتقاط صورة من الفيديو.
- السحب على الجانب الأيسر للتحكم في **السطوع**، وعلى الأيمن في **الصوت**، والسحب لأسفل في المنتصف **للإغلاق**.

#### 🎨 محرر الصور
- **فلاتر** بمعاينة مباشرة، وضبط السطوع والتباين والتشبع، والرسم، والكتابة، والقص بنسب جاهزة (حر، 1:1، 4:3، 3:4، 16:9، 9:16)، والتدوير والقلب والتراجع.
- يحفظ **نسخة** معدلة، أو يمرر الصورة إلى أي تطبيق تعديل آخر مثبت على هاتفك.

#### 🎞 محرر الفيديو
- **القص**، والتدوير، والعكس، وقص الإطار، وكتم الصوت.
- فلاتر (أحادي، نوار، سيبيا، حيوي، دافئ، بارد، باهت، قديم، درامي)، وضبط الألوان، والظهور والاختفاء التدريجي، وسرعة التشغيل.
- الصوت: **رفع مستوى الصوت** و**تقليل الضوضاء**.
- يحفظ **فيديو جديداً**، أو يفتح تطبيقات تحرير الفيديو الأخرى على هاتفك.

#### 🌍 التصميم
- **Material 3** مع ألوان **Material You** الديناميكية وأيقونة متوافقة مع ثيم الهاتف.
- يدعم **العربية** و**الإنجليزية** مع اتجاه الكتابة من اليمين لليسار.
- شاشة ترحيب تشرح الأذونات عند أول تشغيل.

### الأذونات

| الإذن | السبب | مطلوب |
|---|---|---|
| الصور والفيديوهات | عرض الوسائط الموجودة على هاتفك | نعم |
| مواقع الصور | قراءة مكان التقاط الصورة لتجميعها حسب المكان | اختياري |
| الوصول إلى كل الملفات | النقل والنسخ وإعادة التسمية والتدوير في أي مجلد، بما فيه كارت الذاكرة | اختياري |

### التقنيات
Kotlin · Jetpack Compose · Material 3 · Media3 (ExoPlayer وTransformer) · Coil · WorkManager · DataStore · الحد الأدنى `minSdk 30` والهدف `targetSdk 35`.

### البناء

```bash
./gradlew assembleRelease      # app/build/outputs/apk/release  (ملف APK واحد)
```

### التكامل المستمر (GitHub Actions)
الملف `.github/workflows/android.yml` يبني **ملف APK واحداً موقّعاً** مع كل رفع للكود وينشره في إصدار **latest** المتجدد
(أو في إصدار مسمّى عند استخدام وسم مثل `v1.0.0`).

- يُوقَّع الملف دائماً بنفس المفتاح (`app/album-release.jks` المرفوع عمداً) ويزيد `versionCode` مع كل بناء، فيتثبّت كل إصدار جديد **فوق السابق** كتحديث بدون حذف التطبيق.
- *اختياري:* استخدم مفتاحك الخاص عبر أسرار المستودع `KEYSTORE_BASE64` و`KEYSTORE_PASSWORD` و`KEY_ALIAS` و`KEY_PASSWORD`. ولإنشاء قيمة base64 استخدم `base64 -w0 release.jks`. تغيير مفتاح التوقيع لاحقاً يتطلب حذف التطبيق مرة واحدة.

</div>

---

<div align="center">

**Designed and developed by Ahmed Abd El-Aziz**<br>
**تصميم وتطوير Ahmed Abd El-Aziz**

**Made in Egypt 🇪🇬❤️**

</div>
