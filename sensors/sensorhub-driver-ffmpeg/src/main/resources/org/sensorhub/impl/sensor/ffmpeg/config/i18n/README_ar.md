# مشغّل فيديو FFmpeg

يتصل **مشغّل فيديو FFmpeg** ببث كاميرا IP (عبر RTSP/HTTP) أو بملف فيديو، ويقدّم فيديو حياً منخفض زمن الانتقال إلى عارض OSCAR، كما يستخرج إطارات أدلة JPEG المحتفظ بها (`frame-01.jpg` إلى `frame-05.jpg`) عند وقوع إنذار إشغال.

## شرح المصطلحات بلغة مبسّطة

| المصطلح | المعنى |
| --- | --- |
| **الإطار المفتاحي / فترة GOP (`1–2 s`)** | إطار فيديو مرجعي كامل (`I-frame`). ينبغي تهيئة الكاميرات لإرسال إطار مفتاحي كل `1–2 ثانية` (`GOP 30–60` بمعدل `30 fps`) بحيث يبدأ البث المباشر فوراً وتتطابق لقطات الإنذار بدقة مع عبور المركبة. |
| **وسائط الإطارات الخمسة المحتفظ بها** | لكل إشغال يتضمن إنذاراً، يستخرج OSCAR 5 إطارات JPEG متباعدة بانتظام عبر نافذة الإشغال. وبعد 30 يوماً (`retainedSecondaryFramesDays = 30`)، تُقلَّم الإطارات الثانوية (`01` و`02` و`04` و`05`) مع الاحتفاظ بالإطار المفتاحي الأوسط (`frame-03.jpg`) طوال فترة الاحتفاظ الكاملة بالوسائط. |
| **وكيل RTSP المحلي الحلقي (`mediamtx`)** | عندما يكون **وضع البث المباشر** في خدمة OSCAR مضبوطاً على `RTSP_PROXY` أو `HYBRID`، ينشر OSCAR إطارات H.264 إلى خادم `mediamtx` الحلقي المحلي (`127.0.0.1:8554`) ليتمكن عدة مشغّلين من مشاهدة البث الحي في المتصفح دون فتح اتصالات مكرّرة بكاميرا المسار الفعلية. |

## الاتصال

- **سلسلة الاتصال (`Connection String`)** / **مسار الملف (`File Path`)**: عيّن **سلسلة الاتصال** لبث كاميرا RTSP/HTTP مباشر، أو **مسار الملف** لتشغيل فيديو مسجّل.
- **عنوان URL للتدفق الفرعي منخفض النطاق الترددي (اختياري)** (`lowBitrateConnectionString`): تدفق فرعي ثانوي اختياري بصيغة H.264 عبر RTSP (عادةً `480×360` أو `640×360`، ومعدل `10–15 fps`، و`300–450 kbps`، مع GOP مغلق مدته ثانية واحدة) يُستخدم عند الطلب لتشغيل HLS بمعدل بت تكيفي (ABR) (`master.m3u8` ← `live.m3u8` + `low.m3u8`) على الشبكات المحمولة أو الخلوية الضعيفة. لا يفتح أي مقابس خاملة، ولا يجري أي إعادة ترميز برمجية على الخادم، ويعود تلقائياً إلى التدفق الرئيسي إذا تعذّر الوصول إليه.
- **استخدام TCP (`Use TCP`)**: فعّل النقل عبر TCP لكاميرات RTSP على الشبكات التي تعاني فقداناً للحزم أو تقع خلف جدران حماية؛ وإلا يُستخدم UDP.
- **تجاهل الطوابع الزمنية للبيانات (`Ignore Data Timestamps`)**: فعّله عندما تكون الساعة الداخلية للكاميرا غير مضبوطة أو غير موثوقة ليختم OSCAR الإطارات بساعة الخادم.

## المخرجات

- **إطارات الفيديو (`Video Frames`)**: ينشر إطارات فيديو H.264 مرمّزة تُستخدم للعرض المباشر عبر MJPEG/WebRTC/HLS ولاستخراج إطارات الإنذار الخمسة المحتفظ بها.
- **HLS**: ينشر قائمة تشغيل HTTP Live Streaming عند الحاجة إلى مخرج HLS مستند إلى الملفات.
- اضبط معرّف البث ومهلة الاتصال وفترات إعادة الاتصال التلقائي حسب الحاجة.

<details class="oscar-video-guide">
  <summary>دليل فيديو (#11، 12.0 ثانية): فحص البث المباشر لكاميرا المسار ومنحنيات غاما والنيوترون</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/11-live-lane-video-and-charts.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/11-live-lane-video-and-charts.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/11-live-lane-video-and-charts.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/11-live-lane-video-and-charts.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/11-live-lane-video-and-charts.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ar/11-live-lane-video-and-charts.vtt" srclang="ar" label="العربية" default>
  </video>
</details>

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
