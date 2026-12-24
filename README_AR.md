# CarDash Pro - لانشر شاشة السيارة لتابلت 10 بوصة (2 جيجا رام)

مشروع أندرويد كامل جاهز للبناء والتشغيل النهائي بلغة **Kotlin + XML** بأقل استهلاك للرامات والمعالج.

## خطوات استخراج ملف APK النهائي

### الطريقة الأولى: عبر Android Studio (المفضلة)
1. فك الضغط عن الملف `CarDashLauncher_Complete.zip`.
2. افتح برنامج **Android Studio** واختر **Open** ثم حدد مجلد `CarDashLauncher`.
3. انتظر دقيقة حتى ينتهي **Gradle Sync** (يتطلب إنترنت في المرة الأولى فقط).
4. من القائمة العلوية اختر: `Build > Build Bundle(s) / APK(s) > Build APK(s)`.
5. ستجد ملف `app-debug.apk` جاهزاً داخل المسار: `app/build/outputs/apk/debug/`.
6. وللحصول على أخف وأسرع نسخة نهائية (Release) اختر `Build > Generate Signed App Bundle / APK > APK`.

### الطريقة الثانية: بدون تثبيت Android Studio (عبر GitHub Actions مجاناً)
1. ارفع محتويات مجلد `CarDashLauncher` إلى مستودع (Repository) على حسابك في GitHub.
2. افتح تبويب **Actions** وسيبدأ البناء السحابي تلقائياً عبر ملف `.github/workflows/build-apk.yml`.
3. بعد دقيقتين ستجد ملف `CarDashLauncher-APK` جاهزاً للتحميل المباشر.

## خطوات التثبيت والتجهيز على التابلت
1. انقل ملف الـ APK للتابلت وثبّته، وامنحه صلاحيات الموقع (GPS) والملفات.
2. من إعدادات التابلت: `Apps > Default Apps > Home app` اختر **CarDash Pro**.
3. لتفريغ الرامات وتوجيه 100% من قدرات التابلت للانشر، وصّل التابلت بالكمبيوتر (بعد تفعيل USB Debugging) وشغّل ملف:
   - `optimize_tablet_adb.bat` (لويندوز)
   - `optimize_tablet_adb.sh` (لماك أو لينكس)
4. لتثبيت برنامج الراديو المدمج (FM) يدوياً إن لم يُكتشف تلقائياً: اضغط أيقونة الإعدادات في القائمة الجانبية ثم **تحديد برنامج الراديو المحلي (FM) المدمج**.
