# نظام مستشعرات المسار

يُنشئ **نظام مستشعرات المسار** حاوية مسار أباً تضم بوابة رصد إشعاعي واحدة (RPM)، وعملية بيانات الإشغال الخاصة بها، وما يصل إلى أربع كاميرات مسار.

## شرح المصطلحات بلغة مبسّطة

| المصطلح | المعنى |
| --- | --- |
| **مفتاح العرض التشغيلي (`Operational View Key`)** | وسم اختياري (مثل `north-gate` أو `cargo-inbound`) يجمع هذا المسار ضمن مساحة عمل مُسمّاة للمشغّل في عارض OSCAR. |
| **حد الإشغال الممتد (بالدقائق)** | المدة بالدقائق (`1`–`1440`، الافتراضي `1`) قبل تسجيل الإشغال النشط كحدث `Fault - Extended Occupancy`. وأي إنذار غاما فقط (دون إنذار نيوترون) يقع خلال إشغال ممتد يُبَتّ فيه تلقائياً بالرمز `Code 9998: Extended Occupancy Gamma Alarm`. |
| **التعلم الآلي المعزّز (`EML`)** | خوارزمية اختيارية لبوابات Rapiscan تقارن عدّات غاما منخفضة ومتوسطة وعالية الطاقة للتمييز بين الإشعاع الطبيعي للبضائع (**NORM**، المُبَتّ فيه تلقائياً بالرمز `Code 9999: EML Non-Threat`) ومصادر التهديد المركّزة. |
| **التعرف الضوئي على المركبات (`Vehicle OCR` / `ocrConfig`)** | ميزة تعرف ضوئي خلفية اختيارية على مستوى كل مسار (`Enable Vehicle OCR = false` افتراضياً) تقرأ بشكل غير متزامن رموز حاويات الشحن وفق معيار ISO 6346 (مع التحقق من خانة التدقيق) ولوحات المركبات من مقاطع كاميرات الإشغال بما تسمح به موارد المعالج والذاكرة، وتنشر اقتراحات `vehicleOcr` (`PARQUET_PRIMARY`)، وصور القصاصات المصغّرة المقسّمة بالتاريخ (`files/ocr/crops/<YYYY-MM-DD>/`، متوافقة مع وسائط `frame-03.jpg` المحتفظ بها وفترة `ocrCropRetentionDays = 365`)، والملء التلقائي لحقل **معرّف المركبة (`Vehicle ID`)** أثناء البتّ. وعند إلغاء تحديد `Alarms Only`، تُفحص مقاطع غير الإنذار بشكل مؤقت وتُحذف فوراً بعد OCR مع إبقاء `occupancy.videoPaths` فارغاً (`[]`). |
| **أضواء وأصوات بوابة الرصد (`webRelayConfig`)** | تحكم شبكي اختياري بالمرحّلات على مستوى كل مسار (`Enable WebRelay Control = false` افتراضياً) لوحدات ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) العاملة عبر HTTP/XML (`stateFull.xml` / `state.xml`). يدعم وضع **تلقائي (`AUTO`)** لضبط الإشغال وEML (تسليح `R1=1, R2=1` أثناء الإشغالات، وكبت الأضواء والأصوات الفعلية عند `Code 9999: EML Non-Threat` واختيارياً عند `Code 9998: Extended Occupancy Gamma Alarm`، وإرسال نبضات إلى `R3` لضوء غاما الأحمر + الصفارة و/أو `R4` لضوء النيوترون الأزرق عند الإنذارات القابلة للإجراء)، ووضع **التمرير المباشر (`PASS_THROUGH`)**، ووضع **الكتم (`MUTED`)**، وتجاوزات المسؤول اليدوية عبر وحدة العمود الرئيسية ووحدة التلامس الجاف المساعدة الاختيارية. |
| **نطاق عناوين Modbus** | نطاق السجلات (`From` و`To`) المستخدم بواسطة وحدات تحكم بوابة Aspect RPM عبر TCP/IP. |

## التهيئة العامة

- **اسم الوحدة (`Module Name`)** و**معرّف المسار الفريد (`Lane UID`)**: امنح المسار اسم عرض فريداً ومعرّفاً فريداً (تُلحق لاحقة `id` بالبادئة `urn:osh:system:lane:`).
- **مفتاح العرض التشغيلي (`Operational View Key`)**: مفتاح عرض اختياري يُستخدم لتعيين هذا المسار ضمن عرض تشغيلي في خدمة OSCAR.
- **حد الإشغال الممتد (بالدقائق)**: المدة بالدقائق (الافتراضي `1` دقيقة) قبل أن يسجّل الإشغال النشط عطل إشغال ممتد ويفعّل البتّ التلقائي لإنذارات غاما فقط أثناء الإشغال الممتد.
- **التعرف الضوئي على المركبات (`Vehicle OCR`)**: إعدادات OCR اختيارية على مستوى كل مسار (`Enable Vehicle OCR`، `Alarms Only`، `Model Directory`، `Read Container Numbers`، `Read License Plates`، `Camera UIDs`، `Frames Per Clip`، `Container Min Confidence`، `Plate Min Confidence`، `Ignore Top Band Fraction`، `Ignore Bottom Band Fraction`). معطّلة افتراضياً دون أي عبء تشغيلي عند إيقافها.
- **أضواء وأصوات بوابة الرصد (`WebRelay-Quad`)**: إعدادات WebRelay-Quad اختيارية على مستوى كل مسار (`Enable WebRelay Control`، `Operating Mode`، `Suppress Extended Occupancy Gamma (Code 9998)`، `Primary Host / IP`، `HTTP Port`، واختيارياً `Username` / `Password`، و`Gamma Pulse Duration (s)`، و`Neutron Pulse Duration (s)`، و`Poll Interval (s)`، و`HTTP Timeout (ms)`، ووحدة `Ancillary Dry-Contact Unit` الاختيارية). تتضمن أزرار تحكم مباشرة للمسؤول في واجهة إدارة SensorHub وعارض OSCAR (**حالة سلامة النظام** و**عرض المسار**).
- **الموقع (`Location`)**: أدخل خط العرض وخط الطول الثابتين للمسار (أو ضع دبوس المسار على مخطط الموقع في خدمة OSCAR).
- **حذف البيانات عند إزالة المسار (`Delete Data on Lane Removal`)**: فعّله **فقط** عندما ينبغي أن يؤدي حذف هذا المسار إلى مسح سجلاته التاريخية المخزّنة بشكل دائم.

## خيارات المسار

- **التهيئة الأولية لبوابة RPM (`Initial RPM Configuration`)**:
  - اختر **Rapiscan** أو **Aspect** أو **RS-350** وأدخل عنوان IP/المضيف ومنفذ TCP (`10001` عادةً لـ Rapiscan، و`502` عادةً لـ Aspect Modbus، و`1627` عادةً لـ RS-350).
  - بالنسبة إلى **Aspect**، أدخل نطاق عناوين Modbus (`From` و`To`).
  - بالنسبة إلى **Rapiscan**، اضبط **تهيئة EML (`EML Configuration`)** (`EML Enabled`، و`One Panel Mode`، و`Custom Parameters`، و`Use Auto Accumulate Time`) إذا كانت العقدة تحتوي على إضافة EML بصيغة `.jar` مرفوعة.
- **التهيئة الأولية للكاميرا (`Initial Camera Configuration`)**:
  - أضف ما يصل إلى **4** كاميرات من نوع **Sony** أو **Axis** أو **مخصّصة (`Custom`)** لكل مسار.
  - لكاميرات **Axis**، اختر ترميز البث (`H.264`). وللكاميرات **المخصّصة (`Custom`)**، أدخل مسار بث RTSP/HTTP بعد المضيف والمنفذ.
  - **مسار التدفق الفرعي منخفض النطاق الترددي (اختياري)** (`lowBitrateStreamPath`): أدخل مسار RTSP نسبياً (مثل `/cam_01_low` أو `/Streaming/Channels/102`) أو عنوان `rtsp://` كاملاً، أو استخدم العمود السابع الاختياري في ملف CSV (`LowBitrateStreamPath0` / `SubstreamPath0`). يُفعّل هذا الخيار بث HLS المباشر التكيفي عبر الشبكات المحمولة والخلوية (محدد **جودة الفيديو**: `تلقائي / عالية / منخفضة` في عارض OSCAR) باستخدام التدفق الفرعي الأصلي منخفض معدل البت H.264 من الكاميرا دون أي مقابس خاملة أو إعادة ترميز برمجية على الخادم.
- انقر على **تطبيق (`Apply`)** ثم **حفظ (`Save`)** في شريط الأدوات العلوي ليقوم SensorHub بإنشاء وتشغيل وحدات RPM الفرعية وعملية الإشغال والكاميرات.

<details class="oscar-video-guide">
  <summary>دليل فيديو (#06، 14.9 ثانية): تهيئة نظام مسار ومخطط موقع بمرجعية جغرافية</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ar/06-admin-manual-lane-and-site-diagram.vtt" srclang="ar" label="العربية" default>
  </video>
</details>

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

<details class="oscar-video-guide">
  <summary>دليل فيديو (#17، 32.4 ثانية): تهيئة التعرف الضوئي على المركبات (Vehicle OCR) ومقارنة العبورات المتعددة والبتّ في الإنذارات</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ar/17-vehicle-ocr-and-adjudication.vtt" srclang="ar" label="العربية" default>
  </video>
</details>

## إعادة محاولة OCR بالتدوير

في ميزة التعرف الضوئي على المركبات (Vehicle OCR)، تبلغ القيمة الافتراضية للمعامل `uprightContainerConfidence` (ثقة القراءة المعتدلة قبل إعادة المحاولة بالتدوير) `0.85` ويقبل قيماً من `0.0` إلى `1.0`. وتؤدي القيمة الأعلى إلى إعادة محاولة عدد أكبر من قراءات الحاويات المعتدلة غير المؤكدة بتدوير 180 درجة. ينطبق هذا الإعداد على مسار DBNet المدمج بكلتا الدقتين وبشكل مستقل لكل مسار؛ ولا يغيّر عتبات قبول المرشحين أو النموذج السريع أو الإيقاف المبكر متعدد الإطارات. وقد تتجاهل إضافات المحركات المخصّصة هذا الإعداد. تحتفظ التهيئات المحفوظة مسبقاً بالقيمة الافتراضية عند غياب الحقل. احفظ تهيئة المسار وطبّقها باستخدام سير عمل الإدارة المعتاد.
