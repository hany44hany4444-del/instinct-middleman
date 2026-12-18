# التوقيع والتحديثات

النسخة 0.4.0 متوقّعة بمفتاح المشروع، مش بمفتاح الديبج. ده مقصود: عشان أي نسخة
جاية تتحمّل فوقها من غير ما يحتاج يمسح البرنامج.

## الملفات

| الملف | إيه هو |
|---|---|
| `keystore/instinct-middleman.jks` | مفتاح التوقيع (RSA 2048، صالح 10000 يوم) |
| `keystore.properties` | مسار المفتاح وكلمة السر والـalias |
| `app/build.gradle.kts` | بيقرا `keystore.properties` لو موجود ويوقّع بيه |

**المفتاح ده لازم يتحفظ.** لو ضاع، أي نسخة جديدة هتكون بمفتاح مختلف، وساعتها
التليفون مش هيقبل التحديث فوق القديمة — لازم يمسح البرنامج ويثبته من الأول
(وبالتالي يظبط الصلاحيات تاني).

`keystore.properties` فيه كلمة سر المفتاح. أي حد معاه الملف ده والـ`.jks` يقدر
يوقّع نسخة تتحمّل مكان البرنامج. فلو المشروع هيتشارك مع حد، الأفضل تشيل
`keystore/` و`keystore.properties` من النسخة المشتركة وتحتفظ بيهم لنفسك.

## البناء الموقّع

```
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleRelease
```

المخرج: `app/build/outputs/apk/release/app-release.apk`

## التحقق من التوقيع

```
$ANDROID_HOME/build-tools/34.0.0/apksigner verify --verbose --print-certs \
    app/build/outputs/apk/release/app-release.apk
```

## بيانات النسخة 0.4.1

- الحجم: 657,016 بايت (642 كيلوبايت)
- SHA-256: `0ad5c48938e62ef434b6d7524fd3404490d2a18cab36f44025644c917aeee27d`
- الشهادة: `CN=Instinct Middleman, O=Hany Ibrahim, C=EG`
- بصمة الشهادة SHA-256: `19fd550b29242b8b6f2b417d9890db802c6a4afee6d9faa399664bd7b8bea911`
- التوقيع: **v1 + v2 + v3** (اتوقّع بـ`apksigner` مع `--min-sdk-version 21`
  و`--v1-signing-enabled true`، وإلا أندرويد بيتخطى v1 لأن الحد الأدنى 26)
- `zipalign`: سليم، `unzip -t`: سليم
- `application-debuggable` و`testOnly`: غير موجودين
- التحميل: https://github.com/hany44hany4444-del/instinct-middleman/releases/download/v0.4.1/instinct-middleman-0.4.1.apk

### ملاحظة عن v1

`apksigner verify` من غير `--min-sdk-version 21` بيقول v1=false، وده مش معناه إن
التوقيع ناقص: الأداة بتتخطى فحص v1 لما يكون الحد الأدنى للتطبيق 24 أو أعلى، لأن
أندرويد 7+ مش بيستخدمه. الملفات موجودة جوه الـAPK: `META-INF/INSTINCT.SF` و
`META-INF/INSTINCT.RSA`، والفحص بـ`--min-sdk-version 21` بيطلع v1=true.

## التثبيت

الملف بينزل على التليفون ويتفتح. أندرويد هيسأل مرة واحدة عن السماح بالتثبيت من
مصدر غير معروف (من المتصفح أو مدير الملفات)، وبعد كده التحديثات بتتم عادي.
