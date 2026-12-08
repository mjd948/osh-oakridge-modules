# لین سینسر سسٹم

**لین سینسر سسٹم (Lane Sensor System)** ایک ریڈی ایشن پورٹل مانیٹر (RPM)، اس کے آکیوپینسی ڈیٹا پراسیس، اور چار تک لین کیمروں کے لیے ایک پیرنٹ لین کنٹینر تیار کرتا ہے۔

## سادہ زبان میں اصطلاحات

| اصطلاح | مفہوم |
| --- | --- |
| **آپریشنل ویو کی (Operational View Key)** | ایک اختیاری ٹیگ (مثلاً `north-gate` یا `cargo-inbound`) جو اس لین کو OSCAR Viewer میں ایک نامزد آپریٹر ورک اسپیس میں شامل کرتا ہے۔ |
| **طویل آکیوپینسی کی حد (منٹ)** | منٹوں میں مدت (`1`–`1440`، ڈیفالٹ `1`) جس کے بعد کسی فعال آکیوپینسی کو `Fault - Extended Occupancy` ایونٹ کے طور پر درج کیا جاتا ہے۔ طویل آکیوپینسی کے دوران آنے والا کوئی بھی صرف-گیما الارم (بغیر نیوٹران الارم کے) خودکار طور پر `Code 9998: Extended Occupancy Gamma Alarm` کے طور پر ایڈجوڈیکیٹ ہو جاتا ہے۔ |
| **Enhanced Machine Learning (EML)** | اختیاری Rapiscan الگورتھم جو کم، درمیانی، اور زیادہ توانائی والے گیما کاؤنٹس کا موازنہ کر کے قدرتی کارگو تابکاری (**NORM**، جو خودکار طور پر `Code 9999: EML Non-Threat` کے طور پر ایڈجوڈیکیٹ ہوتی ہے) کو مرتکز خطرے کے ذرائع سے الگ کرتا ہے۔ |
| **وہیکل OCR (`ocrConfig`)** | اختیاری فی لین پسِ منظر OCR (ڈیفالٹ طور پر `Enable Vehicle OCR = false`) جو CPU اور ہیپ وسائل کی گنجائش کے مطابق آکیوپینسی کیمرہ کلپس سے ISO 6346 شپنگ کنٹینر کوڈز (چیک-ڈجٹ تصدیق کے ساتھ) اور لائسنس پلیٹس غیر ہم وقت (asynchronously) طور پر پڑھتا ہے، `vehicleOcr` (`PARQUET_PRIMARY`) تجاویز، تاریخ کے لحاظ سے منظم کراپ تھمب نیلز (`files/ocr/crops/<YYYY-MM-DD>/`، جو محفوظ کردہ `frame-03.jpg` میڈیا اور `ocrCropRetentionDays = 365` سے ہم آہنگ ہوتے ہیں)، اور ایڈجوڈیکیشن کے دوران **Vehicle ID** آٹو-فل شائع کرتا ہے۔ جب `Alarms Only` غیر منتخب ہو تو غیر-الارم کلپس عارضی طور پر اسکین ہو کر OCR کے فوراً بعد حذف کر دیے جاتے ہیں جبکہ `occupancy.videoPaths` خالی (`[]`) رہتا ہے۔ |
| **RPM لائٹس اور ساؤنڈ (`webRelayConfig`)** | ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) HTTP/XML یونٹس (`stateFull.xml` / `state.xml`) کے لیے اختیاری فی لین نیٹ ورک ریلے کنٹرول (ڈیفالٹ طور پر `Enable WebRelay Control = false`)۔ یہ **خودکار (`AUTO`)** آکیوپینسی/EML گیٹ کیپنگ (آکیوپینسیز کے دوران `R1=1, R2=1` کو آرم کرنا، `Code 9999: EML Non-Threat` اور اختیاری طور پر `Code 9998: Extended Occupancy Gamma Alarm` پر فزیکل لائٹس اور ساؤنڈ روکنا، اور قابلِ کارروائی الارمز پر `R3` گیما سرخ لائٹ + سائرن اور/یا `R4` نیوٹران نیلی لائٹ پلس کرنا)، **پاس-تھرو (`PASS_THROUGH`)**، **خاموش (`MUTED`)**، اور بنیادی پلر یونٹ نیز اختیاری معاون ڈرائی-کانٹیکٹ یونٹ پر دستی ایڈمنسٹریٹر اوور رائیڈز کو سپورٹ کرتا ہے۔ |
| **Modbus ایڈریس رینج** | رجسٹر رینج (`From` اور `To`) جو Aspect RPM کنٹرولرز TCP/IP پر استعمال کرتے ہیں۔ |

## عمومی کنفیگریشن

- **ماڈیول کا نام (Module Name)** اور **لین UID (Lane UID)**: لین کو ایک منفرد نمائشی نام اور منفرد ID (`id` لاحقہ جو `urn:osh:system:lane:` کے آخر میں جڑتا ہے) دیں۔
- **آپریشنل ویو کی (Operational View Key)**: اختیاری ویو کی جو اس لین کو OSCAR سروس میں کسی آپریشنل ویو سے منسلک کرنے کے لیے استعمال ہوتی ہے۔
- **طویل آکیوپینسی کی حد (منٹ)**: منٹوں میں مدت (ڈیفالٹ `1` منٹ) جس کے بعد فعال آکیوپینسی طویل آکیوپینسی فالٹ درج کرتی ہے اور صرف-گیما طویل آکیوپینسی خودکار ایڈجوڈیکیشن فعال کرتی ہے۔
- **وہیکل OCR**: اختیاری فی لین OCR ترتیبات (`Enable Vehicle OCR`، `Alarms Only`، `Model Directory`، `Read Container Numbers`، `Read License Plates`، `Camera UIDs`، `Frames Per Clip`، `Container Min Confidence`، `Plate Min Confidence`، `Ignore Top Band Fraction`، `Ignore Bottom Band Fraction`)۔ ڈیفالٹ طور پر غیر فعال ہوتا ہے اور بند ہونے پر صفر رن ٹائم اوور ہیڈ رکھتا ہے۔
- **RPM لائٹس اور ساؤنڈ (WebRelay-Quad)**: اختیاری فی لین WebRelay-Quad ترتیبات (`Enable WebRelay Control`، `Operating Mode`، `Suppress Extended Occupancy Gamma (Code 9998)`، `Primary Host / IP`، `HTTP Port`، اختیاری `Username` / `Password`، `Gamma Pulse Duration (s)`، `Neutron Pulse Duration (s)`، `Poll Interval (s)`، `HTTP Timeout (ms)`، اور اختیاری `Ancillary Dry-Contact Unit`)۔ اس میں SensorHub Admin اور OSCAR Viewer (`Status of Health` اور `Lane View`) میں لائیو ایڈمنسٹریٹر کنٹرول بٹنز شامل ہیں۔
- **مقام (Location)**: لین کا مقررہ عرض البلد اور طول البلد درج کریں (یا OSCAR سروس میں سائٹ ڈایاگرام پر لین پن لگائیں)۔
- **لین ہٹانے پر ڈیٹا حذف کریں (Delete Data on Lane Removal)**: اسے **صرف** اسی وقت فعال کریں جب اس لین کو حذف کرنے پر اس کے تمام تاریخی محفوظ شدہ ریکارڈز کو بھی مستقل طور پر مٹانا مقصود ہو۔

## لین کے اختیارات

- **ابتدائی RPM کنفیگریشن**:
  - **Rapiscan**، **Aspect**، یا **RS-350** منتخب کریں اور ڈیوائس کا IP/ہوسٹ اور TCP پورٹ درج کریں (Rapiscan کے لیے عموماً `10001`، Aspect Modbus کے لیے عموماً `502`، RS-350 کے لیے عموماً `1627`)۔
  - **Aspect** کے لیے Modbus ایڈریس رینج (`From` اور `To`) درج کریں۔
  - **Rapiscan** کے لیے، اگر نوڈ پر `.jar` EML پلگ اِن اپ لوڈ ہو تو **EML کنفیگریشن** (`EML Enabled`، `One Panel Mode`، `Custom Parameters`، اور `Use Auto Accumulate Time`) ترتیب دیں۔
- **ابتدائی کیمرہ کنفیگریشن**:
  - فی لین **4** تک **Sony**، **Axis**، یا **Custom** کیمرے شامل کریں۔
  - **Axis** کیمروں کے لیے اسٹریم کوڈیک (`H.264`) منتخب کریں۔ **Custom** کیمروں کے لیے ہوسٹ اور پورٹ کے بعد RTSP/HTTP اسٹریم پاتھ درج کریں۔
  - **کم بینڈوڈتھ سب اسٹریم پاتھ (اختیاری)** (`lowBitrateStreamPath`): نسبتی RTSP پاتھ (مثلاً `/cam_01_low` یا `/Streaming/Channels/102`)، مکمل `rtsp://` URL، یا اختیاری ساتواں CSV کالم `LowBitrateStreamPath0` / `SubstreamPath0` درج کریں۔ یہ کیمرے کے مقامی کم بٹ ریٹ H.264 سب اسٹریم کے ذریعے موبائل/سیلولر لنکس پر ایڈاپٹیو لائیو HLS (Viewer میں **ویڈیو کا معیار**: `خودکار / اعلیٰ / کم`) فعال کرتا ہے، بغیر کسی غیر فعال ساکٹ اور بغیر سرور سائیڈ سافٹ ویئر ٹرانسکوڈنگ کے۔
- اوپری ٹول بار میں **Apply** اور **Save** پر کلک کریں تاکہ SensorHub ذیلی RPM، آکیوپینسی پراسیس، اور کیمرہ ماڈیولز تخلیق اور شروع کر دے۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#06، 14.9s): لین سسٹم اور جیو ریفرنسڈ سائٹ ڈایاگرام کی ترتیب</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ur/06-admin-manual-lane-and-site-diagram.vtt" srclang="ur" label="اردو" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#07، 11.8s): بیرونی EML VM-250 پلگ اِن اپ لوڈ کریں اور فی لین EML فعال کریں</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ur/07-admin-eml-plugin-setup.vtt" srclang="ur" label="اردو" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#17، 32.4s): وہیکل OCR کی ترتیب، کثیر-پاس ٹرانزٹس کا موازنہ اور ایڈجوڈیکیشن</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ur/17-vehicle-ocr-and-adjudication.vtt" srclang="ur" label="اردو" default>
  </video>
</details>

## وہیکل OCR گھماؤ دوبارہ کوشش

وہیکل OCR میں `uprightContainerConfidence` (گھماؤ دوبارہ کوشش سے قبل سیدھے اعتماد کی حد) کی ڈیفالٹ قدر `0.85` ہے اور یہ `0.0` سے `1.0` تک قدریں قبول کرتا ہے۔ زیادہ قدر زیادہ غیر یقینی سیدھی کنٹینر ریڈنگز کو 180 ڈگری پر دوبارہ آزمائے گی۔ یہ ترتیب ہر لین کے لیے آزادانہ طور پر دونوں ریزولوشنز میں بلٹ اِن DBNet پاتھ پر لاگو ہوتی ہے؛ یہ امیدوار کی منظوری، فاسٹ ماڈل، یا ملٹی-فریم ابتدائی-توقف حدود کو تبدیل نہیں کرتی۔ کسٹم انجن پلگ انز اسے نظر انداز کر سکتے ہیں۔ فیلڈ غیر موجود ہونے پر موجودہ محفوظ شدہ کنفیگریشنز ڈیفالٹ قدر برقرار رکھتی ہیں۔ معمول کے Admin ورک فلو کے ذریعے لین کنفیگریشن محفوظ اور لاگو کریں۔
