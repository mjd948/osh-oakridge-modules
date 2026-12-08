# پائیدار OSCAR ڈیلی فائل جرنل سروس

**پائیدار OSCAR ڈیلی فائل جرنل سروس** خام ریڈی ایشن پورٹل مانیٹر (RPM) پیغامات کو کریش سے قابلِ بحالی بائنری جرنل میں محفوظ کرتی ہے اور کرپٹوگرافک سالمیت کے مینی فیسٹس (`SHA-256`) کے ساتھ مصدقہ روزانہ CSV فائلیں (`dailyfiles/`) شائع کرتی ہے۔

## سادہ زبان میں اصطلاحات

| اصطلاح | مفہوم |
| --- | --- |
| **ڈیلی فائل (Daily File)** | ایک معیاری CSV لاگ جس میں کسی لین کے ایک کیلنڈر دن کے خام RPM اسٹیٹس، بیک گراؤنڈ (`GB`، `NB`)، آکیوپینسی آغاز/اختتام (`GS`، `GX`)، گیما/نیوٹران کاؤنٹ (`GC`، `NC`)، اور الارم (`GA`، `NA`، `NS`) کی سطریں شامل ہوتی ہیں۔ |
| **جرنل سیگمنٹ (Journal Segment)** | ایک append-only بائنری فائل جو روزانہ CSV اشاعت سے پہلے ہر موصول ہونے والی RPM سطر کو `CRC32C` چیک سم کے ساتھ محفوظ کرتی ہے۔ اگر دن کے دوران بجلی منقطع ہو جائے تو OSCAR اسٹارٹ اپ پر جرنل کو دوبارہ چلاتا ہے تاکہ کوئی لین پیغام ضائع نہ ہو۔ |
| **مینی فیسٹ اور لیجر (Manifest & Ledger)** | کیلنڈر دن بند ہونے پر لکھی جانے والی تصدیقی فائلیں۔ یہ شائع شدہ CSV کی عین سطروں کی تعداد، بائٹ سائز، اور `SHA-256` چیک سم ریکارڈ کرتی ہیں تاکہ آپریٹرز اور آڈیٹرز تصدیق کر سکیں کہ فائل مکمل اور غیر تبدیل شدہ ہے۔ |
| **Fsync** | آپریٹنگ سسٹم کے بفر شدہ رائٹس کو فزیکل ڈسک پر فلش کرنا تاکہ منظور شدہ RPM پیغامات اچانک ہوسٹ ریبوٹ کے باوجود محفوظ رہیں۔ |

## کنفیگریشن حوالہ

- **اسٹوریج روٹ (Storage Root)**: بنیادی فولڈر جس میں نجی بائنری جرنل اور شائع شدہ روزانہ CSV فائلیں دونوں محفوظ ہوتی ہیں۔
- **جرنل ڈائریکٹری (Journal Directory)**: **اسٹوریج روٹ** کے اندر ذیلی فولڈر جو فعال اور مہر بند بائنری جرنل سیگمنٹس اور روزانہ لیجرز محفوظ کرتا ہے۔
- **پبلیکیشن ڈائریکٹری (Publication Directory)**: **اسٹوریج روٹ** کے اندر ذیلی فولڈر جہاں مکمل شدہ روزانہ CSV فائلیں اور ان کی `.manifest.json` سالمیت فائلیں شائع کی جاتی ہیں۔
- **ڈیلی فائل ٹائم زون (Daily File Time Zone)**: مقامی IANA ٹائم زون (مثلاً `UTC` یا `America/New_York`) جو ڈیلی فائلز کے لیے آدھی رات کے رول اوور کا تعین کرنے کے لیے استعمال ہوتا ہے۔
- **ڈیلی فائل آبزرویشن موڈ (Daily File Observation Mode)**:
  - `LATEST` *(OSCAR 4.0 کا تجویز کردہ ڈیفالٹ `PARQUET_PRIMARY` اور `liveOnlyOutputNames: ["dailyFile"]` کے ساتھ)*: PostgreSQL، WAL، یا Parquet میں قطاریں دوہرائے بغیر براہِ راست پائیدار CRC32C جرنل اور نصف شب CSV/مینی فیسٹ میں لکھتے ہوئے ConSys MQTT پر لائیو `dailyFile` پیغامات اسٹریم کرتا ہے؛ `/buckets/dailyfiles/dailyfile-slice` آج کے غیر مہر بند لائیو جرنل ریکارڈز اور مکمل شدہ دنوں کی CSVs دونوں فراہم کرتا ہے۔
  - `FULL`: لیگیسی ڈپلائمنٹس کے لیے مطابقتی `dailyFile` آبزرویشنز شائع کرتا ہے اور دن کی CSV اور مینی فیسٹ کی تصدیق ہو جانے کے بعد مکمل شدہ ڈیٹابیس قطاریں صاف کر دیتا ہے۔
  - `NONE`: لائیو `dailyFile` ConSys آبزرویشنز شائع کیے بغیر صرف پائیدار بائنری جرنل اور روزانہ CSV فائلیں لکھتا ہے۔
- **Fsync وقفہ (ملی سیکنڈ)**، **زیادہ سے زیادہ ان فورسڈ ریکارڈز**، اور **زیادہ سے زیادہ ان فورسڈ بائٹس**: کنٹرول کرتے ہیں کہ منظور شدہ RPM سطریں کتنی بار فزیکل ڈسک پر فلش کی جاتی ہیں (ڈیفالٹ طور پر `1000 ms`، `256 records`، یا `262144 bytes`)۔
- **زیادہ سے زیادہ سیگمنٹ بائٹس** اور **زیادہ سے زیادہ سیگمنٹ عمر (سیکنڈ)**: کنٹرول کرتے ہیں کہ فعال جرنل فائل کب نئی سیگمنٹ فائل پر منتقل (roll over) ہوتی ہے۔
- **زیادہ سے زیادہ ریکارڈ بائٹس**: UTF-8 بائٹس میں کسی ایک خام RPM پیغام کا زیادہ سے زیادہ اجازت یافتہ سائز۔
- **مہر بند جرنل ریٹینشن (دن)**: دن بند ہونے اور اس کی شائع شدہ CSV کی تصدیق ہو جانے کے بعد مہر بند بائنری جرنل سیگمنٹس محفوظ رکھنے کے دن (`0` مہر بند سیگمنٹس کو غیر معینہ مدت تک محفوظ رکھتا ہے)۔
- **مہر بند جرنل حذف کرنے سے پہلے بیک اپ لازمی قرار دیں**: فعال ہونے پر OSCAR معیاد پوری ہونے والے مہر بند جرنل دن کو اس وقت تک حذف نہیں کرتا جب تک کوئی بیرونی بیک اپ تصدیقی مارکر اس بات کی توثیق نہ کر دے کہ وہ دن آف-ہوسٹ آرکائیو ہو چکا ہے۔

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

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#03، 11.4s): Parquet کولڈ-ٹائر آرکائیوز اور سنگل-اسنیپ شاٹ بیک اپ کی تصدیق کریں</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/03-archive-and-snapshot-backup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/03-archive-and-snapshot-backup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/03-archive-and-snapshot-backup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/03-archive-and-snapshot-backup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/03-archive-and-snapshot-backup.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ur/03-archive-and-snapshot-backup.vtt" srclang="ur" label="اردو" default>
  </video>
</details>
