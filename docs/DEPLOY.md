# خطوات نشر الوسيط

الوسيط ملف واحد (`relay/worker.js`) + إعداد واحد (`relay/wrangler.toml`).
محتاج **حساب Cloudflare بتاع صاحب التليفون**، ومحتاج موافقته قبل التنفيذ.

## قبل ما تبدأ

- الحساب: لازم يكون هو الحساب اللي هنستخدمه على المدى الطويل، لأن اسم النطاق
  (`<account>.workers.dev`) هو اللي هيتحط في التليفون، وتغييره معناه تغيير الإعداد
  في كل نسخة.
- الخطة: Workers Free. مش محتاج كارت ولا دفع.
- اللي بيتنفذ على جهاز فيه Node.js (لـ`npx wrangler`). لو مفيش، فيه بديل من لوحة
  التحكم في آخر الملف.

## الخطوات

### ١) الدخول

```
npx wrangler login
```

بيفتح المتصفح، تسجل دخول بالحساب وتوافق على الـOAuth. المتصفح بيقول
`Successfully logged in`. مفيش أي كلمة سر بتتكتب في التيرمنال.

### ٢) التأكد من الحساب

```
npx wrangler whoami
```

المفروض يطلع سطر فيه اسم الحساب والإيميل و`Account ID`. **لو الحساب مش هو
المطلوب، وقف هنا** و`npx wrangler logout` وبعدها سجل بالحساب الصح.

### ٣) النشر

```
cd relay
npx wrangler deploy
```

## إيه اللي هيظهر في اللوج

```
 ⛅️ wrangler 3.x.x
--------------------
Total Upload: 2.1 KiB / gzip: 0.9 KiB
Your worker has access to the following bindings:
- Durable Objects:
  - ROOMS: Room
Uploaded instinct-relay (1.2 sec)
Published instinct-relay (0.8 sec)
  https://instinct-relay.<account>.workers.dev
Current Deployment ID: 8f3c…-…-…
```

أول نشر بس هو اللي بيطبع سطر عن الترحيل (migration) بإنشاء كلاس `Room` بتخزين
SQLite — ده المتوقع ومش خطأ. لو ظهر خطأ عن `new_sqlite_classes` أو عن الخطة،
معناه إن الحساب على خطة قديمة بكود تخزين KV؛ ساعتها نرجع لـCloudflare قبل أي حاجة.

**العنوان اللي بيتحط في التليفون** هو آخر سطر فيه `workers.dev`، بس ببادئة `wss://`:

```
wss://instinct-relay.<account>.workers.dev
```

## التحقق بعد النشر

```
curl -s -o /dev/null -w "%{http_code}\n" https://instinct-relay.<account>.workers.dev/device/aaaaaaaaaaaaaaaaaaaaaa
```

المتوقع `426` — يعني العامل شغال والمسار صح، وبيرفض طلب مش WebSocket.

```
curl -s -o /dev/null -w "%{http_code}\n" https://instinct-relay.<account>.workers.dev/
```

المتوقع `400` — مسار غلط.

بعد كده من لوحة التحكم: Workers & Pages → `instinct-relay` → Metrics، ومفروض
تشوف الطلبات بتزيد لما التليفون يتصل.

## التراجع

```
npx wrangler delete
```

بيمسح العامل والغرفة. التليفون هيفضل بيحاول يتصل ويفشل بهدوء (إعادة محاولة كل
دقيقة)، ومفيش أي أثر بيانات محفوظ عند Cloudflare غير الرسايل المعلّقة، وبتتمسح
مع العامل.

## البديل من غير تيرمنال

لو مفيش Node: من لوحة التحكم → Workers & Pages → Create → Worker، تلصق محتوى
`relay/worker.js`، وبعدها Settings → Bindings → Durable Object باسم `ROOMS`
وكلاس `Room`، ومigration باسم `v1` و`new_sqlite_classes = ["Room"]`. النتيجة نفسها،
بس الأسهل والأوثق هو `wrangler deploy`.

## بعد النشر

1. العنوان يتحط في التليفون (الشاشة الرئيسية → «عنوان الوسيط» → حفظ).
2. كود الاقتران وغرفة الجهاز يتاخدوا من نفس الشاشة ويتحطوا في أداة السطر
   (`client/instinct_phone.py`) مرة واحدة.
3. أول أمر للتجربة: `--cmd ping`.


## سجل النشر (١٨ ديسمبر ٢٠٢٦)

- **العنوان:** `https://instinct-relay.hany44hany4444.workers.dev`
- **للبرنامج:** `wss://instinct-relay.hany44hany4444.workers.dev`
- **الإصدار:** `272f4db4-ac82-49eb-a84e-477f58564bd4`
- **الحساب:** Hany44hany4444@gmail.com (الخطة المجانية، مفيش أي إضافة مدفوعة)
- **التحقق:** `/` = 400، `/device/<room>` = 426، وأمر `screen.current` رجع رد حقيقي
  عبر القناة، واختبار الطابور نجح (أمر اتحفظ والتليفون لما اتصل نفّذه والرد اتحفظ).
- **التوكن:** اتولد توكن مؤقت `instinct-relay deploy (agent)` بصلاحية 7 أيام، استُخدم
  للنشر، واتمسح بعدها. مش موجود في الحساب دلوقتي.

### ملاحظة من النشر

أول نشر طلع 500 (`Worker not found`) على مسار الـDurable Object، مع إن البايندنج كان
موجود. الحل اللي نجح: `wrangler delete --name instinct-relay` وبعدها `wrangler deploy`
تاني. لو حصل نفس الخطأ في نشر جاي، امسح وانشر من جديد قبل ما تدوّر في الكود.
