# Shizuku — الشاشة التانية

## ليه Shizuku
صلاحية ADB بتسمح للبرنامج ينفّذ أوامر النظام بصلاحية `shell` (uid 2000). من غير Shizuku
إحنا محبوسين في اللي تطبيق عادي يقدر يعمله (Accessibility + الإشعارات).

## اللي اتاخد من المكتبة
مكتبة Shizuku الرسمية، ترخيصها **MIT** (مصدرها: <https://github.com/RikkaApps/Shizuku-API>،
والملفات من Maven Central تحت <https://repo1.maven.org/maven2/dev/rikka/shizuku/>).

| الملف | الإصدار | sha256 |
|---|---|---|
| `aidl-13.1.5.aar` | 13.1.5 | `33fe7191cdd69fcb66d649264f3b0c47acb2f3d6343afc05b98dbbff6f221963` |
| `api-13.1.5.aar` | 13.1.5 | `4def9bde498ef8626614c2fc5db9af4749c86f16f6c33e3f5658d35e70bab59b` |
| `provider-13.1.5.aar` | 13.1.5 | `b0f18cd9812464ec171c53cac93a819fe411718a3965c311f01eb4de265381b3` |
| `shared-13.1.5.aar` | 13.1.5 | `4659642c9339be0a26e9c65bb8648f7ad6d8f4a465f557993ccbc78802381635` |

الملفات محفوظة جوه الريبو عشان البناء يفضل شغال من غير إنترنت وبنفس النسخة بالظبط.
`buildFeatures { aidl = true }` مطلوبة عشان `IShellService.aidl` يتولّد.

## إزاي بنستخدمها
1. `ShizukuProvider` في المانيفست (authority `<applicationId>.shizuku`).
2. المستخدم بيدي الإذن من الشاشة (خطوة ٧).
3. `ShizukuClient` بيعمل bind لـ`ShellService` — كلاس جوه البرنامج بيشتغل في بروسيس
   Shizuku بصلاحية shell. الواجهة فيها ٣ دوال بس: `execText`، `execBytes`، `destroy`.
4. الأوامر نفسها **مكتوبة في الكود** (`SecondaryDisplay`)، واللي جاي من القناة باراميترات
   محدودة (اسم برنامج، مقاس، رقم شاشة) وبتتحقق قبل الاستخدام.

## الشاشة التانية: إيه اللي ممكن وإيه اللي لأ
- **مش** `VirtualDisplay` حقيقي: أندرويد بيرفضه لصلاحية shell (`ADD_TRUSTED_DISPLAY` /
  `CREATE_VIRTUAL_DISPLAY` صلاحيات signature). فيه تطبيق Shizuku حقيقي على أندرويد ١٢ طلع له
  `SecurityException: Requires ADD_TRUSTED_DISPLAY permission to create a trusted virtual display`
  (<https://github.com/jackwener/DSH-Android/issues/60>).
- **الطريق المستخدم**: `settings put global overlay_display_devices "WxH/DPI"` بيخلي النظام
  يعمل شاشة ثانوية محاكاة، و`am start --display <id>` بيفتح البرنامج عليها، و`screencap -p -d <id>`
  بيصوّرها (<https://android.googlesource.com/platform/frameworks/base/+/master/cmds/screencap/screencap.cpp>).
  نفس الطريقة مستخدمة من الكمبيوتر في أدوات معروفة (<https://github.com/Genymobile/scrcpy/issues/1887>).
- النظام بيرسم الشاشة المحاكاة كمان كنافذة على شاشة التليفون. **يعني مش مخفية**، وعشان كده
  اسمها في كل مكان «شاشة تانية».

## الأوامر
| الأمر | الباراميترات | بيرجع |
|---|---|---|
| `shizuku.status` | – | `{ready, state, uid, version, note}` — `note` رسالة عربي جاهزة |
| `display.secondary.open` (و`display.hidden` كاسم مستعار) | `app`, `width?`, `height?`, `dpi?` | `{displayId, app}` |
| `display.secondary.list` | – | `{displays:[ids]}` |
| `display.secondary.close` | – | `{done:true}` |
| `display.secondary.shot` (و`display.hidden.shot`) | `displayId` | `{shot, total, index:0, data}` |
| `display.secondary.chunk` | `shot`, `index`, `total?` | `{index, data}` — آخر جزء بيتمسح بعد كده |

الصورة بترجع أجزاء base64 (١٢ كيلو للجزء) عشان تدخل في إطار واحد.

## رسائل الفشل (عربي، من غير فشل صامت)
- Shizuku مش متسطّب.
- متسطّب بس مش شغال (وبعد كل ريستارت لازم يتشغّل بكابل أو Wireless debugging).
- محتاج إذن / الإذن مرفوض.
- الشركة المصنّعة رفضت إنشاء شاشة تانية.
- الشاشة اتفتحت بس البرنامج مش عايز يشتغل عليها (بنرجّع نص خطأ `am`).
- مش قادر أصوّر الشاشة.

## الإيقاف الفوري
`BridgeService.shutdown()` بيقفل الشاشة التانية (`overlay_display_devices none`) وبيفصل عن
Shizuku وينادي `destroy` على البروسيس. مفيش حاجة بتفضل شغالة بعد الإيقاف.
