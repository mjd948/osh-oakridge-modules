# FFmpeg ویڈیو ڈرائیور

**FFmpeg ویڈیو ڈرائیور** کسی IP کیمرہ اسٹریم (RTSP/HTTP) یا ویڈیو فائل سے منسلک ہوتا ہے، OSCAR Viewer کو کم تاخیر والی لائیو ویڈیو فراہم کرتا ہے، اور آکیوپینسی الارم آنے پر محفوظ کردہ JPEG شواہد کے فریمز (`frame-01.jpg` سے `frame-05.jpg`) اخذ کرتا ہے۔

## سادہ زبان میں اصطلاحات

| اصطلاح | مفہوم |
| --- | --- |
| **کلیدی فریم / GOP وقفہ (`1–2 s`)** | ایک مکمل حوالہ ویڈیو فریم (`I-frame`)۔ کیمروں کو ہر `1–2 سیکنڈ` میں کلیدی فریم بھیجنے کے لیے ترتیب دینا چاہیے (`30 fps` پر `GOP 30–60`) تاکہ لائیو اسٹریمز فوراً شروع ہوں اور الارم اسنیپ شاٹس گاڑی کے گزرنے سے بالکل مطابقت رکھیں۔ |
| **محفوظ کردہ 5 فریم میڈیا** | ہر الارم آکیوپینسی کے لیے OSCAR آکیوپینسی ونڈو میں یکساں فاصلے پر 5 JPEG فریمز اخذ کرتا ہے۔ 30 دن بعد (`retainedSecondaryFramesDays = 30`) ثانوی فریمز (`01`، `02`، `04`، `05`) حذف کر دیے جاتے ہیں جبکہ وسطی کلیدی فریم (`frame-03.jpg`) مکمل میڈیا ریٹینشن مدت کے لیے محفوظ رہتا ہے۔ |
| **لوپ بیک RTSP پراکسی (`mediamtx`)** | جب OSCAR سروس میں **Live Stream Mode** کو `RTSP_PROXY` یا `HYBRID` پر مقرر کیا جائے تو OSCAR مقامی `mediamtx` لوپ بیک سرور (`127.0.0.1:8554`) پر H.264 فریمز شائع کرتا ہے تاکہ متعدد آپریٹر براؤزرز فزیکل لین کیمرے سے دوہرے کنکشن کھولے بغیر لائیو ویڈیو دیکھ سکیں۔ |

## کنکشن

- **کنکشن اسٹرنگ (Connection String)** / **فائل پاتھ (File Path)**: لائیو RTSP/HTTP کیمرہ اسٹریم کے لیے **کنکشن اسٹرنگ**، یا ریکارڈ شدہ ویڈیو پلے بیک کے لیے **فائل پاتھ** مقرر کریں۔
- **کم بینڈوڈتھ سب اسٹریم URL (اختیاری)** (`lowBitrateConnectionString`): موبائل یا کمزور سیلولر لنکس پر طلب کے مطابق ایڈاپٹیو بٹ ریٹ (ABR) HLS (`master.m3u8` ← `live.m3u8` + `low.m3u8`) کے لیے اختیاری ثانوی H.264 RTSP سب اسٹریم (عموماً `480×360` یا `640×360`، `10–15 fps`، `300–450 kbps`، 1 سیکنڈ کلوزڈ GOP)۔ یہ غیر فعال حالت میں کوئی سب اسٹریم ساکٹ نہیں کھولتا، سرور پر کوئی سافٹ ویئر ٹرانسکوڈنگ نہیں کرتا، اور عدم دستیابی کی صورت میں خودکار طور پر بنیادی اسٹریم پر واپس چلا جاتا ہے۔
- **TCP استعمال کریں (Use TCP)**: کمزور یا فائر وال والے نیٹ ورکس پر RTSP کیمروں کے لیے TCP ٹرانسپورٹ فعال کریں؛ ورنہ UDP استعمال ہوتا ہے۔
- **ڈیٹا ٹائم اسٹیمپس نظر انداز کریں (Ignore Data Timestamps)**: جب کیمرے کی اندرونی گھڑی سیٹ نہ ہو یا ناقابلِ بھروسا ہو تو اسے فعال کریں تاکہ OSCAR سرور کی گھڑی سے فریمز پر ٹائم اسٹیمپ لگائے۔

## آؤٹ پٹس

- **ویڈیو فریمز (Video Frames)**: لائیو MJPEG/WebRTC/HLS دیکھنے اور محفوظ کردہ 5 فریم الارم اخراج کے لیے انکوڈ شدہ H.264 ویڈیو فریمز شائع کرتا ہے۔
- **HLS**: جب فائل پر مبنی HLS آؤٹ پٹ درکار ہو تو HTTP Live Streaming پلے لسٹ شائع کرتا ہے۔
- ضرورت کے مطابق اسٹریم ID، کنکشن ٹائم آؤٹ، اور خودکار دوبارہ کنکشن کے وقفے ترتیب دیں۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#11، 12.0s): لائیو لین کیمرہ اسٹریم اور گیما/نیوٹران ویو فارمز کا معائنہ کریں</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/11-live-lane-video-and-charts.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/11-live-lane-video-and-charts.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/11-live-lane-video-and-charts.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/11-live-lane-video-and-charts.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/11-live-lane-video-and-charts.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ur/11-live-lane-video-and-charts.vtt" srclang="ur" label="اردو" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#13، 19.4s): محفوظ کردہ 5 فریم میڈیا اور ڈیلی فائل آؤٹ پٹ کا جائزہ لیں اور ایڈجوڈیکیٹ کریں</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/13-event-details-adjudication-and-daily-file.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/13-event-details-adjudication-and-daily-file.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/13-event-details-adjudication-and-daily-file.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/13-event-details-adjudication-and-daily-file.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/13-event-details-adjudication-and-daily-file.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ur/13-event-details-adjudication-and-daily-file.vtt" srclang="ur" label="اردو" default>
  </video>
</details>
