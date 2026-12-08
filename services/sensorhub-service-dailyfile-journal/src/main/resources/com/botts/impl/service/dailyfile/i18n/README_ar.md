# خدمة يومية الملف اليومي الدائمة لـ OSCAR

تسجّل **خدمة يومية الملف اليومي الدائمة لـ OSCAR** رسائل بوابة الرصد الإشعاعي (RPM) الخام في يومية ثنائية قابلة للاسترداد بعد الأعطال، وتنشر ملفات CSV يومية مُتحقّقاً من سلامتها (`dailyfiles/`) مصحوبة ببيانات تحقق تشفيرية للسلامة (`SHA-256`).

## شرح المصطلحات بلغة مبسّطة

| المصطلح | المعنى |
| --- | --- |
| **الملف اليومي (`Daily File`)** | سجل CSV قياسي يحتوي على يوم تقويمي واحد من سطور RPM الخام الخاصة بالحالة، والخلفية الإشعاعية (`GB` و`NB`)، وبدء/انتهاء الإشغال (`GS` و`GX`)، وعدّات غاما/النيوترون (`GC` و`NC`)، والإنذارات (`GA` و`NA` و`NS`) لمسار محدد. |
| **مقطع اليومية (`Journal Segment`)** | ملف ثنائي يقبل الإلحاق فقط يلتقط كل سطر RPM وارد مع مجموع اختباري `CRC32C` قبل نشر ملف CSV اليومي. وإذا انقطعت الطاقة منتصف اليوم، يعيد OSCAR تشغيل اليومية عند الإقلاع بحيث لا تُفقد أي رسائل من المسار. |
| **بيان التحقق ودفتر القيود (`Manifest & Ledger`)** | ملفات تحقق تُكتب عند إغلاق اليوم التقويمي. وتسجّل العدد الدقيق للسطور، والحجم بالبايت، والمجموع الاختباري `SHA-256` لملف CSV المنشور لتمكين المشغّلين والمدقّقين من التأكد أن الملف مكتمل ولم يتعرض للتغيير. |
| **المزامنة إلى القرص (`Fsync`)** | تفريغ الكتابات المخزّنة مؤقتاً في نظام التشغيل إلى القرص الفعلي لضمان صمود رسائل RPM المقبولة عند إعادة الإقلاع المفاجئة للمضيف. |

## مرجع التهيئة

- **جذر التخزين (`Storage Root`)**: المجلد الأساسي الذي يضم كلاً من اليومية الثنائية الخاصة وملفات CSV اليومية المنشورة.
- **مجلد اليومية (`Journal Directory`)**: مجلد فرعي داخل **جذر التخزين** يخزّن مقاطع اليومية الثنائية النشطة والمختومة ودفاتر القيود اليومية.
- **مجلد النشر (`Publication Directory`)**: مجلد فرعي داخل **جذر التخزين** تُنشر فيه ملفات CSV اليومية المكتملة وملفات سلامتها `.manifest.json`.
- **المنطقة الزمنية للملف اليومي (`Daily File Time Zone`)**: المنطقة الزمنية المحلية وفق IANA (مثل `UTC` أو `America/New_York`) المستخدمة لتحديد وقت التدوير عند منتصف الليل للملفات اليومية.
- **وضع رصد الملف اليومي (`Daily File Observation Mode`)**:
  - `LATEST` *(الإعداد الافتراضي الموصى به في OSCAR 4.0 مع `PARQUET_PRIMARY` و`liveOnlyOutputNames: ["dailyFile"]`)*: يبثّ رسائل `dailyFile` الحية عبر ConSys MQTT مع الكتابة المباشرة إلى اليومية الدائمة المحمية بـ CRC32C وإنتاج CSV/بيان التحقق عند منتصف الليل دون تكرار الصفوف في PostgreSQL أو WAL أو Parquet؛ ويقدّم المسار `/buckets/dailyfiles/dailyfile-slice` كلاً من سجلات اليومية الحية غير المختومة لليوم الحالي وملفات CSV للأيام المكتملة.
  - `FULL`: ينشر أرصاد التوافق `dailyFile` لعمليات النشر التقليدية وينظّف صفوف قاعدة البيانات المكتملة بمجرد التحقق من ملف CSV والبيان الخاصين باليوم.
  - `NONE`: يكتب اليومية الثنائية الدائمة وملفات CSV اليومية فقط دون نشر أرصاد `dailyFile` الحية عبر ConSys.
- **فترة المزامنة إلى القرص Fsync (مللي ثانية)**، و**الحد الأقصى للسجلات غير المثبّتة**، و**الحد الأقصى للبايتات غير المثبّتة**: تتحكم في وتيرة تفريغ سطور RPM المقبولة إلى القرص الفعلي (`1000 ms` أو `256` سجلاً أو `262144` بايتاً افتراضياً).
- **الحد الأقصى لحجم المقطع بالبايت** و**الحد الأقصى لعمر المقطع (بالثواني)**: يتحكمان في موعد تدوير ملف اليومية النشط إلى ملف مقطع جديد.
- **الحد الأقصى لحجم السجل بالبايت**: الحد الأقصى المسموح به لحجم رسالة RPM خام واحدة ببايتات UTF-8.
- **فترة الاحتفاظ باليومية المختومة (بالأيام)**: عدد الأيام للاحتفاظ بمقاطع اليومية الثنائية المختومة بعد إغلاق اليوم واجتياز ملف CSV المنشور للتحقق (`0` يحتفظ بالمقاطع المختومة إلى أجل غير مسمى).
- **اشتراط النسخ الاحتياطي قبل حذف اليومية المختومة**: عند تفعيله، لن يحذف OSCAR أي يوم يومية مختوم منتهي الصلاحية حتى يؤكد وسم تحقق من نسخ احتياطي خارجي أن اليوم قد أُرشف خارج المضيف.

<details class="oscar-video-guide">
  <summary>دليل فيديو (#13، 19.4 ثانية): مراجعة وسائط الإطارات الخمسة المحتفظ بها ومخرجات الملف اليومي والبتّ في الإنذارات</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/13-event-details-adjudication-and-daily-file.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/13-event-details-adjudication-and-daily-file.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/13-event-details-adjudication-and-daily-file.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/13-event-details-adjudication-and-daily-file.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/13-event-details-adjudication-and-daily-file.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ar/13-event-details-adjudication-and-daily-file.vtt" srclang="ar" label="العربية" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>دليل فيديو (#03، 11.4 ثانية): التحقق من أرشيفات Parquet للطبقة الباردة والنسخ الاحتياطي بلقطة واحدة</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/03-archive-and-snapshot-backup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/03-archive-and-snapshot-backup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/03-archive-and-snapshot-backup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/03-archive-and-snapshot-backup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/03-archive-and-snapshot-backup.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ar/03-archive-and-snapshot-backup.vtt" srclang="ar" label="العربية" default>
  </video>
</details>
