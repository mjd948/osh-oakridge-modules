# بوابة الرصد الإشعاعي Rapiscan

يتصل مشغّل Rapiscan ببوابة RPM عبر TCP وينشر بيانات غاما والنيوترون والإشغال والبيانات ذات الصلة.

## التهيئة

- أدخل رقماً تسلسلياً فريداً ومعرّف المسار.
- ضمن **إعدادات الاتصال (`Communication Settings`)**، أضف موفّر TCP وأدخل مضيف بوابة RPM والمنفذ.
- اضبط مهل الاتصال وسلوك إعادة المحاولة وفحوصات قابلية الوصول.
- أدخل موقع المستشعر عندما لا يكون موروثاً من نظام مسار.
- استخدم **إعداد عتاد غاما في RPM (`RPM Gamma Hardware Setup`)** و**إعداد عتاد النيوترون في RPM (`RPM Neutron Hardware Setup`)** لمعاملات عتاد غاما والنيوترون؛ فعندما تنشر بوابة RPM رسائل الإعداد اليومية (`SG1`–`SG3` و`SN1`–`SN2`) ضمن تدفق الملف اليومي، يحدّث المشغّل هذه المعاملات تلقائياً في الذاكرة ويدمج أي تغييرات في تحديث غير متزامن لملف `config.json` دون تعطيل التدفق الفوري.
- فعّل **تحليل EML (`EML Analysis`)** فقط لمسار VM250 EML بعد رفع أرشيف إضافة EML الخارجي في **الخدمات > وحدة خدمة OSCAR > مسار إضافة EML (`Services > OSCAR Service Module > EML Plugin Path`)**، ثم أدخل حالة التسديد الإشعاعي وعرض المسار. تُكبت إنذارات EML غير التهديدية (`RELEASE`) من لوحة المعلومات ويُبَتّ فيها تلقائياً كـ **EML غير تهديدي (`EML Non-Threat`)** (الرمز `9999`) مع بيانات وصفية لـ EML قابلة للاستعلام.
- فعّل **التشغيل التلقائي (`Auto Start`)** لبدء تشغيل المشغّل مع العقدة.

<details class="oscar-video-guide">
  <summary>دليل فيديو (#07، 11.8 ثانية): رفع إضافة EML VM-250 الخارجية وتفعيل EML على مستوى كل مسار</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ar/07-admin-eml-plugin-setup.vtt" srclang="ar" label="العربية" default>
  </video>
</details>
