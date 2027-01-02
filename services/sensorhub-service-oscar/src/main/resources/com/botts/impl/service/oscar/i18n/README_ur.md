# OSCAR 4.6.9 (Empanada) ایڈمنسٹریٹر اور آپریٹر مینوئل

یہ مینوئل پہلے استعمال اور مکمل آپریشنل طریقہ کار کا احاطہ کرتا ہے، بشمول سرٹیفکیٹ پر اعتماد، سائن اِن، سائٹ ڈایاگرام کی جیو ریفرنسنگ، لین امپورٹ/دستی تخلیق، الارم ایڈجوڈیکیشن اور شواہد، واقعات (Events) کا جائزہ، قومی اعداد و شمار، رپورٹس، اور نوڈ فیڈریشن۔

> **ترجمہ نوٹ:** یہ OSCAR ان-ایپ یوزر انٹرفیس اور آپریٹر مینوئل کا اردو ترجمہ ہے، جسے ایڈمنسٹریشن انٹرفیس فعال زبان کے مطابق خودکار طور پر منتخب کرتا ہے۔ اسکرین شاٹس انگریزی انٹرفیس دکھاتے ہیں۔ دیگر 10 دستیاب زبانیں:

- [English](README.md)
- [Español](README_es.md)
- [Français](README_fr.md)
- [Ελληνικά](README_el.md)
- [中文](README_zh.md)
- [हिन्दी](README_hi.md)
- [العربية](README_ar.md)
- [বাংলা](README_bn.md)
- [Português](README_pt.md)
- [Русский](README_ru.md)

> **دائرہ کار اور حفاظت۔** اسکرین شاٹس میں نظر آنے والی قدریں محض مثالیں ہیں۔ اپنی اصل سائٹ کے لیے منتخب کردہ ہوسٹ نام، نقاط (coordinates)، ڈیوائس ایڈریسز، پورٹس، یوزر نیمز، پاس ورڈز، ڈیٹا محفوظ رکھنے کی پالیسی (retention policy)، اور ڈیٹابیس استعمال کریں۔ کنفیگریشن میں تبدیلیوں کے لیے OSCAR ایڈمنسٹریٹر اکاؤنٹ درکار ہے۔ کسی سرٹیفکیٹ پر اعتماد کرنے سے پہلے ڈپلائمنٹ ایڈمنسٹریٹر سے اس کے فنگرپرنٹ کی تصدیق کریں۔ کبھی بھی غیر مصدقہ سرٹیفکیٹ امپورٹ نہ کریں اور نہ ہی مثالی اسناد (credentials) دوبارہ استعمال کریں۔

## فہرستِ مضامین

1. [شروع کرنے سے پہلے](#1-شروع-کرنے-سے-پہلے)
2. [OSCAR سرٹیفکیٹ پر اعتماد کریں](#2-oscar-سرٹیفکیٹ-پر-اعتماد-کریں)
3. [سائن اِن کریں اور محفوظ کرنے کا طریقہ سمجھیں](#3-سائن-اِن-کریں-اور-محفوظ-کرنے-کا-طریقہ-سمجھیں)
4. [OSCAR Service Module کی ترتیب](#4-oscar-service-module-کی-ترتیب)
5. [جیو ریفرنسڈ سائٹ ڈایاگرام بنائیں اور اپ لوڈ کریں](#5-جیو-ریفرنسڈ-سائٹ-ڈایاگرام-بنائیں-اور-اپ-لوڈ-کریں)
6. [`config.csv` کے ذریعے لینز امپورٹ یا ایکسپورٹ کریں](#6-configcsv-کے-ذریعے-لینز-امپورٹ-یا-ایکسپورٹ-کریں)
7. [Lane System دستی طور پر بنائیں](#7-lane-system-دستی-طور-پر-بنائیں)
8. [OSCAR Viewer چلائیں](#8-oscar-viewer-چلائیں)
9. [قومی اعداد و شمار (National Statistics)](#9-قومی-اعداد-و-شمار-national-statistics)
10. [رپورٹ تیار کرنا (Report Generation)](#10-رپورٹ-تیار-کرنا-report-generation)
11. [نوڈ فیڈریشن (Node Federation)](#11-نوڈ-فیڈریشن-node-federation)
12. [ڈیٹا ریٹینشن اور اسٹوریج کا طرزِ عمل](#12-ڈیٹا-ریٹینشن-اور-اسٹوریج-کا-طرزِ-عمل)
13. [تصدیقی چیک لسٹ (Validation Checklist)](#13-تصدیقی-چیک-لسٹ-validation-checklist)
14. [مسائل کا حل (Troubleshooting)](#14-مسائل-کا-حل-troubleshooting)
15. [متعلقہ دستاویزات](#15-متعلقہ-دستاویزات)

## 1. شروع کرنے سے پہلے

آپ کو درج ذیل چیزوں کی ضرورت ہوگی:

- ایک انسٹال شدہ اور فعال OSCAR 4.6.9 ڈپلائمنٹ؛
- OSCAR کا URL، جو عموماً `https://oscar.local/` ہوتا ہے جب تک ڈپلائمنٹ کے دوران کوئی دوسرا ہوسٹ نام منتخب نہ کیا گیا ہو؛
- `/admin/` کے لیے ایک ایڈمنسٹریٹر اکاؤنٹ؛
- منظور شدہ سائٹ تصویر اور اس کے نچلے بائیں (lower-left) اور اوپری دائیں (upper-right) کونوں کے عرض البلد/طول البلد (latitude/longitude)؛
- ہر RPM کا IP ایڈریس یا DNS نام اور پورٹ؛
- ہر کیمرے کا IP ایڈریس یا DNS نام، اسناد (credentials)، مینوفیکچرر، اور اسٹریم کی تفصیلات؛ اور
- ایک ایسے ورک اسٹیشن پر معاونت یافتہ براؤزر جو OSCAR ہوسٹ نام کو حل (resolve) کر سکے اور اس تک رسائی رکھتا ہو۔

انسٹالیشن کے لیے ریلیز [کوئیک اسٹارٹ (Quick Start)](https://github.com/ORNL/oscar/blob/main/dist/release/QUICKSTART.md) استعمال کریں۔ [ڈپلائمنٹ گائیڈ (Deployment Guide)](https://github.com/ORNL/oscar/blob/main/dist/release/DEPLOYMENT.md) میں انیشلائزیشن، DNS، سرٹیفکیٹس، لائف سائیکل کمانڈز، سیکیورٹی چیکس، اور اپ گریڈز کی تفصیل موجود ہے۔ OSCAR میں کوئی پہلے سے طے شدہ (default) ایڈمنسٹریٹر پاس ورڈ شامل نہیں ہوتا؛ پاس ورڈ `oscar init` کے دوران فراہم کیا جاتا ہے۔

نئی پروڈکشن سائٹس کے لیے **Ubuntu Server Bare-Metal Autoinstall USB** (Ubuntu Server 24.04 یا 26.04 LTS) **ترجیحی اور تجویز کردہ ڈپلائمنٹ طریقہ** ہے۔ دستی Ubuntu Server Docker انسٹالیشن (`oscar.sh`) اور Windows 11 + WSL 2 (`oscar.bat`) بدستور معاونت یافتہ متبادل کے طور پر دستیاب ہیں۔

### جغرافیائی نقاط اور نیٹ ورک کے اصول

- عرض البلد (Latitude) اور طول البلد (Longitude) WGS 84 میں اعشاری ڈگریوں (decimal degrees) میں ہوتے ہیں۔ عرض البلد شمال کی طرف مثبت اور جنوب کی طرف منفی ہوتا ہے؛ طول البلد مشرق کی طرف مثبت اور مغرب کی طرف منفی ہوتا ہے۔
- ایک درست سائٹ مستطیل (rectangle) کے لیے ضروری ہے کہ `lower-left latitude < upper-right latitude` اور `lower-left longitude < upper-right longitude` ہو۔ عرض البلد -90 اور 90 کے درمیان، اور طول البلد -180 اور 180 کے درمیان ہونا چاہیے۔
- ہوسٹ کو اسی شکل میں درج کریں جس کی فیلڈ تقاضا کرتی ہے۔ RPM کنفیگریشن میں ہوسٹ اور پورٹ کی الگ الگ فیلڈز ہوتی ہیں۔ کیمرہ کنفیگریشن میں الگ پورٹ فیلڈ نہیں ہوتی، اس لیے غیر-ڈیفالٹ پورٹ کی صورت میں اسے کیمرہ ہوسٹ کے ساتھ شامل کریں، مثلاً `192.0.2.25:8554`۔
- لین کیمرہ ہوسٹ میں `rtsp://` شامل نہ کریں۔ `Lane System` خودکار طور پر RTSP URL تیار کرتا ہے۔

### اہم اصطلاحات کی وضاحت

| اصطلاح | سادہ زبان میں مفہوم |
| --- | --- |
| **آکیوپینسی (Occupancy)** | اندراج (`GS`) اور اخراج (`GX`) کے ٹریگرز کے درمیان کسی ریڈی ایشن پورٹل لین سے کسی گاڑی، کنٹینر، یا پیدل شخص کا ایک مکمل گزرنا۔ |
| **CPS (Counts Per Second)** | بیک گراؤنڈ یا آکیوپینسی کے دوران ہر سیمپلنگ وقفے میں ناپی گئی تابکاری ڈیٹیکٹر کی خام کاؤنٹ شرح (فی سیکنڈ گنتی)۔ |
| **NSIGMA (`N-Sigma`)** | موجودہ گیما کاؤنٹ شرح حالیہ بیک گراؤنڈ اوسط سے کتنے معیاری انحراف (`σ`) اوپر ہے؛ اسے بیک گراؤنڈ کے اتار چڑھاؤ کے باوجود مستقل مزاجی سے گیما الارم ٹریگر کرنے کے لیے استعمال کیا جاتا ہے۔ |
| **NORM (Naturally Occurring Radioactive Material)** | قدرتی ریڈیو آئسوٹوپس پر مشتمل غیر خطرناک کارگو (مثلاً کھاد، کٹی لٹر، سیرامکس، یا کیلوں میں پوٹاشیم-40، یا گرینائٹ اور ٹائل میں تھوریم/یورینیم سیریز)۔ |
| **EML (Enhanced Machine Learning) اور کوڈ `9999`** | Rapiscan پورٹلز کے لیے ایسا الگورتھم جو کم، درمیانی، اور زیادہ توانائی والی گیما ونڈوز کا موازنہ کر کے غیر خطرناک **NORM** کارگو کو مرتکز خطرے کے ذرائع سے الگ کرتا ہے۔ جب EML کسی الارم کو غیر خطرناک قرار دیتا ہے تو OSCAR خودکار ایڈجوڈیکیشن (`Code 9999: EML Non-Threat`) درج کر دیتا ہے۔ |
| **طویل آکیوپینسی (`Fault - Extended Occupancy`) اور کوڈ `9998`** | جب کوئی گاڑی کسی لین میں کم از کم اس کے مقرر کردہ **Extended Occupancy Threshold (min)** (`extendedOccupancyThresholdMinutes`، `1`–`1440` منٹ، ڈیفالٹ `1` منٹ) تک رکی رہے، تو OSCAR `Fault - Extended Occupancy` اسٹیٹس آبزرویشن شائع کرتا ہے اور لین خالی ہونے تک اس خرابی کو رپورٹس/اعداد و شمار میں شمار کرتا ہے۔ اگر وہ طویل آکیوپینسی **صرف گیما الارم** (`gammaAlarm = true`، `neutronAlarm = false`) کے ساتھ مکمل ہو تو OSCAR اسے لائیو ڈیش بورڈ قطار سے روک لیتا ہے اور خودکار ایڈجوڈیکیشن (`Code 9998: Extended Occupancy Gamma Alarm`) درج کر دیتا ہے۔ کسی بھی ایسی طویل آکیوپینسی کی کبھی خودکار ایڈجوڈیکیشن نہیں کی جاتی جس میں نیوٹران الارم شامل ہو۔ |
| **WebID اور DRF (Detector Response Function)** | **WebID** سینڈیا فل اسپیکٹرم (Sandia Full Spectrum) آئسوٹوپ شناختی سروس ہے جو اپ لوڈ کیے گئے ہینڈ ہیلڈ RIID اور پورٹل اسپیکٹرا (`.n42`، Ortec ASCII `.spe`، Ortec/Canberra بائنری `.spc`، اور `.xml`) کا تجزیہ کرتی ہے، اور Full Spectrum کے آف لائن یا ایئر گیپڈ ہونے پر خودکار طور پر مقامی فوٹو پیک نیوکلائیڈ شناخت (local photopeak nuclide identification) پر منتقل ہو جاتی ہے؛ گیما انرجی اسپیکٹروگرامز ڈیفالٹ طور پر لوگاریتھمک `Counts (Log)` اسکیل میں کھلتے ہیں جن میں 1-کلک `Linear` ٹوگل موجود ہوتا ہے۔ **DRF** سروس WebID کو بتاتی ہے کہ اسپیکٹرم حاصل کرنے کے لیے کون سا فزیکل ڈیٹیکٹر ماڈل اور جیومیٹری استعمال ہوئی تھی۔ |
| **ڈیلی فائل اور ریکارڈ کوڈز (`GB`، `GS`، `GA`، `NS`، `GX`، `SG1`–`SG3`، `SN1`–`SN2`)** | خام RPM پیغامات کا فی لین روزانہ CSV لاگ جو OSCAR کے کریش سے قابلِ بحالی ڈیلی جرنل میں ہم وقت (synchronously) محفوظ ہوتا ہے (PostgreSQL یا Parquet میں قطاریں دوہرائے بغیر لائیو اسٹریم ہوتا ہے) اور آج کے فعال جرنل نیز مکمل شدہ دنوں کی CSV فائلوں دونوں سے بلاتعطل فراہم کیا جاتا ہے۔ اہم کوڈز: `GB`/`NB` = گیما/نیوٹران بیک گراؤنڈ، `GS` = آکیوپینسی کا آغاز، `GC`/`NC` = گیما/نیوٹران کاؤنٹ پروفائل، `GA`/`NA`/`NS` = گیما/نیوٹران الارم، `GX` = آکیوپینسی کا اختتام، `TT`/`TC` = ٹیمپر فالٹ/کلیئر، اور `SG1`–`SG3`/`SN1`–`SN2` = روزانہ گیما/نیوٹران ہارڈویئر سیٹ اپ پیرامیٹرز (جو Rapiscan ڈرائیور پر خودکار لاگو ہوتے ہیں)۔ |
| **ایونٹ UUID (Event UUID)** | ہر آکیوپینسی ایونٹ کو تفویض کردہ عالمی منفرد شناخت کار (`UUID`) تاکہ آپریٹرز تلاش کر سکیں، QR خلاصے ایکسپورٹ کر سکیں، اور رپورٹس نیز فیڈریٹڈ نوڈز میں عین اسی ایونٹ کا سراغ لگا سکیں۔ |
| **آپریشنل ویو (Operational View)** | ایک نامزد فلٹر جسے اوپری بار کے **Scoped View** ڈراپ ڈاؤن سے (یا `?view=<key>` / `/view/<key>` URLs کے ذریعے) منتخب کیا جا سکتا ہے، اور جو کسی ورک اسٹیشن کے Dashboard، Events، Status of Health، Map، اور Report Generator کو ہر صارف کی تفویض کردہ ویو اجازتوں کا احترام کرتے ہوئے لینز کے ایک مخصوص گروپ تک محدود رکھتا ہے۔ |
| **Parquet کولڈ ٹائر (`PARQUET_PRIMARY`)** | PostgreSQL اور PostGIS پر OSCAR 4.6.9 کا واحد اسٹوریج موڈ۔ PostgreSQL میں 30 منٹ کی فعال اسٹیجنگ ونڈو رکھی جاتی ہے، جس کے بعد پسِ منظر آرکائیونگ خودکار طور پر مکمل پارٹیشنز کو کمپریسڈ Apache Parquet آرکائیوز میں ایکسپورٹ کر دیتی ہے—جس سے ایک بار لکھے جانے والے تیز رفتار ٹیلی میٹری ڈیٹا کو کمپیکٹ اور قابلِ تلاش ایونٹ آرکائیوز سے الگ کر دیا جاتا ہے—جبکہ ڈیلی فائلیں تہرے اسٹوریج (triple-storage) کے بغیر براہِ راست جرنل میں اسٹریم ہوتی ہیں۔ |
| **محفوظ کردہ 5 فریم میڈیا (Retained 5-Frame Media)** | ہر الارم آکیوپینسی کے لیے OSCAR یکساں فاصلے پر 5 JPEG اسنیپ شاٹس (`frame-01.jpg` سے `frame-05.jpg`) اخذ کرتا ہے۔ 30 دن بعد ثانوی فریمز (`01`، `02`، `04`، `05`) حذف کر دیے جاتے ہیں جبکہ وسطی کلیدی فریم (`frame-03.jpg`) محفوظ رہتا ہے۔ |
| **کنٹینر اور لائسنس پلیٹ OCR (`Vehicle OCR`)** | اختیاری فی لین پسِ منظر OCR (ڈیفالٹ طور پر غیر فعال) جو سرور CPU اور میموری کی گنجائش کے مطابق غیر ہم وقت (asynchronously) طور پر ISO 6346 شپنگ کنٹینر کوڈز (چیک-ڈجٹ تصدیق کے ساتھ) اور لائسنس پلیٹس پڑھتا ہے۔ یہ تاریخ کے لحاظ سے منظم JPEG شواہد کے کراپس `frame-03.jpg` کے ساتھ محفوظ کرتا ہے (ڈیفالٹ ریٹینشن 365 دن) اور تصدیق شدہ کنٹینرز یا زیادہ اعتماد (`>= 85%`) والی پلیٹس کے لیے **Vehicle ID** خودکار پُر کر دیتا ہے؛ جب **Alarms Only** غیر منتخب ہو تو غیر-الارم کلپس اسکین ہو کر فوراً حذف کر دیے جاتے ہیں۔ |
| **کارگو NII (`WCO UFF 2.0` اور `3.0.0`)** | تجارتی کارگو ایکس رے معائنہ آرکائیوز (`.uff`) کے لیے اختیاری انضمام (ڈیفالٹ طور پر غیر فعال)۔ آپریٹرز کسی بھی وقت **Secondary Inspection** میں مقامی `.uff` فائلیں اپ لوڈ کر سکتے ہیں، یا ایڈمنسٹریٹرز صرف-پڑھنے (read-only) کے لیے نیٹ ورک شیئر منسلک کر سکتے ہیں تاکہ تازہ ترین-اوّل شاردڈ انڈیکسنگ، 16-بٹ ریڈیوگراف ویونگ، اور درست یا 1-حرفی فزی (fuzzy) کنٹینر/پلیٹ مطابقت حاصل کی جا سکے۔ |
| **SAN (Subject Alternative Name)** | HTTPS سرٹیفکیٹ کے اندر درج ہوسٹ ناموں اور IP ایڈریسز کی فہرست (مثلاً `oscar.local` اور `192.0.2.10`) جسے براؤزر کنکشن پر اعتماد کرنے سے پہلے جانچتا ہے۔ |
| **Passkeys (WebAuthn / FIDO2) اور مستقل سیشنز** | Windows Hello، Touch ID، Face ID، یا USB/NFC ہارڈویئر سیکیورٹی کیز (مثلاً YubiKey) کے ذریعے فشنگ-مقاوم (phishing-resistant) سائن اِن، جس کی تصدیق انٹرنیٹ رسائی کے بغیر مقامی طور پر OSCAR سرور پر ہوتی ہے۔ مخصوص ورک اسٹیشنز براؤزر ری اسٹارٹ، ہوسٹ ریبوٹ، اور اپ گریڈ کے دوران بھی سائن اِن رہتے ہیں جب تک واضح **Log Out** یا ایڈمنسٹریٹر کی منسوخی نہ ہو؛ فون سے پاک سہولیات مضبوط انفرادی مقامی پاس ورڈز استعمال کر سکتی ہیں (جو کسی بھی ریموٹ Zero-Trust ہب یا کارپوریٹ SSO اسناد سے آزاد ہوتے ہیں)۔ |
| **فیڈریشن سروس ٹوکنز (`oscar_fed_...`)** | محدود دائرہ کار والے اور قابلِ منسوخی اسناد (`Viewer` صرف-پڑھنے یا `Operator`) جو مانیٹر کیے جانے والے نوڈ پر **Users & Access (`/users`) -> Federation Tokens** میں بنائے جاتے ہیں اور مانیٹرنگ/HQ نوڈ پر **Servers (`/servers?auth=bearer`)** میں پیسٹ کیے جاتے ہیں تاکہ دور دراز سائٹس انسانی پاس ورڈز شیئر کیے بغیر ڈیٹا اور الرٹس فیڈریٹ کر سکیں۔ |
| **USB بیک اپس (`/usb-backups`)** | بیرونی USB 3.x NVMe SSD (ڈیفالٹ `NTFS`) پر صفر-ڈاؤن ٹائم انکریمنٹل اختیاری بیک اپ، جس کا انتظام **OSCAR Viewer -> USB Backups** یا `oscar usb-backup` سے کیا جاتا ہے، اور جو `continual` پسِ منظر سنک، `occasional` وزٹ سنک، محفوظ `eject` (`SAFE_TO_UNPLUG`)، لیپ ٹاپ ڈیلٹا کاپی، اور `usb-backup restore` کی سہولت دیتا ہے۔ |
| **پلگ ایبل ایکسٹینشنز (`/extensions`)** | ایڈمنسٹریٹر ورک اسپیس (**OSCAR Viewer -> Runtime Extensions**) جہاں اپ گریڈ-محفوظ علاقائی OCR پیکس، آف لائن Leaflet `.pmtiles` بیس میپس، کسٹم اسپیکٹروسکوپی لائبریریاں، انٹرپرائز CA سرٹیفکیٹس (`.pem`/`.crt`)، ایڈجوڈیکیشن پالیسی پیکس، Enhanced Machine Learning (EML) پلگ انز، کارگو NII SMB شیئرز، اور **Predictive Maintenance** رول پیکس/SPI پلگ انز اپ لوڈ کیے جا سکتے ہیں—نیز براؤزر میں **Visual 20-Rule Threshold Editor** (`/extensions?tab=diagnostics`، جو `/var/lib/oscar/extensions/diagnostics/` میں محفوظ ہوتا ہے) 1-کلک ڈیفالٹ ری سیٹ کے ساتھ۔ |
| **عملی ٹریننگ سینڈ باکس (`oscar-sandbox`، `:8444`)** | الگ تھلگ عارضی مشق کا ماحول (`sudo bash oscar.sh sandbox start` / `.\oscar.bat sandbox start`) جو HTTPS پورٹ `:8444` (`PARQUET_PRIMARY` موڈ، کولڈ آرکائیونگ غیر فعال) پر بلٹ اِن سیمولیٹڈ Rapiscan RPM، RS-350 بیک پیک، RTSP کیمرہ، اور `WebRelay-Quad` ڈیوائسز کے ساتھ چلتا ہے۔ اس میں Operator، Supervisor، اور Administrator ٹریکس میں 23 رہنمائی شدہ 4-لسانی لیبز (بشمول Predictive Subsystem Health اور Bulk Maintenance Triage) شامل ہیں، یہ ہر ایکسپورٹ پر `TRAINING SANDBOX — NON-OPERATIONAL` مہر لگاتا ہے، اور بند ہونے پر لائیو آپریشنل ریکارڈز کو چھوئے بغیر تمام مشقی ڈیٹا مٹا دیتا ہے۔ |
| **RPM لائٹس اور ساؤنڈ (`WebRelay-Quad`)** | ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) پلر اور معاون ڈرائی-کانٹیکٹ یونٹس کے لیے اختیاری فی لین نیٹ ورک ریلے انضمام (ڈیفالٹ طور پر غیر فعال)۔ یہ **Automatic (`AUTO`)** الارم گیٹ کیپنگ (`Code 9999: EML Non-Threat` اور اختیاری طور پر `Code 9998` پر فزیکل لائٹس اور ساؤنڈ روکنا، قابلِ کارروائی الارمز پر گیما/نیوٹران اشارے پلس کرنا، اور بند ہونے پر fail-safe رہنا)، **Pass-Through (`PASS_THROUGH`)**، **Muted (`MUTED`)**، اور لائیو دستی ایڈمنسٹریٹر کنٹرولز فراہم کرتا ہے۔ |
| **سائیڈ بائی سائیڈ CAS RPM ایج پراکسی (`oscar-rpm-proxy`)** | ایسے پورٹلز کے لیے اختیاری الگ کنٹینر سروس (`sudo bash oscar.sh rpm-proxy` / `.\oscar.bat rpm-proxy`) جو موجودہ سینٹرل الارم اسٹیشن (CAS) کے ساتھ OSCAR چلاتے ہیں۔ یہ Port-Mapped (`11601..11650`) یا Transparent Virtual-IP `:1600` موڈ کے ذریعے `< 1 ms` تاخیر پر `1–50` Rapiscan RPM TCP فیڈز کو تقسیم (fan out) کرتی ہے، کیشڈ سیٹ اپ فریمز دوبارہ چلاتی ہے، OSCAR ری اسٹارٹس/اپ گریڈز کے دوران CAS کو منسلک رکھتی ہے، اور `<= 4.0 s` میں فزیکل RPM منقطع ہونے کی اطلاع آگے منتقل کرتی ہے۔ |
| **کسٹم ڈیش بورڈز (`/dashboards`)** | بائیں نیویگیشن ڈراور میں اختیاری (opt-in) ملٹی-وجیٹ ورک اسپیس جو تمام معیاری OSCAR صفحات کو جوں کا توں رکھتا ہے۔ یہ اسٹارٹر ٹیمپلیٹس (**Multi-Lane Wallboard**، **Alarm & Map Overview**، **Statistics Overview**، **Dashboard**، اور **Blank dashboard**)، فی آپریٹر/ویو علیحدگی، تصدیق شدہ JSON امپورٹ/ایکسپورٹ (`<= 512 KiB`)، عالمی سمعی الارم مانیٹرنگ، اور 50-لین کارکردگی کی حفاظتی حدود (`<= 4` لائیو ویڈیو وجیٹس، `<= 6` لائیو چارٹس، اور `>= 60 s` خودکار اعداد و شمار ریفریش) فراہم کرتا ہے۔ |
| **موبائل ڈیٹیکٹر سسٹم (`Mobile Detector System`)** | پہنے جانے والے **RS-350** بیک پیکس (1,024-چینل اسپیکٹرا + `WebID`) اور دستی **Kromek D5** واکرز (4,096-چینل اسپیکٹرا) کے لیے مخصوص Admin Console (`/admin/`) ماڈیول، جو موبائل یونٹس کو مقررہ وہیکل پورٹلز سے صاف طور پر الگ رکھتا ہے۔ یہ **Map (`/map`)** پر GPS گشت کے راستے اور الارم ہاٹ اسپاٹس ریکارڈ کرتا ہے، **Status of Health (`/health`)** پر انڈور/بغیر-GPS آن لائن ہارٹ بیٹس برقرار رکھتا ہے، اور **Lane View (`/lane-view`)** پر لائیو اسپیکٹرا دکھاتا ہے۔ |
| **UPS اور منظم محفوظ شٹ ڈاؤن** | اختیاری مقامی ہوسٹ پاور پروٹیکشن مانیٹرنگ (Linux پر `oscar.sh ups`؛ Windows 11 پر `oscar.bat ups`)، جو غیر کنفیگر ہونے پر پوشیدہ رہتی ہے۔ فعال ہونے پر **Status of Health (`/health`)** لائیو بیٹری چارج، رن ٹائم، اور لوڈ دکھاتا ہے، بجلی منقطع ہونے یا خرابی کی صورت میں ہر OSCAR Viewer صفحے پر اوپری بار میں **UPS Power Alert** بینر ظاہر ہوتا ہے، اور کم بیٹری کی حد پر پہنچنے پر منظم، ڈیٹابیس-محفوظ شٹ ڈاؤن شروع ہوتا ہے (پاور آف سے پہلے OSCAR کو صاف طور پر ڈرین اور PostgreSQL کو فلش کرتے ہوئے)۔ |
| **طویل المدتی صحت کی صورتحال (Predictive Subsystem Health)** | محدود `O(1)` فی گھنٹہ ہیلتھ رول اپ اور کئی مہینوں کا رجحان تجزیہ انجن جو پورٹل ڈیٹیکٹرز، کیمروں، OCR، موبائل یونٹس، سائٹ نیٹ ورکنگ، ہوسٹ اسٹوریج/درجہ حرارت، UPS پاور، اور کنٹرولرز کو کمپریسڈ ماہانہ شاردز (`<stateDir>/subsystem-health/`) میں صفر SQL انڈیکسز اور UI درخواستوں پر صفر DuckDB کوئریز کے ساتھ ٹریک کرتا ہے۔ |
| **مینٹیننس انڈیکیٹر (`DTC`)** | ایک ڈائیگناسٹک ٹربل کوڈ (`DIAG-...`) جو اس وقت `ADVISORY`، `MAINTENANCE`، یا `CRITICAL` شدت پر جاری ہوتا ہے جب مسلسل ٹیلی میٹری کیلیبریٹڈ اصولوں کی خلاف ورزی کرے۔ ہر کارڈ میں مشاہدہ شدہ شواہد، آپریٹر پر اثر، ممکنہ اسباب، فیلڈ چیکس، اور اصول کا ماخذ (`Diagnosed by:` / `ruleId@version`) درج ہوتا ہے، اور یہ Smart Re-Arming (`Snooze`، `Dismiss at Baseline`، `Resolve`) کو سپورٹ کرتا ہے۔ |
| **تاریخی رول اپ بیک فل (Historical Rollup Backfill)** | خودکار، قابلِ تسلسل، تازہ ترین-اوّل پسِ منظر انڈیکسنگ جو ایک واحد میموری-محدود (`256 MB`) تھریڈ پر مہر بند Parquet آرکائیوز سے `120` ماہ (`10` سال) تک کے تاریخی فی گھنٹہ ہیلتھ رول اپس تیار کرتی ہے جبکہ لائیو مانیٹرنگ اور انٹرایکٹو کوئریز کو ترجیح دیتی ہے۔ |
| **اسسمنٹ رولز اور ایڈوائزرز (Assessment Rules & Advisors)** | دو تہوں پر مشتمل پلگ ایبل تشخیصی ڈھانچہ جس کا معائنہ `/health` پر کیا جاتا ہے۔ Layer 1 **Assessment Rules** (`SubsystemAssessmentRule`: 20 بلٹ اِن کیلیبریٹڈ اصول مع اختیاری پلگ انز) محفوظ حدود کے ساتھ بے قاعدگیوں کا پتا لگاتے ہیں؛ Layer 2 **Diagnostic Advisors** (`EquipmentDiagnosticAdvisor`) ہارڈویئر سے مخصوص فیلڈ چیکس اور تکنیکی معاونت کے نوٹس منسلک کرتے ہیں۔ |
| **فلیٹ ریلائیبلٹی ایکسپورٹ (Fleet Reliability Export)** | `30`، `90`، یا `365` دنوں کے شناخت سے پاک (de-identified) آلات کی قابلِ اعتمادیت کے میٹرکس کا رضاکارانہ، ایئر گیپ-محفوظ JSON ایکسپورٹ، جس میں عارضی یا مستقل سائٹ فرضی نام، عمومی آب و ہوا/تھرو پٹ ٹیگز، اور گمنام اصول کا ماخذ شامل ہوتا ہے۔ بلٹ اِن Privacy Verification Gate ڈاؤن لوڈ سے پہلے عین صرف-پڑھنے والے JSON کی تصدیق اور پیش منظر دکھاتا ہے تاکہ کوئی IP، ہوسٹ نام، نقاط، یا آپریشنل ریکارڈ سائٹ سے باہر نہ جائے۔ |
| **ہوسٹ ہیلتھ ایجنٹ (`oscar host-health`)** | صرف-پڑھنے والا ہوسٹ ٹیلی میٹری کلیکٹر (Linux پر `sudo bash oscar.sh host-health`؛ Windows 11 پر `.\oscar.bat host-health`) جو کنٹینرز کو خصوصی ہوسٹ اختیارات دیے بغیر NVMe/USB SSD SMART wear، ڈسک کے استعمال، CPU درجہ حرارت، NIC لنک/خرابیوں، اور NTP کلاک آف سیٹ کا ایٹامک JSON اسنیپ شاٹ (`/run/oscar-host-health/status.json`) شائع کرتا ہے۔ |
| **آپریٹر اسسمنٹ اور نگرانی (`OPERATOR_ASSESSMENT`)** | کمپیکٹ ماہانہ آپریٹر رول اپس جو ابتدائی ٹرائیج تاخیر، ڈسپوزیشن تناسب، بلک ایڈجوڈیکیشن حفاظتی حدود، اور کثیر-کارکن ری-ایڈجوڈیکیشن یا سپروائزر جائزے کو (`0` DuckDB اوپنز کے ساتھ) ٹریک کرتے ہیں۔ یہ مقامی اور قومی ویو اوورسائٹ پینلز نیز اسٹریمنگ 4-فارمیٹ `OPERATOR_ASSESSMENT` رپورٹس کو طاقت فراہم کرتے ہیں۔ |
| **کثیر سالہ آپریشنل تجزیات (`OPERATIONAL_ANALYTICS`)** | محفوظ شدہ بند-ماہ آپریشنل خلاصوں (`0` SQL انڈیکس نمو، `0` DuckDB اوپنز) پر مبنی فوری کثیر سالہ سائٹ تجزیات (`GET /sensorhub/oscar/diagnostics/operational-analytics`)۔ یہ `24×7` شفٹ-اسٹافنگ ہیٹ میپس، 3-اعشاری `99.x%` RPM/کیمرہ اپ ٹائم SLAs، `> 8 kph` رفتار کی تعمیل (`> 100 kph` خرابیوں کو مستثنیٰ کر کے)، اور اسٹریمنگ `OPERATIONAL_ANALYTICS` رپورٹس فراہم کرتے ہیں۔ |
| **بعد از مرمت قبل/بعد تصدیق (Post-Maintenance Before/After Verification)** | لین، موبائل، ہوسٹ، اور نیٹ ورک دائرہ کار میں ہر درج شدہ سروس اینوٹیشن کے ساتھ خودکار طور پر منسلک مرمت سے قبل کے 7 دن بمقابلہ مرمت کے بعد کے 7 دن کے رول اپس کا موازنہ۔ یہ `/health` اور `SUBSYSTEM_HEALTH` رپورٹس میں مصدقہ نتائج کے چپس (`VERIFIED_IMPROVED`، `UNCHANGED_ESCALATE`، `WORSENED_ESCALATE`، `PENDING_POST_WINDOW`، `INSUFFICIENT_DATA`) اور ایسکلیشن رہنمائی دکھاتا ہے۔ |
| **کراس-سائٹ آلات اور فرم ویئر بینچ مارکنگ** | آف لائن، پرائیویسی-محفوظ کثیر-سائٹ قابلِ اعتمادیت ایگریگیٹر (`POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate`، صفر PII، IPs، GPS نقاط، میڈیا، یا آزاد متن) جو `/national-summary` میں نارملائزڈ فلیٹ ریلائیبلٹی رجحانات کے ساتھ منسلک ہے۔ |
| **زیرو-SSH ہوسٹ ایڈمنسٹریشن (`/sensorhub/oscar/host-admin/*`)** | الگ تھلگ، صفر-`docker.sock` ایڈمنسٹریٹر برج (`HostAdminServlet`) جو براؤزر کے ذریعے 19 اجازت یافتہ روزمرہ ہوسٹ کارروائیوں (UPS پالیسی اور ڈرائی رن، TLS Root CA ڈاؤن لوڈ اور SAN ریفریش، آرکائیو تصدیق اور قانونی ریٹینشن ہولڈز، ہوسٹ تیاری، ہوسٹ ہیلتھ، ریڈیکٹڈ کنٹینر لاگز، صرف-پڑھنے والی Sensor-LAN دریافت، Zero-Trust Hub اندراج، اور CAS RPM پراکسی) کے اجرا کی سہولت دیتا ہے۔ |

## 2. OSCAR سرٹیفکیٹ پر اعتماد کریں

OSCAR HTTPS استعمال کرتا ہے۔ اپنے تیار کردہ سیلف-سائنڈ (self-signed) سرٹیفکیٹ کے ساتھ چلنے والی ڈپلائمنٹ میں براؤزر پرائیویسی وارننگ دکھاتا ہے جب تک ورک اسٹیشن اس سرٹیفکیٹ پر اعتماد نہ کر لے۔ اگر ڈپلائمنٹ کسی پہلے سے قابلِ اعتماد تنظیمی یا عوامی سرٹیفکیٹ اتھارٹی کا سرٹیفکیٹ استعمال کر رہی ہو تو اس طریقہ کار کی ضرورت نہیں ہوتی۔

![Chrome سرٹیفکیٹ وارننگ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/01-certificate-warning.png)

### 2.1 اعتماد کرنے سے پہلے تصدیق کریں

1. تصدیق کریں کہ ایڈریس بار میں عین وہی OSCAR ہوسٹ نام درج ہے جو ایڈمنسٹریٹر نے فراہم کیا ہے۔
2. ڈپلائمنٹ ایڈمنسٹریٹر سے OSCAR سرٹیفکیٹ یا جاری کنندہ سرٹیفکیٹ اتھارٹی کا SHA-256 فنگرپرنٹ طلب کریں۔
3. براؤزر میں سرٹیفکیٹ کی تفصیلات کھولیں اور فنگرپرنٹ کا موازنہ کریں۔ اگر یہ مطابقت نہ رکھے تو فوراً رک جائیں۔

اسکرین شاٹس Windows پر Chrome کے ہیں۔ براؤزر کے الفاظ ورژن کے لحاظ سے مختلف ہو سکتے ہیں۔

### 2.2 Windows پر Chrome سے سرٹیفکیٹ ایکسپورٹ کریں

1. `https://<oscar-host>/admin/` کھولیں۔
2. پرائیویسی وارننگ پر **Advanced** صرف اسی وقت استعمال کریں جب آپ تصدیق کر لیں کہ یہ واقعی مطلوبہ OSCAR سرور ہے۔
3. ایڈریس کے ساتھ موجود سائٹ-انفارمیشن کنٹرول کھولیں اور **Certificate details** منتخب کریں۔

![سرٹیفکیٹ کی تفصیلات کھولیں](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/02-certificate-details.png)

4. سرٹیفکیٹ ویور میں وہ سرٹیفکیٹ منتخب کریں جس پر اعتماد کرنا ہے، **Details** کھولیں، اور **Export** منتخب کریں۔

![سرٹیفکیٹ ایکسپورٹ کریں](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/03-certificate-export.png)

5. اسے Base-64-encoded X.509 سرٹیفکیٹ کے طور پر محفوظ کریں۔ `.cer` یا `.crt` ایکسٹینشن کو ترجیح دیں۔ مثال میں نظر آنے والی `.download` ایکسٹینشن بھی امپورٹ کی جا سکتی ہے اگر Windows اسے سرٹیفکیٹ کے طور پر پہچان لے، تاہم `.cer` زیادہ واضح ہے۔

![ایکسپورٹ شدہ سرٹیفکیٹ محفوظ کریں](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/04-certificate-save.png)

اگر ڈپلائمنٹ نجی سرٹیفکیٹ اتھارٹی استعمال کرتی ہے تو ایڈمنسٹریٹر کی فراہم کردہ **CA certificate** امپورٹ کریں، نہ کہ کسی غیر مصدقہ صفحے سے ڈاؤن لوڈ کیا گیا کوئی عام سرور سرٹیفکیٹ۔

### 2.3 اسے Windows ٹرسٹ اسٹور میں امپورٹ کریں

1. ایکسپورٹ شدہ سرٹیفکیٹ کھولیں اور **Install Certificate** منتخب کریں، یا `certmgr.msc` چلائیں، **Trusted Root Certification Authorities > Certificates** کھولیں، اور **Import** منتخب کریں۔
2. جب اعتماد صرف سائن اِن صارف کے لیے درکار ہو تو **Current User** منتخب کریں۔ **Local Machine** صرف اس وقت منتخب کریں جب تنظیمی پالیسی پوری مشین کے لیے اعتماد کا تقاضا کرے اور آپ کے پاس ایڈمنسٹریٹر اختیار ہو۔
3. **Place all certificates in the following store** منتخب کریں اور **Trusted Root Certification Authorities** چنیں۔
4. ایکسپورٹ شدہ فائل منتخب کریں اور وزرڈ مکمل کریں۔

![امپورٹ کرنے کے لیے سرٹیفکیٹ منتخب کریں](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/05-certificate-import.png)

5. براؤزر کی تمام ونڈوز بند کریں، براؤزر دوبارہ کھولیں، اور OSCAR کو ری لوڈ کریں۔ وارننگ ختم ہو جانی چاہیے اور منتخب ہوسٹ نام کے لیے سرٹیفکیٹ درست قرار پانا چاہیے۔

منظم ورک اسٹیشنز (managed workstations) کے لیے اعتماد کو تنظیم کے معمول کے سرٹیفکیٹ مینجمنٹ عمل کے ذریعے تقسیم کریں۔ macOS پر تصدیق شدہ سرٹیفکیٹ یا CA کو Keychain Access میں امپورٹ کریں اور منظور شدہ ٹرسٹ پالیسی مقرر کریں۔ Linux پر ڈسٹری بیوشن کے تقاضے کے مطابق براؤزر یا آپریٹنگ سسٹم کا ٹرسٹ اسٹور طریقہ کار استعمال کریں۔ سرور سرٹیفکیٹ خود کیسے بنایا یا تبدیل کیا جاتا ہے، اس کے لیے ڈپلائمنٹ گائیڈ ہی مستند حوالہ ہے۔

### 2.4 Android (11–17 / Pixel اور Samsung) اور موبائل آلات پر سرٹیفکیٹ پر اعتماد کریں

Android اور iOS کے براؤزرز `Passkey` کی اجازت دینے سے پہلے ایک قابلِ اعتماد Root CA (`CA:TRUE`) سرٹیفکیٹ چین (یا Let's Encrypt HTTPS کے ساتھ عوامی طور پر قابلِ اعتماد Zero-Trust ریموٹ ٹنل) کا تقاضا کرتے ہیں۔ نجی LANs پر اپنے پاس ورڈ کے ساتھ ایک بار OSCAR میں سائن اِن کریں، **Users & Access** (`/users`) یا **Help (`?`) → Manual & Video Guides** کھولیں، اور **Download HTTPS Root CA Certificate (`.crt`)** پر ٹیپ کریں:

1. **Settings → Security & privacy → Other settings** (Android 17 / Pixel پر) **→ More security & privacy → Security → Encryption & credentials** کھولیں۔
2. **Install a certificate → CA certificate → Install anyway** پر ٹیپ کریں، اپنا آلہ ان لاک کریں، اور **Downloads** سے `oscar-ca-certificate.crt` منتخب کریں (Samsung پر: **Settings → Security and privacy → More security settings → Install from device storage → CA certificate**)۔
3. **لازمی Chrome کیش ریفریش:** **Settings → Apps → Chrome → Force stop** کھولیں، نئے ٹیب میں OSCAR دوبارہ کھولیں، اور **Add a Passkey or Security Key** پر ٹیپ کرنے سے پہلے تصدیق کریں کہ ایڈریس بار میں وارننگ آئیکن (`⚠️`) غائب ہو چکا ہے۔ (اگر Chrome میں بائی پاس کی گئی وارننگ کیش میں باقی رہے تو `Passkey` کی تخلیق فوراً مسترد ہو جاتی ہے۔)

![Android 11–17 (Pixel) Root CA سرٹیفکیٹ انسٹالیشن اور Chrome Force stop کے مراحل](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/59-android-17-ca-certificate-import-steps.png)

## 3. سائن اِن کریں اور محفوظ کرنے کا طریقہ سمجھیں

`https://<oscar-host>/admin/` کھولیں اور ڈپلائمنٹ کے دوران بنائے گئے ایڈمنسٹریٹر اسناد (credentials) درج کریں۔

![OSCAR ایڈمنسٹریٹر لاگ اِن](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/06-login.png)

### 3.1 زبان (Language)

ایڈمنسٹریشن انٹرفیس یا OSCAR Viewer کے اوپری حصے میں زبان کا انتخاب کنندہ (یا **Settings**، جس پر **گیئر آئیکن** ہے) استعمال کریں۔ تنگ فون اسکرینوں (`< 900 px`) پر، OSCAR Viewer کا اوپری بار گلوب آئیکن اور زبان کے کوڈ والا ایک مختصر بٹن (مثلاً `UR`) دکھاتا ہے جو مکمل زبان کا مینو کھولتا ہے، جبکہ یہ انتخاب کنندہ نیویگیشن ڈراور اور **Settings** میں بھی دستیاب رہتا ہے۔ انگریزی، ہسپانوی، فرانسیسی، اور یونانی معاونت یافتہ ہیں۔ یہ انتخاب دونوں انٹرفیسز کے درمیان مشترک ہوتا ہے اور مطلوبہ انٹرفیس کے لوڈ یا ری لوڈ ہونے پر نافذ ہوتا ہے۔ یہ README ٹیب خودکار طور پر متعلقہ مقامی مینوئل کھولتا ہے، اور تمام 40 بنڈلڈ آف لائن `1080p` `30 fps` ویڈیو گائیڈز میں مقامی انگریزی (`en`)، ہسپانوی (`es`)، فرانسیسی (`fr`)، اور یونانی (`el`) سب ٹائٹل ٹریکس شامل ہیں جو آپریٹر کی منتخب کردہ زبان کے ساتھ خودکار تبدیل ہو جاتے ہیں۔ کسی بھی OSCAR اپ گریڈ کے بعد **Help (`?`) → What's New** کھولیں تاکہ صارف پر اثر انداز ہونے والے کنٹرول اپ ڈیٹس کا جائزہ لیں اور براہِ راست اپ ڈیٹ شدہ ہیلپ ٹیبز اور ویڈیو گائیڈز تک پہنچیں۔

### 3.2 متحد ایڈمن کنسول (`/admin/`)، انتباہی نوٹس، خطرے کا علاقہ اور آڈٹ لاگ

OSCAR `4.5.0+` پرانے Vaadin `/sensorhub/admin` (`302 -> /admin/`) کو 11 زبانوں کے مقامی **ایڈمن کنسول** (`/admin/`) سے تبدیل کرتا ہے۔ **Save & Apply** ایک ہی مرحلے میں `config.json` محفوظ کرتا ہے، اور اس میں پاس ورڈ ماسکنگ (`hasSecret`)، **انتباہی نوٹس**، سرخ **خطرے کا علاقہ (Danger Zone)**، سرور پر مقفل فیلڈز اور محدود **سیٹنگز آڈٹ لاگ** (`/admin?tab=auditLog`، `<= 10 MiB`، CSV/JSON ایکسپورٹ اور سپورٹ بنڈل سمیت) شامل ہیں۔

![Admin Caution Notices, Danger Zone and Server-Locked Infrastructure Fields](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/73-admin-danger-zone-and-locked-fields.png)

![Admin Settings Audit Log](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/74-admin-settings-audit-log.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#44): انتباہی نوٹس، خطرے کا علاقہ، مقفل فیلڈز اور سیٹنگز آڈٹ لاگ</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/44-admin-danger-zone-locked-fields-and-audit-log.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="el" label="Ελληνικά">

    <track kind="captions" src="/video-guides/captions/zh/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="zh" label="中文">
    <track kind="captions" src="/video-guides/captions/hi/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="hi" label="हिन्दी">
    <track kind="captions" src="/video-guides/captions/ar/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ar" label="العربية">
    <track kind="captions" src="/video-guides/captions/bn/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="bn" label="বাংলা">
    <track kind="captions" src="/video-guides/captions/pt/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="pt" label="Português">
    <track kind="captions" src="/video-guides/captions/ru/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ru" label="Русский">
    <track kind="captions" src="/video-guides/captions/ur/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ur" label="اردو" default>
  </video>

</details>

### 3.3 غیر-IT صارفین اور رسائی (`/users`)، آف لائن Passkeys، مستقل سیشنز اور بلک QR اندراج

فائلوں میں ترمیم یا کمانڈ لائن استعمال کیے بغیر اکاؤنٹس کا انتظام کرنے کے لیے OSCAR Viewer نیویگیشن ڈراور سے **Users & Access** (`/users`، جس پر **شخص اور گیئر آئیکن** ہے) کھولیں (یا اوپری بار میں اپنا سائن اِن یوزر نیم منتخب کریں):

![OSCAR صارفین، Passkeys اور رسائی کنٹرول](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/36-users-and-passkeys.png)

- **لاگ آؤٹ تک سائن اِن رہیں (Stay Signed In Until Log Out):** ڈیفالٹ طور پر `/login` پر **Keep me signed in until I log out** منتخب کرنے سے مخصوص گیٹ ہاؤس ورک اسٹیشنز براؤزر ری اسٹارٹس، ہوسٹ ریبوٹس، اور اپ گریڈز کے دوران بھی سائن اِن رہتے ہیں جب تک واضح **Log Out** یا ایڈمنسٹریٹر کی منسوخی نہ ہو۔ مشترکہ کیوسکس **Sign-In & SSO Policy** کے تحت `30m` غیر فعالی / `8h` زیادہ سے زیادہ پری سیٹ پر منتقل ہو سکتے ہیں۔
- **آف لائن Passkeys اور مقامی پاس ورڈز (`My Account & Passkeys`):** کوئی بھی سائن اِن صارف 1-ٹیپ آف لائن سائن اِن کے لیے Windows Hello، Touch ID، Face ID، یا USB/NFC YubiKey رجسٹر کر سکتا ہے، یا فون سے پاک سہولیات کے لیے اپنا مقامی پاس ورڈ (`>= 14` حروف) اپ ڈیٹ کر سکتا ہے۔
  - **ریموٹ SSO سے آزاد:** اپنا مقامی OSCAR پاس ورڈ تبدیل کرنے سے Authentik / Zero-Trust Hub اسناد یا فعال ریموٹ-ایکسیس ٹنل پر کبھی اثر نہیں پڑتا، اور اگر WAN کنکشن منقطع ہو جائے تب بھی مقامی آف لائن `Passkey` LAN پر کام کرتے رہتے ہیں۔
  - **یک وقتی LAN `Passkey` شرائط:** پاس ورڈ سائن اِن ڈومین ناموں اور LAN IP ایڈریسز دونوں پر کام کرتا ہے، جبکہ براؤزر Passkeys کے لیے ضروری ہے کہ **(1)** OSCAR کو ہوسٹ نام کے ذریعے کھولا جائے (مثلاً `https://oscar.local` یا مقامی DNS / `hosts` میں درج فی نوڈ نام) اور **(2)** کلائنٹ ورک اسٹیشن پر سرور یا سائٹ Root CA سرٹیفکیٹ پر اعتماد کیا جائے (سیکشن 2 اور `DEPLOYMENT.md` دیکھیں)۔ چونکہ Passkeys کسی ہوسٹ نام سے منسلک ہوتے ہیں، اگر آپ ریموٹ Zero-Trust URL کے ذریعے بھی منسلک ہوتے ہیں تو ایک اضافی `Passkey` ایک بار رجسٹر کر لیں۔
- **انفرادی اور بلک روسٹر اندراج (`Users & Roles`):** ایڈمنسٹریٹرز `Administrator`، `Operator`، یا صرف-پڑھنے کے `Viewer` کردار تفویض کرتے ہیں اور اختیاری طور پر اکاؤنٹس کو مخصوص **Operational Views** (مثلاً `north-gate`) تک محدود کر سکتے ہیں۔ **Bulk Enroll (CSV / Paste)** منتخب کرنے سے CSV یا Excel فہرست (`username, role, display_name, views`) امپورٹ ہوتی ہے اور **Startup Messages & 1-Tap Setup QR Codes** پیک تیار ہوتا ہے—جس میں بھیجنے کے لیے تیار پیغام، پرنٹ ایبل ہینڈ آؤٹ کارڈز، یک وقتی `/login/enroll?token=oscar_inv_...` QR کوڈز، اور فون سے پاک ورک اسٹیشنز کے لیے قابلِ مطالعہ متبادل کوڈز شامل ہوتے ہیں۔
- **محدود فیڈریشن سروس ٹوکنز (`Federation Tokens` -> `Servers`):** مانیٹر کی جانے والی سائٹ پر **Users & Access -> Federation Tokens** میں ایک قابلِ منسوخی `Viewer` یا `Operator` ٹوکن (`oscar_fed_...`) جاری کریں۔ مانیٹرنگ/HQ ویور پر **Servers** (`/servers?auth=bearer`، **بادل آئیکن**) کھولیں یا **Open Servers Page (Federation Token Mode)** پر کلک کریں، HTTPS (`443`) پر ریموٹ ہوسٹ نام درج کریں، اور ٹوکن کو **Federation Service Token** میں پیسٹ کر دیں۔
- **سیلف ہوسٹڈ ملٹی-سائٹ فیڈریشن ہب اور مرکزی SSO (`Sign-In & SSO Policy`):** ایسی کثیر-سائٹ ڈپلائمنٹس جنہیں صرف آؤٹ باؤنڈ HTTPS ریموٹ رسائی اور ایک مرکزی یوزر روسٹر درکار ہو، وہ [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub) (`./oscar-hub.sh init --domain hub.example.org` اور `./oscar-hub.sh add-site <slug>`) ڈپلائے کر سکتی ہیں۔ ہر فیلڈ نوڈ کو `oscar.sh remote-access enable` (یا `oscar.bat remote-access enable`) کے ذریعے منسلک کریں اور پرنٹ شدہ `OIDC` یا ٹرسٹڈ-ٹنل سیٹنگز درج کریں (نیز `/users` پر 1-کلک شارٹ کٹ کے لیے اختیاری **External SSO Admin Console URL**)، جبکہ مقامی LAN Passkeys اور پاس ورڈز مکمل طور پر آزاد رہتے ہیں۔

![بلک صارف اندراج اور 1-ٹیپ QR اسٹارٹ اپ دعوت نامے](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/37-bulk-enroll-qr-invites.png)

![1-ٹیپ Passkey اور پاس ورڈ اکاؤنٹ ایکٹیویشن صفحہ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/38-login-enroll-passkey.png)

![فیڈریشن سروس ٹوکنز اور 1-کلک سرورز سیٹ اپ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/39-federation-tokens-and-servers.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#19، 24.4s): صارفین، بلک QR دعوت نامے، آف لائن Passkeys اور فیڈریشن ٹوکنز کا انتظام</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/19-viewer-users-passkeys-and-access.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/19-viewer-users-passkeys-and-access.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/19-viewer-users-passkeys-and-access.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/19-viewer-users-passkeys-and-access.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/19-viewer-users-passkeys-and-access.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 3.4 بلٹ اِن 4 سطحی بے راز سائٹ آرکیٹیکچر اور نیٹ ورک حوالہ (`/admin?tab=siteReference`)

OSCAR `4.5.0+` `/admin/?tab=siteReference`، `/health`، **مدد (`?`)** اور CLI (`sudo bash oscar.sh site-reference` / `.\oscar.bat site-reference`) سے تمام 11 زبانوں میں لائیو **سائٹ آرکیٹیکچر اور نیٹ ورک حوالہ** (`HTML` یا `JSON`) تیار کرتا ہے، اور آؤٹ پٹ سے پہلے تمام پاس ورڈز، ٹوکنز اور RTSP `user:pass@` خودکار طور پر حذف کر دیتا ہے:

- **سطح 1 — سائٹ کا خلاصہ:** سائٹ کی شناخت، ورژن، ڈپلائمنٹ موڈ، خودکار SVG ٹوپولوجی، اثاثوں کی گنتی اور ہوسٹ/UPS صحت۔
- **سطح 2 — آپریشنل ویوز / گیٹس اور لینز:** ہر ویو کے تحت RPMs، کیمرے، WebRelay، OCR اور لائیو حالت۔
- **سطح 3 — مکمل نیٹ ورک، سینسر اور پیریفرل فہرست:** تمام RPMs، کیمرے (پاس ورڈ کے بغیر URL)، WebRelay، موبائل ڈیٹیکٹرز (`RS-350` / `OSCAR-MIKE`)، Cargo UFF شیئرز اور `ModuleRegistry` خودکار دریافت۔
- **سطح 4 — انفراسٹرکچر، اسٹوریج، پورٹ میٹرکس اور فوری حوالہ:** ہوسٹ ہارڈویئر، `PARQUET_PRIMARY` + PostgreSQL، بیک اپ/UPS، پورٹ باؤنڈری میٹرکس، کردار کے لحاظ سے اکاؤنٹس (صرف نام اور کردار) اور 1 صفحے کا آپریٹر فوری حوالہ۔

![متحد ایڈمن کنسول میں 4 سطحی بے راز سائٹ آرکیٹیکچر حوالہ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/71-unified-admin-site-reference.png)

## 4. OSCAR Service Module کی ترتیب

**`/admin/`** کھولیں اور **OSCAR سروس (`OSCAR Service`)** ٹیب منتخب کریں۔

![OSCAR Service Module عمومی کنفیگریشن](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/14-service-general.png)

### 4.1 عمومی ٹیب (General)

| فیلڈ | مفہوم اور رہنمائی |
| --- | --- |
| Module Class | ماڈیول کے لیے منتخب کردہ Java امپلیمینٹیشن۔ اسے سسٹم کے زیرِ انتظام سمجھیں۔ |
| Module Name | ایڈمنسٹریشن ٹری میں نظر آنے والا انسانی مطالعے کے قابل نام۔ |
| Module ID | منفرد مقامی رجسٹری ID۔ جب تک کنٹرولڈ مائیگریشن نہ کی جا رہی ہو، تیار کردہ قدر برقرار رکھیں۔ |
| Description | اختیاری ایڈمنسٹریٹر تفصیل۔ |
| Spreadsheet Config Path | CSV لین کنفیگریشن کو فوری اپ لوڈ کرتا ہے۔ **Download** فی الحال لوڈ شدہ لینز کو `config.csv` کے طور پر ایکسپورٹ کرتا ہے؛ جب کوئی لین لوڈ نہ ہو تو یہ غیر دستیاب ہوتا ہے۔ |
| EML Plugin Path | بیرونی LLNL EML پلگ اِن آرکائیو یا کسٹم الارم اسسمنٹ الگورتھم پلگ اِن (`.jar`، `.tar.gz`، `.tgz`، یا `.zip`) کو نجی OSCAR اسٹیٹ (`/var/lib/oscar/eml-plugin/`) میں اپ لوڈ کرتا ہے اور ان Rapiscan لینز پر فوری فعال کر دیتا ہے جہاں **EML Analysis** (`EMLEnabled=true`) فعال ہو۔ OSCAR خود EML تقسیم نہیں کرتا؛ سائٹ کی مجاز کردہ `EML-VM250-*.tar.gz` کو `tools/package-eml-jar.sh` (یا `tools/package-eml-jar.ps1`) کے ساتھ ایک اپ لوڈ ایبل JAR میں پیک کریں، آرکائیو براہِ راست اپ لوڈ کریں، یا کسٹم الگورتھم JAR اپ لوڈ کریں (`docs/EML_INTEGRATION.md` دیکھیں)۔ |
| Node ID | اس OSCAR نوڈ کے لیے لازمی منفرد شناخت کار۔ سائٹ کے نام رکھنے کا طریقہ اپنائیں اور اسے کسی دوسرے نوڈ پر دوبارہ استعمال نہ کریں۔ |
| Database ID | OSCAR کے زیرِ استعمال آبزرویشن-سسٹم ڈیٹابیس۔ خالی چھوڑنے پر اعداد و شمار فیڈریٹڈ ڈیٹابیس استعمال کرتے ہیں، لیکن ڈیٹابیس سے مخصوص پرج/ایکسپورٹ جابز صرف اس وقت شروع ہوتی ہیں جب کوئی ڈیٹابیس واضح طور پر منتخب ہو۔ |
| WebID API Root | Sandia Full Spectrum Web ID API کا بنیادی URL۔ ڈیفالٹ `https://full-spectrum.sandia.gov/api/v1` ہے۔ الگ تھلگ (isolated) ڈپلائمنٹ کے لیے منظور شدہ مقامی اینڈپوائنٹ استعمال کریں، یا Web ID کلائنٹ کی تخلیق غیر فعال کرنے کے لیے اسے خالی چھوڑ دیں۔ |
| Stats Frequency (min) | منٹوں میں وہ وقفہ جس پر اعداد و شمار شائع کیے جاتے ہیں۔ ڈیفالٹ 60 ہے۔ |
| Delegate Observation Lifecycle to Database | اس وقت فعال کریں جب کنفیگر شدہ ٹائرڈ ڈیٹابیس ہاٹ/کولڈ آبزرویشن ریٹینشن کا مالک ہو۔ OSCAR بدستور کنکشن-اسٹیٹس اور مینی فیسٹ-گیٹڈ ڈیلی فائل مینٹیننس انجام دیتا ہے۔ |
| Daily File Purge Work Limit | ہر شیڈولڈ کیچ-اپ اجرا (بشمول فی گھنٹہ ری ٹرائی) میں پراسیس ہونے والی زیادہ سے زیادہ لین/دن مطابقت-آبزرویشن ونڈوز۔ ڈیفالٹ: 50۔ |
| Auto Start | نوڈ لوڈ ہونے پر OSCAR Service Module کو شروع کرتا ہے۔ آپریشنل ڈپلائمنٹ میں اسے عموماً فعال ہونا چاہیے۔ |

اس سروس کے لیے ایک فعال (started) Bucket Storage Service درکار ہے۔ اگر ماڈیول رپورٹ کرے کہ اسے بکٹ سروس نہیں مل رہی تو **Services > Bucket Storage Service** شروع اور تصدیق کریں، پھر OSCAR Service Module کو دوبارہ انیشلائز یا ری اسٹارٹ کریں۔

### 4.2 سائٹ ڈایاگرام کنفیگ ٹیب (Site Diagram Config)

یہ ٹیب ایک PNG/JPG/JPEG منتخب کرتا ہے اور اس کی نچلی بائیں اور اوپری دائیں جغرافیائی حدود تفویض کرتا ہے۔ سیکشن 5 میں مکمل طریقہ کار درج ہے۔

### 4.3 ویڈیو ریٹینشن کنفیگ ٹیب (Video Retention Config)

| فیلڈ | ڈیفالٹ | طرزِ عمل |
| --- | ---: | --- |
| پانچ فریم ریٹینشن سے قبل عمر (دن) (Age Before Five-Frame Retention) | 0 | وہ کم از کم عمر جس کے بعد کوئی آکیوپینسی سورس ویڈیو عین پانچ محفوظ شدہ JPEGs میں تبدیلی کا اہل ہوتا ہے۔ صفر مکمل شدہ کلپس کو فوری طور پر غیر ہم وقت تبدیلی کا اہل بنا دیتا ہے۔ |
| ویڈیو کوئری وقفہ (منٹ) (Video Query Period) | 5 | نئے اہل آکیوپینسی ویڈیوز کی تلاش کے درمیان وقفہ؛ یہ ہر ڈیٹابیس کوئری کی زیادہ سے زیادہ ایونٹ-ٹائم چوڑائی بھی ہے۔ |
| زیادہ سے زیادہ ریٹینشن کیچ-اپ (گھنٹے) (Maximum Retention Catch-up) | 6 | ایک سائیکل میں پراسیس ہونے والا زیادہ سے زیادہ تاریخی ایونٹ-ٹائم دورانیہ۔ باقی بیک لاگ ایک پائیدار کرسر (durable cursor) سے دوبارہ شروع ہوتا ہے۔ |
| تاخیر سے آمد کی گنجائش (گھنٹے) (Late-arrival Allowance) | 24 | وہ تاخیر جس سے قبل مسلسل لیٹ-ارائیول کرسر کسی ایونٹ ٹائم اسٹیمپ کو حتمی شکل دیتا ہے۔ اس گنجائش کے اندر کے کمٹس کو نظر انداز نہیں کیا جا سکتا۔ |
| تاخیر سے آمد سوئپ وقفہ (منٹ) (Late-arrival Sweep Period) | 360 | نئی تاخیر شدہ محفوظ حد کی جانچ کے درمیان کم از کم وقفہ۔ منقطع ہونے والا منجمد سوئپ اگلے پانچ منٹ کے سائیکل میں بحال ہو جاتا ہے۔ |
| فی سائیکل تاخیر سے آمد کیچ-اپ (گھنٹے) (Late-arrival Catch-up per Cycle) | 2 | ایک سائیکل میں پراسیس ہونے والا فعال تاخیر شدہ سوئپ کا زیادہ سے زیادہ حصہ؛ کام پانچ منٹ کی ڈیٹابیس ونڈوز میں تقسیم ہوتا ہے۔ |
| فی سائیکل تاریخی مطابقت (گھنٹے) (Historical Reconciliation per Cycle) | 24 | ایک سائیکل میں پراسیس ہونے والا فعال منجمد مکمل-تاریخ سوئپ کا زیادہ سے زیادہ حصہ۔ فعال پیش رفت اور منجمد اختتام ری اسٹارٹ کے بعد بھی برقرار رہتے ہیں۔ |
| تاریخی مطابقت کا وقفہ (گھنٹے) (Historical Reconciliation Period) | 24 | مکمل تاریخ کے سوئپ کے اختتام کے بعد ابتدائی ترین اہل آکیوپینسی سے دوبارہ شروع کرنے سے پہلے کی تاخیر۔ یہ گنجائش سے زیادہ تاخیر سے آنے والے کمٹس کو بازیافت کرتا ہے۔ |
| آکیوپینسی اسٹریم ریفریش وقفہ (منٹ) (Occupancy Stream Refresh Period) | 15 | آکیوپینسی آؤٹ پٹ ناموں کو کیشڈ ڈیٹاسٹریم IDs میں حل کرنے کی تعدد، جو براہِ راست آبزرویشن کوئریز میں استعمال ہوتے ہیں۔ |
| میڈیا مینٹیننس ورک لمٹ (Media Maintenance Work Limit) | 200 | ایک سائیکل میں جانچی جانے والی زیادہ سے زیادہ کیٹلاگ-مطابقت، شاردڈ ری ٹرائی، اور سورس-لائف سائیکل اندراجات۔ |
| میڈیا میٹا ڈیٹا بازیابی ورک لمٹ (Media Metadata Reclamation Work Limit) | 200 | ایک سائیکل میں بازیافت کیے جانے والے زیادہ سے زیادہ براہِ راست پتے والے UTC پراسیسڈ-آبزرویشن گھنٹہ بکٹس، بشمول غائب گھنٹے۔ بازیابی کبھی پائیدار تاخیر شدہ کرسر یا موجودہ کٹ آف سے آگے نہیں بڑھتی۔ ہر گھنٹہ بارہ مقررہ پانچ منٹ کی جانچوں پر مشتمل ہوتا ہے؛ یہ آکیوپینسی گنتی نہیں ہے۔ |
| فریم ریٹینشن فعال کریں (Enable Frame Retention) | فعال | فعال ہونے پر پرانے کلپس عین پانچ محفوظ شدہ JPEGs کے سیٹ میں تبدیل ہو جاتے ہیں۔ غیر فعال ہونے پر اہل کلپس پرانا حذف کرنے کا طریقہ استعمال کرتے ہیں۔ |
| محفوظ فریمز کی تعداد (Retained Frame Count) | 5 | فریم ریٹینشن فعال ہونے پر Schema v1 کو عین پانچ فریمز درکار ہوتے ہیں۔ |
| محفوظ JPEG معیار (Retained JPEG Quality) | 85 | 1 سے 100 تک بیس لائن sRGB JPEG انکوڈنگ معیار۔ |
| سورس رول بیک گریس مدت (گھنٹے) (Source Rollback Grace) | 24 | تمام پانچ JPEGs اور ان کے مینی فیسٹ کے کمٹ ہونے کے بعد اصل کلپ کے دستیاب رہنے کا کم از کم وقت۔ |

یہ ترتیبات تاریخی آکیوپینسی ویڈیو کو متاثر کرتی ہیں، لائیو اسٹریم کنفیگریشن کو نہیں۔ اسکینر ایک پائیدار آگے بڑھنے والا کرسر استعمال کرتا ہے اور ہر وقفے پر کبھی پوری تاریخ کو دوبارہ اسکین نہیں کرتا۔ ناکام میڈیا جابز اور رول بیک گریس کے بعد سورس کلین اپ الگ الگ محدود اور پائیدار انڈیکسز استعمال کرتے ہیں۔ تاخیر شدہ کرسر اور دہرایا جانے والا منجمد مکمل-تاریخ مطابقتی عمل دیر سے آنے والی یا پہلے سے غیر کیٹلاگ شدہ آکیوپینسیز کو بغیر کسی لامحدود ری اسٹارٹ اسکین یا ایسی متحرک حد کے بالآخر قابلِ دید بنا دیتا ہے جو مرمت سے آگے نکل جائے۔ گھڑی کو پیچھے درست کرنے کے بعد، فعال منجمد سوئپس اپنا پائیدار اختتام کھوئے بغیر موجودہ اہلیت کے کٹ آف پر رک جاتے ہیں۔ قابلِ استعمال رزلٹ-ٹائم رینج کے بغیر کسی اسٹریم کی براہِ راست جانچ کی جاتی ہے؛ ابتدائی دریافت کسی دوسرے اسٹریم کی نئی رینج پر بھروسا کرنے کے بجائے محفوظ طور پر epoch پر صرف اسی وقت واپس جاتی ہے جب اس اسٹریم میں کوئی اہل آکیوپینسی موجود ہو۔ خالی رینج-رہت اسٹریم فال بیک پر مجبور نہیں کرتا۔ ڈیفالٹس کے ساتھ، ایک مکمل شدہ کلپ فوری طور پر اہل ہو جاتا ہے اور شیڈولڈ ریٹینشن ورکر اسے غیر ہم وقت طور پر تبدیل کر دیتا ہے۔ سورس MP4 کامیاب اشاعت کے بعد کم از کم 24 گھنٹے تک محفوظ رہتا ہے، اس لیے معمول کا سورس حذف ہونا اس اشاعت سے متعلقہ ڈیڈلائن سے پہلے نہیں ہو سکتا۔ پانچ JPEGs محفوظ شدہ شواہد کی نمائندگی کے طور پر باقی رہتے ہیں۔ کلین اپ فعال کرنے سے پہلے ایسی قدریں منتخب کریں جو سائٹ کی شواہد-ریٹینشن پالیسی کے مطابق ہوں۔

عارضی ریگریشن فکسچرز مقررہ ٹیسٹس کو تیز کرنے کے لیے جان بوجھ کر کوئری وقفہ 1 منٹ تک کم کر سکتے ہیں۔ یہ صرف ٹیسٹنگ کے لیے اوور رائیڈ ہے؛ پروڈکشن کوئری وقفہ ڈیفالٹ بدستور 5 منٹ رہتا ہے۔

### 4.4 اسٹوریج پریشر ریٹینشن کنفیگ ٹیب (Storage Pressure Retention Config)

| فیلڈ | ڈیفالٹ | طرزِ عمل |
| --- | ---: | --- |
| ابتدائی ثانوی فریم پرون استعمال (%) (Early secondary-frame prune usage) | 75 | اس حد پر (85% پر مکمل میڈیا حذف ہونے سے پہلے)، OSCAR غیر بنیادی فریمز (`frame-01`، `frame-02`، `frame-04`، `frame-05`) کو حذف کر دیتا ہے جبکہ ہر ایونٹ کے بنیادی وسطی فریم (`frame-03.jpg`) اور OCR شواہد کے کراپس کو محفوظ رکھتا ہے (`0` ابتدائی پروننگ کو غیر فعال کرتا ہے)۔ |
| ٹریگر استعمال (%) (Trigger usage) | 85 | جب **Storage path** پر مشتمل فائل سسٹم اس فیصد تک پہنچ جائے تو صفائی شروع ہو جاتی ہے۔ یہ ہدف (target) سے زیادہ اور 100 سے کم یا برابر ہونا چاہیے۔ |
| ہدف استعمال (%) (Target usage) | 80 | صفائی اس وقت تک جاری رہتی ہے جب تک استعمال اس فیصد تک نہ آ جائے، یا کوئی اہل فائل باقی نہ رہے۔ |
| جانچ کا وقفہ (منٹ) (Check period) | 1 | فائل سسٹم کی جانچ کی تعدد؛ صفر سے زیادہ ہونی چاہیے۔ |
| کم از کم آبجیکٹ عمر (منٹ) (Minimum object age) | 10 | اس سے نئی فائلیں پریشر کلین اپ سے محفوظ رہتی ہیں؛ منفی نہیں ہو سکتی۔ |
| فی سائیکل زیادہ سے زیادہ میڈیا سیٹس (Maximum media sets per cycle) | 200 | ایک سائیکل میں جانچے جانے والے براہِ راست انڈیکس اندراجات کی حد مقرر کرتا ہے۔ پائیدار قطار (durable queue) باقی کام ری اسٹارٹ کے بعد یا اگلے سائیکل میں مکمل کرتی ہے۔ |
| اسٹوریج پاتھ (Storage path) | `files` | فائل سسٹم پاتھ جس کا استعمال صفائی کو کنٹرول کرتا ہے۔ یہ غیر خالی ہونا چاہیے اور اصل OSCAR فائل والیوم کی نشان دہی کرنی چاہیے۔ |

پریشر کلین اپ مکمل ڈائریکٹری ٹری کو اسکین کیے بغیر اشاعت کی ترتیب سے صرف `videos` بکٹ سے اہل آبجیکٹس کو ہٹاتا ہے۔ میڈیا کلین اپ کے ساتھ ساتھ، جب آرکائیو ڈسک کا استعمال `85%` (ہدف `80%`) تک پہنچ جائے تو Parquet کولڈ آرکائیو خودکار طور پر ڈسک کی گنجائش محفوظ رکھتا ہے۔ یہ `365 days` سے پرانے خام ٹیلی میٹری آرکائیوز (یا `>= 92%` نازک استعمال پر `30 days` سے پرانے) بازیافت کرتا ہے جبکہ **100% واقعات (events)، ایڈجوڈیکیشنز، قانونی ہولڈز، روزانہ CSV ایکسپورٹس، اور تازہ ترین اسٹیٹ ریکارڈز** کو محفوظ رکھتا ہے۔ خودکار ٹائم اسٹیمپ شدہ `config.json.bak.*` بیک اپس دستی طور پر نامزد بیک اپس کو محفوظ رکھتے ہوئے `25` فائلوں کی حد تک روٹیٹ ہوتے ہیں۔ آپریٹنگ سسٹم کی اسٹوریج مانیٹرنگ بھی کنفیگر کریں—یہ فیچر ایک ہنگامی دباؤ کنٹرول ہے، بیک اپ پالیسی نہیں۔

OSCAR پراسیس شدہ مشاہدات اور پریشر سے حذف شدہ میڈیا کو `videos/retained-media/v1` کے تحت محفوظ کمپیکٹ، چیک سم شدہ اندرونی انڈیکسز کے ذریعے ٹریک کرتا ہے تاکہ تاریخی مطابقت کبھی جان بوجھ کر حذف کیے گئے میڈیا کو دوبارہ نہ بنائے۔ ہمیشہ مکمل `videos/retained-media/v1` ڈائریکٹری کو ڈیٹابیس کے ساتھ ایک واحد اکائی کے طور پر بیک اپ اور ری اسٹور کریں، اور کبھی بھی کسی 4.4.5 اسٹوریج ٹری کے خلاف پرانی OSCAR بائنری نہ چلائیں۔

### 4.5 سب سسٹم ڈائیگناسٹکس کنفیگ ٹیب (Subsystem Diagnostics Config)

**Services > OSCAR Service Module > Subsystem Diagnostics Config** (`subsystemDiagnosticsConfig`) کے تحت ایڈمنسٹریٹرز طویل المدتی صحت کی صورتحال (`enabled = true`)، ہاٹ RAM رول اپ ریٹینشن (`hotRingDays = 90`، محدود `7..365`)، تشخیص کا وقفہ (`evaluationIntervalMinutes = 15`)، ڈسک فلش وقفہ (`flushIntervalMinutes = 5`)، پیئر نارملائزیشن فلور (`peerNormalizationMinLanes = 4`)، اور تازہ ترین-اوّل Parquet بیک فل (`backfillEnabled = true`، `backfillMaxMonths = 120`، `backfillInitialDelaySeconds = 45`، `backfillInterBatchPauseMs = 750`) کو کنٹرول کرتے ہیں۔

JSON میں ترمیم کیے بغیر Layer 1 انڈیکیٹرز کو بصری طور پر ایڈجسٹ یا دبانا ہو تو **OSCAR Viewer -> Runtime Extensions -> Predictive Maintenance** (`/extensions?tab=diagnostics`) کے تحت براؤزر **Visual 20-Rule Threshold Editor** استعمال کریں۔ ایڈمنسٹریٹرز **Disabled Assessment Rule IDs** (`disabledRuleIds`) میں کوما سے الگ شدہ رول IDs یا **Assessment Rule Parameter Overrides (JSON)** (`ruleParameterOverridesJson`) میں تصدیق شدہ JSON اوور رائیڈ میپ بھی درج کر سکتے ہیں؛ حد سے باہر عددی اوور رائیڈز خودکار طور پر محفوظ حدود میں آ جاتے ہیں۔ تمام 20 بلٹ اِن انڈیکیٹرز کے لیے سیکشن 8.7 اور درست حدود نیز کسٹم `ServiceLoader` SPIs کے لیے [Predictive Subsystem Health Developer Guide](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md) دیکھیں۔

### کسٹم ڈسپوزیشن کوڈز (Custom disposition codes)

OSCAR Service Module کنفیگریشن میں **Custom Disposition Codes** (`customAdjudicationCodes`) میں اندراجات شامل کریں۔ ہر اندراج کے لیے 11 سے بڑا ایک منفرد صحیح عدد `code` (`9998` کے علاوہ، جو خودکار **Extended Occupancy Gamma Alarm** ایڈجوڈیکیشنز کے لیے مخصوص ہے، اور `9999` کے علاوہ، جو خودکار **EML Non-Threat** ایڈجوڈیکیشنز کے لیے مخصوص ہے) اور ایک غیر خالی `label` درکار ہوتا ہے۔ کوڈز 0–11 بلٹ اِن رہتے ہیں اور انہیں تبدیل نہیں کیا جا سکتا۔ مثال کے طور پر:

```json
"customAdjudicationCodes": [{"code": 12, "label": "Local review completed"}]
```

`adjudicationCode: 12` جمع کرانے سے پہلے سروس کنفیگریشن لاگو کریں۔ لینز ہر جمع آوری کی تصدیق کرتے وقت موجودہ سروس کنفیگریشن استعمال کرتی ہیں؛ غیر کنفیگر شدہ کوڈز مسترد کر دیے جاتے ہیں۔ کسی کسٹم کوڈ کو ہٹانے سے اس کوڈ کے ساتھ نئی جمع آوریاں رک جاتی ہیں اور موجودہ ایڈجوڈیکیشنز بدستور برقرار رہتی ہیں۔ سروس یہ اختیارات صرف سسٹم اور ڈیٹابیس رجسٹریشن مکمل ہونے کے بعد شائع کرتی ہے، بشمول کنفیگریشن تبدیلیوں کے بعد۔ ویور `adjudicationCodes` ڈیٹاسٹریم پڑھتا ہے اور تفصیل، ڈیش بورڈ پیش منظر، اور بلک ایڈجوڈیکیشن فارمز میں بلٹ اِن کوڈز کے ساتھ یہ اختیارات پیش کرتا ہے۔ ویور مشترکہ MQTT کلائنٹ کے ذریعے ڈسپوزیشن آؤٹ پٹ کو سبسکرائب کرتا ہے اور ابتدائی حالت کے لیے تازہ ترین آبزرویشن ایک بار پڑھتا ہے۔ شائع شدہ اضافے، ترامیم، اور حذف شدہ اندراجات پولنگ یا صفحہ ری لوڈ کیے بغیر کھلے ہوئے سلیکٹرز کو فوری اپ ڈیٹ کر دیتے ہیں۔ کمپوننٹ ہٹنے یا اس کے ہدف نوڈز تبدیل ہونے پر سبسکرپشنز منقطع ہو جاتی ہیں۔ فہرست دوبارہ کھولنے پر ناکام سبسکرپشنز یا غائب اسٹریمز کی دوبارہ کوشش کی جاتی ہے۔ متعدد نوڈز پر پھیلے بلک انتخاب صرف وہی کسٹم کوڈز پیش کرتے ہیں جن کے نمبرز اور لیبلز ہر ہدف نوڈ پر متفق ہوں۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#04، 12.3s): OSCAR سروس ریٹینشن اور کسٹم ڈسپوزیشن کوڈز کی ترتیب</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/04-admin-oscar-service-and-custom-codes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/04-admin-oscar-service-and-custom-codes.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/04-admin-oscar-service-and-custom-codes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/04-admin-oscar-service-and-custom-codes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/04-admin-oscar-service-and-custom-codes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#07، 11.8s): بیرونی EML VM-250 پلگ اِن اپ لوڈ کریں اور فی لین EML فعال کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 5. جیو ریفرنسڈ سائٹ ڈایاگرام بنائیں اور اپ لوڈ کریں

سائٹ ڈایاگرام ایک شمال-اوپر (north-up) مستطیل تصویر ہوتی ہے جو دو جغرافیائی کونوں کے درمیان خطی طور پر میپ کی جاتی ہے۔ جب OSM قابلِ رسائی ہو اور کوئی ڈایاگرام کنفیگر نہ ہو تو OSCAR ڈیفالٹ طور پر OSM دکھاتا ہے۔ جب ایک درست ڈایاگرام کنفیگر ہو تو ویور نقشے کو اس کی حدود کے مطابق فٹ کر دیتا ہے اور ڈایاگرام کو سب سے اوپری راسٹر لیئر کے طور پر رینڈر کرتا ہے؛ لین مارکرز اس کے اوپر رینڈر ہوتے ہیں۔

### 5.1 فارم کھولیں

1. **Services > OSCAR Service Module > Site Diagram Config** کھولیں۔
2. اگر اختیاری کنفیگریشن موجود نہ ہو تو **Add** منتخب کریں۔

![خالی سائٹ ڈایاگرام کنفیگریشن](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/07-site-diagram-empty.png)

اس فارم میں تصویر اپ لوڈ کرنے کا اختیار اور نقاط کے دو جوڑے موجود ہوتے ہیں۔

![سائٹ ڈایاگرام کی فیلڈز](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/08-site-diagram-fields.png)

### 5.2 تصویر تیار کریں

1. کوئی منظور شدہ میپنگ یا سائٹ-پلان ماخذ کھولیں۔ اگر Google Maps استعمال کر رہے ہوں تو اس کی شرائط اور حاصل کردہ تصاویر کے لیے تنظیم کی پالیسی پر عمل کریں۔
2. شمال-اوپر (north-up)، بغیر جھکاؤ (untilted) منظر استعمال کریں۔ نقشے کو گھمائیں یا پرسپیکٹو-ٹلٹ نہ کریں؛ OSCAR جیو ریفرنسنگ ماڈل محور-ہموار مستطیل (axis-aligned rectangle) ہے۔
3. وہ چھوٹا ترین مستطیل فریم کریں جس میں آپریشنل ایریا اور تمام مجوزہ لینز شامل ہوں۔ ایک تنگ اور درست مستطیل بہترین ڈیفالٹ زوم دیتا ہے۔
4. صرف مطلوبہ نقشہ مستطیل کیپچر کریں اور اسے `.png`، `.jpg`، یا `.jpeg` کے طور پر محفوظ کریں۔

![کیپچر کے لیے فریم کیا گیا ماخذ نقشہ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/09-source-map.png)

![کراپ کیا گیا سائٹ ڈایاگرام](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/10-cropped-site-diagram.png)

کراپ میں براؤزر کروم، مینیوز، کرسرز، اور بڑے حاشیوں سے گریز کریں۔ تصویر میں پہلے سے موجود لیبلز اور مارکر صرف پکسلز ہیں، OSCAR لین مارکرز نہیں۔

### 5.3 حدود (Bounds) حاصل کریں

تصویر کے عین کونوں کے نقاط ریکارڈ کریں:

- **Site Lower Left Bound**: جنوب مغربی کونا (`latitude`، `longitude`)۔
- **Site Upper Right Bound**: شمال مشرقی کونا (`latitude`، `longitude`)۔

Google Maps میں کسی نقطے پر رائٹ کلک کر کے اس کا اعشاری ڈگری نقطہ دیکھیں اور کاپی کریں۔ کراپ سے مطابقت رکھنے والے دونوں مخالف کونوں پر یہی عمل دہرائیں۔

![کونے کا نقطہ کاپی کریں](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/11-corner-coordinate.png)

اپ لوڈ کرنے سے پہلے قدروں کی صحت کی جانچ کریں:

- اوپری دائیں عرض البلد نچلے بائیں عرض البلد سے بڑا (زیادہ شمال میں) ہو؛
- اوپری دائیں طول البلد نچلے بائیں طول البلد سے بڑا (زیادہ مشرق میں) ہو—مثالی امریکی سائٹ پر یہ کم-منفی عدد ہوتا ہے؛
- کوئی بھی جوڑا `0, 0` نہ ہو؛ اور
- مستطیل اتنا بڑا نہ ہو کہ سہولت اس کے صرف ایک چھوٹے سے حصے پر مشتمل ہو۔

### 5.4 اپ لوڈ اور مستقل محفوظ کریں

1. **Choose File** کے ذریعے تصویر منتخب کریں۔
2. **Upload** منتخب کرنے سے پہلے چاروں حدوں کی قدریں درج کریں۔

![درج شدہ سائٹ ڈایاگرام حدود](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/12-site-bounds-entered.png)

3. **Upload** منتخب کریں۔ سبز کامیابی کے پیغام کا انتظار کریں۔

![سائٹ ڈایاگرام کا کامیاب اپ لوڈ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/13-site-upload-success.png)

4. **Save & Apply** منتخب کریں، پھر عالمی **Save** بٹن دبائیں۔
5. OSCAR Viewer کھولیں یا ری لوڈ کریں اور تصدیق کریں کہ تصویر نقشے کے ساتھ درست ہم آہنگ ہے اور ابتدائی نقشے کے پھیلاؤ کو پُر کرتی ہے۔

دوسری درست تصویر اپ لوڈ کرنے سے فعال ڈایاگرام کا حوالہ تبدیل ہو جاتا ہے؛ اس سے لین کے نقاط تبدیل نہیں ہوتے۔ اگر اپ لوڈ غلط یا غائب حدود کی اطلاع دے تو دوبارہ کوشش کرنے سے پہلے نقاط کی ترتیب اور رینج درست کریں۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#06، 14.9s): Lane System اور جیو ریفرنسڈ سائٹ ڈایاگرام کی ترتیب</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 6. `config.csv` کے ذریعے لینز امپورٹ یا ایکسپورٹ کریں

بہت سی لینز ایک ساتھ بنانے کے لیے بلک امپورٹ ترجیحی طریقہ ہے۔ کسی موجودہ سائٹ کے لیے پہلے **Download** استعمال کریں تاکہ لوڈ شدہ لینز سے تیار کردہ ایک درست ٹیمپلیٹ حاصل ہو سکے۔ اس فائل کو حساس سمجھیں کیونکہ ایکسپورٹ شدہ کیمرہ یوزر نیمز اور پاس ورڈز سادہ متن (plain text) میں ہوتے ہیں۔

### 6.1 اپ لوڈ کا طریقہ کار

1. **Services > OSCAR Service Module > General** کھولیں۔
2. **Spreadsheet Config Path** پر ایک `.csv` فائل منتخب کریں۔

![لین CSV منتخب کریں](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/15-csv-selected.png)

3. **Upload** منتخب کریں اور کامیابی کے پیغام کا انتظار کریں۔

![کامیاب CSV اپ لوڈ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/16-csv-upload-success.png)

4. **Sensors** کھولیں اور ہر نئی لین نیز اس کے تیار کردہ RPM/کیمرہ سب ماڈیولز کا معائنہ کریں۔ لوڈنگ غیر ہم وقت (asynchronous) ہوتی ہے، اس لیے تمام قطاروں کے ظاہر ہونے کے لیے وقت دیں۔
5. فی لین کسی بھی قدر کو درست کریں، **Save & Apply** استعمال کریں، عالمی **Save** منتخب کریں، **Yes** کی تصدیق کریں، اور **SensorHub Configuration Saved** کا انتظار کریں۔ **Yes** منتخب کیے بغیر تصدیقی ڈائیلاگ کھولنے سے محفوظ نہیں ہوتا۔ جب تک عالمی Save کامیاب نہ ہو جائے، امپورٹ شدہ لینز صرف میموری میں موجود رہتی ہیں اور ری اسٹارٹ پر غائب ہو سکتی ہیں۔
6. منصوبہ بند تصدیقی وقفے کے دوران، معاونت یافتہ ڈپلائمنٹ کمانڈ کے ذریعے OSCAR کو ری اسٹارٹ کریں، دوبارہ سائن اِن کریں، اور تصدیق کریں کہ ہر متوقع لین اور اس کے RPM/کیمرہ ذیلی ماڈیولز **Sensors** کے تحت دوبارہ ظاہر ہوتے ہیں۔ جب تک یہ ری اسٹارٹ جانچ کامیاب نہ ہو جائے، امپورٹ کو مکمل تصور نہ کریں۔

![Sensors میں امپورٹ شدہ لینز](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/17-sensors-overview.png)

اگر کسی اپ لوڈ شدہ قطار کا `UniqueID` پہلے سے کسی لوڈ شدہ Lane System سے تعلق رکھتا ہو تو وہ قطار چھوڑ دی جاتی ہے۔ موجودہ لینز اوور رائٹ نہیں ہوتیں۔ یقینی بنائیں کہ اپ لوڈ فائل کے اندر بھی `UniqueID` منفرد ہو؛ ایک ہی فائل میں دوہری قطاریں اپ ڈیٹ کرنے کا معاونت یافتہ طریقہ نہیں ہیں۔ پارسنگ ماڈیول لوڈنگ سے پہلے ہوتی ہے، لیکن ذیلی ماڈیول کی انیشلائزیشن غیر ہم وقت ہوتی ہے، چنانچہ کسی ڈیوائس کی خرابی ایک امپورٹ شدہ لین کو متاثر کر سکتی ہے بغیر ان لینز کو واپس لیے جو پہلے قبول ہو چکی ہیں۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#05، 10.6s): ملٹی لین اسپریڈشیٹ کنفیگریشن (config.csv) سنک کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/05-admin-lane-spreadsheet-sync.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/05-admin-lane-spreadsheet-sync.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/05-admin-lane-spreadsheet-sync.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/05-admin-lane-spreadsheet-sync.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/05-admin-lane-spreadsheet-sync.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 6.2 درست اسکیما (Exact schema)

موجودہ اسکیما میں اسی عین ترتیب سے 14 لازمی، کیس-حساس (case-sensitive) مرکزی ہیڈرز موجود ہیں۔ `OperationalViews` چھٹا کالم ہے:

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth
```

امپورٹس پرانے 13-ہیڈر اسکیما کے ساتھ بھی مطابقت رکھتے ہیں جس میں `OperationalViews` شامل نہیں ہوتا؛ ان لینز کو کوئی آپریشنل ویو تفویض نہیں کیا جاتا۔ نئے ایکسپورٹس ہمیشہ 14-ہیڈر اسکیما استعمال کرتے ہیں۔ موجودہ ہیڈر کے ساتھ، ہر قطار میں `OperationalViews` سیل شامل ہونا ضروری ہے، خواہ اس کی قدر خالی ہو۔

اس کے بعد کم از کم ایک چھ-کالم والا کیمرہ گروپ شامل کریں۔ جب لین میں کوئی کیمرہ نہ ہو تو خالی `CameraType0` گروپ استعمال کریں؛ اضافی کیمرہ نمبرز لازماً تسلسل میں رہنے چاہئیں:

```csv
CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0
CameraType1,CameraHost1,CameraPath1,Codec1,Username1,Password1
```

ڈوئل اسٹریم ایڈاپٹیو بٹ ریٹ (ABR) HLS فعال کرنے کے لیے ہر کیمرہ گروپ میں ایک اختیاری ساتواں کالم `LowBitrateStreamPath0` (یا متبادل نام `SubstreamPath0`، ہر کیمرے کے لیے سلسلہ وار نمبر کے ساتھ) بھی شامل کیا جا سکتا ہے۔ CSV ایکسپورٹس میں یہ کالم صرف اسی وقت شامل ہوتا ہے جب کم از کم ایک لین کیمرے میں سب اسٹریم ترتیب دیا گیا ہو۔

CSV پارسر تسلسل والے کیمرہ گروپس پر کوئی مقررہ حد عائد نہیں کرتا، لیکن ہوسٹ کی صلاحیت کل سائٹ اسٹریم تعداد کے مطابق ہونی چاہیے۔ پانچ-فریم محفوظ شدہ میڈیا گیلری ہر ایونٹ کے لیے فی کیمرہ تمام پانچ فریمز پر زیادہ سے زیادہ `8` کیمرے، `120` میگا پکسلز، اور `64 MiB` کی حد رکھتی ہے (`1080p` پر فی لین `8` کیمرے تک، `5 MP` `3072×1728` پر `4`، یا `4K` `3840×2160` پر `2`)۔ ہر ڈیٹا قطار میں ہیڈر کے عین برابر تعداد میں سیلز ہونے چاہئیں۔ امپورٹر سادہ کوما ڈیلیمیٹر استعمال کرتا ہے: قدروں کے اندر کوما یا لائن بریکس نہ ڈالیں، چاہے کوٹس (quotes) کے اندر ہی کیوں نہ ہوں۔ بغیر کوٹس والے خالی سیلز استعمال کریں۔

### 6.3 لین اور RPM کالمز

| کالم | لازمی | قابلِ قبول قدر اور اثر |
| --- | --- | --- |
| `Name` | ہاں | ڈسپلے نام۔ لین انیشلائزیشن 12 حروف سے طویل نام مسترد کر دیتی ہے۔ |
| `UniqueID` | ہاں | مستحکم لین شناخت کار۔ اسے دوبارہ استعمال نہ کریں۔ ایک سادہ لاحقہ (suffix) OSCAR لین URN بن جاتا ہے۔ |
| `AutoStart` | ہاں | `true` یا `false`۔ Java بولین پارسنگ صرف کیس-غیر حساس `true` کو درست مانتی ہے۔ |
| `Latitude` / `Longitude` | ایک ساتھ | اعشاری WGS 84 ڈگریاں۔ مقررہ مقام شامل نہ کرنے کے لیے دونوں خالی چھوڑ دیں۔ |
| `OperationalViews` | نہیں | سیمی کولن سے الگ شدہ ورک اسٹیشن ویو کلیدیں، مثلاً `north-gate;secondary`۔ ہر کلید 1–63 چھوٹے ASCII حروف (`a`–`z`)، اعداد، یا ہائفن پر مشتمل ہونی چاہیے اور ہائفن سے شروع یا ختم نہیں ہو سکتی۔ کوئی اسکوپڈ ویو تفویض نہ کرنے کے لیے خالی چھوڑ دیں۔ |
| `RPMConfigType` | نہیں | بغیر ابتدائی RPM کے خالی، یا `Aspect`، `Rapiscan`، یا `RS350` (کیس-غیر حساس)۔ |
| `RPMHost` | RPM کے ساتھ | RPM کا IP ایڈریس یا DNS نام۔ |
| `RPMPort` | RPM کے ساتھ | صحیح عدد TCP پورٹ۔ |
| `AspectAddressStart` / `AspectAddressEnd` | صرف Aspect | شامل Modbus ایڈریس اسکین رینج؛ دونوں صحیح اعداد۔ دستی فارم میں ڈیفالٹس 1 سے 32 ہیں۔ |
| `EMLEnabled` | صرف Rapiscan | صرف VM250/EML لین کے لیے `true`؛ بصورتِ دیگر `false`۔ |
| `EMLCollimated` | صرف Rapiscan | کولیمیشن اسٹیٹس کے لیے `true` یا `false`۔ |
| `LaneWidth` | صرف Rapiscan | میٹرز میں لین کی چوڑائی۔ EML غیر فعال ہونے پر بھی ایک درست عدد درج کریں؛ دستی فارم کا ڈیفالٹ 4.82 ہے۔ |

### 6.4 کیمرہ کالمز

| کالم | قابلِ قبول قدر اور اثر |
| --- | --- |
| `CameraTypeN` | اس انڈیکس پر بغیر کیمرہ کے خالی، یا `Sony`، `Axis`، یا `Custom` (کیس-غیر حساس)۔ |
| `CameraHostN` | لازمی غیر خالی کیمرہ IP/DNS نام۔ غیر-ڈیفالٹ RTSP پورٹ درکار ہونے پر `:port` شامل کریں۔ `rtsp://` شامل نہ کریں۔ |
| `CameraPathN` | صرف `Custom` کے لیے استعمال ہوتا ہے۔ `/` سے شروع کریں، مثلاً `/stream1`۔ `Sony` اور `Axis` اپنے راستے خود تیار کرتے ہیں۔ |
| `CodecN` | صرف `Axis` کے لیے استعمال ہوتا ہے۔ `H264`/`H.264` سے H.264 منتخب ہوتا ہے؛ `MJPEG`/`JPEG` سے Motion JPEG منتخب ہوتا ہے۔ |
| `UsernameN` / `PasswordN` | ضرورت کے وقت کیمرہ اسناد۔ CSV کی حفاظت کریں اور امپورٹ کے بعد غیر محفوظ نقول حذف کر دیں۔ |
| `LowBitrateStreamPathN` (اختیاری؛ متبادل نام `SubstreamPathN`) | کیمرے کے مقامی کم بٹ ریٹ H.264 RTSP سب اسٹریم پاتھ (مثلاً `/cam_01_low` یا `/Streaming/Channels/102`) یا مکمل `rtsp://` URL کے لیے اختیاری ساتواں کالم۔ بغیر کسی غیر فعال ساکٹ اور بغیر سرور سائیڈ سافٹ ویئر ٹرانسکوڈنگ کے طلب پر ڈوئل اسٹریم ABR HLS فعال کرتا ہے؛ سنگل اسٹریم کیمروں کے لیے خالی چھوڑ دیں یا حذف کریں۔ |

CSV اسکیما **Camera Video Buffer Length** کو ظاہر نہیں کرتا؛ CSV کے ذریعے امپورٹ کیے گئے کیمرے اس کی ڈیفالٹ قدر `0` استعمال کرتے ہیں۔ اگر سائٹ کو بفر درکار ہو تو بعد میں کیمرہ ذیلی کنفیگریشن میں اس قدر کو تبدیل کریں۔

### 6.5 کم از کم مثالیں

ایک `Axis` کیمرے کے ساتھ ایک `Rapiscan` لین:

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth,CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0
Lane01,lane01,true,35.8858,-84.2121,north-gate,Rapiscan,192.0.2.10,1601,,,false,false,4.82,Axis,192.0.2.20,,H264,operator,replace-me
```

دو کیمروں کے ساتھ ایک `Aspect` لین:

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth,CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0,CameraType1,CameraHost1,CameraPath1,Codec1,Username1,Password1
Lane02,lane02,true,35.8859,-84.2119,north-gate;secondary,Aspect,192.0.2.11,502,1,32,,,,Sony,192.0.2.21,,,operator,replace-me,Custom,192.0.2.22:8554,/stream1,,operator,replace-me
```

تمام مثالی پتے اور اسناد تبدیل کر دیں۔ اسپریڈشیٹ سافٹ ویئر کی ایسی خصوصیات سے بچیں جو خاموشی سے شناخت کاروں، بولین قدروں، یا اعشاری نقاط کی فارمیٹنگ بدل دیتی ہیں۔

### 6.6 اختیاری سائیڈ بائی سائیڈ CAS Rapiscan RPM ایج پراکسی (`oscar-rpm-proxy`)

ایسے پورٹلز جو موجودہ سینٹرل الارم اسٹیشن (CAS) کے ساتھ OSCAR چلاتے ہیں، وہ ایک الگ کنٹینر `oscar-rpm-proxy` (Ubuntu Server 24.04 / 26.04 LTS پر `sudo bash oscar.sh rpm-proxy` یا Windows 11 + WSL 2 پر `.\oscar.bat rpm-proxy`) کے اندر حقیقی وقت (`< 1 ms` تاخیر) میں `1–50` Rapiscan RPM TCP فیڈز کو تقسیم (fan out) کر سکتے ہیں۔ OSCAR ری اسٹارٹس یا اپ گریڈز کبھی CAS میں خلل نہیں ڈالتے۔ یہ پراکسی **Port-Mapped mode** (`11601..11650`) اور **Ubuntu Transparent Virtual-IP `:1600` mode**، خودکار `SG1..SG3` / `SN1..SN2` سیٹ اپ ری پلے، لائن-الائنڈ فریمنگ، اور `<= 4 s` منقطع ہونے کی شناخت کو سپورٹ کرتی ہے:

- **Ubuntu Server 24.04:** `sudo bash oscar.sh rpm-proxy configure --from-csv config.csv --emit-oscar-csv oscar-proxied-lanes.csv && sudo bash oscar.sh rpm-proxy start`
- **Windows 11 + WSL 2:** `.\oscar.bat rpm-proxy configure --from-csv config.csv --emit-oscar-csv oscar-proxied-lanes.csv` اور اس کے بعد `.\oscar.bat rpm-proxy start`

تیار کردہ `oscar-proxied-lanes.csv` کو OSCAR میں اپ لوڈ کریں (**`/admin/` → Lanes & CSV → Import CSV → Confirm & Import**) تاکہ OSCAR مقامی `oscar-rpm-proxy` لسنرز سے جڑ جائے جبکہ موجودہ CAS بغیر کسی رکاوٹ کے چلتا رہے۔

## 7. Lane System دستی طور پر بنائیں

دستی تخلیق ایک لین، غیر معمولی ہارڈویئر، یا مسائل کے حل کے لیے مفید ہے۔ بڑی سائٹس کو عموماً CSV طریقہ کار استعمال کرنا چاہیے اور پھر ہر لین کا جائزہ لینا چاہیے۔

### 7.1 `/admin/` میں لین شامل، ترتیب یا ریٹائر کریں

**ایڈمن کنسول** (`/admin/`) میں **لینز اور CSV** کھول کر **لین شامل کریں** (یا **تمام ماڈیولز** ← **ماڈیول شامل کریں**) پر کلک کریں۔ لین حذف/ریٹائر کرنے پر (`4.5.5+`) وہ لائیو **نقشے** (`/map`)، **ڈیش بورڈ** اور **صحت کی کیفیت** سے فوراً ہٹ جاتی ہے، جبکہ **ایونٹ لاگ** اور **رپورٹس** میں 100% تاریخی ریکارڈ محفوظ رہتا ہے۔

![سینسر کانٹیکسٹ مینیو](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/20-lane-context-menu.png)

ماڈیول پکر میں **Lane System** منتخب کریں۔

![ماڈیول کی قسم کا انتخاب کنندہ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/21-module-picker.png)

پکر ہر انسٹال شدہ مطابقت رکھنے والی قسم دکھاتا ہے۔ تصویر میں موجود بلڈ میں شامل ہیں:

| قسم | استعمال |
| --- | --- |
| Lane System | ایک RPM اور ایک یا زیادہ لین کیمروں کا بنیادی نظام؛ عام OSCAR لینز کے لیے استعمال کریں۔ |
| Mobile Detector System | لائیو GPS نقشہ راستوں، الارم پاپ اپس، اور اسپیکٹروسکوپی کے ساتھ قابلِ سراغ `RS350` بیک پیک یا Kromek D5 واکر (مقررہ پورٹل کیمرہ، OCR، Extended Occupancy، اور WebRelay اختیارات پوشیدہ رکھتا ہے)۔ |
| Aspect Sensor Driver | براہِ راست `Aspect` RPM ڈرائیور، جو عموماً لین کے اندر تیار ہوتا ہے۔ |
| Rapiscan Sensor Driver | براہِ راست `Rapiscan` RPM ڈرائیور، جو عموماً لین کے اندر تیار ہوتا ہے۔ |
| RS-350 Radiation Sensor Driver | براہِ راست `RS350` ڈرائیور؛ ایک لین معاون آکیوپینسی پراسیس بھی بناتی ہے۔ |
| FFmpeg Video Driver | براہِ راست FFmpeg-مطابق کیمرہ ڈرائیور، جو عموماً لین کے اندر تیار ہوتا ہے۔ |
| RTSP/RTP Camera Driver | عمومی RTSP/RTP کیمرہ انضمام؛ یہ Lane System کا مینوفیکچرر ٹیمپلیٹ نہیں ہے۔ |
| OSCAR-MIKE فون ڈرائیور | Android OSCAR-MIKE فون یونٹس کے لیے براہِ راست HTTPS انگیسٹ ڈرائیور (عموماً Mobile Detector System کے اندر بنایا جاتا ہے)۔ |
| SWE Virtual Sensor | موجودہ SWE/OSH ڈیٹا سے بنایا گیا عمومی سینسر۔ |
| Sensor System | OSCAR Lane System طرزِ عمل کے بغیر عمومی بنیادی سسٹم۔ |

دستیاب فہرست انسٹال شدہ بنڈلز کے ساتھ تبدیل ہو سکتی ہے۔ عام لین سیٹ اپ کے لیے **Lane System** منتخب کریں، پھر اس کی ابتدائی کنفیگریشن کے ذریعے معاونت یافتہ ذیلی ماڈیولز تیار کریں۔

### 7.2 عمومی ٹیب (General)

![نئے Lane System کی عمومی فیلڈز](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/22-lane-general.png)

| فیلڈ | رہنمائی |
| --- | --- |
| Module Class | سسٹم کے زیرِ انتظام Lane System امپلیمینٹیشن۔ |
| Module Name | لازمی ڈسپلے نام، زیادہ سے زیادہ 12 حروف۔ سائٹ کی مستحکم ترتیب استعمال کریں، مثلاً `Lane01`۔ |
| Module ID | تیار کردہ مقامی رجسٹری ID۔ کسی دوسرے ماڈیول کی قدر کاپی نہ کریں۔ |
| Description | اختیاری آپریٹر تفصیل۔ |
| SensorML URL | بنیادی SensorML تفصیل کا اختیاری URL۔ خالی چھوڑ دیں جب تک سائٹ اسے برقرار نہ رکھتی ہو۔ |
| Unique ID | لازمی مستحکم ID۔ لاحقہ جیسے `lane01` خود `urn:osh:system:lane:lane01` بن جاتا ہے؛ مکمل URN بھی قابلِ قبول ہے۔ خالی جگہوں (spaces) سے بچیں اور مائیگریشن پلان کے بغیر کبھی ریٹائر شدہ لین کی ID دوبارہ استعمال نہ کریں۔ |
| Last Updated | آخری SensorML تفصیل اپ ڈیٹ کا ٹائم اسٹیمپ؛ عموماً سسٹم کے زیرِ انتظام/خالی چھوڑ دیا جاتا ہے جب تک بیرونی SensorML استعمال نہ ہو۔ |
| Auto Start | کنفیگریشن لوڈ ہونے پر لین کو خودکار شروع کرتا ہے۔ کنفیگریشن کی تصدیق کے بعد آپریشنل لینز کے لیے فعال کریں۔ |
| Operational View Keys | اس لین کو دکھانے کی مجاز ورک اسٹیشن ویو کلیدوں کی اختیاری فہرست۔ ہر کلید الگ سے شامل کریں؛ 1–63 چھوٹے ASCII حروف (`a`–`z`)، اعداد، یا ہائفن استعمال کریں، شروع یا آخر میں ہائفن نہ ہو۔ جب لین کے لیے کوئی اسکوپڈ ویو تفویض نہ کرنا ہو تو خالی چھوڑ دیں۔ |
| Extended Occupancy Threshold (min) | منٹوں میں دورانیہ (`1`–`1440`، ڈیفالٹ `1`) جس کے بعد فعال آکیوپینسی `Fault - Extended Occupancy` اسٹیٹس آبزرویشن شائع کرتی ہے اور لین کی `Ext-Occ` خرابیوں کی گنتی بڑھاتی ہے۔ جب کوئی طویل آکیوپینسی صرف گیما الارم (بغیر نیوٹران الارم) کے ساتھ مکمل ہو تو OSCAR اسے لائیو ڈیش بورڈ قطار سے روک کر خودکار طور پر **Code 9998: Extended Occupancy Gamma Alarm** کے طور پر ایڈجوڈیکیٹ کر دیتا ہے۔ |
| Vehicle OCR | اختیاری فی لین کنٹینر اور لائسنس پلیٹ شناخت (ڈیفالٹ طور پر غیر فعال، بند ہونے پر صفر رن ٹائم بوجھ)۔ فی لین OCR سیٹنگز کے لیے سیکشن 7.5 دیکھیں۔ |
| RPM Lights & Sound (`WebRelay-Quad`) | اختیاری فی لین ControlByWeb `WebRelay-Quad` (`X-WR-4R3-E` / `X-410`) ترتیبات (ڈیفالٹ طور پر غیر فعال): `Operating Mode` (`AUTO`، `PASS_THROUGH`، `MUTED`)، `Suppress Extended Occupancy Gamma (Code 9998)`، پرائمری/معاون ریلے ہوسٹ اور ٹائمنگ پیرامیٹرز، Admin Console (`/admin/`) اور ویور میں لائیو **Lights & Sound** دستی کنٹرولز (**میگافون اسپیکر آئیکن**)، اور `config.csv` میں راؤنڈ-ٹرپ تحفظ۔ |
| Delete Data on Lane Removal | ڈیفالٹ طور پر غیر فعال، تاکہ لین ہٹانے (ریٹائر کرنے) پر تمام تاریخی ایونٹ لاگ، الارم، N42 اور رپورٹ ریکارڈز محفوظ رہیں۔ صرف اسی صورت فعال کریں جب آپ لین ہٹاتے وقت تاریخی ڈیٹابیس ریکارڈز دانستہ طور پر حذف کرنا چاہتے ہوں۔ |
| Data Source Info | کچھ بلڈز میں نظر آنے والا اختیاری وراثتی میٹا ڈیٹا؛ صرف اس وقت استعمال کریں جب سائٹ کے SensorML/ڈیٹا-سورس ماڈل کو اس کی ضرورت ہو۔ |

![فی لین فزیکل RPM لائٹس اور ساؤنڈ کنٹرول (WebRelay-Quad)](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/53-lane-webrelay-lights-and-sound.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#29): فی لین فزیکل RPM لائٹس اور ساؤنڈ (WebRelay-Quad) کنفیگر اور کنٹرول کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/29-lane-webrelay-lights-and-sound.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/29-lane-webrelay-lights-and-sound.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/29-lane-webrelay-lights-and-sound.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/29-lane-webrelay-lights-and-sound.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/29-lane-webrelay-lights-and-sound.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 7.3 مقررہ مقام ٹیب (Fixed Location)

لین کا عرض البلد، طول البلد، اور اختیاری بلندی (WGS 84 بیضوی سطح سے میٹرز میں اونچائی) درج کریں۔

اگر ایک درست سائٹ ڈایاگرام پہلے ہی اپ لوڈ کیا جا چکا ہو تو فارم اسے دکھاتا ہے۔ لین کے عین مقام پر کلک کریں اور OSCAR ڈایاگرام کی حدود سے عرض البلد اور طول البلد خود حساب کر لے گا۔ محفوظ کرنے سے پہلے حساب شدہ قدروں کا جائزہ لیں۔ آپ اس کے بجائے نقاط براہِ راست ٹائپ بھی کر سکتے ہیں۔

![جیو ریفرنسڈ ڈایاگرام پر لین کا مقام منتخب کریں](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/23-lane-location.png)

### 7.4 مقررہ سمت ٹیب (Fixed Orientation)

سمت (Orientation) مقامی North-East-Down ریفرنس فریم استعمال کرتی ہے:

- **Heading** (yaw): Z محور کے گرد گردش، ڈگریوں میں؛
- **Pitch**: Y محور کے گرد گردش، ڈگریوں میں؛ اور
- **Roll**: X محور کے گرد گردش، ڈگریوں میں۔

اختیاری سمت کو خالی چھوڑ دیں جب تک سائٹ اسے استعمال نہ کرتی ہو۔ سمت مقررہ مقام کا متبادل نہیں ہے اور ڈایاگرام کو جیو ریفرنس نہیں کرتی۔

### 7.5 لین اختیارات ٹیب (Lane Options)

**Initial RPM Configuration** کے تحت **Add** اور **Initial Camera Configuration** کے تحت پلس/**Add** کنٹرول منتخب کریں۔

![خالی ابتدائی لین اختیارات](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/24-lane-options-empty.png)

ابتدائی اختیارات Lane System کے انیشلائز ہونے پر ذیلی ماڈیولز تیار کرتے ہیں۔ یہ ہر ذیلی سیٹنگ کی دوسری لائیو کاپی نہیں ہیں۔ تخلیق کے بعد، Sensors ٹری میں لین کے تحت تیار کردہ RPM اور کیمرہ ماڈیولز کا معائنہ اور دیکھ بھال کریں۔

#### RPM کی اقسام

ہر RPM قسم کے لیے درکار ہے:

- **Remote Host**: ڈیوائس کا IP ایڈریس یا DNS نام؛ اور
- **Remote Port**: ڈیوائس/سائٹ کنفیگریشن سے فراہم کردہ صحیح عدد TCP پورٹ۔

اضافی اختیارات:

| RPM قسم | اضافی فیلڈز |
| --- | --- |
| `Aspect` | **Find Device Within Address Range — From/To**۔ لازمی شامل Modbus اسکین رینج؛ ڈیفالٹس 1 اور 32 ہیں۔ |
| `Rapiscan` | **Enable EML Analysis** صرف VM250/EML لین کے لیے؛ **Is Collimated** کولیمیشن اسٹیٹس ریکارڈ کرتا ہے؛ **Lane Width (m)** کا ڈیفالٹ 4.82 ہے۔ جب کوئی `Rapiscan` RPM ڈیلی فائل اسٹریم میں اپنے روزانہ سیٹ اپ پیغامات (`SG1`–`SG3` اور `SN1`–`SN2`) شائع کرتا ہے تو ڈرائیور خودکار طور پر میموری میں اپنے گیما اور نیوٹران سیٹ اپ پیرامیٹرز اپ ڈیٹ کرتا ہے اور اسٹریم کی کارکردگی یا تاخیر کو متاثر کیے بغیر کسی بھی تبدیلی کو غیر ہم وقت `config.json` اپ ڈیٹ میں یکجا کر دیتا ہے۔ |
| `RS350` | کوئی اضافی ابتدائی فیلڈ نہیں۔ لین شروع ہونے پر RS-350 ڈرائیور اور ایک آکیوپینسی پراسیس تیار کرتی ہے۔ |

پورٹ یا `Aspect` ایڈریس رینج کا اندازہ نہ لگائیں۔ ڈیوائس ایڈمنسٹریٹر سے اس کی تصدیق کریں۔ کسی ناکام RPM کنکشن کو آزاد لینز کے کام میں رکاوٹ نہیں ڈالنی چاہیے، لیکن جب تک اس کی ڈیوائس کنفیگریشن درست نہ ہو جائے، اس لین میں معمول کا آکیوپینسی ڈیٹا موجود نہیں ہوگا۔

#### کیمرے کی اقسام

ہر کیمرہ قسم میں یہ فیلڈز ہوتی ہیں:

- **Remote Host**: IP/DNS نام اور ضرورت پڑنے پر `:port`؛
- **Username** اور **Password**: کیمرے کے لیے درکار اسناد؛ اور
- **Camera Video Buffer Length**: FFmpeg ان پٹ-بفر سیٹنگ؛ ڈیفالٹ `0`۔ ڈیفالٹ برقرار رکھیں جب تک ٹیسٹنگ یہ ظاہر نہ کرے کہ سائٹ کو بفرنگ کی ضرورت ہے، کیونکہ بڑا بفر میموری کے استعمال اور تاخیر میں اضافہ کر سکتا ہے۔
- **کم بینڈوڈتھ سب اسٹریم پاتھ (اختیاری)** (`lowBitrateStreamPath`): کیمرے کے مقامی کم بٹ ریٹ H.264 سب اسٹریم کے لیے اختیاری نسبتی RTSP پاتھ (مثلاً `/cam_01_low` یا `/Streaming/Channels/102`) یا مکمل `rtsp://` URL۔ محدود سیلولر یا WAN لنکس پر بغیر غیر فعال کنکشنز، بغیر سرور سائیڈ سافٹ ویئر ٹرانسکوڈنگ، اور عدم دستیابی پر بنیادی اسٹریم کی طرف خودکار واپسی کے ساتھ طلب پر ڈوئل اسٹریم ABR HLS فعال کرتا ہے؛ سنگل اسٹریم کیمروں کے لیے خالی چھوڑ دیں۔

مینوفیکچرر سے مخصوص طرزِ عمل:

| کیمرہ قسم | اسٹریم کا طرزِ عمل |
| --- | --- |
| `Sony` | `rtsp://[credentials@]<host>:554/media/video1` تیار کرتا ہے۔ ہوسٹ کو اسکیم یا دوہرے پورٹ کے بغیر درج کریں۔ |
| `Axis` | **H264** (ڈیفالٹ، 15 کی فریم وقفے کے ساتھ تیار کردہ 640×480 H.264 اینڈپوائنٹ) یا **MJPEG** (تیار کردہ 640×480 JPEG اینڈپوائنٹ) منتخب کریں۔ |
| `Custom` | `/` سے شروع ہونے والا **Stream Path** درج کریں۔ OSCAR `rtsp://[credentials@]<host><path>` تیار کرتا ہے۔ ہوسٹ میں کسٹم پورٹ شامل کریں۔ خالی پاتھ ڈیفالٹ `Axis` H.264 پاتھ پر واپس چلا جاتا ہے اور کسٹم کیمرے کے لیے اس پر بھروسا نہیں کرنا چاہیے۔ |

تیار کردہ FFmpeg ذیلی ماڈیولز TCP استعمال کرتے ہیں، 24 فریمز فی سیکنڈ طلب کرتے ہیں، HLS آؤٹ پٹ فعال کرتے ہیں، انفرادی ویڈیو-فریم آؤٹ پٹ غیر فعال رکھتے ہیں، 5 سیکنڈ کا کنکشن ٹائم آؤٹ استعمال کرتے ہیں، اور دوبارہ جڑنے کی کوشش کرتے ہیں۔ اصل نتیجے کا تعین بدستور کیمرے کی صلاحیت اور نیٹ ورک گنجائش سے ہوتا ہے۔

![کنفیگر شدہ RPM اور کیمرہ اختیارات](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/25-lane-options-filled.png)

**اختیاری فی لین Vehicle OCR:** کسی لین پر **Vehicle OCR** ٹیب صرف اسی وقت کھولیں جب غیر ہم وقت کنٹینر یا لائسنس پلیٹ شناخت درکار ہو (**Enable Vehicle OCR** ڈیفالٹ طور پر بند ہوتا ہے، اور غیر فعال لینز پر صفر رن ٹائم بوجھ ڈالتا ہے)۔ **Alarms Only** (تجویز کردہ `true`؛ غیر منتخب ہونے پر غیر-الارم آکیوپینسی کلپس عارضی طور پر اسکین ہو کر OCR کے فوراً بعد حذف ہو جاتے ہیں)، **Frames Per Clip** (ڈیفالٹ `6`)، **Container Min Confidence** (`0.5`)، اور **Plate Min Confidence** (`0.6`) کنفیگر کریں۔ شائع شدہ OCR نتائج `PARQUET_PRIMARY` میں آرکائیو ہوتے ہیں، اور تاریخ کے لحاظ سے منظم JPEG کراپ تھمب نیلز `frame-03.jpg` کے ساتھ محفوظ رہتے ہیں (`365`-دن ڈیفالٹ، ہولڈ اور آپریٹر-ایڈجوڈیکیٹڈ واقعات کو محفوظ رکھتے ہوئے)۔

![اختیاری فی لین Vehicle OCR کنفیگریشن](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/33-lane-vehicle-ocr.png)

### 7.6 مکمل کریں اور تصدیق کریں

1. ہر ٹیب کا جائزہ لیں۔
2. ماڈیول شامل کریں، یا اگر موجودہ لین میں ترمیم کر رہے ہوں تو **Save & Apply** منتخب کریں۔
3. لین اور تیار کردہ ذیلی ماڈیولز کے انیشلائز ہونے کا انتظار کریں۔
4. **Sensors** میں لین کو پھیلائیں۔ تصدیق کریں کہ ایک مطلوبہ RPM، تمام مطلوبہ کیمرے، اور—`RS350` کے لیے—آکیوپینسی پراسیس موجود ہے۔
5. ضرورت پڑنے پر ذیلی کنفیگریشن درست کریں اور تصدیق کریں کہ ہر مطلوبہ ماڈیول **Started** حالت تک پہنچ گیا ہے۔
6. عالمی **Save** منتخب کریں۔

ڈرائیور سے مخصوص تفصیلات کے لیے [Rapiscan](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-rapiscan)، [Aspect](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-aspect)، [RS-350](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-rs350)، اور [FFmpeg](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-ffmpeg) ماڈیول دستاویزات دیکھیں۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#17، 32.4s): Vehicle OCR کنفیگر کریں، کثیر-گزرگاہ ٹرانزٹس کا موازنہ اور ایڈجوڈیکیٹ کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 7.7 Mobile Detector System بنائیں (`RS350` بیک پیک اور `OSCAR-MIKE` فون)

مقررہ پورٹل گاڑیوں کے گیٹس کے بغیر پہنے جانے والے **RS-350** (`RS350`) بیک پیک یا دستی **Kromek D5** واکر کی نگرانی کے لیے، **`/admin/` → Mobile Detectors → Add Mobile Detector** پر رائٹ کلک کریں اور **Mobile Detector System** منتخب کریں:

1. **Module Name** (`12` یا اس سے کم حروف، مثلاً `Walker01`)، **Unique ID** (مثلاً `backpack-01`، جو `urn:osh:system:lane:backpack-01` پر میپ ہوتا ہے)، اور اختیاری **Operational View Keys** درج کریں۔
2. **Detector Connection** کے تحت **RS-350 Backpack** (ANSI N42.42 XML اسٹریم، مثلاً `198.51.100.40` پورٹ `10110`) یا **Kromek D5** (1 Hz پولڈ SLIP پروٹوکول، مثلاً `198.51.100.41` پورٹ `10111`) منتخب کریں، پھر **Save & Apply** پر کلک کریں، ماڈیول شروع کریں، اور عالمی **Save** دبائیں۔
3. **Mobile Detector System** خودکار طور پر GPS لوکیشن ٹریکنگ فعال کر دیتا ہے جبکہ مقررہ RS-350 پورٹلز کو الگ رکھتا ہے اور مقررہ-پورٹل کیمرہ، Vehicle OCR، طویل آکیوپینسی (`Code 9998`)، اور WebRelay اختیارات کو پوشیدہ رکھتا ہے۔ تمام موبائل لوکیشن، الارم، اور ریڈیومیٹرک اسٹریمز خودکار طور پر `PARQUET_PRIMARY` میں آرکائیو ہو جاتے ہیں۔
4. OSCAR Viewer میں، **Map** (`/map`) لائیو `1 Hz` GPS بریڈکرمب راستے اور ہاٹ اسپاٹ الارم پاپ اپس پلاٹ کرتا ہے، **Status of Health** (`/health`) GPS کے بغیر انڈور ماحول میں بھی `Online` فعالی برقرار رکھتا ہے (`Indoor / GPS unavailable`)، اور **Lane View** (`/lane-view`) الارم ایڈجوڈیکیشن کے ساتھ حقیقی وقت میں **1,024-چینل** RS-350 (`WebID`) یا **4,096-چینل** Kromek D5 انرجی اسپیکٹرا دکھاتا ہے۔

![Mobile Detector System لائیو GPS نقشہ راستہ، الارم ہاٹ اسپاٹس، اور اسپیکٹروسکوپی ویو](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/57-mobile-detector-map-and-lane-view.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#33): موبائل ریڈی ایشن ڈیٹیکٹرز (RS-350 بیک پیک اور Kromek D5) کنفیگر اور ٹریک کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/33-mobile-radiation-detectors.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/33-mobile-radiation-detectors.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/33-mobile-radiation-detectors.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/33-mobile-radiation-detectors.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/33-mobile-radiation-detectors.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>


#### OSCAR-MIKE اینڈرائیڈ فون ڈیٹیکٹرز (`4.5.5+`) اور `mobile-ingest` کردار

`/admin/` ← **موبائل ڈیٹیکٹرز** ← **موبائل ڈیٹیکٹر شامل کریں** میں **OSCAR-MIKE فون** منتخب کریں (ہوسٹ/پورٹ درکار نہیں؛ فون HTTPS کے ذریعے `/sensorhub/buckets/mobile/<laneKey>` پر ریڈنگز بھیجتا ہے)۔ `/users` میں صرف اپ لوڈ کے لیے **`mobile-ingest`** اکاؤنٹ بنائیں اور ضرورت ہو تو `sudo ./oscar-hub.sh mobile-ingest on <site-slug>` چلائیں۔

![OSCAR-MIKE Phone Detector in /admin and Live Telemetry on /map](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/72-oscar-mike-phone-admin-and-map.png)

![OSCAR-MIKE فون QR پیئرنگ اور لین باؤنڈ oscar_mob_* Bearer ٹوکن لائف سائیکل](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/76-phone-qr-pairing-and-token-lifecycle.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#43): OSCAR-MIKE فون ڈیٹیکٹرز، mobile-ingest کردار اور Hub</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/43-oscar-mike-phone-detectors-and-mobile-ingest.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="el" label="Ελληνικά">

    <track kind="captions" src="/video-guides/captions/zh/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="zh" label="中文">
    <track kind="captions" src="/video-guides/captions/hi/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="hi" label="हिन्दी">
    <track kind="captions" src="/video-guides/captions/ar/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ar" label="العربية">
    <track kind="captions" src="/video-guides/captions/bn/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="bn" label="বাংলা">
    <track kind="captions" src="/video-guides/captions/pt/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="pt" label="Português">
    <track kind="captions" src="/video-guides/captions/ru/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ru" label="Русский">
    <track kind="captions" src="/video-guides/captions/ur/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ur" label="اردو" default>
  </video>

</details>

## 8. OSCAR Viewer چلائیں

`https://<oscar-host>/` کھولیں۔ **Dashboard** (`/`، **چار-ٹائل گرڈ آئیکن** سے نشان زد) لین اسٹیٹس، ایونٹ ٹیبل، اور **Map** (`/map` یا ایمبیڈڈ کارڈ، **میپ-پن آئیکن** سے نشان زد) دکھاتا ہے۔ جب سائٹ ڈایاگرام کنفیگر ہو تو یہ نقشے کی سب سے اوپری تصویر ہوتی ہے اور ابتدائی پھیلاؤ اس کی اپ لوڈ کردہ حدود سے مطابقت رکھتا ہے۔ OSCAR کے تیار کردہ لین مارکرز ڈایاگرام کے اوپر انٹرایکٹو رہتے ہیں؛ سورس اسکرین شاٹ کے اندر بنی ہوئی کوئی پن محض تصویر کا حصہ ہوتی ہے۔

OSCAR Viewer کنسول کا ہر صفحہ اور اوپری بار/لین کنٹرول ایک الگ بصری آئیکن علامت سے منسلک ہے (اور **Guided Walkthrough**—**گریجویشن کیپ آئیکن**—نیز **Operator Help (`?`)**—**دائرے میں سوالیہ نشان (`?`) آئیکن**—دونوں میں **Status of Health** اور دیگر تمام صفحات/ٹولز کے لیے 1-کلک **Highlight Icon** بٹن شامل ہیں):

| صفحہ یا کنٹرول | روٹ / مقام | بصری آئیکن علامت |
| --- | --- | --- |
| **Dashboard** | `/` | چار-ٹائل گرڈ آئیکن (Four-tile grid icon) |
| **Custom Dashboards** | `/dashboards` | ڈیش بورڈ-کسٹمائز موزیک (`+` ٹائل-گرڈ) آئیکن |
| **Events** | `/event-log` | انتباہی مثلث (`!`) آئیکن |
| **Status of Health** | `/health` | ہارٹ-پلس مانیٹر آئیکن |
| **Map** | `/map` | میپ-پن آئیکن |
| **National** | `/national-view` | مربوط-نوڈز نیٹ ورک آئیکن |
| **Report Generator** | `/report` | بار-چارٹ آئیکن |
| **Alarm Transfer** | `/alarm-transfer` | QR-اسکینر آئیکن |
| **Users & Access** | `/users` | شخص اور گیئر آئیکن |
| **USB Backups** | `/usb-backups` | USB-ٹرائیڈنٹ آئیکن |
| **Runtime Extensions** | `/extensions` | پزل-پیس آئیکن |
| **Servers** | `/servers` | بادل آئیکن |
| **Guided Walkthrough / Training Coach** | اوپری بار اور Help (`?`) | گریجویشن-کیپ آئیکن |
| **Operator Help (`?`)** | اوپری بار | دائرے میں سوالیہ نشان (`?`) آئیکن |
| **Settings** | اوپری بار / نیویگیشن | گیئر آئیکن |
| **Lights & Sound (`WebRelay-Quad`)** | `/health` اور `/lane-view` | میگافون اسپیکر آئیکن |

![OSCAR Viewer ڈیش بورڈ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/18-viewer-dashboard.png)

### 8.1 ڈیش بورڈ کی جانچ اور الارم قطار

1. تصدیق کریں کہ ہر متوقع لین **Lane Status** میں ظاہر ہو رہی ہے۔ جب کسی ورک اسٹیشن یا Operational View میں ڈیش بورڈ کارڈز (**Lane Status**، **Map**، **Event Table**) دکھانے، چھپانے، یا ترتیب بدلنے کی ضرورت ہو تو ڈیش بورڈ ہیڈر میں **Customize Dashboard** استعمال کریں؛ چھپے ہوئے کارڈز لے آؤٹ کی جگہ خالی کر دیتے ہیں اور ترجیحات فی ورک اسٹیشن/ویو محفوظ رہتی ہیں۔ جب کثیر-لین سائٹس پر **Lane Status** سمیٹا (collapsed) ہو، تو کمپیکٹ **Collapsed Dashboard Exception Strip** نظر آتی رہتی ہے—جو کلک کے قابل استثنائی پِلز (`RPMs offline`، `Cameras down`، `Tampers active`، اور `Maintenance`) یا سب کچھ درست ہونے پر `All subsystems nominal` دکھاتی ہے—تاکہ آپریٹرز پاپ اوور میں متاثرہ لینز کا معائنہ کر کے براہِ راست **Lane View** (`/lane-view`) یا **Status of Health** (`/health`) پر جا سکیں۔
2. تصدیق کریں کہ لین مارکر ڈایاگرام پر متوقع نقطے کے قریب ہے۔ نقشہ خودکار طور پر فعال لین مارکرز کی حدود پر درست زوم کر لیتا ہے۔
3. جب ہم آہنگی کی تصدیق درکار ہو تو سائٹ ڈایاگرام کا OSM یا Esri کے ساتھ موازنہ کرنے کے لیے لیئر کنٹرول استعمال کریں۔
4. تصدیق کریں کہ نئی آکیوپینسیز ایونٹ ٹیبل تک پہنچ رہی ہیں اور آغاز/اختتام کے اوقات، گیما، نیوٹران، اور اسٹیٹس کی قدریں معقول ہیں۔
5. ڈیش بورڈ الارم ٹیبل میں وہ الارم کرنے والی آکیوپینسیز شامل ہوتی ہیں جن کی ابھی تک ایڈجوڈیکیشن نہیں ہوئی۔ خودکار ڈسپوزیشن کی دو اقسام اشاعت (`t = 0`) کے وقت ہی فعال ڈیش بورڈ الارم قطار اور براؤزر اطلاعات سے روک دی جاتی ہیں:
   - **Extended Occupancy Gamma Alarm (`Code 9998`)**: جب کوئی گاڑی کسی لین میں کم از کم اس کے مقررہ `extendedOccupancyThresholdMinutes` (`1`–`1440` منٹ، ڈیفالٹ `1` منٹ) تک رکی رہے، تو OSCAR `occupancyStatus` پر `Fault - Extended Occupancy` شائع کرتا ہے۔ اگر وہ طویل آکیوپینسی **صرف گیما الارم** (`gammaAlarm = true` اور `neutronAlarm = false`) کے ساتھ مکمل ہو تو OSCAR اسے لائیو ڈیش بورڈ قطار سے روک لیتا ہے اور خودکار طور پر **Extended Occupancy Gamma Alarm** (کوڈ `9998`، `username = "AUTO"`) کے طور پر ایڈجوڈیکیٹ کر دیتا ہے۔ کوئی بھی طویل آکیوپینسی جس میں **نیوٹران الارم** (`Gamma-Neutron` یا `Neutron`) شامل ہو، اس کی **کبھی** خودکار ایڈجوڈیکیشن نہیں ہوتی اور وہ فعال ڈیش بورڈ قطار میں باقی رہتی ہے۔
   - **EML Non-Threat (`Code 9999`)**: ایسی Rapiscan VM250 لینز پر جہاں **EML Analysis** فعال ہو اور ایک EML پلگ اِن چل رہا ہو، EML کی جانب سے غیر خطرناک (`RELEASE`) قرار دیے گئے الارمز کو ڈیش بورڈ قطار اور براؤزر اطلاعات سے روک دیا جاتا ہے، اور قابلِ کوئری EML میٹا ڈیٹا کے ساتھ خودکار طور پر **EML Non-Threat** (کوڈ `9999`) کے طور پر ایڈجوڈیکیٹ کر دیا جاتا ہے۔ `INVESTIGATE` قرار دیے گئے الارمز (یا EML پلگ اِن کے بغیر پیش آنے والے الارمز) معمول کے مطابق ڈیش بورڈ قطار میں ظاہر ہوتے ہیں۔
   - **پیش منظر اور پڑھے/ان پڑھے کی ٹریکنگ (Preview & Read/Unread Tracking)**: کسی قطار کا پیش منظر کھولنے کے لیے ایک بار اور بند کرنے کے لیے دوبارہ منتخب کریں؛ اسٹیٹس سیل Gamma، Neutron، یا Gamma & Neutron کے لیے رنگ-کوڈڈ ہوتا ہے۔ ان پڑھے الارمز جلی حروف اور ایک اشارے کے نقطے کے ساتھ ظاہر ہوتے ہیں، اور پڑھے جانے کی حالت ورک اسٹیشنز کے درمیان فی لین مشترک ہوتی ہے (**Events** کو متاثر کیے بغیر)۔ قطار پر توجہ مرکوز رکھنے کے لیے **Unread only** یا وقت کی ونڈو پری سیٹس (`15m`، `1h`، `24h`، ڈیفالٹ `15d`) استعمال کریں۔
   - **تصدیق اور آڈیو (Acknowledgement & Audio)**: الارم پیش منظر یا تفصیلات کھولنا، ایڈجوڈیکیٹ کرنا، یا **Acknowledge Selected** / **Acknowledge All** (فعال Operational View، ٹائم ونڈو، اور فلٹرز تک محدود) پر کلک کرنا الارمز کو پڑھا ہوا نشان زد کر دیتا ہے۔ **Settings** (**گیئر آئیکن**) میں آپریٹرز **Unread alarm banner** (تمام صفحات پر ان پڑھے الارمز کی مکمل گنتی) اور **Latching alarm audio** (دائرہ کار میں ان پڑھے الارمز کی تصدیق ہونے تک مسلسل بجنا) بھی فعال کر سکتے ہیں۔
   - **عالمی فعال الارم بینر (Global Active Alarm Banner)**: جب دائرہ کار میں کوئی بھی لین ایسا مکمل گاما یا نیوٹران الارم ریکارڈ کرتی ہے جسے EML (`Code 9999`) یا طویل عبور (`Code 9998`) کے ذریعے کم درج نہ کیا گیا ہو، تو ہر OSCAR Viewer صفحے پر ایک عارضی نمایاں بینر ظاہر ہوتا ہے (اور فکسڈ لین الارم آڈیو بجتی ہے)۔ بیک وقت الارمز نیوٹران-اول ترتیب میں الگ کلک ایبل `<Lane> · <Type>` پِلز کے طور پر نظر آتے ہیں: کسی پِل پر کلک کرنے سے براہِ راست `/event-details` کھلتا ہے اور صرف وہی پِل ہٹتی ہے، ہوور یا فوکس پر 30 سیکنڈ کا ٹائمر رک جاتا ہے، پانچ سے زیادہ پِلز کی صورت میں اوور فلو `/event-log` سے جڑتا ہے، اور آپریٹرز انفرادی پِل برخاست کر سکتے ہیں، سب برخاست کر سکتے ہیں یا **Settings** (**گیئر آئیکن**) میں ڈیسک ٹاپ اطلاعات اور الارم والیوم کے ساتھ **Alarm banner** بند کر سکتے ہیں۔
6. پیش منظر میں، CPS/NSIGMA چارٹ ٹیبز، انٹرایکٹو 5-فریم محفوظ شدہ میڈیا JPEG فلم اسٹرپ (`FIRST`، `QUARTER`، `MIDDLE`، `THREE_QUARTERS`، `LAST`)، اور ہر دستیاب ریکارڈ شدہ کیمرہ آئٹم کا جائزہ لیں۔ تیر (arrow) کنٹرولز میڈیا آئٹمز کے درمیان منتقل ہوتے ہیں۔
7. مکمل Event Details صفحہ کھولنے کے لیے ایکسپینڈ (expand) ایکشن استعمال کریں۔ ٹیبل کی کسی قطار پر ڈبل کلک کرنے سے بھی Event Details کھل جاتا ہے۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#09، 12.9s): لائیو 50-لین ڈیش بورڈ کی نگرانی اور الارم قطاروں کا معائنہ</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/09-dashboard-monitoring-and-quick-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.2 ڈیش بورڈ پر فوری ایڈجوڈیکیشن

![ڈیش بورڈ الارم پیش منظر اور ایڈجوڈیکیشن](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/26-dashboard-adjudication.png)

ڈیش بورڈ فارم اس وقت استعمال کریں جب چارٹ/ویڈیو کافی ہو اور کسی شواہد اپ لوڈ یا `WebID` تجزیے کی ضرورت نہ ہو:

1. اگر معلوم ہو تو **Vehicle ID** درج کریں (ایسی لینز پر جہاں **Container / Plate OCR** فعال ہو، OSCAR خودکار طور پر ISO 6346 چیک سم-درست کنٹینر کوڈز یا `>= 85%` اعتماد والی لائسنس پلیٹس پُر کر دیتا ہے جب تک آپ نے فیلڈ میں ترمیم نہ کی ہو، اور کراپ پیش منظر کے ساتھ کلک کے قابل تجویزی چپس دکھاتا ہے)۔
2. سیکشن 8.5 میں دی گئی گروپ شدہ فہرست سے ایک **Adjudicate** کوڈ منتخب کریں۔
3. **Secondary Inspection** کو **None**، **Requested**، یا **Completed** پر سیٹ کریں۔
4. فیصلے کی تائید میں **Notes** شامل کریں۔
5. **Submit** منتخب کریں۔ ایک کامیابی کی اطلاع آکیوپینسی کی شناخت کرتی ہے، اور ایڈجوڈیکیٹ شدہ الارم ڈیش بورڈ الارم قطار سے نکل جاتا ہے۔ جمع کرائے بغیر مقامی فارم صاف کرنے کے لیے **Reset** منتخب کریں۔

جمع کرانے سے ایک ایڈجوڈیکیشن ریکارڈ بنتا ہے؛ یہ اصل ڈیٹیکٹر آبزرویشن کو تبدیل نہیں کرتا۔ کوئی عارضی (placeholder) کوڈ جمع نہ کرائیں۔ اگر شواہد، آئسوٹوپ انتخاب، QR کیپچر، `WebID` پراسیسنگ، یا سابقہ فیصلوں کا جائزہ درکار ہو تو اس کے بجائے Event Details کھولیں۔

### 8.3 ایونٹس صفحہ (Events)

![ایونٹس کی فہرست](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/27-event-list.png)

**Events** صفحہ (`/event-log`، ویور نیویگیشن میں **انتباہی مثلث (`!`) آئیکن** سے نشان زد) کنفیگر شدہ مقامی اور فیڈریٹڈ نوڈز کی تاریخی فہرست ہے۔ اس میں تمام آکیوپینسیز شامل ہوتی ہیں، نہ کہ صرف فعال غیر ایڈجوڈیکیٹڈ الارمز۔ ہر قطار میں لین اور بنیادی نوڈ، آکیوپینسی ID، آغاز/اختتام کا وقت، زیادہ سے زیادہ گیما اور نیوٹران کاؤنٹ ریٹس، الارم اسٹیٹس، اور آیا کوئی ایڈجوڈیکیشن موجود ہے، دکھایا جاتا ہے۔

- مقامی اور فیڈریٹڈ نوڈز پر آپریٹر ایڈجوڈیکیشنز اور OCR ریڈز دونوں میں نارملائزڈ ISO 6346 کنٹینر کوڈز اور لائسنس پلیٹس تلاش کرنے کے لیے **Vehicle ID** سرچ بار (`Equals`، `Contains`، یا `Starts With`) استعمال کریں (حروف کے چھوٹے بڑے ہونے، خالی جگہوں، اور ہائفنز کو نظر انداز کرتے ہوئے)، پھر **Compare Passes (`N`)** منتخب کریں تاکہ شانہ بشانہ تجزیے، منسلک ایڈجوڈیکیشن، اور 1-کلک `VEHICLE_INCIDENT` ایکسپورٹ کے لیے **Vehicle Pass Comparison** کھل سکے۔
- فعال ٹائم ونڈو (`15m`، `1h`، `24h`، یا `15d`) میں زمرے یا عین مشترکہ وقوع (co-occurrence) کے لحاظ سے آکیوپینسیز کا معائنہ اور فلٹر کرنے کے لیے **Alarm Category Co-Occurrence (UpSet)** (`Show`) کو پھیلائیں۔ ڈیٹا والے مرکزی زمرے (`Unknown`، `SNM`، `NORM`، `Medical`، `Industrial`، `Gamma`، `Neutron`) صفر گنتی والے زمروں سے **پہلے** (`count > 0`) ظاہر ہوتے ہیں؛ فلٹر کرنے کے لیے کسی بھی ڈیٹا والے زمرے کے چپ یا **Combinations** بار پر کلک کریں۔ اوپری 18 کالموں سے آگے کے نایاب `SNM` تقاطعات ایک کلک کے قابل قرمزی **`Other SNM`** کالم میں یکجا ہو جاتے ہیں تاکہ عمودی SNM بارز ہمیشہ بائیں جانب عین `SNM` کل کے برابر رہیں۔
- Event Details، PDF، یا الارم ٹرانسفر سے پائیدار ایونٹ شناخت کار پیسٹ کرنے کے لیے **Find event by UUID** استعمال کریں۔ OSCAR فلٹر چین کے بجائے براہِ راست درست آبزرویشن تلاش کر کے اس ایونٹ کو کھول دیتا ہے۔ یہ شناخت کار OSCAR کی عوامی انکوڈڈ آبزرویشن ID ہے؛ آپریٹرز کے لیے اسے Event UUID کا لیبل دیا گیا ہے لیکن اس میں RFC-4122 UUID پنکچویشن ہونا لازمی نہیں۔
- **Columns** اختیاری کالم دکھاتا/چھپاتا ہے؛ **Filters** سرور-سائیڈ فلٹرز کھولتا ہے؛ **Saved Queries** براؤزر میں دوبارہ قابلِ استعمال فلٹر یا Vehicle ID کوئریز بک مارک کرتا ہے؛ **Reset Query** فعال کوئری صاف کرتا ہے؛ **Density** قطاروں کا فاصلہ تبدیل کرتا ہے۔ فلٹرز، گنتی، صفحات، اور بلک انتخاب صرف فی الحال نظر آنے والے صفحے پر نہیں بلکہ مکمل مطابقت رکھنے والے سرور-سائیڈ رزلٹ سیٹ پر لاگو ہوتے ہیں۔
- **All conditions (AND)** یا **Any condition (OR)** کے ساتھ فلٹر گروپس بنائیں، اور جب کسی ورک فلو میں دونوں درکار ہوں تو گروپس کو نیسٹ کریں۔ 20 اصولوں اور تین گروپ سطحوں تک کی سہولت موجود ہے۔ نوڈ اور لین شرائط یہ طے کرتی ہیں کہ کن اسٹریمز سے کوئری کی جائے؛ آکیوپینسی ID، وقت، گیما/نیوٹران کی زیادہ سے زیادہ قدریں، الارم اسٹیٹس، ایڈجوڈیکیشن حالت، اور ایڈجوڈیکیشن کوڈ کی شرائط ہر متعلقہ لین کے لیے سرور کو بھیجی جاتی ہیں۔ فلٹر لاگو کرنے پر آپ صفحہ 1 پر واپس آ جاتے ہیں۔
- ہر فیلڈ کے لیے فراہم کردہ آپریٹرز استعمال کریں: اوقات before، after، اور between کو سپورٹ کرتے ہیں؛ عددی قدریں inclusive limits، between، اور exact match کو؛ اسٹیٹس None، Gamma، Neutron، یا Gamma & Neutron کو؛ اور ایڈجوڈیکیشن Yes، No، **EML Non-Threat**، اور empty/not empty کو سپورٹ کرتی ہے۔ **Adjudication Code** بلٹ اِن کوڈز `1–11`، خودکار **Code 9998: Extended Occupancy Gamma Alarm**، خودکار **Code 9999: EML Non-Threat**، اور کنفیگر شدہ **Custom Disposition Codes** پر equals، does not equal، is any of، is empty، اور is not empty کو سپورٹ کرتا ہے۔
- انفرادی غیر ایڈجوڈیکیٹڈ الارمز پر نشان لگائیں، یا موجودہ لوڈ وقت پر مکمل اہل رزلٹ سیٹ (بشمول دیگر صفحات) کو منجمد کرنے کے لیے **Select all filtered alarms** منتخب کریں۔ اس کے بعد آپ انفرادی قطاریں غیر منتخب کر سکتے ہیں۔ بلک ایڈجوڈیکیشن منتخب کردہ سیٹ پر ایک کوڈ، سیکنڈری انسپیکشن اسٹیٹ، اختیاری گاڑی ID، اور نوٹس لاگو کرتی ہے؛ یہ بیک وقت زیادہ سے زیادہ چھ ایونٹس پراسیس کرتی ہے۔ یہ شواہد یا آئسوٹوپ انتخاب منسلک نہیں کرتی؛ جب وہ درکار ہوں تو Event Details استعمال کریں۔
- جمع کرانے سے پہلے تعداد اور انتباہ کا جائزہ لیں۔ کامیاب ایونٹس الارم قطار سے نکل جاتے ہیں یا ایڈجوڈیکیٹ شدہ نظر آتے ہیں۔ ناکام ایونٹس نمایاں اور منتخب رہتے ہیں، اور **Retry failed** صرف ان ناکامیوں کی دوبارہ کوشش کرتا ہے۔ اگر OSCAR مکمل فلٹر شدہ نتیجے کی گنتی نہ کر سکے تو یہ جزوی سیٹ کو خاموشی سے ایڈجوڈیکیٹ کرنے کے بجائے کچھ بھی منتخب نہیں کرتا۔
- **بلک ایڈجوڈیکیشن حفاظتی حدود اور کثیر-کارکن ماخذ (Bulk-adjudication guardrails & multi-actor provenance):** ہر ایڈجوڈیکیشن ڈیٹیکٹر ریکارڈ اسکیما کو بدلے بغیر جمع کرانے کا طریقہ (`EVENT_DETAILS`، `QUICK_VIEW`، یا `BULK_UI`)، بیچ شناخت کار اور حجم، اور آپریٹر کے ٹھہرنے کا وقت (dwell time) ریکارڈ کرتی ہے۔ OSCAR ابتدائی ٹرائیج کو بعد کی ری-ایڈجوڈیکیشنز اور سپروائزر جائزوں سے الگ ٹریک کرتا ہے، اور Operator Assessment کے اندر زیادہ بلک تناسب، تیز ٹائم اسٹیمپ برسٹس، یا بلک نیوٹران کلیئرنس کی نشان دہی کرتا ہے۔
- نتائج تازہ ترین-اوّل ترتیب میں ہوتے ہیں اور فی صفحہ 15 دکھائے جاتے ہیں۔ فٹر صفحات کے درمیان آگے پیچھے جاتا ہے۔ گنتی ہر کنفیگر شدہ نوڈ سے فی الحال قابلِ رسائی آکیوپینسی اسٹریمز کا احاطہ کرتی ہے۔
- پیش منظر کے لیے کسی قطار کو منتخب کریں۔ Event Details کھولنے کے لیے اس پر ڈبل کلک کریں، یا قطار کا **Details** ایکشن منتخب کریں۔
- اگر کوئی فیڈریٹڈ نوڈ یا لین غیر دستیاب ہو تو اس کی قطاریں/گنتی نامکمل ہو سکتی ہیں؛ صفر کو واقعات کی عدم موجودگی سمجھنے کے بجائے نوڈ کنیکٹیویٹی درست کریں اور ریفریش کریں۔

![UpSet الارم کیٹیگری کو-اَکرنس مع ڈیٹا-اوّل زمرہ فلٹرز اور Other SNM رول اپ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/40-upset-category-filters-and-other-snm.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#12، 27.0s): UpSet زمروں، Vehicle ID، ایڈجوڈیکیشن کوڈ اور Event UUID کے ذریعے ایونٹ لاگ فلٹر کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/12-event-log-filtering-and-adjudication-codes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/12-event-log-filtering-and-adjudication-codes.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/12-event-log-filtering-and-adjudication-codes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/12-event-log-filtering-and-adjudication-codes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/12-event-log-filtering-and-adjudication-codes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.4 ایونٹ کی تفصیلات (Event Details)

![ایونٹ تفصیلات کا خلاصہ، چارٹس، اور ویڈیو](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/28-event-details-summary.png)

اس صفحے میں درج ذیل شامل ہو سکتا ہے:

- Event UUID مع لین، آکیوپینسی، وقت، الارم اسٹیٹس، رفتار، اور دیگر کیپچر شدہ فیلڈز؛
- گیما، تھریش ہولڈ، نیوٹران، اور معاونت یافتہ `RS350` چارٹس، بشمول **Show Individual Detectors** (جو غیر مجموعی گیما ڈیٹیکٹرز `G1`–`G4+` کو ایک ملٹی لائن چارٹ پر اور غیر مجموعی نیوٹران ڈیٹیکٹرز `N1`–`N4+` کو دوسرے چارٹ پر یکجا کرتا ہے، اور اس میں ایک مستقل **Separate Plots (Accessibility)** ٹوگل موجود ہے جو کلر-بلائنڈ سہولت کے لیے ہر ڈیٹیکٹر کو اس کے اپنے الگ چارٹ میں تقسیم کر دیتا ہے)؛
- ایونٹ ونڈو کے لیے 5-فریم محفوظ شدہ میڈیا JPEG فلم اسٹرپ (`FIRST`، `QUARTER`، `MIDDLE`، `THREE_QUARTERS`، `LAST`) اور ریکارڈ شدہ ویڈیو؛
- آکیوپینسی ونڈو کے لیے **Daily File Output** پیغامات (آج کے فعال جرنل اور مکمل شدہ دنوں کی شائع شدہ CSV فائلوں دونوں سے بلاتعطل فراہم کردہ، بشمول آدھی رات کو عبور کرنے والی ونڈوز)، **EML Automated Analysis** میٹا ڈیٹا (جب EML نے جائزہ لیا ہو)، **WebID Analysis Results**، اور مکمل اپینڈ-اونلی **Logged Adjudications** ہسٹری؛
- اپ لوڈ کردہ شواہد اور اسپیکٹروسکوپک QR شواہد؛
- اختیاری `WebID` تجزیہ اور دستی آئسوٹوپ انتخاب؛
- وہیکل ID، نوٹس، سیکنڈری انسپیکشن اسٹیٹس، اور ایڈجوڈیکیشن کوڈ؛ اور
- رینڈر شدہ ایونٹ رپورٹ کے لیے **Export as PDF**۔

جب کسی دوسرے آپریٹر کو یہی ایونٹ تلاش کرنا ہو تو **Copy UUID** استعمال کریں۔ **Copy direct link** ایک نوڈ-کوالیفائیڈ URL تیار کرتا ہے جو Events فلٹرز کو دوبارہ چلائے بغیر ایونٹ کھول دیتا ہے؛ فعال آپریشنل ویو کلید برقرار رہتی ہے۔ براہِ راست لنک صرف اسی وقت کامیاب ہوتا ہے جب سورس آبزرویشن محفوظ ہو، کنفیگر شدہ نوڈ قابلِ رسائی ہو، اور موجودہ آپریشنل ویو اس لین کی اجازت دیتا ہو۔ جب شناخت کار کسی غیر-آکیوپینسی اسٹریم یا فعال ویو سے باہر کی لین سے تعلق رکھتا ہو تو OSCAR fail-closed ہو جاتا ہے۔

اپنی کوئری دوبارہ بنائے بغیر اصل فہرست پر واپس جانے کے لیے **Back** (یا فلٹر شدہ Events کوئری سے کھولنے پر **Back to Filtered Events** / **All Events**) استعمال کریں۔ جب دونوں معاونت یافتہ ہوں تو **CPS** اور **NSIGMA** گیما چارٹ کی پیشکش منتخب کرتے ہیں۔ ویڈیو تیر (arrows) کیمرہ ریکارڈنگز کے درمیان منتقل ہوتے ہیں۔ **Export as PDF** فی الحال رینڈر شدہ Event Details صفحے کے لیے براؤزر پرنٹ ڈائیلاگ کھولتا ہے؛ محفوظ کرنے کے لیے براؤزر کا PDF ہدف منتخب کریں۔ نظر آنے والا Event UUID اس PDF میں شامل ہوتا ہے۔ کسی ابھی موصول ہونے والے لائیو ایونٹ کے لیے، جب تک OSCAR محفوظ شدہ Event UUID حل کر رہا ہو، PDF اور QR ایکسپورٹ غیر دستیاب رہتے ہیں؛ اگر خودکار حل ناکام ہو تو **Retry** منتخب کریں یا **Events** سے ایونٹ دوبارہ کھولیں۔ یہ سیکشن 10 میں بیان کردہ سرور سے تیار ہونے والی رپورٹس سے الگ ہے۔

دستیاب ڈیٹا ڈیٹیکٹر کی قسم، کیمرے کی صحت، ریٹینشن، ایونٹ کی عمر، صارف کی اجازتوں، اور `WebID` کنیکٹیویٹی پر منحصر ہوتا ہے۔ کسی پینل کا نہ ہونا اس بات کا ثبوت نہیں کہ ایونٹ میں ڈیٹا موجود نہیں تھا؛ لین، اسٹریم، کیمرہ، اور ریٹینشن اسٹیٹس کی تصدیق کریں۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#13، 40.5s): محفوظ شدہ 5-فریم میڈیا، ڈیلی فائل آؤٹ پٹ کا جائزہ اور ایڈجوڈیکیشن</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/13-event-details-adjudication-and-daily-file.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/13-event-details-adjudication-and-daily-file.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/13-event-details-adjudication-and-daily-file.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/13-event-details-adjudication-and-daily-file.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/13-event-details-adjudication-and-daily-file.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.5 مکمل ایڈجوڈیکیشن اور شواہد کا طریقہ کار

![ایونٹ تفصیلات شواہد اور ایڈجوڈیکیشن](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/29-event-details-adjudication.png)

Event Details کے نچلے نصف حصے میں تین مربوط حصے ہوتے ہیں:

- **WebID Analysis Results** میں ٹائم اسٹیمپ، آئسوٹوپ کا نام/قسم، اعتماد اور اعتماد کا متن، کاؤنٹ ریٹ، آئسوٹوپ متن/گنتی، انتباہات کی گنتی/متن، کائی-اسکوائر (`chi square`)، ڈیٹیکٹر رسپانس فنکشن (`DRF`)، خرابی کا پیغام، اور تخمینی خوراک (dose) درج ہوتی ہے۔ طویل متن کے لیے **Read more** موجود ہوتا ہے۔
- **Logged Adjudications** میں آکیوپینسی، ٹائم اسٹیمپ، صارف، کوڈ، فیڈبیک، آئسوٹوپس، شواہد کے راستے (evidence paths)، سیکنڈری انسپیکشن حالت، اور وہیکل ID درج ہوتی ہے۔ نوڈ قابلِ رسائی ہونے پر شواہد کے راستے محفوظ آبجیکٹ کھول دیتے ہیں۔
- **Evidence Collection** اور **Adjudication Form** ایک نیا فیصلہ تخلیق کرتے ہیں۔ بعد کی جمع آوری ایک اور لاگ شدہ ریکارڈ شامل کرتی ہے؛ یہ خاموشی سے سابقہ ریکارڈ کو تبدیل نہیں کرتی۔

#### شواہد کا اجتماع (Evidence Collection)

1. ایک یا زیادہ فائلیں شامل کرنے کے لیے **Upload Files** منتخب کریں۔ OSCAR یہاں براؤزر فائل-ٹائپ فلٹر عائد نہیں کرتا؛ سائٹ پالیسی پر عمل کریں اور کبھی غیر متعلقہ یا غیر قابلِ اعتماد مواد اپ لوڈ نہ کریں۔
2. جس اسپیکٹرم کا تجزیہ کرنا ہو اس کے لیے **WebID** فعال کریں، Sandia Full Spectrum سروس کی فراہم کردہ DRF منتخب کریں، **Foreground** یا **Background** چنیں، اور—صرف Foreground کے لیے—اختیاری طور پر **Synthesize Background** فعال کریں۔ جب دونوں فراہم کیے جائیں تو Foreground/Background جوڑا ایک ساتھ جمع کرایا جاتا ہے۔
3. ڈیوائس کیمرے کے ذریعے اسپیکٹروسکوپک متن کیپچر کرنے کے لیے **QR Scanner** منتخب کریں۔ کیمرے کی اجازت دیں، ایک یا زیادہ کوڈز اسکین کریں، کیپچرز کا جائزہ لیں/حذف کریں، وہی `WebID`/DRF/اسپیکٹرم اختیارات کنفیگر کریں، پھر **Done** منتخب کریں۔ جمع کرانے پر QR کیپچرز متنی شواہد کی فائلیں بن جاتے ہیں۔
4. حتمی ایڈجوڈیکیشن سے پہلے کنفیگر شدہ اور تاحال غیر اپ لوڈ شدہ `WebID` شواہد (`.n42`، `.spe`، `.spc`، یا `.xml`) کو پراسیس کرنے کے لیے **Upload to WebID** منتخب کریں۔ جب کوئی اہل چیز منتخب نہ ہو تو یہ بٹن غیر فعال رہتا ہے۔ کنفیگر شدہ بکٹ اینڈپوائنٹ تک نیٹ ورک رسائی درکار ہوتی ہے؛ اگر ریموٹ Sandia Full Spectrum سروس غیر قابلِ رسائی یا آف لائن ہو تو OSCAR خودکار طور پر مقامی فوٹو پیک نیوکلائیڈ شناخت پر منتقل ہو جاتا ہے۔
5. واپس آنے والی قطاروں کا جائزہ لیں۔ فارم میں **WebID Evidence** ایک یا زیادہ نتائج منتخب کر سکتا ہے؛ **Use Selected Result** ان کے آئسوٹوپ نتائج لاگو کر دیتا ہے۔ حتمی فیصلے کی ذمہ داری آپریٹر ہی پر عائد ہوتی ہے۔

جمع کرانے سے پہلے کسی آئٹم کو حذف کرنے سے وہ صرف زیرِ التوا فارم سے ہٹتا ہے۔ اپ لوڈ کے بعد ریکارڈ شدہ شواہد کا راستہ اور سائٹ کا شواہد-ریٹینشن طریقہ کار استعمال کریں؛ یہ فرض نہ کریں کہ براؤزر سے ہٹانے پر سرور کے شواہد حذف ہو جاتے ہیں۔

#### ایڈجوڈیکیشن فارم (Adjudication Form)

1. اگر معلوم ہو تو **Vehicle ID** درج کریں۔
2. عین ایک ایڈجوڈیکیشن کوڈ منتخب کریں۔ صفر یا زیادہ **Isotopes** منتخب کریں؛ **Unknown** نامزد آئسوٹوپس کے ساتھ بیک وقت منتخب نہیں ہو سکتا۔ دستیاب نامزد اختیارات یہ ہیں: Neptunium، Plutonium، Uranium-233/235/238، Americium، Barium، Bismuth، Californium، Cesium-134/137، Cobalt-57/60، Europium-152، Iridium، Manganese، Selenium، Sodium، Strontium، Fluorine، Gallium، Iodine-123/131، Indium، Palladium، Technetium، Xenon، Potassium، Radium، اور Thorium۔
3. **Notes** شامل کریں اور سیکنڈری انسپیکشن منتخب کریں: **None**، **Requested**، یا **Completed** (جب کوئی اسپیکٹروسکوپک `.n42`، `.spe`، `.spc`، یا `.xml` فائل یا QR کیپچر منسلک ہو تو یہ خودکار طور پر **Completed** پر منتخب ہو جاتا ہے، جب تک آپ اسے دستی طور پر تبدیل نہ کریں؛ مکمل شدہ اسپیکٹروسکوپک جمع آوریاں اسپیکٹروسکوپک سیکنڈریز میں شمار ہوتی ہیں)۔
4. **Submit** منتخب کریں۔ تصدیقی ڈائیلاگ کا جائزہ لیں، بشمول کوڈ/گروپ، گاڑی، آئسوٹوپس، نوٹس، معائنے کی حالت، اپ لوڈ کردہ فائلیں، اور QR ریکارڈز۔ بھیجنے کے لیے **Confirm and Submit** منتخب کریں، یا فارم درست کرنے کے لیے واپس جائیں۔
5. کامیابی کے پیغام اور نئی **Logged Adjudications** قطار کی تصدیق کریں۔ اگر جمع کرانا ناکام ہو جائے تو فارم محفوظ رکھیں، تصدیق کریں کہ لین کا ایڈجوڈیکیشن کنٹرول اسٹریم اور نوڈ قابلِ رسائی ہیں، اور سبب حل کرنے کے بعد ہی دوبارہ کوشش کریں۔

**ملٹی-پاس Vehicle ID تلاش، موازنہ، اور منسلک ایڈجوڈیکیشن:** جب کوئی گاڑی کسی گراس-کاؤنٹنگ RPM سے دوبارہ گزرے یا کسی پرائمری `Rapiscan`/`Aspect` لین سے سیکنڈری اسپیکٹروسکوپک `RS350` لین کی طرف بڑھے—اسی نوڈ پر یا فیڈریٹڈ نوڈز کے درمیان—تو **Vehicle Pass Comparison** استعمال کریں۔ اسے **Events** پر **Vehicle ID** سرچ بار سے (جو حروف کی کیس، خالی جگہوں، یا ہائفنز سے قطع نظر آپریٹر اندراجات اور OCR ریڈز سے مطابقت رکھتا ہے) یا **Event Details** میں **Related Vehicle Passes** بینر سے کھولیں:

- **ملٹی-پاس کو-اَکرنس (UpSet) چارٹ:** تمام الارم کرنے والی گزرگاہوں میں الارم اور ماخذ-زمرے کے تقاطعات کا خلاصہ دکھاتا ہے؛ پاس فہرست فلٹر کرنے کے لیے کسی بھی سب سیٹ پر کلک کریں۔
- **زمانی پاس ہم آہنگی (Chronological Pass Alignment):** گزرنے والے وقت کے فرق، پیک گیما/نیوٹران کاؤنٹس، EML اور `RS350`/`WebID` آئسوٹوپ نتائج، محفوظ شدہ کلیدی فریمز اور OCR کراپس، اور آن-ڈیمانڈ اوورلے شدہ ریڈی ایشن پروفائل ٹریسز کا موازنہ کرتا ہے۔
- **منسلک ایڈجوڈیکیشن اور انسیڈنٹ ایکسپورٹ:** متعدد کھلے الارمز کو ایک ساتھ ایڈجوڈیکیٹ کریں (اسپیکٹروسکوپک طور پر تصدیق شدہ آئسوٹوپس کے 1-کلک اطلاق کے ساتھ) اور ایک یکجا **Vehicle Incident Report (`VEHICLE_INCIDENT`)** ایکسپورٹ کریں۔

![ملٹی-پاس گاڑی موازنہ، ریڈی ایشن پروفائل اوورلے، اور منسلک ایڈجوڈیکیشن](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/35-vehicle-pass-comparison.png)

#### ایڈجوڈیکیشن کوڈز

| گروپ | کوڈز |
| --- | --- |
| Real Alarm | 1 Contraband Found؛ 2 Other |
| Innocent Alarm | 3 Medical Isotope Found؛ 4 NORM Found؛ 5 Declared Shipment of Radioactive Material |
| False Alarm | 6 Physical Inspection Negative؛ 7 RIID/ASP Indicates Background Only؛ 8 Other |
| Test/Maintenance | 9 Authorized Test, Maintenance, or Training Activity |
| Tamper/Fault | 10 Unauthorized Activity |
| Other | 11 Other |
| Automated | 9998 Extended Occupancy Gamma Alarm (سسٹم کی جانب سے خودکار تیار کردہ جب کوئی آکیوپینسی لین کے طویل آکیوپینسی تھریش ہولڈ تک پہنچے یا تجاوز کرے اور صرف گیما الارم بغیر نیوٹران الارم کے مکمل ہو)؛ 9999 EML Non-Threat (سسٹم کی جانب سے خودکار تیار کردہ جب EML کسی الارم کو غیر خطرناک قرار دے؛ **Event Details** میں release/investigate امکانات، ماڈل/کولیمیشن میٹا ڈیٹا، اور سورس بریک ڈاؤن شامل ہوتا ہے) |

کوڈ کے انتخاب کے لیے سہولت نہیں بلکہ سائٹ کے مقررہ طریقہ کار پر عمل کریں۔

### 8.6 ایئر گیپڈ ماحول میں QR کوڈ کے ذریعے الارم منتقل کریں

OSCAR کسی انٹرنیٹ سروس سے رابطہ کیے بغیر ایک مختصر الارم خلاصہ ایک واحد QR کوڈ میں پیک کر سکتا ہے۔ اس ایکسپورٹ میں سورس نوڈ اور لین، Event UUID اور انسانی مطالعے کے قابل آکیوپینسی ID، ایونٹ کے اوقات، اسٹیٹس اور زیادہ سے زیادہ قدریں، موجود ہونے پر مختصر ایڈجوڈیکیشن میٹا ڈیٹا، اور ڈاؤن سیمپلڈ گیما، نیوٹران، اور تھریش ہولڈ چارٹ ڈیٹا شامل ہوتا ہے۔ اس میں ویڈیو، شواہد کی فائلیں، اسپیکٹرا، یا ہر اصل چارٹ سیمپل شامل **نہیں** ہوتا۔ نئے ایکسپورٹس کے لیے حل شدہ Event UUID درکار ہوتا ہے؛ اس کے بغیر امپورٹ کیے گئے پرانے ورژن-1 پیکجز بدستور قابلِ مطالعہ رہتے ہیں اور اسی مناسبت سے لیبل کیے جاتے ہیں۔

ایکسپورٹ کرنے کے لیے:

1. ڈیش بورڈ پر الارم پیش منظر یا **Event Details** کھولیں اور **Export alarm QR** منتخب کریں۔
2. انتظار کریں جب تک OSCAR ایونٹ-ونڈو مشاہدات پڑھتا ہے۔ ڈائیلاگ ایکسپورٹ شدہ/اصل گیما اور نیوٹران پوائنٹس کی تعداد بتاتا ہے۔
3. وصول کنندہ آلے سے دکھایا گیا کوڈ اسکین کروائیں، پرنٹ ایبل PNG منتقل کرنے کے لیے **Download QR image** منتخب کریں، اسی پیکج کو `.oscar-alarm.json` کے طور پر محفوظ کرنے کے لیے **Download alarm file** منتخب کریں، یا **Share alarm** منتخب کریں۔ اگر براؤزر فائلیں شیئر نہ کر سکے تو OSCAR اس کے بجائے فائل ڈاؤن لوڈ کر دیتا ہے۔

سیمپلر باقی پوائنٹس کو کم کرنے سے پہلے دونوں سرے، عالمی کم از کم/زیادہ سے زیادہ قدریں، تھریش ہولڈ کراسنگ کے دونوں اطراف کے گیما پوائنٹس، اور مقامی بکٹ کے کم از کم/زیادہ سے زیادہ پوائنٹس محفوظ رکھتا ہے۔ قدریں تین اعشاری درجوں تک راؤنڈ کی جاتی ہیں۔ پیکج مکمل سورس سیریز کا SHA-256 ڈائجسٹ ریکارڈ کرتا ہے تاکہ بعد میں مکمل ڈیٹا رکھنے والا سسٹم ان کا موازنہ کر سکے، تاہم حذف شدہ سیمپلز کو QR کوڈ سے دوبارہ تشکیل نہیں دیا جا سکتا۔

وصول کرنے کے لیے:

1. ویور نیویگیشن سے **Alarm Transfer** (`/alarm-transfer`، **QR-اسکینر آئیکن** سے نشان زد) کھولیں۔
2. **Start camera scan**، **Scan QR image**، **Import alarm file** استعمال کریں، یا `OSCAR-ALARM:1:` ٹرانسپورٹ متن پیسٹ کریں۔ کیمرہ اسکیننگ کے لیے براؤزر اجازت اور محفوظ HTTPS ماحول درکار ہوتا ہے؛ جب کیمرے تک رسائی ممنوع ہو تو تصویر/فائل امپورٹ دستیاب رہتا ہے۔
3. OSCAR پیکج کو ڈی کمپریس کرتا ہے، حجم اور چارٹ-ڈیٹا حدود لاگو کرتا ہے، اس کے SHA-256 ٹرانسفر ڈائجسٹ کی تصدیق کرتا ہے، اور ڈاؤن سیمپلڈ چارٹس دوبارہ بناتا ہے۔
4. نوڈ، لین، Event UUID، آکیوپینسی، اوقات، اسٹیٹس، اور چارٹس کی تصدیق کریں، پھر اگر مجاز ہوں تو موصول شدہ الارم فائل ڈاؤن لوڈ یا شیئر کریں۔ UUID اصل ایونٹ کو صرف اسی OSCAR سسٹم پر تلاش کر سکتا ہے جو اب بھی اس سورس آبزرویشن کو محفوظ رکھتا اور مجاز قرار دیتا ہو؛ پیکج امپورٹ کرنے سے سرور پر کوئی نیا ایونٹ نہیں بنتا۔

> **سیکیورٹی حد (Security boundary)۔** یہ پیکج کمپریسڈ اور سالمیت کی جانچ شدہ (integrity-checked) ہوتا ہے، لیکن یہ نہ تو انکرپٹڈ ہوتا ہے اور نہ ہی ڈیجیٹل طور پر دستخط شدہ۔ ڈائجسٹ خرابی کا پتا لگاتا ہے؛ یہ بھیجنے والے کی شناخت نہیں کرتا کیونکہ جو شخص مواد تبدیل کرے وہ نیا ڈائجسٹ بھی حساب کر سکتا ہے۔ امپورٹ شدہ ڈیٹا کو ایک پورٹیبل پیش منظر سمجھیں، آپریشنل استعمال سے پہلے آزادانہ طور پر اس کے ماخذ کی تصدیق کریں، اور اسے صرف سائٹ پالیسی کے منظور شدہ میڈیا اور آلات کے ذریعے منتقل کریں۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#14، 25.2s): الارم QR ایکسپورٹ کریں اور ایئر گیپڈ ٹرانسفر پر آف لائن تصدیق کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/14-airgapped-alarm-qr-transfer.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/14-airgapped-alarm-qr-transfer.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/14-airgapped-alarm-qr-transfer.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/14-airgapped-alarm-qr-transfer.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/14-airgapped-alarm-qr-transfer.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.7 صحت کی صورتحال (Status of Health) کی نگرانی کریں

ویور نیویگیشن میں **ہارٹ-پلس مانیٹر آئیکن** کے ذریعے **Status of Health** (`/health`) کھولیں (یا اسکرین پر اسے نمایاں کرنے کے لیے **Guided Walkthrough** یا **Operator Help (`?`)** کے اندر **Highlight Icon** استعمال کریں)۔ یہ صفحہ موجودہ دائرہ کار میں نظر آنے والی ہر لین کے لیے ایک قطار دکھاتا ہے؛ `/health?view=<key>` اسے تفویض کردہ آپریشنل ویو تک محدود کرتا ہے، اور جن لینز پر WebRelay فعال ہو وہاں **Lights & Sound** ایکشن (**میگافون اسپیکر آئیکن**) بھی ظاہر ہوتا ہے۔

- **Connections** ہر RPM اور ہر کنفیگر شدہ کیمرے کو **Online**، **Offline**، یا **Waiting** کے طور پر رپورٹ کرتا ہے۔ Waiting کا مطلب ہے کہ کوئی قابلِ استعمال موجودہ کنکشن قدر موصول نہیں ہوئی اور اسے صحت مند شمار نہیں کیا جاتا۔
- **Fault status** گیما ہائی، گیما لو، نیوٹران ہائی، ٹیمپر، اور طویل آکیوپینسی کو **Fault**، **Clear**، یا **Unknown** کے طور پر رپورٹ کرتا ہے۔ غائب یا ناکام ٹیلی میٹری Unknown رہتی ہے اور کبھی صحت مند شمار نہیں کی جاتی اور نہ Clear دکھائی جاتی ہے۔
- **Current occupancy** `Rapiscan`، `Aspect`، اور `RS350` RPMs میں یکساں اور مستحکم گزرا ہوا وقت دکھانے کے لیے Lane System کا مستند `occupancyStatus` اسٹریم استعمال کرتا ہے۔
- **Last update** اس قطار کے لیے تازہ ترین کنکشن یا خرابی اپ ڈیٹ کا براؤزر-مقامی وقت ہوتا ہے۔
- **گیٹ وے TLS سرٹیفکیٹ بینر** `/health` کے اوپر (`GET /sensorhub/oscar/diagnostics/tls-status` کے ذریعے) صرف اس وقت خودکار ظاہر ہوتا ہے جب فعال HTTPS گیٹ وے سرٹیفکیٹ کی میعاد ختم ہونے میں `30 days` باقی ہوں (انتباہ)، `7 days` باقی ہوں (نازک)، یا میعاد ختم ہو چکی ہو، اور ایڈمنسٹریٹرز کو `sudo bash oscar.sh refresh-tls` (Ubuntu) یا `.\oscar.bat refresh-tls` (Windows 11) کے ذریعے اس کی تجدید کی ہدایت کرتا ہے۔

ہر لین Admin Console (`/admin/`) (**Lane Sensor System > General > Extended Occupancy Threshold (min)**) میں سرور-سائیڈ **Extended Occupancy Threshold (min)** (`extendedOccupancyThresholdMinutes`، `1` سے `1440` منٹ، ڈیفالٹ `1` منٹ) کنفیگر کرتی ہے۔ جب کوئی گاڑی کم از کم اس حد تک لین میں رکی رہے تو لین `occupancyStatus` پر `Fault - Extended Occupancy` شائع کرتی ہے، **Extended occupancy** اشارے کو فعال کرتی ہے، اور لین خالی ہونے تک قومی اعداد و شمار اور لین رپورٹس میں لین کی `Ext-Occ` خرابیوں کی گنتی بڑھاتی ہے۔ اگر وہ طویل آکیوپینسی **صرف گیما الارم** (`gammaAlarm = true` اور `neutronAlarm = false`) کے ساتھ مکمل ہو تو OSCAR اسے لائیو ڈیش بورڈ قطار سے روک کر خودکار طور پر **Code 9998: Extended Occupancy Gamma Alarm** (`username = "AUTO"`) کے طور پر ایڈجوڈیکیٹ کر دیتا ہے، جبکہ نیوٹران الارم والی کوئی بھی طویل آکیوپینسی فعال الارم رہتی ہے جس کے لیے آپریٹر ایڈجوڈیکیشن درکار ہوتی ہے۔ `/health` پر آپریٹرز **Extended occupancy threshold** میں 1 سے 1440 منٹ تک ایک براؤزر-مقامی قدر بھی درج کر سکتے ہیں تاکہ سرور مشاہدات، ایڈجوڈیکیشنز، یا رپورٹس کو تبدیل کیے بغیر اسی براؤزر میں گزری ہوئی آکیوپینسی کا فوری دوبارہ جائزہ لیا جا سکے۔

`Rapiscan` ٹیمپر پیغامات وقفے وقفے سے دوہرائے جانے والے اسنیپ شاٹ کے بجائے حالت کی تبدیلی (transitions) رپورٹ کرتے ہیں۔ [DOE/PNNL Rapiscan maintenance guide](https://d5.pnnl.gov/sites/default/files/2023-02/RPM_Maint_Guide_Drawings.pdf) بیان کرتا ہے کہ جب کوئی مانیٹر شدہ دروازہ یا پاور حالت ٹیمپر میں داخل ہو تو RPM ایک بار `TT` بھیجتا ہے اور حالت بحال ہونے پر ایک بار `TC` بھیجتا ہے۔ OSCAR پالیسی کے تحت، ہر نیا قائم ہونے والا `Rapiscan` کنکشن ڈیوائس پیغامات پراسیس کرنے سے پہلے ایک **Clear** ٹیمپر بیس لائن شائع کرتا ہے۔ بعد میں آنے والا `TT` اسے فوراً **Fault** میں بدل دیتا ہے، اور بعد کا `TC` اسے دوبارہ **Clear** بحال کر دیتا ہے۔ غائب یا ناقابلِ مطالعہ ٹیمپر ڈیٹاسٹریم **Unknown** رہتا ہے۔

اپ گریڈ کے بعد تصدیق کریں کہ ہر Lane System `occupancyStatus` شائع کرتا ہے اور ہر RPM اور FFmpeg کیمرہ کنکشن اسٹیٹس شائع کرتا ہے۔ کسی منظور شدہ ٹیسٹ کیمرے کو روکیں اور دوبارہ شروع کریں اور پہلے Offline اور پھر Online کی تصدیق کریں۔ تصدیق کریں کہ غیر دستیاب فالٹ ٹیلی میٹری Unknown رہتی ہے، پھر صرف سائٹ کے منظور شدہ ہارڈویئر طریقہ کار کے تحت گیما، نیوٹران، ٹیمپر، اور ایک منٹ کی طویل آکیوپینسی ٹیسٹ انجام دیں۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#15، 10.2s): RPM/کیمرہ اسٹیٹس آف ہیلتھ اور جیو ریفرنسڈ سائٹ نقشے کی نگرانی</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/15-status-of-health-and-site-map.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/15-status-of-health-and-site-map.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/15-status-of-health-and-site-map.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/15-status-of-health-and-site-map.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/15-status-of-health-and-site-map.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

#### پیش گوئی پر مبنی سب سسٹم ہیلتھ ("Long-Term Status of Health")

ریئل ٹائم کنکشنز اور فعال خرابیوں کے ساتھ ساتھ، **Status of Health** (`/health`) میں **Subsystem Health** کنسول شامل ہے جو پورٹل ڈیٹیکٹرز، کیمروں، OCR، موبائل یونٹس، نیٹ ورکنگ، ہوسٹ اسٹوریج/درجہ حرارت، UPS پاور، اور پورٹل کنٹرولرز میں کئی دنوں اور مہینوں کی تدریجی خرابی کا پتا لگاتا ہے۔ تمام UI پینلز اور `SUBSYSTEM_HEALTH` رپورٹس سختی کے ساتھ `<stateDir>/subsystem-health/` کے تحت محدود ماہانہ شاردز سے پڑھتی ہیں (HTTP درخواستوں پر `0` DuckDB کوئریز، `0` بڑھنے والے SQL انڈیکسز)۔

- **سب سسٹم KPI کارڈز اور ڈومین ٹیبز:** خلاصہ KPI کارڈز اور چپس فعال Operational View میں صحت مند، خراب، منقطع، اور ٹیلی میٹری کی منتظر لینز کو ٹریک کرتے ہیں۔ **Subsystem Health** کنسول کو **All**، **Detectors & Lanes**، **Network & Integrations**، اور **Host & Storage** میں فلٹر کریں (آپ کسٹم ڈیش بورڈ پر **Subsystem Maintenance** وجیٹ بھی رکھ سکتے ہیں)۔ جب پچھلے `6` گھنٹوں کے اندر غیر خطرناک بارش کا واش آؤٹ پیش آیا ہو تو ایک معلوماتی موسمی نوٹس ظاہر ہوتا ہے اور ساتھ ہی آپریٹرز کو یاد دلاتا ہے کہ فعال خرابیوں کے دوران ثانوی معائنہ بدستور لاگو رہتا ہے۔
- **تاریخی رول اپ بیک فل بینر (Historical Rollup Backfill):** کثیر سالہ یا اپ گریڈ شدہ سائٹس پر، OSCAR خودکار طور پر ایک واحد میموری-محدود (`256 MB`) پسِ منظر تھریڈ پر تازہ ترین-اوّل ترتیب میں `120` ماہ (`10` سال) تک کے مہر بند Parquet آرکائیوز کو انڈیکس کرتا ہے۔ حالیہ 90 دنوں کی تشخیص پہلے ظاہر ہوتی ہے جبکہ پرانے سال پسِ منظر میں پُر ہوتے رہتے ہیں؛ ایڈمنسٹریٹرز لائیو مانیٹرنگ میں خلل ڈالے بغیر **Pause**، **Resume**، **Retry**، یا **Rebuild Historical Rollups** کر سکتے ہیں۔
- **50-لین فلیٹ ہیلتھ میٹرکس:** دائرہ کار میں موجود ہر لین کے لیے `30` یا `90` دنوں کی روزانہ صحت کو رنگ اور قابلِ رسائی علامات (`·` OK، `i` Advisory، `!` Maintenance، `×` Critical، `–` Offline) دونوں کے ذریعے دکھاتا ہے تاکہ 50-لین پیمانے پر کمزور ہوتی لینز فوراً نمایاں ہو سکیں۔
- **سادہ زبان میں 4-لسانی تشخیصات:** ہر بلٹ اِن مینٹیننس مسئلہ منتخب زبان (`en`، `es`، `fr`، `el`) میں سادہ زبان کا عنوان، مشاہدہ شدہ ٹیلی میٹری ریڈ آؤٹ، آپریٹر پر اثر، ممکنہ اسباب، اور تجویز کردہ جانچیں پیش کرتا ہے۔ تکنیکی کوڈ (`DIAG-*`) انجینئرنگ معاونت کے لیے ایک مختصر فٹر چپ میں رہتا ہے۔
- **فعال مینٹیننس انڈیکیٹرز اور `Diagnosed by:` ماخذ:** ہر کارڈ میں شدت (`ADVISORY`، `MAINTENANCE`، یا `CRITICAL`)، ہدف لین یا ہوسٹ، آلات کی فیملی، Layer 2 ایڈوائزر بیج، اور عین اصول کا ماخذ (`Diagnosed by:` / `ruleId@version`، مثلاً `oscar.builtin.gamma.baseline-drift@4.1.0`) دکھایا جاتا ہے۔ کارڈز میں سائٹ میڈین کے مقابلے میں 72 گھنٹے کی اسپارک لائن اور ڈرل ڈاؤن بٹن شامل ہوتے ہیں (مقررہ لینز کے لیے **Inspect Lane Trends** اور **Open Event Log**؛ ہوسٹ، نیٹ ورک، اور موبائل کارڈز `/health` پر ہی رہتے ہیں)۔ بیک وقت کثیر-لین نیٹ ورک ڈراپس ایک مخصوص **Correlated Multi-Lane Outages** کارڈ میں یکجا ہو جاتے ہیں۔
- **بلک ملٹی سلیکٹ مینٹیننس ٹرائیج:** اسٹکی بلک ایکشن بار کھولنے کے لیے انفرادی مسائل کی قطاریں یا گروپ-ہیڈر کا **Select All** چیک باکس (بیک وقت `100` مسائل تک) منتخب کریں۔ ایک مشترکہ نوٹ اور اختیاری فی ہدف سروس اینوٹیشنز کے ساتھ ایک ہی بیچ میں **Defer to Maintenance**، **Snooze** (`24h`، `7d`، `30d`)، **Dismiss at Baseline**، **Resolve**، یا **Reopen** لاگو کریں۔
- **سنگل-ایشو ٹرائیج اور اسمارٹ ری-آرمنگ (Smart Re-Arming):** یہی اسٹیٹس لاگو کرنے اور اختیاری طور پر سروس مارکر (`Calibration`، `Hardware Replace`، `Cleaning & Alignment`، `Network Fix`، `Firmware Update`، `Other`) درج کرنے کے لیے کسی بھی کارڈ پر **Acknowledge / Resolve** منتخب کریں۔ **Defer to Maintenance** کسی جاری مسئلے کو مرکزی ڈیش بورڈ کی استثنائی پٹی سے غیر معینہ مدت کے لیے چھپا دیتا ہے جبکہ مرمت (`RESOLVED`) تک اسے `/health` پر کھلا رکھتا ہے۔ **Mark Resolved** مرمت کے بعد کا ٹیلی میٹری کٹ آف لاگو کرتا ہے تاکہ مرمت سے پہلے کی ہسٹری فوراً الرٹ کو دوبارہ ٹریگر نہ کرے، جبکہ مرمت کے بعد نئے اعادے اسے دوبارہ `ACTIVE` کر دیتے ہیں۔ ہسٹری دیکھنے کے لیے **Include snoozed / dismissed / resolved** فعال کریں (`RESOLVED` آئٹمز `90` دن تک نظر آتے ہیں)؛ اگر شدت بڑھ جائے یا خرابی کی شرح دوگنی (`>= 2.0x` بیس لائن) ہو جائے تو موخر، اسنوز، اور مسترد کردہ مسائل فوراً دوبارہ `ACTIVE` ہو جاتے ہیں۔
- **لین ٹرینڈ ڈراور (`/lane-view` پر `Long-Term Baseline & Diagnostics`):** کسی لین کا `7d / 30d / 90d` تشخیصی منظر کھولنے کے لیے **Inspect Lane Trends** منتخب کریں جس میں تین ہم آہنگ چارٹس شامل ہوتے ہیں—سائٹ پیئر لفافے (`p25–p75`) کے مقابلے میں گیما بیس لائن مع قبل/بعد مینٹیننس اینوٹیشنز، 24 گھنٹے کا یومیہ کلاک ہیٹ میپ، اور ایونٹ برسٹ بارکوڈ—نیز **Log Maintenance Action**۔ قلیل مدتی رجحانات کے نیچے **Seasonal & Year-over-Year Analysis** پینل `120` ماہ (`10` سال) تک کی صاف ماہانہ پُرسکون قبل از فجر (`02:00–05:00` مقامی) بمقابلہ پیک سہ پہر (`12:00–16:00` مقامی) بیس لائنز، اسٹیشنری ود-اِن-آور 1 Hz فانو تناسب، اور Rule #20 (`DIAG-GAMMA-SEASONAL`) کی معاونت کرنے والے ہم-کیلنڈر-ماہ سال-بمقابلہ-سال موازنے پلاٹ کرتا ہے۔
- **موبائل ڈیٹیکٹرز اور ہوسٹ ہیلتھ پینلز:** **Mobile Spectroscopic Units** `RS-350` اور `Kromek D5` یونٹس کے لیے بیٹری رن ٹائم کمی، K-40 اسٹیبلائزیشن/ڈرفٹ، FWHM ریزولوشن، RTC کلاک اسکیو، اور GPS فکس ہیلتھ ٹریک کرتا ہے (مقررہ-لین ڈرل ڈاؤنز کے بغیر)۔ **Host Hardware & Storage Health** صرف-پڑھنے والے Host Health Agent (Linux پر `sudo bash oscar.sh host-health install|snapshot|status`؛ Windows 11 پر `.\oscar.bat host-health install|snapshot|status`) کی شائع کردہ `/run/oscar-host-health/status.json` کو پڑھتا ہے تاکہ NVMe/USB SSD SMART wear، `85%` تک ڈسک بھرنے کی پیش گوئی، CPU تھرمل تھراٹلنگ، NIC لنک اسپیڈ/خرابیاں، NTP آف سیٹ، مصدقہ بیک اپ کی عمر، اور TLS میعاد ظاہر کر سکے۔
- **Assessment Rules & Advisors اور Visual 20-Rule Threshold Editor (رن ٹائم ایکسٹینشن ڈومین #8):** تمام رجسٹرڈ Layer 1 اصولوں (`Built-In` بمقابلہ `Plugin`)، ترجیح، فعالی کی حالت، اور محفوظ پیرامیٹر حدود نیز Layer 2 ایڈوائزرز کا معائنہ کرنے کے لیے `/health` پر **Assessment Rules & Advisors** کو پھیلائیں۔ ایڈمنسٹریٹرز براؤزر **Visual 20-Rule Threshold Editor** میں اصولوں کو ٹوگل اور تمام 20 بلٹ اِن حدود کو بصری طور پر ایڈجسٹ کر سکتے ہیں، یا **Runtime Extensions** (`/extensions?tab=diagnostics`، **پزل-پیس آئیکن**) **-> Predictive Maintenance** کے تحت اپ گریڈ-محفوظ `.json` رول پیکس (`org.oscar.diagnostics-pack` v1)، کسٹم `.jar` SPI رول/ایڈوائزر پلگ انز، یا ہائبرڈ `.zip` بنڈلز ہاٹ-سواپ کر سکتے ہیں۔ ہر اپ لوڈ صفر ڈاؤن ٹائم کے ساتھ فعال ہونے سے پہلے سخت تصدیق نافذ کرتا ہے، `/var/lib/oscar/extensions/diagnostics/` میں محفوظ رہتا ہے، اور 1-کلک **Reset to Shipped Default** فراہم کرتا ہے۔
- **خودکار بعد از مرمت قبل/بعد تصدیق:** ہر درج شدہ سروس اینوٹیشن خودکار طور پر لین، موبائل، ہوسٹ، اور نیٹ ورک دائرہ کار میں مرمت سے قبل کے `7` دن بمقابلہ مرمت کے بعد کے `7` دن کے رول اپس کا موازنہ کرتی ہے۔ OSCAR `/health` پر اور `SUBSYSTEM_HEALTH` رپورٹس کے اندر مصدقہ نتائج کے چپس (`VERIFIED_IMPROVED`، `UNCHANGED_ESCALATE`، `WORSENED_ESCALATE`، `PENDING_POST_WINDOW`، یا `INSUFFICIENT_DATA`) اور قابلِ عمل ایسکلیشن رہنمائی دکھاتا ہے۔
- **فوری کثیر سالہ آپریشنل تجزیات:** ناقابلِ تبدیلی کیشڈ بند-ماہ آپریشنل خلاصوں (`0` SQL انڈیکس نمو، `0` DuckDB اوپنز) پر مبنی، `GET /sensorhub/oscar/diagnostics/operational-analytics` کثیر سالہ تھرو پٹ، خصوصی الارم تفصیلات، 3-اعشاری `99.x%` RPM اور کیمرہ اپ ٹائم SLAs، `24×7` شفٹ-اسٹافنگ ہیٹ میپ، اور `> 8 kph` رفتار کی تعمیل (`> 100 kph` فوٹو-بیم خرابیوں کو سختی سے خارج کر کے) فراہم کرتا ہے۔ اسٹریمنگ `OPERATIONAL_ANALYTICS` رپورٹ (سیکشن 10) کے ذریعے مکمل ورک بکس اور PDFs ایکسپورٹ کریں۔
- **آپریٹر اسسمنٹ اور نگرانی:** کمپیکٹ ماہانہ آپریٹر رول اپس (`0` DuckDB اوپنز) مقامی اور قومی ویو اوورسائٹ پینلز کو چلاتے ہیں جو فی آپریٹر ابتدائی ٹرائیج تاخیر، ڈسپوزیشن تقسیم، بلک ایڈجوڈیکیشن حفاظتی حدود، کثیر-کارکن ابتدائی ٹرائیج بمقابلہ ری-ایڈجوڈیکیشن/سپروائزر جائزہ، اور توجہ کے نشانات دکھاتے ہیں، نیز اسٹریمنگ 4-فارمیٹ `OPERATOR_ASSESSMENT` رپورٹس فراہم کرتے ہیں۔
- **`SUBSYSTEM_HEALTH` رپورٹس، Fleet Reliability Export اور کراس-سائٹ بینچ مارکنگ:** **Report Generator (`/report`)** (سیکشن 10) میں باقاعدہ **Subsystem Health & Maintenance History (`SUBSYSTEM_HEALTH`)** رپورٹس (`PDF`، `CSV`، `JSON`، `Excel (.xlsx)`) تیار کریں۔ ایڈمنسٹریٹرز `/health` یا `/report` سے **Fleet Reliability Export** بھی کھول سکتے ہیں تاکہ لائیو Privacy Verification Gate اور عین صرف-پڑھنے والے JSON پیش منظر کا جائزہ لینے کے بعد رضاکارانہ، شناخت سے پاک JSON پیکج (`30`، `90`، یا `365` دن) ڈاؤن لوڈ کریں—اس بات کی تصدیق کرتے ہوئے کہ کوئی IP، ہوسٹ نام، نقاط، یا آپریشنل ریکارڈ سائٹ سے باہر نہیں جاتا۔ متعدد سائٹس میں آلات کے ماڈلز اور موبائل فرم ویئر کا آف لائن موازنہ کرنے کے لیے، ایڈمنسٹریٹرز `POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate` کے ذریعے `50` رضاکارانہ ایکسپورٹس تک یکجا کر سکتے ہیں (لازمی Privacy Verification Gate کے ساتھ جو صفر PII، IP، GPS، میڈیا، یا آزاد متن کے اخراج کو یقینی بناتا ہے) اور `/national-summary` میں نارملائزڈ فلیٹ ریلائیبلٹی رجحانات کا معائنہ کر سکتے ہیں۔
- **مینٹیننس ہینڈ آف (NMT / ایئر گیپڈ QR اور کلوزڈ-لوپ سروس رسیدیں):** بیرونی مینٹیننس سسٹمز مثلاً NMT کو حوالگی کے لیے `/sensorhub/oscar/diagnostics/handoff/package` کے ذریعے Ed25519-دستخط شدہ مینٹیننس ہینڈ آف پیکجز (`org.oscar.maintenance-handoff` v1) بطور JSON، فارمولا-محفوظ CSV، یا ملٹی-فریم الفانیومیرک QR (`OSCAR-MH:1:`) اس سائٹ کی قابلِ تصدیق پبلک کی (`/handoff/public-key`، JSON یا PEM) کے ساتھ ایکسپورٹ کریں۔ جب فیلڈ ٹیکنیشنز سروس مکمل کر لیں تو آپریٹرز یا ایڈمنسٹریٹرز `/handoff/import-receipt` کے ذریعے دستخط شدہ/ساختہ کلوزڈ-لوپ سروس رسیدوں (`org.oscar.service-receipt` v1 JSON یا `OSCAR-SR:1:` QR) کا پیش منظر (`dryRun`) دیکھ کر اور دوہرے اندراجات کے بغیر امپورٹ کر کے سروس اینوٹیشنز درج اور متعلقہ انڈیکیٹرز کو حل یا موخر کر سکتے ہیں۔

##### بلٹ اِن مینٹیننس انڈیکیٹرز (تمام 20 اصول)

جب کم از کم `4` پورٹل لینز گیما ٹیلی میٹری رپورٹ کر رہی ہوں تو OSCAR لینز کو سائٹ کے فی گھنٹہ میڈین کے مقابلے میں کراس-نارملائز کرتا ہے (چھوٹی سائٹس پر `SELF_BASELINE` فال بیک) اور خودکار طور پر بارش کے واش آؤٹ گھنٹوں کو گیما ہارڈویئر الرٹس سے اور سائٹ AC بجلی بندش کو فی لین ٹیمپر چیٹر سے دبا دیتا ہے:

| DTC کوڈ اور شدت | یہ کس چیز کا پتا لگاتا ہے (سادہ زبان) | کلیدی ڈیفالٹ حدود اور ونڈوز |
| --- | --- | --- |
| `DIAG-WEATHER-RAINFALL` (`ADVISORY`) | تمام چینلز پر یکجا `Rn-222 -> Pb-214` بارش کے باعث گیما اضافہ جبکہ نیوٹران ہموار رہیں، اور چند گھنٹوں میں واپس کم ہو جائیں؛ بارش کے دوران غلط گیما الرٹس کو دباتا ہے۔ | گیما سابقہ `6h` میڈین کا `>= 1.15x`؛ نیوٹران `10%` کے اندر؛ `<= 8h` میں کمی (`24h` ونڈو)۔ |
| `DIAG-GAMMA-DIURNAL` (`MAINTENANCE`) | صاف غیر بارش والے دنوں میں بار بار 24 گھنٹے کا تھرمل/PMT یومیہ گیما اتار چڑھاؤ جو حد سے یا سائٹ پیئر میڈین کے `>= 3x` سے تجاوز کر جائے۔ | پیک-ٹو-مین اتار چڑھاؤ `> 20%`؛ `7d` میں لگاتار `>= 3` یا کل `>= 5` دن۔ |
| `DIAG-GAMMA-DRIFT` (`ADVISORY` / `MAINTENANCE`) | دو-افقی صاف-گھنٹہ گیما بیس لائن ڈرفٹ: 14 روزہ مسلسل اسٹیپ شفٹ (سائٹ بھر کی تبدیلیوں کے لیے پیئر-دبایا ہوا، 6h بعد از ٹیمپر جانچ کے ساتھ) یا 45–180d پیئر-نارملائزڈ یک طرفہ کوارٹائل ایجنگ ریمپ۔ | `14d` اسٹیپ `>= 15%` (`25%` Maintenance)؛ `45–180d` ریمپ `>= 8%` (`15%` Maintenance)، `>= 45` صاف دن۔ |
| `DIAG-GAMMA-ALIGNMENT` (`MAINTENANCE`) | ایک واحد گیما چینل (`g1..g4`) کا اپنے 3 ہمسایہ چینلز سے انحراف، یا صاف گھنٹوں میں Master (`g1+g2`) بمقابلہ Slave (`g3+g4`) پلر عدم توازن۔ | `24h` میں `>= 12h` تک مسلسل `> 20%` انحراف۔ |
| `DIAG-GAMMA-HV-SHORT` (`MAINTENANCE` / `CRITICAL`) | فانو نوائز گیٹنگ کے ساتھ پوائسن-آگاہ (`5.5σ`/`4.5σ`) دو طرفہ HV جھٹکے، زائد فانو تناسب، پیئر-گیٹڈ پھنسا/مردہ اسکیلر (`Fano < 0.05` بمقابلہ پوائسن پیئرز)، یا بار بار Gamma Low (`GL`) خرابیاں۔ | `highFano > 6.0` (یا جھٹکوں کے ساتھ `> 3.0`)، `24h` میں `>= 6` خراب گھنٹے؛ `GL >= 3` (`24h`) یا `>= 5` (`7d`)۔ |
| `DIAG-GAMMA-SUPPRESSION` (`ADVISORY`) | بار بار `>= 10%` بیک گراؤنڈ کمی مع سب-تھریش ہولڈ گیما الارمز جو بیک گراؤنڈ اپ ڈیٹ کے دوران کھڑی گاڑیوں کے ڈیٹیکٹرز کو ڈھانپنے سے پیدا ہوں۔ | `7d` میں `>= 3` ڈپ واقعات اور `>= 3` سب-تھریش ہولڈ گیما الارمز۔ |
| `DIAG-GAMMA-HIGH-REPEAT` (`ADVISORY`) | 8 گھنٹے کی UTC شفٹ میں جمع ہونے والی بار بار غیر-بارش تیز-بحالی Gamma High (`GH`) خرابیاں (مثلاً متصل ایکس رے/NII مداخلت)۔ | `GH >= 3` (`24h`) یا `>= 5` (`7d`) جو `<= 5 min` میں `+-5%` کے اندر واپس آ جائیں۔ |
| `DIAG-NEUTRON-CORONA` (`MAINTENANCE`) | سنگل-چینل He-3 HV کرونا اسپائک برسٹس (`>= 8` کاؤنٹ فلور اور ہمسایوں کا `>= 5x`) یا دوپہر کی بیس لائن کے مقابلے میں صبح سویرے (`04:00–08:00 UTC`) نمی کا اضافہ۔ | `>= 2h` میں `>= 5` اسپائکس (یا `1h` میں `>= 8`)؛ `7d` میں `>= 2d` پر صبح/دوپہر `>= 1.35x`۔ |
| `DIAG-NEUTRON-DRIFT` (`ADVISORY` / `MAINTENANCE`) | مسلسل 14 روزہ نیوٹران ریٹ شفٹ (`>= 4`-لین سائٹس پر سائٹ بھر کی تبدیلیوں کے لیے پیئر-دبایا ہوا، مطلق `nps` فلور کے ساتھ) یا طویل غیر معمولی نیوٹران فانو تناسب (`> 3.0` یا `< 0.15`)۔ | شفٹ `>= 25%` (`40%` Maintenance) اور `>= 0.30 nps`؛ یا `14d` میں `>= 24` غیر معمولی-فانو گھنٹے۔ |
| `DIAG-RF-GAMMA-NEUTRON` (`MAINTENANCE`) | بیک وقت (`<= 5 s`) گیما + نیوٹران الارمز جہاں Master پلر نیوٹران Slave پر حاوی ہوں (`(n1+n2) >= 4 * (n3+n4)`)، جو RF/ریلے کراس ٹاک کی نشان دہی کرتا ہے۔ | `7d` میں `>= 3` صرف-Master بیک وقت واقعات۔ |
| `DIAG-TAMPER-FLAP` (`ADVISORY`) | مختصر فعال دورانیے کے ساتھ سنگل-لین تیز تعدد کیبنٹ ٹیمپر سوئچ چیٹر؛ سائٹ AC بندش کے دوران خودکار دبایا جاتا ہے۔ | `24h` میں `< 30 s` اوسط ٹھہراؤ کے ساتھ `>= 5` تبدیلیاں۔ |
| `DIAG-POWER-LOSS-TAMPER` (`CRITICAL`) | سائٹ AC بجلی بندش (`30 s` کے اندر `>= 2` لینز کا ٹیمپر)، RPM منقطع ہونے سے پہلے 5–9h بیک اپ ختم ہونا، یا مختصر بیک اپ بیٹری بقا۔ | `>= 2` بیک وقت لینز؛ مختصر بیٹری بقا `< 120 min` (`7d` ونڈو)۔ |
| `DIAG-OCC-SPEED-ANOMALY` (`ADVISORY` / `MAINTENANCE`) | مردہ آکیوپینسی سینسر (فعال پیئرز کے مقابلے `0` occs/48h)، پھنسا ہوا الارم (`MAINTENANCE`)، `< 1 s` گھوسٹ ٹریگرز، غائب رفتار، زیادہ موڈل رفتار (`> 100 kph` مستثنیٰ)، یا پیئر-نارملائزڈ گیما الارم شرح۔ | پھنسا `>= 85%` (`24h`)، گھوسٹس `>= 20` (`24h`)، غائب رفتار `>= 40%` (`7d`)، موڈل رفتار `> 16 kph`، الارم شرح `>= 3%` (`7d`)۔ |
| `DIAG-CAM-OPTICS-OCR` (`MAINTENANCE`) | کیمرہ RTSP منقطع چرن/بندش (بیک وقت ملٹی-لین ری اسٹارٹ فلورز کو فلٹر کر کے)، رات کی IR کم روشنی (`>= 2` راتوں میں `>= 80%`)، OCR P50 اعتماد میں کمی، یا WebRelay خرابی برسٹس۔ | `>= 6` ڈراپس یا `>= 900 s` آف لائن (`24h`)، OCR تناسب `<= 0.75` بمقابلہ `6d`، WebRelay خرابیاں `>= 5` (`24h`)۔ |
| `DIAG-MOBILE-STAB-BATT` (`ADVISORY` / `MAINTENANCE`) | موبائل `RS-350`/`Kromek D5` بیٹری رن ٹائم کمی، سست K-40 اسٹیبلائزیشن یا لاک لاس، K-40/FWHM اسپیکٹروسکوپک ڈرفٹ، RTC اسکیو، یا `>= 50%` GPS فکس لاس۔ | رن ٹائم `< 480 min` یا `>= 30%` 30d کمی؛ `stabP95 > 300 s`؛ `|K-40| >= 2%`؛ `|RTC| > 30 s`۔ |
| `DIAG-NET-CORRELATED-DROP` (`MAINTENANCE` / `CRITICAL`) | `<= 3 s` کے اندر باہم مربوط `>= 3`-لین ڈراپس (`>= 5` لینز یا NIC خرابی کے ساتھ `CRITICAL`)، NIC اسپیڈ ڈاؤن گریڈ یا ہارڈویئر RX/TX خرابیاں (غیر نقصان دہ RX ڈراپس سے الگ)، NTP ڈرفٹ، Cargo UFF SMB رکاوٹیں، یا ٹنل چرن۔ | ہارڈویئر NIC خرابیاں `>= 100` (`24h`)، `|NTP| > 500 ms`، UFF تاخیر `> 5000 ms`، ٹنل ڈراپس `>= 6` (`24h`)۔ |
| `DIAG-HOST-STORAGE-THERMAL` (`MAINTENANCE` / `CRITICAL`) | NVMe/USB SSD SMART wear یا میڈیا خرابیاں، CPU تھرمل تھراٹلنگ، ڈسک استعمال یا `85%` تک بھرنے کا تخمینہ، پرانا بیک اپ (`> 48h`)، یا گیٹ وے TLS میعاد۔ | SMART wear `>= 80%`، ڈسک `>= 85%`، تخمینہ `<= 30d`، تھراٹلنگ `>= 3h` (`24h`)، TLS `<= 30d`۔ |
| `DIAG-UPS-POWER-QUALITY` (`MAINTENANCE` / `CRITICAL`) | ہوسٹ UPS `replaceBattery` خرابی (`CRITICAL`)، بجلی براؤن آؤٹس (`< 105 V`)، بار بار آن-بیٹری منتقلی، یا 30d فل-چارج رن ٹائم کمی (`>= 50%` پر `CRITICAL`)۔ | `>= 5` براؤن آؤٹس (`30d`)، `>= 3` منتقلی (`7d`) یا `>= 5` (`30d`)، رن ٹائم کمی `>= 30%` (`30d`)۔ |
| `DIAG-CONFIG-OR-REBOOT` (`ADVISORY` / `MAINTENANCE`) | کنٹرولر `SG2` ڈیٹیکٹر ماسک ڈراپ (`MAINTENANCE`)، سیٹ اپ ترامیم، الگ تھلگ دوپہر کے پاور سائیکلز، یا آدھی رات کا کلاک اسکیو؛ `>= 3`-لین سائٹ رول اوورز کو فلٹر کر دیتا ہے۔ | سائٹ رول اوور `>= 3` لینز، کلاک اسکیو `15–120 min`، `>= 3` الگ تھلگ ریبوٹس (`7d`) `MAINTENANCE` پر ایسکلیٹ ہوتے ہیں۔ |
| `DIAG-GAMMA-SEASONAL` (`ADVISORY` / `MAINTENANCE`) | کثیر سالہ (`120` ماہ تک) موسمی اور سال-بمقابلہ-سال ڈیٹیکٹر استحکام: ہم-کیلنڈر-ماہ پُرسکون قبل از فجر (`02:00–05:00` مقامی) بیس لائن ڈرفٹ، زیادہ/پھیلتا ہوا سالانہ موسمی ایمپلی ٹیوڈ، یا پیئر نارملائزیشن کے ساتھ YoY اسٹیشنری ود-اِن-آور 1 Hz پیک-ونڈو (`12:00–16:00` مقامی) فانو نوائز گراوٹ۔ | YoY ڈرفٹ `>= 10%` (`18%` Maintenance)؛ سالانہ ایمپلی ٹیوڈ `> 25%` (`35%` یا پیئرز کا `>= 3x` Maintenance) یا YoY پھیلاؤ `>= 8 pp`؛ YoY پیک فانو ڈیلٹا `>= +0.40` اور `>= 1.60` (`>= 9` صاف ماہ / `>= 2` مماثل YoY ماہ)۔ |

مکمل رول فارمولوں، غلط مثبت روک تھام کے حفاظتی اصولوں، قابلِ ایڈجسٹ `[min, max]` حدود، اور کسٹم Layer 1/Layer 2 `ServiceLoader` SPI ٹیمپلیٹس کے لیے [Predictive Subsystem Health Developer Guide](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md) دیکھیں۔ OSCAR CI میں 24 سیمولیٹڈ لینز اور 9 فالٹ اقسام پر ایک کثیر-سیڈ **Monte Carlo Poisson Ground-Truth Verifier** کے ساتھ ان بلٹ اِن اصولوں کی مسلسل تصدیق کرتا ہے (`100%` لگائی گئی خرابیوں کی شناخت اور `0` صاف-لین غلط مثبت نتائج)۔

![اسٹیٹس آف ہیلتھ پر مینٹیننس مسائل کا ٹیب جس میں بلک ٹرائیج کنٹرولز، Verified Improved چپ کے ساتھ کھلا ہوا Sustained Gamma Background Drift کارڈ، اور مرمت کے بعد قبل بمقابلہ بعد ٹیلی میٹری موازنہ ٹیبل نظر آ رہا ہے](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/62-predictive-subsystem-health-issues.png)

![فلیٹ میٹرکس اور موبائل ٹیب جو 14 روزہ 50-لین فلیٹ ہیلتھ میٹرکس دکھا رہا ہے](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/63-predictive-subsystem-health-fleet-matrix.png)

![Host, Power & Rules ٹیب جو ریڈ اونلی ہوسٹ ہارڈویئر اور اسٹوریج ہیلتھ ٹیلی میٹری، Windows 11 WSL 2 VHDX فعال ext4 اور قابلِ بحالی جگہ کی تفصیل، Windows Maintenance Guidance بینر، HTTPS گیٹ وے سرٹیفکیٹ کی کیفیت اور Zero-SSH Host Administration Console دکھا رہا ہے](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/64-predictive-subsystem-health-infrastructure.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#37، 70s): پیش گوئی پر مبنی سب سسٹم ہیلتھ، بعد از مرمت تصدیق اور فلیٹ میٹرکس کا ٹرائیج</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/37-predictive-subsystem-health.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/37-predictive-subsystem-health.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/37-predictive-subsystem-health.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/37-predictive-subsystem-health.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/37-predictive-subsystem-health.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

#### مقامی UPS مانیٹرنگ اور فعال بجلی بندش الرٹس

جب ہوسٹ UPS مانیٹرنگ کنفیگر ہو تو **Status of Health** (`/health`) ایک لائیو **UPS Power** اسٹیٹس کارڈ دکھاتا ہے جو ایک محفوظ صرف-پڑھنے والے ماؤنٹ کے ذریعے ہوسٹ کے شائع کردہ پاور اسنیپ شاٹس پڑھتا ہے (کنٹینر اختیارات میں صفر اضافے کے ساتھ)۔ ایسی ڈپلائمنٹس جہاں UPS مانیٹرنگ کنفیگر نہ ہو، `UNCONFIGURED` حالت میں رہتی ہیں اور `/health` یا اوپری نیویگیشن بار میں **کچھ نہیں** دکھاتیں۔

- **`ONLINE` (`Online (AC Power)`):** `/health` پر بیٹری چارج فیصد، تخمینی رن ٹائم، لوڈ فیصد، اور ایک قابلِ توسیع **UPS telemetry & shutdown policy details** سیکشن (ماڈل، UPS نام، ڈرائیور، ان پٹ وولٹیج، آٹو-شٹ ڈاؤن اسٹیٹس، بیٹری/رن ٹائم حدود، ہوسٹ پاور-آف سیٹنگ، اور آخری ہارٹ بیٹ) کے ساتھ ایک پُرسکون خلاصہ کارڈ دکھاتا ہے۔
- **فعال الرٹ اسٹیٹس (`ON_BATTERY`، `LOW_BATTERY`، `SHUTTING_DOWN`، `COMMS_LOST`، `STALE`):** ہر OSCAR Viewer صفحے کے اوپر ایک مختصر، یک-قطاری عالمی **UPS Power Alert** بینر دکھاتے ہیں اور `/health` کے **UPS Power** کارڈ کو نمایاں کرتے ہیں (جب UPS کی جانب سے رپورٹ ہوں تو **Overload** یا **Replace Battery** انتباہات کے ساتھ)۔ اگر ہوسٹ ٹیلی میٹری `90 s` سے زیادہ اپ ڈیٹ ہونا بند ہو جائے تو OSCAR اسٹیٹس کو `STALE` (`Telemetry Stale`) تک بڑھا دیتا ہے جبکہ فعال `SHUTTING_DOWN` انتباہ کو ہمیشہ برقرار رکھتا ہے۔
- **ہوسٹ CLI اور ڈیٹابیس-محفوظ منظم شٹ ڈاؤن:** ڈپلائمنٹ فولڈر سے `sudo bash oscar.sh ups configure|status|shutdown --dry-run|simulate` (Ubuntu/Linux) یا `.\oscar.bat ups configure|status|shutdown -DryRun|simulate` (Windows 11) کے ذریعے UPS مانیٹرنگ کنفیگر اور تصدیق کریں۔ `shutdown --dry-run` / `-DryRun` اور `simulate` دونوں محفوظ تصدیقی کمانڈز ہیں جو کبھی کنٹینرز بند نہیں کرتیں اور نہ ہوسٹ کو پاور آف کرتی ہیں۔ حقیقی کم-بیٹری شٹ ڈاؤن کے دوران، ہوسٹ ایجنٹ `SHUTTING_DOWN` شائع کرتا ہے، معاون سروسز اور گیٹ وے کو بند کرتا ہے، PostgreSQL آن لائن رہتے ہوئے OSCAR کو صاف طور پر ڈرین کرتا ہے، PostgreSQL `CHECKPOINT;` چلاتا ہے، PostgreSQL بند کرتا ہے، ڈسکس سنک کرتا ہے، اور اختیاری طور پر ہوسٹ کو پاور آف کر دیتا ہے۔ ریڈیکٹڈ UPS اسٹیٹس خودکار طور پر سپورٹ بنڈلز میں بھی شامل ہوتا ہے۔

![اسٹیٹس آف ہیلتھ پر UPS پاور اسٹیٹس پینل اور پھیلائی گئی ٹیلی میٹری تفصیلات](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/60-ups-health-status-panel.png)

![آن-بیٹری بجلی منقطع ہونے کے دوران عالمی UPS پاور الرٹ بینر](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/61-ups-power-loss-alert-banner.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#36): مقامی UPS مانیٹرنگ، بجلی بندش الرٹس اور منظم شٹ ڈاؤن کی ترتیب</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/36-ups-monitoring-and-controlled-shutdown.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.8 آپریشنل ویو ورک اسٹیشن استعمال کریں

`https://<oscar-host>/?view=<key>` یا `https://<oscar-host>/view/<key>` کھولیں۔ OSCAR نیویگیشن کے دوران اس کلید کو برقرار رکھتا ہے اور لین دریافت، واقعات، نقشے، اطلاعات، رپورٹس، الارم ٹرانسفر، اور Status of Health کو تفویض کردہ لینز تک محدود رکھتا ہے۔ بغیر اسکوپ والا بنیادی URL تمام لینز لوڈ کرتا ہے۔ غلط کلیدیں اور ایسی درست کلیدیں جن سے کوئی لین منسلک نہ ہو، fail-closed ہو جاتی ہیں اور کوئی لین ڈیٹا لوڈ نہیں کرتیں۔

آپریشنل ویوز ورک اسٹیشن کی پیشکش کو الگ کرتے ہیں؛ یہ اختیاراتی حد (authorization boundary) نہیں ہیں۔ جب خود رسائی کو محدود کرنا ضروری ہو تو OSCAR توثیق اور نیٹ ورک کنٹرولز استعمال کریں۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#10، 11.4s): Fail-Closed آپریشنل ویوز کے ساتھ ورک اسٹیشن لینز محدود کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/10-operational-views-scoping.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/10-operational-views-scoping.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/10-operational-views-scoping.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/10-operational-views-scoping.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/10-operational-views-scoping.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.9 لائیو لین ویڈیو دیکھیں

کیمرہ کنفیگر کی گئی کسی لین کے لیے **Lane Details** کھولیں۔ پینل ابتدائی طور پر **Preparing live video… waiting for a keyframe.** دکھاتا ہے جب تک OSCAR ایک ڈیکوڈ ایبل HLS پلے لسٹ تیار کرتا ہے (جب اپ اسٹریم اسٹریم پہلے سے گرم ہو تو محدود کلیدی-فریم-ہم آہنگ GOP کیش سے فوراً سیڈ ہو جاتی ہے)۔ مطابقت رکھنے والے کیمرے کے ساتھ، پلے بیک عموماً کیمرے کے کی فریم وقفے—ایک سے دو سیکنڈ—جمع معمول کے نیٹ ورک اور براؤزر تاخیر کے اندر شروع ہو جاتا ہے۔ لائیو ویڈیو کے ساتھ، آپ **Show Individual Detectors** ٹوگل کر کے تمام غیر مجموعی گیما ڈیٹیکٹرز (`G1`–`G4+`) کو ایک مشترکہ چارٹ پر اور تمام غیر مجموعی نیوٹران ڈیٹیکٹرز (`N1`–`N4+`) کو دوسرے چارٹ پر دیکھ سکتے ہیں، یا کلر-بلائنڈ سہولت کے لیے ہر ڈیٹیکٹر کو اس کے اپنے چارٹ میں الگ کرنے کے لیے **Separate Plots (Accessibility)** فعال کر سکتے ہیں۔

کیمرے کو کلوزڈ GOP اور ہر ایک سے دو سیکنڈ میں ایک IDR/کی فریم کے ساتھ H.264 فراہم کرنا چاہیے۔ طویل یا اوپن GOP آغاز میں تاخیر کر سکتا ہے یا پہلے سیگمنٹ کو آزادانہ طور پر ڈیکوڈ ہونے سے روک سکتا ہے۔

جب کوئی کیمرہ ترتیب شدہ کم بینڈوڈتھ سب اسٹریم فراہم کرتا ہے تو لائیو پلیئر **ویڈیو کا معیار** انتخاب کنندہ (**خودکار** / **اعلیٰ** / **کم**) دکھاتا ہے۔ **خودکار** موڈ کمزور سیلولر یا WAN لنکس پر بغیر کسی سرور سائیڈ سافٹ ویئر ٹرانسکوڈنگ کے بنیادی اسٹریم اور کم بٹ ریٹ سب اسٹریم کے درمیان بلا رکاوٹ مطابقت اختیار کرتا ہے، اور سب اسٹریم دستیاب نہ ہونے پر خودکار طور پر بنیادی اسٹریم پر واپس چلا جاتا ہے۔ عارضی سیلولر یا WAN رکاوٹوں کے دوران، OSCAR پلیئر کو خالی کرنے کے بجائے غیر رکاوٹی **لائیو ویڈیو بفر ہو رہی ہے…** بیج کے نیچے آخری ویڈیو فریم دکھائے رکھتا ہے۔

الارم ریکارڈنگ بھی یہی کی فریم تقاضا استعمال کرتی ہے۔ ایک `OPEN` کمانڈ پانچ سیکنڈ سے زیادہ زیرِ التوا نہیں رہتی، جب تک موجودہ ریکارڈنگ جنریشن اپنا پہلا کی فریم کامیابی سے مکس (mux) نہ کر لے؛ GOP کے درمیان سے آنے والے پیکٹس ترک کر دیے جاتے ہیں۔ بہت مختصر آکیوپینسی کے لیے `CLOSE` اس `OPEN` کے پیچھے اور، ضرورت پڑنے پر، OSCAR کے محدود الارم/محفوظ فیصلے کا انتظار کرتا ہے۔ فی کیمرہ کمانڈ واچ ڈاگ صرف دونوں انتظارات ختم ہونے اور کیمرہ آپریشن واقعی جمع ہونے کے بعد شروع ہوتا ہے؛ کسی بھی انتظار کے دورانیے کو کیمرہ خرابی نہیں سمجھا جاتا۔ اگر کی فریم نہ پہنچے، یا ریکارڈر رک جائے یا ناکام ہو جائے، تو OSCAR اس جنریشن کو منسوخ کر دیتا ہے اور ایونٹ کے ساتھ خالی یا ناقابلِ ڈیکوڈ MP4 منسلک کرنے کے بجائے اس کی پوشیدہ جزوی فائل ہٹا دیتا ہے۔ جب کسی الارم میں ویڈیو نہ ہو تو پانچ سیکنڈ یا اس سے کم کے H.264 کی فریم وقفے کی جانچ کریں۔

اگر محدود خودکار بحالی ناکام ہو جائے تو پینل **Live video could not be played.** دکھاتا ہے۔ تصدیق کریں کہ کیمرہ اور نیٹ ورک قابلِ رسائی ہیں، پھر **Retry** منتخب کریں۔ Retry پچھلی اسٹریم کوشش کو روک کر ایک نئی کوشش شروع کرتا ہے؛ اس کے لیے OSCAR کو ری سیٹ یا ری اسٹارٹ کرنے، لینز دوبارہ امپورٹ کرنے، یا ایپلیکیشن اسٹیٹ یا Docker والیومز حذف کرنے کی ضرورت نہیں ہوتی۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#11، 12.0s): لائیو لین کیمرہ اسٹریم اور گیما/نیوٹران ویو فارمز کا معائنہ</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/11-live-lane-video-and-charts.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/11-live-lane-video-and-charts.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/11-live-lane-video-and-charts.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/11-live-lane-video-and-charts.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/11-live-lane-video-and-charts.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.10 اختیاری کسٹم وجیٹ ڈیش بورڈز (`/dashboards`)

بائیں نیویگیشن ڈراور میں **Custom Dashboards** (`/dashboards`، **ڈیش بورڈ-کسٹمائز موزیک (`+` ٹائل-گرڈ) آئیکن** سے نشان زد) منتخب کریں تاکہ تمام معیاری OSCAR روٹس (`/`, `/event-log`, `/event-details`, `/lane-view`, `/health`, `/map`, `/national-view`, `/report`) کو جوں کا توں رکھتے ہوئے اختیاری ملٹی-وجیٹ ورک اسپیسز بنائیں:

1. **اسٹارٹر ٹیمپلیٹس اور لے آؤٹ ایڈیٹنگ:** **Multi-Lane Wallboard**، **Alarm & Map Overview**، **Statistics Overview**، **Dashboard**، یا **Blank dashboard** سے کسٹم صفحہ شروع کریں (یا **Add Dashboard** پر کلک کریں)، پھر `12`/`8`/`4`-کالم رسپانسیو گرڈز پر وجیٹس کو ڈریگ، ری سائز، کنفیگر، اور لاک کرنے کے لیے **Edit Layout** استعمال کریں۔
2. **اسکوپ علیحدگی اور JSON پورٹیبلٹی:** لے آؤٹس ہر سائن اِن آپریٹر اور فعال **Operational View** کے لیے الگ الگ محفوظ ہوتے ہیں۔ واحد یا کثیر-صفحہ JSON تعریفات ایکسپورٹ کرنے یا تصدیق شدہ `<= 512 KiB` JSON لے آؤٹس امپورٹ (**Merge** یا **Replace all**) کرنے کے لیے **Import / Export** استعمال کریں۔
3. **50-لین کارکردگی اور حفاظتی حدود:** ہر صفحہ `<= 4` لائیو ویڈیو وجیٹس اور `<= 6` لائیو کاؤنٹ-چارٹ وجیٹس کی حد نافذ کرتا ہے۔ **Alarm Statistics** وجیٹس دستی (`0 s`) یا `>= 60 s` خودکار ریفریش (ڈیفالٹ `300 s`) استعمال کرتے ہیں، کسٹم **Alarm/Event Table** وجیٹس پڑھے جانے اور انتخاب کی حالت کو مرکزی ڈیش بورڈ سے الگ رکھتے ہیں، اور عالمی سمعی الارم الرٹس `/dashboards` اور ہر روٹ پر فعال رہتے ہیں۔

![اختیاری کسٹم وجیٹ ڈیش بورڈز ورک اسپیس اور اسٹارٹر ٹیمپلیٹس](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/56-custom-dashboards-workspace.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#32): اختیاری کسٹم وجیٹ ڈیش بورڈز (`/dashboards`) بنائیں، محدود کریں اور ایکسپورٹ کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/32-custom-widget-dashboards.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/32-custom-widget-dashboards.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/32-custom-widget-dashboards.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/32-custom-widget-dashboards.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/32-custom-widget-dashboards.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 9. قومی اعداد و شمار (National Statistics)

![قومی اعداد و شمار](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/30-national-statistics.png)

**National** صفحہ (`/national-view`، ویور نیویگیشن میں **مربوط-نوڈز نیٹ ورک آئیکن** سے نشان زد) ہر کنفیگر شدہ نوڈ کا خلاصہ فی نوڈ ایک قطار میں پیش کرتا ہے۔ کالمز یہ ہیں: **Node ID**، **Gamma Alarms**، **Neutron Alarms**، **Gamma-Neutron Alarms**، **Occupancies**، **Tamper**، **Gamma Faults**، **Neutron Faults**، اور کل **Faults**۔ گرڈ کو ایڈجسٹ کرنے کے لیے **Columns**، **Filters**، اور **Density** استعمال کریں۔

1. **All Time**، **Last 30 Days**، **Last 7 Days**، **Last 24 Hours**، یا **Custom Range** منتخب کریں۔
2. کسٹم رینج کے لیے آغاز اور اختتام دونوں تاریخ/وقت منتخب کریں۔ اختتام آغاز سے پہلے نہیں ہو سکتا۔
3. **Refresh Statistics** منتخب کریں۔ OSCAR ہر نوڈ کے OSCAR سروس کنٹرول اسٹریم کو اعداد و شمار تیار کرنے کی کمانڈ بھیجتا ہے۔ کسٹم تاریخیں صرف Custom Range کے لیے بھیجی جاتی ہیں؛ پری سیٹ رینجز سرور کی متعلقہ محفوظ/شماریاتی ونڈو استعمال کرتی ہیں۔
4. تکمیل کا انتظار کریں اور ہر قطار کا جائزہ لیں۔ صفر ایک واپس آنے والی یا غائب عددی قدر ہے، اس بات کا آزاد ثبوت نہیں کہ نوڈ قابلِ رسائی تھا۔ کسی بھی نوڈ-مخصوص ریفریش یا کنٹرول-اسٹریم خرابی کی تحقیق کریں۔

ویور فوری تبدیلی کے لیے پری سیٹ رینجز کو کیش کرتا ہے اور کامیاب پری سیٹ ریفریش کے بعد انہیں دوبارہ حاصل کرتا ہے۔ نتائج ہر نوڈ کے کنفیگر شدہ اعداد و شمار کے شیڈول، محفوظ سورس ڈیٹا، گھڑی/ٹائم زون کی درستگی، اور نیٹ ورک دستیابی پر منحصر ہوتے ہیں۔

- **Operational Analytics ٹیب (`/national-view?tab=analytics`):** کیشڈ بند-ماہ خلاصوں سے `120` ماہ (`10` سال) تک کے ٹریفک حجم، خصوصی الارم شرحوں، 3-اعشاری `99.x%` RPM اور کیمرہ اپ ٹائم SLAs، `24×7` شفٹ-اسٹافنگ ہیٹ میپس، اور `> 8 kph` رفتار کی تعمیل کا معائنہ کریں (سیکشن 10 کے ذریعے مکمل ورک بکس ایکسپورٹ کریں)۔
- **Operator Oversight ٹیب (`/national-view?tab=oversight`):** ایڈمنسٹریٹرز اور مجاز فیڈریشن سروس اکاؤنٹس `GET /sensorhub/oscar/diagnostics/operator-assessment` کے ذریعے پورٹ-بائی-پورٹ نگرانی کے خلاصے، چھ KPI کارڈز (بشمول **Neutron Bulk Clearances**)، فی آپریٹر ٹرائیج تاخیر، فعال اور تاریخی اکاؤنٹس، بلک ایڈجوڈیکیشن حفاظتی حدود، اور توجہ کے نشانات کا جائزہ لیتے ہیں۔
- **Fleet Benchmark ٹیب (`/national-view?tab=benchmark`):** ہر سائٹ کے `/sensorhub/oscar/diagnostics/national-summary` پے لوڈ میں نارملائزڈ آلات اور موبائل فرم ویئر قابلِ اعتمادیت رجحانات کے ساتھ ساتھ آف لائن رضاکارانہ پیئر JSON بینچ مارکنگ (`POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate`، صفر-PII Privacy Redaction Gate کے زیرِ نفاذ) شامل ہوتی ہے۔

![نیشنل ویو پر Operator Oversight ٹیب جو پورٹ-بائی-پورٹ اوورسائٹ خلاصہ، Neutron Bulk Clearances سمیت چھ KPI کارڈز، اور فعال و تاریخی اکاؤنٹس نیز توجہ کے نشانات کے ساتھ فی آپریٹر اسکور کارڈ دکھا رہا ہے](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/65-operator-assessment-oversight.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#38، 44s): آپریٹر اسسمنٹ، بلک ایڈجوڈیکیشن حفاظتی حدود اور نگرانی رپورٹس کا آڈٹ</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/38-operator-assessment-and-bulk-oversight.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/38-operator-assessment-and-bulk-oversight.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/38-operator-assessment-and-bulk-oversight.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/38-operator-assessment-and-bulk-oversight.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/38-operator-assessment-and-bulk-oversight.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![نیشنل ویو پر Operational Analytics ٹیب جو 10 سالہ 120 ماہ کا منظر مع کل آکیوپینسیز اور الارم شرح، RPM اور کیمرہ اپ ٹائم SLAs، اور 2017-01 تا 2026-12 ٹریفک و الارم شرح رجحان چارٹ دکھا رہا ہے](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/66-operational-analytics-multi-year.png)

![نیشنل ویو پر Fleet Benchmark ٹیب جو صفر-PII Privacy Redaction Gate پاس کرنے والا آف لائن رضاکارانہ پیئر JSON اپ لوڈ اور پورٹل آلات کے ماڈلز نیز موبائل ماڈل و فرم ویئر فی-1,000-گھنٹہ قابلِ اعتمادیت کا موازنہ دکھا رہا ہے](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/67-fleet-benchmark-cross-site.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#39، 51.5s): کثیر سالہ آپریشنل تجزیات، اپ ٹائم SLAs اور کراس-سائٹ فلیٹ بینچ مارکس کا تجزیہ</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/39-multi-year-operational-analytics-and-fleet-benchmarking.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 10. رپورٹ تیار کرنا (Report Generation)

![تیار شدہ RDS Site رپورٹ کے ساتھ رپورٹ جنریٹر](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/31-report-generator.png)

**Report Generator** (`/report`، ویور نیویگیشن میں **بار-چارٹ آئیکن** سے نشان زد) منتخب نوڈ کے `reports` بکٹ میں تازہ رپورٹس (`PDF`، `CSV`، `JSON`، یا `Excel (.xlsx)`) تیار کرتا ہے۔ **Generated Report** پین یا تو ایمبیڈڈ PDF یا براہِ راست ڈاؤن لوڈ کے ساتھ انٹرایکٹو ٹیبل پیش منظر دکھاتا ہے۔ ایڈمنسٹریٹرز اس صفحے سے پرائیویسی-تصدیق شدہ **Fleet Reliability Export** شارٹ کٹ بھی کھول سکتے ہیں۔

1. ایک **Node** منتخب کریں۔
2. **Report Scope** منتخب کریں:
   - **Entire Node**: منتخب نوڈ کی تمام لینز کو یکجا کرتا ہے۔
   - **Operational View**: رپورٹ کو منتخب Operational View کلید سے منسلک تمام لینز تک محدود کرتا ہے۔
   - **Specific Lanes**: آپ کو ایک یا زیادہ انفرادی لینز منتخب کرنے دیتا ہے (**Select All** پوری لین فہرست کو ٹوگل کرتا ہے)۔
3. **Report Type** منتخب کریں:
   - **RDS Site Report (`RDS_SITE`)**: سائٹ بھر کا ایگزیکٹو KPI خلاصہ، آکیوپینسی اور الارم شرحیں، خودکار ڈسپوزیشن تفصیل (`EML Suppressed (9999)`، `Extended Occupancy Gamma Alarm (9998)`، اور `Operator Review Required`)، خرابیوں کی تفصیل، اسٹوریج گنجائش، اور فی لین خلاصہ ٹیبل (بغیر دوہرے ڈیٹا ٹیبلز کے)۔
   - **Lane Report (`LANE`)**: منتخب دائرہ کار کے لیے فی لین آپریشنل KPIs، الارم اور خودکار ڈسپوزیشن (`9998`/`9999`) شرحیں، خرابیوں کی تفصیل، اور روزانہ ٹائم سیریز سرگرمی۔
   - **Event Report (`EVENT`)**: ٹائم سیریز چارٹس، ٹیبلز، اور **UpSet** کو-اَکرنس میٹرکس تیار کرنے کے لیے **Alarms and Occupancies**، **Alarms**، یا **State of Health** (`Gamma High`، `Gamma Low`، `Neutron High`، `Tamper`) منتخب کریں۔ ڈیٹا والے زمرے پہلے ظاہر ہوتے ہیں، اور کالم 18 سے آگے کے نایاب `SNM Present` تقاطعات ایک قرمزی **`Other SNM`** کالم میں یکجا ہو جاتے ہیں تاکہ عمودی SNM بارز ہمیشہ عین `SNM` سیٹ کل کے برابر رہیں۔
   - **Adjudication Report (`ADJUDICATION`)**: دائرہ کار میں موجود تمام لینز کے مجموعی **All Selected Lanes (`ALL_LANES`)** **Disposition** اور **Isotope Results** خلاصہ ٹیبلز سے شروع ہوتی ہے، جس کے بعد ہر منتخب لین کے لیے الگ الگ **Disposition** اور **Isotope Results** سیکشنز آتے ہیں۔
   - **Adjudication Details Extract (`ADJUDICATION_DETAILS`)**: انفرادی ایڈجوڈیکیشن جمع آوریوں کا مکمل سطر-بہ-سطر آڈٹ ایکسٹریکٹ (`Submission Time`، `Lane`، `Username`، `Occupancy Count`، `Adjudication Code`، `Feedback`، `Secondary Inspection Status`، `Isotopes`، `Vehicle ID`، `File Paths`، اور `Occupancy ID`)۔
   - **Vehicle Incident Report (`VEHICLE_INCIDENT`)**: نارملائزڈ Vehicle ID (آپریٹر ایڈجوڈیکیشنز اور OCR ریڈز میں ISO 6346 کنٹینر یا لائسنس پلیٹ، بشمول اختیاری فیڈریٹڈ نوڈ گزرگاہیں) کے لیے یکجا ملٹی-پاس ڈوزیئر۔ یہ انسیڈنٹ KPIs، زمانی پاس موازنہ (پرائمری سے `RS350` سیکنڈری ٹرانزٹس)، اوورلے شدہ گیما/نیوٹران پروفائلز، EML اور `WebID` نتائج، محفوظ شدہ کلیدی فریمز اور OCR کراپس، اور مکمل ایڈجوڈیکیشن ہسٹری کو یکجا کرتی ہے۔
   - **Subsystem Health & Maintenance History (`SUBSYSTEM_HEALTH`)**: طویل المدتی قابلِ اعتمادیت رپورٹ جو فعال اور تاریخی مینٹیننس انڈیکیٹرز (`DIAG-...`)، فی لین اپ ٹائم اور بیس لائن KPIs، موبائل اسپیکٹروسکوپک یونٹ کی صحت، ہوسٹ/UPS خلاصے، درج شدہ مینٹیننس سروس اینوٹیشنز، اور **Automated Post-Maintenance Before/After Verification** کے فرق اور ایسکلیشن نتائج کا خلاصہ پیش کرتی ہے۔ `PDF`، `CSV`، `JSON`، اور `Excel (.xlsx)` سب میں صفر DuckDB کوئریز کے ساتھ براہِ راست محدود ماہانہ شاردز سے پڑھتی ہے۔
   - **Operator Assessment Report (`OPERATOR_ASSESSMENT`)**: اسٹریمنگ 4-فارمیٹ نگرانی رپورٹ (`.xlsx` میں `Summary`، `Operators`، اور `Bulk Batches` شیٹس) جو فی آپریٹر ابتدائی ٹرائیج تاخیر، ڈسپوزیشن تقسیم، بلک ایڈجوڈیکیشن حفاظتی حدود، توجہ کے نشانات، اور کثیر-کارکن ابتدائی ٹرائیج بمقابلہ ری-ایڈجوڈیکیشن و سپروائزر جائزے کا خلاصہ دیتی ہے۔ صفر DuckDB اوپنز کے ساتھ کمپیکٹ ماہانہ آپریٹر رول اپس سے پڑھتی ہے۔
   - **Operational Analytics Report (`OPERATIONAL_ANALYTICS`)**: اسٹریمنگ 4-فارمیٹ کثیر سالہ تجزیاتی رپورٹ (`.xlsx` میں `Site Summary`، `Trend Series`، `Lane SLA & Speed`، `24x7 Shift Heatmap`، اور `Speed Distribution` شیٹس) جو تھرو پٹ، خصوصی الارم تجزیہ، 3-اعشاری `99.x%` RPM اور کیمرہ اپ ٹائم SLAs، `24×7` شفٹ-اسٹافنگ ہیٹ میپ، اور `> 8 kph` رفتار کی تعمیل (`> 100 kph` فوٹو-بیم خرابیوں کو سختی سے خارج کر کے) کا احاطہ کرتی ہے۔ صفر SQL انڈیکس نمو اور صفر DuckDB اوپنز کے ساتھ کیشڈ بند-ماہ آپریشنل خلاصوں سے پڑھتی ہے۔
4. **Export Format** منتخب کریں: **PDF**، **CSV**، **JSON**، یا **Excel (`.xlsx`)**۔
5. **Last 24 Hours**، **Last 7 Days**، **Last 30 Days**، **This Month**، یا **Custom Range** منتخب کریں۔ کسٹم کے لیے آغاز اور اختتام دونوں تاریخ/وقت درکار ہوتے ہیں، اور اختتام آغاز سے پہلے نہیں ہو سکتا۔
6. **Generate Report** منتخب کریں۔ رپورٹ مکمل ہونے تک صفحہ کھلا رکھیں۔
7. دائیں جانب کے پین میں تیار شدہ رپورٹ کا جائزہ لیں:
   - **PDF** رپورٹس براؤزر زوم، پرنٹ، اور ڈاؤن لوڈ کنٹرولز کے ساتھ براہِ راست ایمبیڈڈ PDF ویور میں رینڈر ہوتی ہیں۔
   - **CSV**، **JSON**، اور **Excel (`.xlsx`)** رپورٹس **Download** بٹن کے ساتھ ان لائن ٹیبل پیش منظر دکھاتی ہیں (بہت بڑے کثیر سالہ ایکسپورٹس پیش منظر کے حجم کا نوٹس دکھاتے ہیں جبکہ **Download** ہمیشہ مکمل فائل حاصل کرتا ہے)۔

### کثیر سالہ ایکسپورٹ حدود اور فارمیٹ کا طرزِ عمل

- **مکمل کثیر سالہ ایکسپورٹس (`CSV`، `JSON`، اور `Excel (.xlsx)`):** کثیر سالہ ادوار (بشمول 10 سالہ `ADJUDICATION` اور `ADJUDICATION_DETAILS` ایکسٹریکٹس) میں ہر مطابقت رکھنے والی قطار کو **صفر قطار کٹوتی** کے ساتھ براہِ راست ڈسک پر اسٹریم کرتے ہیں۔
- **پرنٹ ایبل `PDF` تفصیلی قطار حد (`10,000` قطاریں):** PDF فائلوں کو پرنٹ ایبل اور تیز رکھنے کے لیے تفصیلی PDF ٹیبلز **`10,000` قطاروں** تک محدود رہتے ہیں۔ جب مطابقت رکھنے والی قطاریں `10,000` سے تجاوز کر جائیں تو PDF ایک واضح انتباہی نوٹ دکھاتی ہے جو آپریٹرز کو مکمل ریکارڈ سیٹ کے لیے **`CSV`**، **`JSON`**، یا **`Excel (.xlsx)`** ایکسپورٹ کرنے کی ہدایت کرتا ہے۔
- **کثیر سالہ `Event` (`EVENT`) PDFs کے لیے خودکار ماہانہ رول اپ:** جب کوئی `EVENT` PDF کئی برسوں پر محیط ہو تو OSCAR خودکار طور پر روزانہ سیریز کو **ماہانہ خلاصوں** میں یکجا کر دیتا ہے تاکہ رجحان چارٹس اور ٹیبلز مختصر اور قابلِ مطالعہ رہیں۔

ہر رپورٹ کی درخواست ایک تازہ فائل تیار کرتی ہے اور اسی نوڈ، قسم، فارمیٹ، اور ٹائم ونڈو والی کسی بھی سابقہ فائل کو اوور رائٹ کر دیتی ہے تاکہ نئی درج شدہ آکیوپینسیز یا ایڈجوڈیکیشنز ہمیشہ فوری شامل ہوں۔ رپورٹس صرف محفوظ شدہ ڈیٹا کی عکاسی کرتی ہیں؛ غائب یا میعاد ختم ہو چکے سورس ڈیٹا کو رپورٹ جنریٹر دوبارہ تشکیل نہیں دے سکتا۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#16، 19.6s): نیشنل ویو اعداد و شمار کا تجزیہ اور کثیر فارمیٹ رپورٹس کی تیاری</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/16-national-statistics-and-reports.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/16-national-statistics-and-reports.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/16-national-statistics-and-reports.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/16-national-statistics-and-reports.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/16-national-statistics-and-reports.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 11. نوڈ فیڈریشن (Node Federation)

![نوڈ فیڈریشن](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/32-node-federation.png)

**Servers / Nodes** صفحہ (`/servers`، ویور نیویگیشن میں **بادل آئیکن** سے نشان زد) ایک ہی ویور کو متعدد OSCAR/OpenSensorHub نوڈز سے کوئری کرنے کی سہولت دیتا ہے۔ براؤزر سے اخذ کردہ مقامی نوڈ ڈیفالٹ ہوتا ہے اور اسے حذف نہیں کیا جا سکتا۔ ریموٹ نوڈز شامل، ترمیم، یا حذف کیے جا سکتے ہیں۔

### 11.1 نوڈ شامل کریں یا ترمیم کریں

1. ایک منفرد **Name** اور نوڈ **Address** (ہوسٹ نام یا IP، `http://` یا `https://` کے بغیر) درج کریں۔
2. **Port** درج کریں (معیاری HTTPS گیٹ وے یا Federation Token موڈ پر جڑنے کے لیے `443`؛ غیر-پراکسیڈ SensorHub HTTP لسنر سے براہِ راست جڑنے کے لیے `8282`)۔
3. **Connected Systems API Endpoint** درج کریں؛ ڈیفالٹ `/api` ہے۔ یہ مقررہ SensorHub روٹ `/sensorhub` کے آخر میں جڑ جاتا ہے۔
4. HTTPS/WSS/MQTTS کے لیے **Use a secure connection** فعال کریں۔ جب بھی ریموٹ اینڈپوائنٹ TLS کو سپورٹ کرے اسے استعمال کریں؛ ایڈریس/سرٹیفکیٹ نام مطابقت رکھنا چاہیے۔
5. **Authentication Method** منتخب کریں (یا فارم کے اوپر **Use Federation Token (`oscar_fed_...`)** پر کلک کریں، یا **Users & Access -> Federation Tokens** سے براہِ راست `/servers?auth=bearer` کھولیں):
   - **Interactive Browser Session (Cookie / Passkey / SSO)** (ڈیفالٹ): ایک مبہم `HttpOnly` سیشن کوکی قائم کرنے کے لیے ایک بار **Username** اور **Password** درج کریں؛ ویور توثیق کے فوراً بعد درج کردہ پاس ورڈ ضائع کر دیتا ہے۔
   - **Federation Service Token (`oscar_fed_...`)** (غیر نگرانی شدہ National View اور ملٹی-پاس وہیکل سرچ فیڈریشن کے لیے تجویز کردہ): ریموٹ نوڈ پر **Users & Access -> Federation Tokens** کے تحت ایک قابلِ منسوخی `Viewer` یا `Operator` ٹوکن بنائیں اور اسے **Federation Service Token** میں پیسٹ کر دیں۔ `oscar_fed_...` ٹوکن پیسٹ کرنے سے فارم خودکار طور پر Federation Token + HTTPS `443` موڈ میں منتقل ہو جاتا ہے اور انسانی پاس ورڈز شیئر کیے بغیر HTTP API درخواستوں اور لائیو MQTT اسٹریمز دونوں کی توثیق کرتا ہے۔
   - **Basic-only node**: صرف اس وقت استعمال کریں جب کسی ایسے پرانے OpenSensorHub سرور سے جڑنا ہو جس میں سیشن یا ٹوکن اینڈپوائنٹس نہ ہوں؛ `Basic` اسناد ری لوڈ تک صرف میموری میں رہتی ہیں۔
6. **Add Node** یا **Save** منتخب کریں۔ OSCAR پہلے مکمل Connected Systems اینڈپوائنٹ کی جانچ کرتا ہے اور ہر کنفیگر شدہ نوڈ کارڈ پر توثیق موڈ بیج (`Browser Session`، `Federation Token`، یا `HTTP Basic`) دکھاتا ہے۔ غیر قابلِ رسائی یا غیر مجاز نوڈ محفوظ نہیں کیا جاتا۔ **Cancel** ترامیم ترک کر دیتا ہے۔

محفوظ شدہ نوڈ کنفیگریشن میں نام، نیٹ ورک اینڈپوائنٹس، TLS/توثیق موڈ، اور نقشہ میٹا ڈیٹا شامل ہوتے ہیں۔ یوزر نیمز اور پاس ورڈز کو جان بوجھ کر براؤزر اسٹوریج سے خارج رکھا جاتا ہے، بشمول اس وقت جب پرانی محفوظ اندراجات دوبارہ لوڈ ہوں۔ سیشن کوکی کا انتظام ریموٹ سرور کرتا ہے؛ `Basic`-اونلی اسناد ری لوڈ کے بعد دوبارہ درج کرنی پڑتی ہیں۔

دوہرے نام اور دوہرے ایڈریس/پورٹ جوڑے مسترد کر دیے جاتے ہیں۔ **Edit** نوڈ میں تبدیلی کرتا ہے؛ **Delete** ریموٹ نوڈ کو اس براؤزر کی فیڈریشن فہرست سے ہٹاتا ہے لیکن ریموٹ سرور یا اس کا ڈیٹا حذف نہیں کرتا۔ ریموٹ نوڈ کے لیے ضروری ہے کہ وہ حسبِ ضرورت ویور کے اوریجن، اسناد، API/بکٹ راستوں، WebSocket/MQTT ٹریفک، اور سرٹیفکیٹ اعتماد کی اجازت دے۔

### 11.2 فیڈریشن کی تصدیق کریں

1. تصدیق کریں کہ نوڈ بغیر کسی خرابی کے **Nodes** میں ظاہر ہوتا ہے۔
2. Dashboard/Events کھولیں اور تصدیق کریں کہ اس کی لینز اور آکیوپینسیز ریموٹ نوڈ کا نام دکھاتی ہیں۔
3. National کھولیں اور اعداد و شمار ریفریش کریں؛ ہر قابلِ رسائی کنفیگر شدہ نوڈ کے لیے ایک قطار ہونی چاہیے۔
4. اس نوڈ کے لیے مخصوص رپورٹ تیار کریں اور اس نوڈ سے ایک ایونٹ کھولیں تاکہ صرف لاگ اِن ہی نہیں بلکہ Connected Systems، کنٹرول، بکٹ، اور میڈیا رسائی کی بھی تصدیق ہو سکے۔
5. ری لوڈ کے بعد تصدیق کریں کہ سیشن-اہل نوڈز دوبارہ منسلک ہو جاتے ہیں۔ کسی بھی `Basic`-اونلی نوڈ کے لیے اسناد دوبارہ درج کریں۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#08، 16.9s): OSCAR Viewer میں سائن اِن کریں، زبان بدلیں اور نوڈز کا انتظام کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/08-viewer-signin-language-and-nodes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/08-viewer-signin-language-and-nodes.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/08-viewer-signin-language-and-nodes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/08-viewer-signin-language-and-nodes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/08-viewer-signin-language-and-nodes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 11.3 کثیر-نوڈ گاڑی تلاش، یکجا انسیڈنٹ رپورٹس اور مرکزی صارف منسوخی

- **کراس-سائٹ گاڑی تلاش اور رپورٹس:** ایک بار ریموٹ پورٹلز `oscar_fed_...` فیڈریشن سروس ٹوکنز کے ذریعے منسلک ہو جائیں، تو **Events -> Compare Passes** بیک وقت تمام قابلِ رسائی نوڈز پر نارملائزڈ ISO 6346 کنٹینر IDs اور لائسنس پلیٹس کو باہم مربوط کرتا ہے۔ **Report Generator** میں **Vehicle Incident Report (`VEHICLE_INCIDENT`)** پر **Include correlated passes from federated nodes** منتخب کرنے سے ایک واحد `PDF`، `CSV`، `JSON`، یا `Excel (.xlsx)` ڈوزیئر تیار ہوتا ہے جو ہر گزرگاہ پر اس کے اصل نوڈ اور لین کی مہر لگاتا ہے۔
- **فوری مرکزی صارف منسوخی:** [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub) استعمال کرنے والی ڈپلائمنٹس پر، Authentik (**Directory -> Users**) میں کسی سبکدوش صارف کو غیر فعال یا حذف کریں۔ ریموٹ رسائی بغیر کسی پولنگ تاخیر کے گیٹ وے پر فوراً بند ہو جاتی ہے، اور ایڈمنسٹریٹرز **Users & Access -> Users & Roles** میں کسی بھی کیشڈ صارف کی قطار ہٹا سکتے ہیں (مقامی آف لائن `Passkey` LAN پر آزاد رہتے ہیں)۔

![کثیر-نوڈ گاڑی تلاش اور موازنہ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/41-multi-node-vehicle-search.png)

![یکجا کثیر-نوڈ وہیکل انسیڈنٹ رپورٹ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/42-multi-node-incident-report.png)

![مرکزی SSO صارف آف بورڈنگ اور منسوخی](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/43-sso-user-revocation.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#20، 28.4s): ملٹی سائٹ نوڈز فیڈریٹ کریں، پورٹلز میں گاڑیاں تلاش کریں اور رپورٹس بنائیں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/20-multi-node-federation-vehicle-search-and-report.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#21، 24.0s): Authentik SSO Passkey صارفین کی آن بورڈنگ اور تمام تہوں پر رسائی کی منسوخی</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/21-federated-sso-passkey-onboarding-and-revocation.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 12. ڈیٹا ریٹینشن اور اسٹوریج کا طرزِ عمل

OSCAR 4.6.9 (Empanada) ایک ٹائرڈ PostgreSQL 19.0 + PostGIS 3.7.0 اور Apache Parquet V2 اسٹوریج آرکیٹیکچر استعمال کرتا ہے جو 10 سالہ، 50-لین آپریشن کے لیے ڈیزائن کیا گیا ہے:

- **ٹائرڈ PostgreSQL اور Parquet اسٹوریج (`PARQUET_PRIMARY`):** `PARQUET_PRIMARY` ہی OSCAR 4.6.9 کا واحد اسٹوریج موڈ ہے (عارضی ٹریننگ سینڈ باکس بھی کولڈ آرکائیونگ غیر فعال رکھ کر `PARQUET_PRIMARY` میں چلتا ہے)۔ آپریشنل، شواہدی، اور موبائل ڈیٹیکٹر آؤٹ پٹس 30 منٹ کی PostgreSQL اسٹیجنگ ونڈوز میں آتے ہیں اور ہر ونڈو بند ہونے کے پانچ منٹ بعد خودکار طور پر کمپریسڈ Apache Parquet V2 فائلوں میں آرکائیو ہو جاتے ہیں—جس سے ایک بار لکھے جانے والے تیز رفتار ٹیلی میٹری ڈیٹا کو کمپیکٹ اور قابلِ تلاش ایونٹ آرکائیوز (`RAW_EVENTS` -> `DAILY_EVENTS` -> `MONTHLY_EVENTS`) سے الگ کر دیا جاتا ہے۔ عین قطار اور سالمیت کی تصدیق کے بعد مکمل شدہ اسٹیجنگ پارٹیشنز خودکار طور پر ڈراپ ہو جاتے ہیں تاکہ PostgreSQL چھوٹا رہے۔ آرکائیو شدہ واقعات کی ایڈجوڈیکیشنز اور ری-ایڈجوڈیکیشنز تاریخی Parquet فائلوں کو دوبارہ لکھے بغیر صاف طور پر لاگو ہوتی ہیں، اور ہر حذف کا عمل fail-closed انداز میں آرکائیو کی ملکیت، سالمیت، اور فعال قانونی ہولڈز کی تصدیق کرتا ہے۔
- **براہِ راست ڈیلی فائل جرنل:** ہر RPM ڈرائیور خام پورٹل پیغامات کو ہم وقت طور پر کریش سے قابلِ بحالی بائنری جرنل میں لکھتا ہے اور ہر مکمل کیلنڈر دن کو ایک ناقابلِ تبدیلی CSV مع SHA-256 مینی فیسٹ کے طور پر شائع کرتا ہے۔ ڈیلی فائلیں PostgreSQL یا Parquet میں تہرے اسٹوریج کے بغیر براہِ راست جرنل میں اسٹریم ہوتی ہیں، اور **Event Details** اور **Lane View** آج کے فعال جرنل اور مکمل شدہ دنوں کی CSV فائلوں دونوں کو بلاتعطل فراہم کرتے ہیں (بشمول آدھی رات کو عبور کرنے والی ونڈوز)۔ مہر بند جرنل سیگمنٹس مصدقہ اشاعت کے بعد 30 دن تک محفوظ رہتے ہیں، اور اس میں اختیاری بیک اپ تصدیقی گیٹ (`requireBackupBeforeSealedJournalDeletion`) بھی شامل ہے۔ ڈیٹابیس ریٹینشن کو کبھی اس جرنل کا متبادل نہیں بننا چاہیے۔
- **محفوظ کردہ الارم ویڈیو اور 5-فریم میڈیا:** ہر آکیوپینسی ریکارڈنگ اپنی عین لین، کیمرے، ٹائم اسٹیمپ، اور ریکارڈنگ جنریشن سے منسلک ہوتی ہے؛ ناکام، غیر-الارم، یا جزوی ریکارڈنگز کو کسی دوسرے ایونٹ سے جوڑنے کے بجائے صاف طور پر ہٹا دیا جاتا ہے۔ اہل الارم کلپس غیر ہم وقت طور پر پانچ مصدقہ JPEGs میں تبدیل ہو جاتے ہیں (ٹائمنگ اور پریشر ڈیفالٹس کے لیے سیکشن 4.3 اور 4.4 دیکھیں)، سورس MP4 کو 24 گھنٹے کی رول بیک گریس مدت کے لیے محفوظ رکھتے ہیں، اور وسطی کلیدی فریم (`frame-03.jpg`) کو برقرار رکھتے ہوئے 30 دن بعد ثانوی فریمز حذف کر دیتے ہیں۔ اسٹوریج-پریشر کلین اپ صرف مکمل اہل میڈیا سیٹس ہٹاتا ہے اور کبھی ڈیلی فائلیں، رپورٹس، ایڈجوڈیکیشنز، قانونی ہولڈز، یا Parquet آرکائیوز حذف نہیں کرتا۔
- **پیش گوئی پر مبنی سب سسٹم ہیلتھ، آپریٹر اور آپریشنل رول اپس (`<stateDir>/subsystem-health/`):** محدود `O(1)` فی گھنٹہ رول اپس، کیشڈ بند-ماہ آپریشنل تجزیاتی خلاصے (`operational-analytics-cache.v1.json.gz`)، کمپیکٹ ماہانہ آپریٹر اسسمنٹ رول اپس، سروس اینوٹیشنز، اور انڈیکیٹر تصدیقی اسٹیٹ ایٹامک JSON فائلوں اور کمپریسڈ ماہانہ NDJSON شاردز (`YYYY-MM.ndjson.gz`) کے طور پر محفوظ رہتے ہیں، جن سے صفر بڑھنے والے SQL انڈیکسز، صفر ڈیٹابیس اسکیما مائیگریشنز، اور انٹرایکٹو UI یا رپورٹ درخواستوں پر صفر DuckDB اوپنز ہوتے ہیں۔
- **بیک اپس، اپ گریڈز اور منظم شٹ ڈاؤن:** OSCAR کے زیرِ انتظام بیک اپس ڈیفالٹ طور پر غیر فعال ہوتے ہیں؛ جن سائٹس کو OSCAR کے زیرِ انتظام ریکوری اسنیپ شاٹ درکار ہو وہ ایک مخصوص مطلق بیک اپ پاتھ پر `single` موڈ منتخب کر سکتی ہیں (انکرپشن کی کو الگ سے محفوظ رکھتے ہوئے)۔ صرف ریلیز لانچر استعمال کریں (`archive status`، `archive verify`، ہولڈز، پورٹیبل ایکسپورٹ، ٹوکنائزڈ پرج، اور `single`-موڈ `backup`/`backup-verify`)—کبھی کیٹلاگ شدہ فائلیں دستی طور پر حذف نہ کریں۔ 4.0 سے پہلے کی پائلٹ سائٹس تازہ `oscar init` انجام دیتی ہیں، جبکہ تمام `4.0.x -> 4.x -> 5.x` ریلیزز خودکار رول بیک حفاظت کے ساتھ اپنی جگہ (in-place) صاف طور پر اپ گریڈ ہوتی ہیں۔ `stop` اور `restart` کے لیے ہمیشہ ریلیز لانچر استعمال کریں (کبھی غیر محدود `docker compose stop`/`restart` نہیں) تاکہ گیٹ وے پہلے بند ہو، PostgreSQL آن لائن رہتے ہوئے OSCAR ڈرین ہو، اور PostgreSQL آخر میں بند ہو؛ مقامی UPS منظم شٹ ڈاؤن بھی اسی منظم ڈرین کے ساتھ ایک واضح PostgreSQL `CHECKPOINT;` پر عمل کرتا ہے۔
- **اسکیل-محفوظ بکٹ لسٹنگز:** Bucket Storage محدود کرسر پیجینیشن نافذ کرتا ہے اور حجم نیز کٹوتی کے ہیڈرز (`X-OSCAR-Truncated`، `X-OSCAR-Object-Size`) ظاہر کرتا ہے، اور زیادہ تعداد والے بکٹس (`videos`، `dailyfiles`، `ocr`) پر غیر محدود مکمل-بکٹ لسٹنگز کو HTTP `400` کے ساتھ مسترد کر دیتا ہے تاکہ کثیر سالہ آرکائیوز کبھی سرور میموری ختم نہ کر دیں۔

ریٹینشن، ڈیٹابیس انتخاب، اسٹوریج پاتھس، بیک اپ موڈ، یا **Delete Data on Lane Removal** تبدیل کرنے سے پہلے، سائٹ کے شواہد، پرائیویسی، قانونی ہولڈ، ریکوری، اور ریکارڈز تلف کرنے کے تقاضوں کی تصدیق کریں۔ پیکجڈ `documentation/` اسٹوریج گائیڈز مستند رن بکس ہیں۔

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#01، 11.2s): OSCAR ڈپلائمنٹ، ایڈمن اسناد اور TLS کی انیشلائزیشن</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/01-deployment-init-and-credentials.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/01-deployment-init-and-credentials.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/01-deployment-init-and-credentials.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/01-deployment-init-and-credentials.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/01-deployment-init-and-credentials.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#02، 12.8s): صاف ریلیز ڈائریکٹری میں OSCAR کو اپ گریڈ کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/02-clean-directory-upgrade.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/02-clean-directory-upgrade.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/02-clean-directory-upgrade.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/02-clean-directory-upgrade.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/02-clean-directory-upgrade.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#03، 11.4s): Parquet کولڈ ٹائر آرکائیوز اور سنگل اسنیپ شاٹ بیک اپ کی تصدیق</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/03-archive-and-snapshot-backup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/03-archive-and-snapshot-backup.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/03-archive-and-snapshot-backup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/03-archive-and-snapshot-backup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/03-archive-and-snapshot-backup.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

مسلسل (Continual) اور وقتی (Occasional) USB NVMe بیک اپ ڈرائیوز کا معائنہ کرنے اور محفوظ فیلڈ ایجیکٹ چلانے کے لیے **USB Backups** (`/usb-backups`، **USB-ٹرائیڈنٹ آئیکن** سے نشان زد) کھولیں۔ OCR پیکس، **Map** (`/map`، **میپ-پن آئیکن**) پر آف لائن علاقائی `.pmtiles` بیس میپس، کارگو NII شیئرز، اور اپ گریڈ-محفوظ **Predictive Maintenance** `.json` پیکس یا `.jar`/`.zip` SPI پلگ انز کو ہاٹ-سواپ کرنے کے لیے **Runtime Extensions** (`/extensions`، **پزل-پیس آئیکن** سے نشان زد) کھولیں۔ ایڈمنسٹریٹرز براؤزر **Visual 20-Rule Threshold Editor** (`/extensions?tab=diagnostics`، جو `/var/lib/oscar/extensions/diagnostics/` میں 1-کلک **Reset to Shipped Default** کے ساتھ محفوظ رہتا ہے) میں براہِ راست تمام 20 بلٹ اِن اصولوں کو بھی ایڈجسٹ کر سکتے ہیں۔

**زیرو-SSH ہوسٹ ایڈمنسٹریشن (`/health?tab=infrastructure` اور `/sensorhub/oscar/host-admin/*`):** جب الگ تھلگ ہوسٹ ایجنٹ (Ubuntu 24.04/26.04 LTS پر `oscar-host-admin.sh` یا Windows 11 + WSL 2 پر `oscar-host-admin.ps1`) فعال ہو، تو ایڈمنسٹریٹرز SSH کے بغیر اور **صفر `docker.sock` رسائی** کے ساتھ براہِ راست **Status of Health -> Host, Power & Rules** سے **19 سختی سے اجازت یافتہ ہوسٹ کارروائیاں** چلا سکتے ہیں۔ معاونت یافتہ اعمال میں UPS پالیسی اور ڈرائی رن (`ups-status`، `ups-configure`، `ups-disable`، `ups-dry-run`)، TLS Root CA ڈاؤن لوڈ اور SAN ریفریش (`tls-refresh`)، اور آرکائیو تصدیق مع قانونی ریٹینشن ہولڈز (`archive-status`، `archive-verify`، `archive-hold-list`، `archive-hold-create`، `archive-hold-release`) شامل ہیں۔ ان میں ہوسٹ تیاری (`host-check`)، ہوسٹ ہیلتھ ریفریش (`host-health-refresh`)، ریڈیکٹڈ کنٹینر لاگز (`container-logs`)، صرف-پڑھنے والی Sensor-LAN دریافت (`discover-devices`)، Zero-Trust Hub اندراج (`remote-access-status`، عارضی `0600` کی علیحدگی کے ساتھ `remote-access-enroll`)، اور CAS RPM پراکسی لائف سائیکل (`rpm-proxy-status`، `rpm-proxy-restart`، `rpm-proxy-stop`) بھی شامل ہیں۔ Ubuntu Linux ہوسٹس پر `/health?tab=infrastructure` مزید `/boot` کی خالی جگہ، زیر التوا Ubuntu اور Docker CE سیکیورٹی اپ ڈیٹس، ریبوٹ کی ضرورت، APT کیش کی عمر اور Ubuntu LTS EOL تاریخ بھی دکھاتا ہے، اور `sudo bash oscar.sh os-patch` کے تحت Linux کے لیے مخصوص `os-patch-check`، `os-patch-apply` (`PATCH` تصدیق اور LUKS2/TPM2 تحفظ کے ساتھ)، اور `os-patch-export-manifest` فراہم کرتا ہے (ایئر گیپڈ سائٹس کے لیے GPG تصدیق شدہ آف لائن بنڈلز کے ساتھ)۔ تخریبی (destructive) اور بوٹ اسٹریپ کارروائیاں سختی کے ساتھ صرف ہوسٹ CLI تک محدود رہتی ہیں۔

![مسلسل اور وقتی USB NVMe بیک اپس مینیجر](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/45-usb-backups-manager.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#24، 16.7s): مسلسل اور وقتی USB NVMe بیک اپس اور محفوظ فیلڈ ایجیکٹ کا انتظام</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/24-continual-and-occasional-usb-backups.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/24-continual-and-occasional-usb-backups.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/24-continual-and-occasional-usb-backups.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/24-continual-and-occasional-usb-backups.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/24-continual-and-occasional-usb-backups.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![پلگ ایبل رن ٹائم ایکسٹینشنز اور علاقائی پیکس ہب](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/46-runtime-extensions-hub.png)

![میپ ویو پر ایئر گیپڈ آف لائن PMTiles علاقائی بیس میپ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/47-offline-pmtiles-basemap.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#25، 20.7s): پلگ ایبل OCR پیکس اور ایئر گیپڈ علاقائی .pmtiles بیس میپس تبدیل کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/25-pluggable-runtime-extensions-and-pmtiles.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![رن ٹائم ایکسٹینشنز کے تحت بصری Predictive Maintenance رول اور تھریش ہولڈ ایڈیٹر جو تمام 20 بلٹ اِن اصول، فی رول فعالی ٹوگلز، اور محدود min/max پیرامیٹر ان پٹس دکھا رہا ہے](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/68-diagnostics-visual-rule-editor.png)

![اسٹیٹس آف ہیلتھ پر Zero-SSH Host Administration Console جو منسلک برج بیج، کنٹینرز کے اندر صفر docker.sock انڈیکیٹر، Windows پر Compact WSL Virtual Disk کنٹرول سمیت تمام چھ اجازت یافتہ سیکشنز، اور حالیہ Host-Admin Tasks دکھا رہا ہے](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/69-host-admin-zero-ssh-console.png)

![Zero-SSH ہوسٹ ایڈمنسٹریشن کنسول میں Ubuntu Host OS اور Docker سیکیورٹی پیچنگ سیکشن، جو /boot خالی جگہ، زیر التواء سیکیورٹی اپ ڈیٹس، Docker ہولڈز، LTS EOL، اپ ڈیٹ چیک، ایئر گیپڈ مینی فیسٹ ایکسپورٹ، اپ ڈیٹ اطلاق اور محفوظ کنٹینر لاگز دکھاتا ہے](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/75-ubuntu-os-docker-security-patching.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#40، 69s): Predictive Maintenance اصولوں کو بصری طور پر ایڈجسٹ کریں اور Zero-SSH ہوسٹ ایڈمنسٹریشن چلائیں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/40-visual-diagnostic-rule-editor-and-host-admin-console.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Windows 11 ڈیڈیکیٹڈ ایڈمن OSCAR Maintenance Utility GUI جو بغیر مشترکہ پاس ورڈ کے Multi-Admin S4U Broker ڈیلیگیشن، لائیو OSCAR-Linux گیسٹ کیفیت اور نان-اسپارس VHDX سَلیک خلاصہ، Cancel Wait کے ساتھ WAITING_FOR_BACKUP بینر، تمام آٹھ گائیڈڈ بٹن اور لائیو کنسول آؤٹ پٹ دکھا رہا ہے](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/70-windows-maintenance-utility-gui.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#23، 53 سیکنڈ): Windows 11 WSL 2 ہوسٹس تیار کرنا، GUI مینٹیننس چلانا اور 100% OCR کا درست پیمانہ طے کرنا</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/23-windows-wsl2-host-readiness-and-ocr-scaling.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#26، 15.6s): Ubuntu 24.04 کو آف سائٹ اسٹیج کریں اور ایئر گیپڈ پورٹل سب نیٹس پر منتقل کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/26-ubuntu-hotel-staging-and-airgapped-cutover.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### کارگو غیر مداخلتی معائنہ (`WCO UFF` 2.0 اور 3.0) شیئر اور 16-بٹ ریڈیوگراف معائنہ

کارگو UFF شیئر انضمام **ڈیفالٹ طور پر غیر فعال** (`enabled = false`) ہوتا ہے تاکہ علیحدہ RPM پورٹلز کو صفر اضافی UI کنٹرولز، پسِ منظر جابز، یا نیٹ ورک پولز نظر آئیں۔ شیئر انضمام بند ہونے پر بھی، آپریٹرز **Secondary Inspection** میں **Upload Files** کے ذریعے ضرورت کے وقت مقامی `.uff` فائلیں (`up to 200 MB`) معائنہ کر سکتے ہیں (جو خودکار طور پر `WebID` کے لیے کوئی بھی ایمبیڈڈ `.n42` اسپیکٹرم اخذ کرتا ہے اور غیر ترمیم شدہ **Vehicle ID** فیلڈز پُر کر دیتا ہے)۔

کارگو ایکس رے NII اسکینرز (`UFF 2.0` یا `UFF 3.0.0`) کے ساتھ چلنے والے پورٹلز کے لیے:

- **صرف-پڑھنے والا SMB شیئر سیٹ اپ:** **Runtime Extensions** (`/extensions`، **پزل-پیس آئیکن**) **-> Cargo NII (WCO UFF)** کھولیں، صرف-پڑھنے والا SMBv2/SMBv3 شیئر درج کریں (مثلاً `\\nas.port.local\oscar-uff`؛ اسناد اسٹوریج پر انکرپٹ اور سپورٹ بنڈلز میں ریڈیکٹ ہوتی ہیں)، **Test Connection** پر کلک کریں، اور **Save & Apply** پر کلک کریں۔
- **غیر ہم وقت تازہ ترین-اوّل شاردڈ انڈیکسنگ:** شیئر دریافت اور ریفریش UI کو روکے بغیر پسِ منظر میں غیر ہم وقت طور پر چلتے ہیں، اور بڑے پورٹ NAS شیئرز پر فولڈرز کو **تازہ ترین-اوّل** ترتیب میں اسکین کرتے ہیں (`OSCAR_UFF_MAX_INDEXED_FILES` کے ذریعے ڈیفالٹ `500,000`-فائل حد، `1`–`2,000,000` تک قابلِ ترتیب، جس میں تازہ ترین `50,000` خلاصے میموری میں ہاٹ رکھے جاتے ہیں)۔ OSCAR کنٹینر-ID فلٹرنگ کے ساتھ ماہانہ شاردڈ انڈیکس فائلیں محفوظ رکھتا ہے تاکہ کثیر سالہ شیئرز پر تلاش تیز رہے۔
- **آپریٹر کٹوتی انتباہی بینر:** اگر شیئر میں کنفیگر شدہ فائل حد سے زیادہ `.uff` آرکائیوز موجود ہوں، تو OSCAR **Runtime Extensions -> Cargo NII (WCO UFF)** اور **Cargo UFF Share Browser** دونوں میں ایک واضح انتباہی بینر دکھاتا ہے جو انڈیکس شدہ بمقابلہ دریافت شدہ کل تعداد بتاتا ہے تاکہ آپریٹرز جان سکیں کہ حد سے پرانے اسکینز خارج ہیں۔
- **باہمی مطابقت، 16-بٹ ایکس رے جائزہ اور زیرو-ڈاؤن لوڈ لنکنگ:** آپریٹرز کنٹینر یا پلیٹ کے ذریعے خودکار طور پر اسکینز کو مربوط کر سکتے ہیں (بشمول **1-حرفی فزی OCR میچنگ** `OCR ±1`)، اسکینر لین اور الارم ونڈو کے لحاظ سے براؤز کر سکتے ہیں (**Browse Cargo UFF**)، یا **Events** (`/event-log`) میں UFF UUID یا `.uff` پاتھ پیسٹ کر کے غیر لیبل شدہ **Tier-1** اسکینز تلاش کر سکتے ہیں۔ بلٹ اِن ویور 16-بٹ TIFF ریڈیوگرافس کو **HEMD** میٹریل بینڈز (`Z_eff`) کے ساتھ RPM گیما/نیوٹران پروفائل کے ہم آہنگ دکھاتا ہے اور NAS سے بڑے آرکائیوز ڈاؤن لوڈ کیے بغیر اسکینز کو ایڈجوڈیکیشنز سے لنک کرتا ہے۔

![رن ٹائم ایکسٹینشنز میں کارگو NII صرف-پڑھنے والا SMB شیئر کنفیگریشن](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/48-cargo-uff-smb-share-extension.png)

![کارگو UFF شیئر براؤزر اور 1-حرفی فزی OCR مطابقت](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/50-cargo-uff-smb-picker-and-fuzzy-ocr.png)

![16-بٹ کارگو ایکس رے ریڈیوگراف، HEMD میٹریل اوورلے، اور RPM اسٹرپ ہم آہنگی](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/49-cargo-uff-16bit-xray-inspector.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#27، 24.5s): کارگو UFF SMB شیئرز منسلک کریں، UUID سے تلاش کریں اور 16-بٹ ریڈیوگرافس کا معائنہ کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/27-cargo-uff-smb-and-xray-inspection.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 13. تصدیقی چیک لسٹ (Validation Checklist)

### سرٹیفکیٹ اور رسائی

- [ ] براؤزر بغیر کسی سرٹیفکیٹ وارننگ کے درست OSCAR ہوسٹ نام کھولتا ہے۔
- [ ] قابلِ اعتماد سرٹیفکیٹ کا فنگرپرنٹ ایڈمنسٹریٹر کے فراہم کردہ فنگرپرنٹ سے مطابقت رکھتا ہے۔
- [ ] ایڈمنسٹریٹر سائن اِن کام کرتا ہے؛ کوئی مشترکہ/ڈیفالٹ پروڈکشن پاس ورڈ موجود نہیں ہے۔
- [ ] زبان کا انتخاب متعلقہ ترجمہ شدہ کنٹرولز اور ہیلپ کھولتا ہے۔

### OSCAR Service Module

- [ ] Node ID منفرد اور مستحکم ہے۔
- [ ] Database ID، `WebID` روٹ، اعداد و شمار کا وقفہ، اور Auto Start سائٹ پالیسی سے مطابقت رکھتے ہیں۔
- [ ] کلین اپ فعال کرنے سے پہلے ویڈیو اور پریشر-ریٹینشن ترتیبات کا جائزہ لے لیا گیا ہے۔
- [ ] ایک تازہ OSCAR 4.6.9 ڈیٹابیس/کنفیگریشن یا منظور شدہ ان-پلیس 4.x اپ گریڈ استعمال کیا گیا؛ آرکائیو اسٹیٹس اور سالمیت کی تصدیق کامیاب ہے۔
- [ ] بیک اپ موڈ ریکارڈ کر لیا گیا ہے۔ غیر فعال موڈ کوئی OSCAR-منظم بیک اپ نہیں بناتا؛ اگر `single` فعال ہے تو اس کا موجودہ اسنیپ شاٹ تصدیق شدہ ہے، اس کی بیرونی کلید الگ سے محفوظ ہے، اور ایک الگ تھلگ ری اسٹور مشق کامیاب ہو چکی ہے۔
- [ ] ایک نمونہ لین جرنل پر مبنی روزانہ CSV/مینی فیسٹ شائع کرتی ہے؛ محفوظ شدہ ایونٹس پانچ JPEGs دکھاتے ہیں جبکہ پرانے ایونٹس بدستور چلتے ہیں۔
- [ ] Bucket Storage Service اور OSCAR Service Module شروع (Started) حالت میں ہیں۔

### سائٹ ڈایاگرام

- [ ] تصویر شمال-اوپر، درست کراپ شدہ، اور PNG/JPG/JPEG فارمیٹ میں ہے۔
- [ ] نچلے بائیں اور اوپری دائیں قدریں درست، صحیح ترتیب میں، اور صفر نہیں ہیں۔
- [ ] اپ لوڈ کامیابی کی اطلاع دیتا ہے؛ Save & Apply استعمال کیا گیا؛ عالمی Save کی Yes کے ساتھ تصدیق ہوئی؛ محفوظ ہونے کی اطلاع ظاہر ہوئی۔
- [ ] ویور ڈایاگرام کے پھیلاؤ سے کھلتا ہے؛ تصویر کی ہم آہنگی اور لین مارکر کی پوزیشنز درست ہیں۔

### لینز اور ڈیوائسز

- [ ] ہر لین کا نام 12 یا اس سے کم حروف کا ہے اور ہر Unique ID منفرد ہے۔
- [ ] RPM کی قسم، ہوسٹ، پورٹ، اور قسم سے مخصوص اختیارات ڈیوائس سے مطابقت رکھتے ہیں۔
- [ ] ہر کیمرے کی قسم، ہوسٹ/پورٹ، اسناد، پاتھ/کوڈیک، اور بفر کی قدر درست ہے۔
- [ ] متوقع ذیلی ماڈیولز موجود ہیں اور Started حالت تک پہنچ جاتے ہیں؛ ایک لین میں ناکام ہارڈویئر دیگر لینز کی تصدیق میں رکاوٹ نہیں ڈالتا۔
- [ ] امپورٹ/دستی سیٹ اپ کے بعد عالمی Save منتخب اور Yes کے ساتھ تصدیق کیا گیا؛ محفوظ ہونے کی اطلاع ظاہر ہوئی۔

### ویور (Viewer)

- [ ] لین اسٹیٹس اور نقشہ مارکرز اپ ڈیٹ ہوتے ہیں۔
- [ ] ایک ٹیسٹ آکیوپینسی معقول قدروں کے ساتھ ظاہر ہوتی ہے۔
- [ ] لائیو اور ریکارڈ شدہ کیمرہ ویڈیو لوڈ ہوتے ہیں، بشمول براؤزر ریفریش کے بعد۔
- [ ] Event Details بغیر کسی کلائنٹ-سائیڈ خرابی کے کھلتا ہے۔
- [ ] سائٹ طریقہ کار کے تحت ایک کنٹرولڈ ٹیسٹ ایڈجوڈیکیشن کا جائزہ اور جمع آوری ممکن ہے۔
- [ ] نیسٹڈ AND/OR Events فلٹرز، آل-فلٹرڈ-رزلٹ انتخاب، کنٹرولڈ بلک ایڈجوڈیکیشن، National ریفریش، اور ہر مطلوبہ رپورٹ کی قسم کی جانچ کر لی گئی ہے۔
- [ ] ایک کنٹرولڈ الارم QR ایکسپورٹ ہوتا ہے، وصول کنندہ آلے پر اسکین/امپورٹ ہوتا ہے، سالمیت کی تصدیق پاس کرتا ہے، اور معقول گیما/نیوٹران منحنی خطوط دوبارہ بناتا ہے۔
- [ ] **Status of Health** ہر متوقع لین کو درج کرتا ہے؛ RPM اور کیمرے درست طور پر Online/Offline/Waiting دکھاتے ہیں، خرابیاں درست طور پر Fault/Clear/Unknown دکھاتی ہیں، اور منظور شدہ گیما، نیوٹران، ٹیمپر، اور ایک منٹ کی طویل آکیوپینسی ٹیسٹس متوقع حالت پیدا کرتے ہیں۔
- [ ] **Status of Health** پر **Subsystem Health** کنسول، **Fleet Health Matrix**، بعد از مرمت قبل/بعد تصدیقی چپس، اور **Assessment Rules & Advisors** رینڈر ہوتے ہیں؛ اگر کنفیگر ہو تو **Host Hardware & Storage Health** (`oscar host-health status`) تازہ ٹیلی میٹری رپورٹ کرتا ہے، اور `SUBSYSTEM_HEALTH`، `OPERATOR_ASSESSMENT`، اور `OPERATIONAL_ANALYTICS` ایکسپورٹس کامیاب ہوتے ہیں۔
- [ ] **Runtime Extensions -> Predictive Maintenance** (`/extensions?tab=diagnostics`) میں Visual 20-Rule Threshold Editor تمام 20 اصول دکھاتا ہے، اور—جب فعال ہو—Zero-SSH Host Administration برج تازہ ہارٹ بیٹ رپورٹ کرتا ہے۔
- [ ] بغیر اسکوپ والا URL تمام لینز دکھاتا ہے، اور ہر منظور شدہ `?view=<key>` یا `/view/<key>` URL ڈیش بورڈ، ایونٹس، رپورٹس، الارم ٹرانسفر، اور Status of Health میں صرف اپنی تفویض کردہ لینز دکھاتا ہے۔
- [ ] براؤزر ری لوڈ کے بعد ہر فیڈریٹڈ نوڈ کی دوبارہ جانچ کی گئی؛ براؤزر اسٹوریج میں کوئی اسناد نہیں ملیں۔

### رہنمائی شدہ ریفریشر (`:443`) اور عارضی عملی ٹریننگ سینڈ باکس (`:8444`)

- **صرف-پڑھنے کا ریفریشر موڈ (`:443`):** کوئی بھی سائن اِن صارف جعلی الارم بنائے یا آپریشنل ڈیٹا تبدیل کیے بغیر لائیو کنسول پر **Guided Walkthrough** (اوپری بار میں **گریجویشن-کیپ آئیکن**، یا **Help (`?`)** کے اندر **دائرے میں سوالیہ نشان (`?`) آئیکن**) پر کلک کر سکتا ہے۔ یہ `en`، `es`، `fr`، اور `el` میں تمام **23 کردار پر مبنی لیبز** (سادہ زبان میں اہم اصطلاحات، عام غلطیوں، کردار گائیڈز، اور پیش رفت بارز کے ساتھ)، خودکار تبدیل ہونے والے سب ٹائٹلز کے ساتھ تمام **40 بنڈلڈ آف لائن `1080p` `30 fps` ویڈیو گائیڈز**، تشریح شدہ اسکرین شاٹس، اور اسکرین پر **Status of Health** یا کسی بھی کنسول ٹول کو نمایاں کرنے کے لیے 1-کلک **Highlight Icon** بٹن فراہم کرتا ہے۔
- **عملی ٹریننگ سینڈ باکس (`oscar-sandbox`، `:8444`) شروع کریں:** لائیو سینسرز کو چھوئے بغیر محفوظ طریقے سے الارم انجیکٹ کرنے، نمونہ فائلیں اپ لوڈ کرنے، یا لینز میں ترمیم کی مشق کریں۔ **Guided Walkthrough** / **Help (`?`)** سے 1 کلک میں شروع کریں (جب Ubuntu پر `sudo bash oscar.sh sandbox enable-ui-bridge` فعال ہو) یا CLI کے ذریعے (کوئی بھی سائن اِن صارف شروع کر سکتا ہے؛ قبل از وقت `stop`/`reset` کے لیے **Administrator** درکار ہے):
  - **Ubuntu Server 24.04 / 26.04 LTS:** `sudo bash oscar.sh sandbox start` (`sudo bash oscar.sh sandbox stop` کے ذریعے روکیں اور صاف کریں)۔
  - **Windows 11 + WSL 2:** `.\oscar.bat sandbox start` (`.\oscar.bat sandbox stop` کے ذریعے روکیں اور صاف کریں)۔
- **علیحدگی اور بلٹ اِن سیمولیٹڈ ڈیوائسز:** سینڈ باکس عارضی والیومز، یک طرفہ صرف-پڑھنے والی اسناد/`Passkey` کاپینگ (ترامیم کبھی `:443` پر واپس نہیں لکھی جاتیں)، `>= 3.5 GiB` فری-RAM پریفلائٹ، کولڈ آرکائیونگ غیر فعال کے ساتھ `PARQUET_PRIMARY` موڈ، میعاد ختم ہونے پر خودکار `120 min` (2 گھنٹے) آٹو-شٹ ڈاؤن اور مکمل صفائی، اور ہر ایکسپورٹ پر `TRAINING SANDBOX — NON-OPERATIONAL` واٹر مارکس کے ساتھ `https://<host>:8444` پر انسٹال شدہ OSCAR امیجز دوبارہ استعمال کرتا ہے۔
- **23 رہنمائی شدہ لیبز اور تکمیل سرٹیفکیٹ:** بلٹ اِن سیمولیٹڈ `Rapiscan` RPM، `RS350` بیک پیک، RTSP کنٹینر کیمرہ، اور `WebRelay-Quad` ڈیوائسز **23 رہنمائی شدہ لیبز** چلاتے ہیں (`8` Operator/Viewer، `6` Supervisor/Analyst بشمول Predictive Subsystem Health اور Bulk Maintenance Triage، اور `9` Administrator—جو الارمز، `Code 9999`/`9998`، کسٹم ڈیش بورڈز، EML/OCR/Proxy، WebRelay، موبائل ڈیٹیکٹرز، USB بیک اپس، سسٹم اپ ڈیٹ ریلیز چینلز، اور اسپلٹ-پین `/admin/` کا احاطہ کرتی ہیں)۔ آٹو-شٹ ڈاؤن ٹائمر ختم ہونے سے پہلے 1-صفحے کا PDF تکمیل ریکارڈ ڈاؤن لوڈ کریں۔
- **مشترکہ `:8444` سیشن موجودگی اور ملٹی-ٹیننٹ OSCAR اکیڈمی:** جب متعدد صارفین بیک وقت مشترکہ `:8444` ٹریننگ سینڈ باکس کھولیں تو ایک ان-میموری سیشن موجودگی انڈیکیٹر (`POST /sensorhub/oscar/sandbox/presence`، صفر ڈیٹابیس/ڈسک تحریر) تربیت یافتگان کو الارم انجیکٹ کرنے یا مشترکہ اسٹیٹ ری سیٹ کرنے سے پہلے متنبہ کرتا ہے۔ مخصوص کثیر-صارف کلاس رومز یا ریموٹ تدریس کے لیے، ایڈمنسٹریٹرز اختیاری طور پر **Multi-Tenant OSCAR Academy** (`sudo bash oscar-academy.sh`) ڈپلائے کر کے ضرورت کے مطابق ہر صارف کے لیے الگ عارضی سینڈ باکسز فراہم کر سکتے ہیں۔

![عملی ٹریننگ سینڈ باکس کوچ اور آپریٹر لیب](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/51-training-sandbox-coach-and-operator-lab.png)

![اسپلٹ-پین Admin Console (`/admin/`) اور ٹریننگ کوچ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/52-training-sandbox-admin-split-pane.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#28): عارضی عملی ٹریننگ سینڈ باکس اور گائیڈڈ اکیڈمی (:8444) میں محفوظ مشق کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/28-hands-on-training-sandbox.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/28-hands-on-training-sandbox.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/28-hands-on-training-sandbox.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/28-hands-on-training-sandbox.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/28-hands-on-training-sandbox.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### زیرو-لاگ اِن GitHub اور ایئر گیپڈ سسٹم اپ ڈیٹ اور بیئر میٹل Autoinstall USB Creator

ایڈمنسٹریٹرز **کسی GitHub لاگ اِن یا ٹوکن کے بغیر** براہِ راست **OSCAR Viewer -> Users & Access (`/users?tab=update`) -> System Update** سے (یا Ubuntu 24.04 / 26.04 LTS پر `sudo bash oscar.sh update check|apply` اور Windows 11 پر `.\oscar.bat update check|apply` کے ذریعے) OSCAR کو اپ ڈیٹ کر سکتے ہیں:

- **ریلیز چینلز:** OSCAR ڈیفالٹ طور پر **`Production (Stable — Latest)`** کو ٹریک کرتا ہے۔ جانچ یا اسٹیجنگ سائٹس اسی پینل میں (یا `--channel dev` / `update channel dev` کے ذریعے) **`Development (Pre-release — Opt-in)`** منتخب کر سکتی ہیں اور مستحکم ریلیز آنے پر صاف طور پر واپس Production پر منتقل ہو سکتی ہیں۔
- **تصدیق شدہ اَن پیک اور خودکار رول بیک:** OSCAR صاف سبلنگ ڈائریکٹری میں اَن پیک کرنے سے پہلے ڈاؤن لوڈ دستخط اور SHA-256 چیک سم کی تصدیق کرتا ہے، `.env`، `secrets/`، `tls/`، اور ڈیٹا والیومز محفوظ رکھتا ہے، اور اسٹارٹ اپ ہیلتھ چیکس ناکام ہونے پر خودکار طور پر رول بیک کر دیتا ہے۔
- **ایئر گیپڈ آف لائن اپ ڈیٹس:** انٹرنیٹ رسائی کے بغیر پورٹلز اسی **System Update** پینل میں براہِ راست `oscar-<version>.zip` اپ لوڈ کر سکتے ہیں۔

![زیرو-لاگ اِن GitHub اور آف لائن سسٹم اپ ڈیٹ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/54-zero-login-github-system-update.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#30): GitHub لاگ اِن کے بغیر GUI سے OSCAR اپ ڈیٹ کریں (GitHub اور آف لائن .zip)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/30-zero-login-github-system-update.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/30-zero-login-github-system-update.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/30-zero-login-github-system-update.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/30-zero-login-github-system-update.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/30-zero-login-github-system-update.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

نئی پروڈکشن تنصیبات کے لیے مقامی کراس پلیٹ فارم **11-زبانوں کی OSCAR Installer & Imager** ایپ اور **Ubuntu 26.04 / 24.04 LTS بیئر میٹل آٹو انسٹال USB** **ترجیحی اور تجویز کردہ طریقہ** ہیں (`oscar.sh`، Windows 11 + WSL 2 `oscar.bat` اور macOS Lima VM بھی معاون متبادل ہیں)۔ مقامی **OSCAR Installer & Imager** ڈیسک ٹاپ ایپ (Windows 11 کے لیے `.exe`، macOS کے لیے `.dmg`، یا Ubuntu Linux کے لیے `.deb` / `.AppImage`) ڈاؤن لوڈ کریں یا ایمبیڈڈ اسٹیٹک Go CLI (`oscar-ctl image` / `oscar.sh create-autoinstall-usb`) چلائیں:

- **کم از کم مراعات کے ساتھ 11-زبانوں والا مقامی گائیڈڈ سیٹ اپ (`server`، `desktop`، یا `local`):** تمام 11 OSCAR زبانوں (بشمول اردو اور عربی RTL) میں **کم از کم مراعات موڈ** میں چلتا ہے اور **Dedicated Server USB** (`server`، ڈیفالٹ)، **Standalone Desktop Workstation USB** (`desktop`، `oscarop` اور خودکار Firefox TLS ٹرسٹ کے ساتھ)، یا **Install OSCAR on This Computer** (`local`) منتخب کرنے دیتا ہے۔ منسلک مشینوں پر یہ **Ed25519 سے دستخط شدہ `imager-manifest.json`** کے ذریعے تازہ ترین OSCAR اور Ubuntu LTS ISO ٹریک کر کے `SHA-256` تصدیق کرتا ہے اور ایک ہی OS ایلیویشن پرامپٹ پر دستخط شدہ `oscar-ctl` چلاتا ہے (آف لائن مقامی فائلیں اور `oscar-ctl image` / `oscar.sh create-autoinstall-usb` بھی دستیاب ہیں)، جبکہ اندرونی OS اور `OSCAR_BACKUP` ڈرائیوز محفوظ رہتی ہیں۔
- **زیرو ٹچ فرسٹ بوٹ، ہیڈلیس اپلائنس کنسول اور خودکار خرابی کی تشخیص:** SHA-512 Linux پاس ورڈ، اختیاری LUKS2 انکرپشن، `--require-sudo-password`، `--ssh-keys-only`، PBKDF2 ہیش شدہ `admin` پاس ورڈ (`14+` حروف، USB پر کوئی سادہ متن نہیں)، `lanes.csv` اور `-AutoInitOscar` / `--auto-init-oscar` پہلے سے سیٹ کریں۔ سرور پر `tty1` **اپلائنس کنسول** لائیو پیش رفت، `https://<IP>/`، QR کوڈ، `[L]` لائیو زبان/کی بورڈ تبدیلی اور PAM-محفوظ ایڈمن مینو دکھاتا ہے؛ BIOS/ہارڈویئر خرابی (جیسے Intel VMD) پر USB `OSCAR_MEDIA` میں خودکار طور پر رازوں سے پاک `oscar-install-failure-<timestamp>.zip` محفوظ ہو جاتا ہے۔
- **11-زبانوں کی آف لائن ہینڈ اوور گائیڈ HTML اور 2-صفحہ ٹیکنیشن PDF:** کسی بھی ملک کے ٹیکنیشنز کے لیے بغیر پاس ورڈ والی `OSCAR-Handover-Guide.html` USB میں شامل ہوتی ہے، جبکہ خفیہ مقامی کاپی اور پرنٹ کے قابل 2-صفحہ **ٹیکنیشن ہینڈ اوور PDF** (لاگ ان تفصیلات + محفوظ BIOS چیک لسٹ اور مسائل کا حل) صرف مقامی ورک سٹیشن پر مالک تک محدود اجازتوں کے ساتھ محفوظ کیے جاتے ہیں۔

- **بینچ اور بغیر اسکرین اسٹیجنگ کے لیے اختیاری Wi-Fi (`oscar.sh configure-wifi`):** گائیڈڈ انسٹالر کے مرحلہ 3 میں اختیاری Wi-Fi فیلڈز کھولیں (ڈیفالٹ `wpa2-psk` صرف PBKDF2 ہیش شدہ `WIFI_PSK` کو `OSCAR_MEDIA/seed/wifi.env` میں لکھتا ہے، کبھی سادہ پاس ورڈ نہیں) یا Wi-Fi ہارڈویئر موجود ہونے پر اپلائنس کنسول میں `[W]` دبائیں۔ وائرڈ ایتھرنیٹ (میٹرک `100`) کو ہمیشہ Wi-Fi (میٹرک `600`) پر فوقیت حاصل رہتی ہے، آف لائن بوٹ کبھی نہیں رکتا (`optional: true`)، اور `sudo bash oscar.sh configure-wifi --disable` سائٹ ہینڈ آف سے پہلے Wi-Fi کو مکمل طور پر ہٹا دیتا ہے۔

![مقامی 11-زبانوں کی OSCAR Installer & Imager ایپ (کم از کم مراعات مقامی انسٹال اور بیئر میٹل آٹو انسٹال USB)](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/55-bare-metal-autoinstall-usb-creator.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#31): OSCAR مقامی طور پر نصب کریں یا بیئر میٹل آٹو انسٹال USB بنائیں (11 زبانوں کی مقامی OSCAR Installer &amp; Imager ایپ)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/31-bare-metal-autoinstall-usb-creator.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/31-bare-metal-autoinstall-usb-creator.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/31-bare-metal-autoinstall-usb-creator.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/31-bare-metal-autoinstall-usb-creator.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/31-bare-metal-autoinstall-usb-creator.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 14. مسائل کا حل (Troubleshooting)

| علامت (Symptom) | جانچ اور اصلاحی کارروائی |
| --- | --- |
| امپورٹ کے بعد بھی براؤزر وارننگ دیتا ہے | ہوسٹ نام/SAN کی مطابقت، سرٹیفکیٹ کی میعاد کی تاریخیں، درست ٹرسٹ اسٹور اور صارف/مشین دائرہ کار کی تصدیق کریں، پھر براؤزر مکمل ری اسٹارٹ کریں۔ فنگرپرنٹ عدم مطابقت کو کبھی بائی پاس نہ کریں۔ |
| سائٹ اپ لوڈ کہتا ہے کہ حدود غلط ہیں | دونوں باؤنڈ آبجیکٹس شامل کریں؛ چاروں محدود نقاط درج کریں؛ عرض البلد/طول البلد کی حدود کی تصدیق کریں اور یقینی بنائیں کہ نچلی بائیں قدریں اوپری دائیں قدروں سے کم ہیں۔ |
| اپ لوڈ کامیاب ہوتا ہے مگر ڈایاگرام غائب ہے | Save & Apply اور Save منتخب کریں، یقینی بنائیں کہ OSCAR Service اور Bucket Storage Started ہیں، ویور ری لوڈ کریں، اور تصدیق کریں کہ اپ لوڈ کردہ آبجیکٹ اب بھی موجود ہے۔ |
| ڈایاگرام بہت چھوٹا نظر آتا ہے | ایک زیادہ تنگ مستطیل دوبارہ کیپچر کریں اور تصویر کے عین کونوں کی حدود درج کریں۔ ڈیفالٹ نقشے کا پھیلاؤ انہی حدود کے مطابق ہوتا ہے۔ |
| لین مارکر غائب ہے | تصدیق کریں کہ لین میں Fixed Location موجود ہے، عرض البلد/طول البلد محفوظ ہوئے تھے، اور مقام ڈایاگرام کی حدود کے اندر واقع ہے۔ صرف سورس تصویر کے اندر نظر آنے والا مارکر OSCAR مارکر نہیں ہوتا۔ |
| OSM ٹائلز 403/بلاک دکھاتے ہیں | ٹائل پالیسی کی خلاف ورزی کرتے ہوئے پروڈکشن ٹریفک کو براہِ راست رضاکار OSM ٹائلز کی طرف مت بھیجیں۔ ڈپلائمنٹ کا منظور شدہ OSM پرووائیڈر/پراکسی استعمال کریں یا جب تک ٹائل سروس کنفیگریشن درست ہو، Esri منتخب کریں۔ |
| CSV مسترد ہو گئی | عین ہیڈر/ترتیب، تسلسل والے انڈیکسز کے ساتھ چھ-کالم کیمرہ گروپس، ہر قطار پر سیلز کی تعداد، عددی فیلڈز، اور سادہ بغیر کوٹس والے خالی سیلز کا موازنہ کریں۔ قدروں سے کوما ہٹائیں۔ |
| CSV کامیابی بتاتی ہے مگر ایک لین غائب ہے | اسی UniqueID والی پہلے سے لوڈ شدہ لین، 12 حروف سے طویل نام، ڈیوائس ذیلی ماڈیول انیشلائزیشن خرابیوں، اور آیا غیر ہم وقت لوڈنگ مکمل ہو چکی ہے، کی جانچ کریں۔ |
| CSV اپ لوڈ کے بعد ری اسٹارٹ پر **Sensors** خالی ہو جاتا ہے | اپ لوڈ نے ان-میموری ماڈیولز بنائے تھے، مگر مکمل کنفیگریشن مستقل محفوظ نہیں ہوئی تھی۔ ضرورت پڑنے پر دوبارہ اپ لوڈ کریں، تمام لینز اور ذیلی ماڈیولز ظاہر ہونے کا انتظار کریں، عالمی **Save** منتخب کریں، OSCAR ری اسٹارٹ کریں، اور دوبارہ **Sensors** کی تصدیق کریں۔ اگر OSCAR 4.6.9 نوڈ پھر بھی لینز کھو دے تو OSCAR لاگز چیک کریں اور تصدیق کریں کہ `/var/lib/oscar/config.json` مالک کے لیے قابلِ تحریر (owner-writable) ہے۔ |
| اسکوپڈ آپریشنل ویو خالی ہے یا اپنی کلید مسترد کرتا ہے | تصدیق کریں کہ لین کے **Operational View Keys** میں عین چھوٹے حروف والی کلید موجود ہے، کنفیگریشن لاگو اور عالمی Save کریں، ضرورت پڑنے پر لین ری اسٹارٹ کریں، اور `?view=<key>` یا `/view/<key>` استعمال کریں۔ خالی تفویض کبھی کسی اسکوپڈ ویو سے مطابقت نہیں رکھتی۔ |
| RPM شروع نہیں ہوتا | ہوسٹ کی رسائی، درست TCP پورٹ، فائر وال، `Aspect` رینج، اور ڈیوائس کی دستیابی کی تصدیق کریں۔ صرف بنیادی لین ہی نہیں بلکہ ذیلی ڈرائیور کا اسٹیٹس/خرابی بھی دیکھیں۔ |
| کیمرہ شروع نہیں ہوتا | RTSP رسائی اور اسناد کی تصدیق کریں، ہوسٹ سے `rtsp://` ہٹائیں، ضروری پورٹ صرف ایک بار شامل کریں، `Axis` کوڈیک یا `Custom` پاتھ کی تصدیق کریں، اور OSCAR ہوسٹ سے تیار کردہ اینڈپوائنٹ کی جانچ کریں۔ |
| ویڈیو ابتدا میں دکھائی دیتی ہے مگر ریفریش کے بعد نہیں | تصدیق کریں کہ کیمرہ ذیلی ماڈیول اور HLS آؤٹ پٹ Started حالت میں برقرار ہیں اور سرور/براؤزر لاگز کا معائنہ کریں۔ ریفریش کے لیے لین دوبارہ بنانے کی ضرورت نہیں ہونی چاہیے۔ |
| Event Details میں کوئی میڈیا نہیں ہے | تصدیق کریں کہ ایونٹ کسی دستیاب لین سے تعلق رکھتا ہے، اس کے وقت کی حد کے لیے مطلوبہ ڈیٹاسٹریمز موجود ہیں، محفوظ شدہ ویڈیو ضرورت سے زیادہ حذف/کم نہیں کی گئی، اور صارف کو اجازت حاصل ہے۔ |
| Status of Health پر لین/ڈیوائس غائب ہے، یا اس کا کنکشن Waiting یا Offline ہے | تصدیق کریں کہ لین موجودہ ویو میں شامل ہے، لین اور ڈیوائس ذیلی ماڈیول چل رہے ہیں، اور RPM یا FFmpeg کیمرہ کنکشن اسٹیٹس شائع کرتا ہے۔ Waiting کنکشن ٹیلی میٹری پر لاگو ہوتا ہے اور اس کا مطلب ہے کہ کوئی قابلِ استعمال کنکشن قدر موصول نہیں ہوئی؛ صحت مند تصور کرنے سے پہلے رسائی کی جانچ کریں اور ذیلی لاگز دیکھیں۔ |
| UPS Power Alert میں Telemetry Stale یا Comms Lost دکھائی دیتا ہے | OSCAR ہوسٹ پر `sudo bash oscar.sh ups status` (Ubuntu/Linux) یا `.\oscar.bat ups status` (Windows 11) چلائیں تاکہ UPS کیبل/ڈرائیور (NUT، `apcupsd`، sysfs، یا Windows بیٹری ایجنٹ) کی تصدیق ہو اور ہوسٹ ٹیلی میٹری `90 s` کے اندر اپ ڈیٹ ہو رہی ہو۔ ہوسٹ کو بند کیے بغیر محفوظ طریقے سے الرٹس جانچنے کے لیے `ups shutdown --dry-run` / `-DryRun` یا `ups simulate` استعمال کریں۔ |
| Host Hardware & Storage Health پینل کوئی ڈیٹا یا پرانی ٹیلی میٹری دکھاتا ہے | OSCAR ہوسٹ پر `sudo bash oscar.sh host-health status` (Ubuntu/Linux) یا `.\oscar.bat host-health status` (Windows 11) چلائیں۔ `host-health install` (یا `host-health snapshot`) چلائیں اور تصدیق کریں کہ صرف-پڑھنے والا ماؤنٹ OSCAR کنٹینر کو `/run/oscar-host-health/status.json` فراہم کرتا ہے۔ |
| Zero-SSH Host Administration غیر دستیاب یا پرانی ہارٹ بیٹ رپورٹ کرتا ہے | تصدیق کریں کہ الگ تھلگ ہوسٹ ایجنٹ (Ubuntu پر `oscar-host-admin.sh` یا Windows 11 پر `oscar-host-admin.ps1`) چل رہا ہے اور `90 s` کے اندر `/var/lib/oscar/.moduledata/host-admin-control/status.json` کو اپ ڈیٹ کر رہا ہے۔ تخریبی یا بوٹ اسٹریپ کمانڈز ڈیزائن کے مطابق صرف ہوسٹ CLI پر دستیاب رہتی ہیں۔ |
| آف لائن فلیٹ بینچ مارک HTTP `422` کے ساتھ ایکسپورٹ مسترد کر دیتا ہے | لازمی Privacy Verification Gate نے ایسے ایکسپورٹ کو روک دیا جس میں IP ایڈریس، ہوسٹ نام، GPS نقطہ، میڈیا پاتھ، یا غیر ریڈیکٹڈ آزاد متن شامل تھا۔ OSCAR کے بلٹ اِن **Fleet Reliability Export** کا استعمال کرتے ہوئے فائل دوبارہ تیار کریں اور کوشش کریں۔ |
| اسنوز یا مسترد شدہ مینٹیننس انڈیکیٹر دوبارہ ظاہر ہو گیا، یا بیک فل ابھی انڈیکسنگ کر رہا ہے | Smart Re-Arming جان بوجھ کر اس وقت انڈیکیٹرز دوبارہ فعال کرتا ہے جب شدت بڑھ جائے یا خرابی کی شرح دوگنی (`>= 2.0x` تسلیم شدہ بیس لائن) ہو جائے۔ کثیر سالہ بیک فل کے دوران حالیہ 90 دن کی تشخیص پہلے لوڈ ہوتی ہے جبکہ پرانے Parquet مہینے پسِ منظر میں تازہ ترین-اوّل انڈیکس ہوتے ہیں؛ ایڈمنسٹریٹرز `/health` پر **Pause**، **Resume**، یا **Rebuild Historical Rollups** کر سکتے ہیں۔ |
| فالٹ یا ٹیمپر اسٹیٹس Unknown ہے | تصدیق کریں کہ اس کا ڈیٹاسٹریم موجود ہے اور قابلِ مطالعہ تازہ ترین آبزرویشن رکھتا ہے۔ موجودہ `Rapiscan` ڈرائیور جب بھی RPM کنکشن قائم کرتا ہے تو Clear ٹیمپر بیس لائن شائع کرتا ہے؛ تصدیق کریں کہ ذیلی ڈرائیور دوبارہ جڑ گیا اور بیس لائن آبزرویشن قابلِ مطالعہ ہے۔ بعد کا ہارڈویئر `TT` بدستور اسٹیٹس کو Fault میں تبدیل کرے گا۔ |
| طویل آکیوپینسی (Extended occupancy) ظاہر نہیں ہوتی | تصدیق کریں کہ Lane System `occupancyStatus` شائع کرتا ہے، RPM کا ڈیلی فائل/اسٹیٹس ان پٹ اندراج اور اخراج رپورٹ کرتا ہے، Admin Console (`/admin/`) میں لین کا **Extended Occupancy Threshold (min)** (`extendedOccupancyThresholdMinutes`، 1–1440 منٹ) اور اس براؤزر میں 1–1440 منٹ کی حد چیک کریں، اور مستحکم گزرے ہوئے وقت کے اس سے تجاوز کرنے کا انتظار کریں۔ |
| بلک ایڈجوڈیکیشن جزوی طور پر ناکام ہو جاتی ہے | ناکام قطاروں کو منتخب رہنے دیں، لین/نوڈ کنیکٹیویٹی اور ایڈجوڈیکیشن کنٹرول اسٹریم کا جائزہ لیں، پھر **Retry failed** استعمال کریں۔ کامیاب قطاریں دوبارہ جمع نہیں کی جاتیں۔ |
| ایڈجوڈیکیشن ناکام ہو جاتی ہے | تصدیق کریں کہ کوئی کوڈ منتخب کیا گیا تھا، لین/نوڈ قابلِ رسائی ہے، ایڈجوڈیکیشن کنٹرول اسٹریم موجود ہے، اور کوئی بھی شواہد اپ لوڈ مکمل ہو گیا ہے۔ اصل نتیجہ معلوم ہونے سے پہلے بار بار جمع نہ کرائیں۔ |
| `WebID` کنٹرولز میں کوئی DRF/نتائج نہیں ہیں | کنفیگر شدہ Sandia Full Spectrum سروس تک انٹرنیٹ رسائی کی تصدیق کریں، DRF اور foreground/background قسم منتخب کریں، اور واپس آنے والے warning/error کالمز کا معائنہ کریں۔ دستی ایڈجوڈیکیشن بدستور آپریٹر کی ذمہ داری رہتی ہے۔ |
| National قطار صفر/غائب ہے | مطلوبہ رینج ریفریش کریں، اس نوڈ کے OSCAR اعداد و شمار کنٹرول اسٹریم اور محفوظ ڈیٹا کی تصدیق کریں، اور نوڈ توثیق/کنیکٹیویٹی درست کریں۔ |
| رپورٹ تیار نہیں ہوتی یا PDF تفصیلی قطاروں کی حد لگا دیتی ہے | نوڈ، دائرہ کار، رپورٹ کی قسم، ایکسپورٹ فارمیٹ (`PDF`، `CSV`، `JSON`، یا `XLSX`)، وقت کی رینج، اور مطلوبہ لین/ویو/ایونٹ قسم منتخب کریں، تصدیق کریں کہ آغاز اختتام سے پہلے ہے، پھر نوڈ رپورٹ کنٹرول اسٹریم اور `reports` بکٹ چیک کریں۔ اگر `PDF` تفصیلی ٹیبل `10,000`-قطار کی حد کا انتباہ دکھائے تو صفر کٹوتی کے ساتھ ہر مطابقت رکھنے والی قطار حاصل کرنے کے لیے `CSV`، `JSON`، یا `Excel (.xlsx)` میں دوبارہ ایکسپورٹ کریں۔ |
| کارگو UFF انڈیکس کٹوتی بینر دکھاتا ہے | منسلک شیئر میں کنفیگر شدہ فائل حد (ڈیفالٹ `500,000`، تازہ ترین-اوّل) سے زیادہ `.uff` آرکائیوز موجود ہیں۔ کنفیگر شدہ سب فولڈر کو محدود کریں، پرانے اسکینز کو فعال شیئر سے باہر آرکائیو کریں، یا `OSCAR_UFF_MAX_INDEXED_FILES` (`1`–`2,000,000`) بڑھا کر ریفریش کریں۔ |
| ری لوڈ کے بعد فیڈریٹڈ نوڈ غائب ہو جاتا ہے یا درخواستیں مسترد کرتا ہے | سیشن نوڈز کو ایک درست ریموٹ کوکی درکار ہوتی ہے؛ `Basic`-اونلی اسرار جان بوجھ کر صرف میموری میں رکھے جاتے ہیں اور انہیں دوبارہ درج کرنا ضروری ہے۔ TLS، CORS، پاتھس، پورٹ، اور ریموٹ اجازت کی تصدیق کریں۔ |
| الارم QR تیار نہیں ہو سکتا | تصدیق کریں کہ ایونٹ کی لین دستیاب ہے اور اس کے گیما یا نیوٹران ڈیٹاسٹریم میں ایونٹ وقفے کے لیے محفوظ مشاہدات موجود ہیں۔ بہت زیادہ اختیاری میٹا ڈیٹا ایک-کوڈ گنجائش سے تجاوز کر سکتا ہے؛ جب QR منتقلی ممکن نہ ہو تو ڈاؤن لوڈ ایبل الارم فائل استعمال کریں۔ |
| الارم QR اسکین/امپورٹ نہیں ہوتا | اسکرین کی روشنی بڑھائیں یا ڈاؤن لوڈ کردہ PNG کو اصل سائز میں استعمال کریں۔ بصورتِ دیگر `.oscar-alarm.json` فائل امپورٹ کریں۔ سالمیت کی ناکامی کا مطلب ہے کہ پیکج نامکمل یا تبدیل شدہ ہے؛ تصدیق کو بائی پاس کرنے کے بجائے نیا ایکسپورٹ حاصل کریں۔ |
| ری اسٹارٹ کے بعد تبدیلیاں غائب ہو جاتی ہیں | ماڈیول فارم لاگو (Apply) کریں، ایڈمنسٹریشن ہیڈر کا عالمی Save استعمال کریں، Yes کی تصدیق کریں، اور ری اسٹارٹ کرنے سے پہلے محفوظ ہونے کی اطلاع کا انتظار کریں۔ |

سپورٹ ڈیٹا اکٹھا کرتے وقت ایک ریڈیکٹڈ ٹربل شوٹنگ سپورٹ بنڈل (`.zip`) ایکسپورٹ کریں:
- **OSCAR Viewer سے (جب UI قابلِ رسائی ہو):** اوپری نیویگیشن بار میں **Help (`?`)** (**دائرے میں سوالیہ نشان (`?`) آئیکن**، جو **Status of Health** اور ہر کنسول صفحے/ٹول کے لیے 1-کلک **Highlight Icon** بٹن بھی فراہم کرتا ہے) منتخب کریں اور **Export Support Bundle** منتخب کریں (**Troubleshooting & FAQ** کے تحت بھی دستیاب ہے)۔ OSCAR حالیہ براؤزر انتباہات/خرابیوں، ناکام یا سست API درخواستوں، ماڈیول/لین اسٹیٹس، JVM اور اسٹوریج خلاصوں، ریڈیکٹڈ کنفیگریشن، اور رولنگ سرور لاگز کو پیک کرتا ہے (`oscar-support-<UTC>.zip`)، یا اگر سرور تک رسائی ممکن نہ ہو تو صرف-کلائنٹ بنڈل (`oscar-client-support-<UTC>.zip`) ڈاؤن لوڈ کرتا ہے۔
- **ہوسٹ سرور CLI سے (جب OSCAR خراب ہو یا بوٹ نہ ہو رہا ہو):** Ubuntu پر `sudo bash oscar.sh support-bundle` یا Windows پر `.\oscar.bat support-bundle` (اختیاری `--tail`/`-Tail` اور `--output`/`-Destination`) چلائیں تاکہ ہوسٹ/Docker اسٹیٹ، کنٹینر لاگز، TLS سرٹیفکیٹ میٹا ڈیٹا، اور صرف-پڑھنے والے `oscar_oscar_state` لاگز/کنفیگریشن کو `oscar-host-support-<UTC>.zip` میں جمع کیا جا سکے۔ پاس ورڈز، ٹوکنز، سیشن کوکیز، ای میل ایڈریسز، `secrets/*`، اور TLS نجی کلیدیں (`tls/server.key`) خودکار طور پر ریڈیکٹ یا خارج ہو جاتی ہیں؛ کسی بھی بنڈل کو بیرونی طور پر شیئر کرنے سے پہلے سائٹ پالیسی کا جائزہ لیں۔

![آپریٹر کوئیک گائیڈ اور ریڈیکٹڈ سپورٹ بنڈل ایکسپورٹ](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/34-viewer-help-support-bundle.png)

<details class="oscar-video-guide">
  <summary>ویڈیو گائیڈ (#18، 45.5s): آپریٹر کوئیک گائیڈ (?) استعمال کریں اور ریڈیکٹڈ سپورٹ بنڈل ایکسپورٹ کریں</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/18-operator-help-and-support-bundle.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/18-operator-help-and-support-bundle.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/18-operator-help-and-support-bundle.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/18-operator-help-and-support-bundle.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/18-operator-help-and-support-bundle.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 15. متعلقہ دستاویزات

- [OSCAR طریقہ کار ویڈیو گائیڈز](https://github.com/ORNL/oscar-video-guides)
- [OSCAR ویڈیو گائیڈز انڈیکس](https://github.com/ORNL/oscar/blob/main/docs/VIDEO_GUIDES.md)
- [OSCAR ریلیز کوئیک اسٹارٹ (Quick Start)](https://github.com/ORNL/oscar/blob/main/dist/release/QUICKSTART.md)
- [OSCAR ڈپلائمنٹ گائیڈ (Deployment Guide)](https://github.com/ORNL/oscar/blob/main/dist/release/DEPLOYMENT.md)
- [Ubuntu آف سائٹ اسٹیجنگ اور ایئر گیپڈ سیٹ اپ گائیڈ](https://github.com/ORNL/oscar/blob/main/docs/UBUNTU_FIELD_SETUP_GUIDE.md)
- [مسلسل اور وقتی USB NVMe بیک اپ گائیڈ](https://github.com/ORNL/oscar/blob/main/docs/CONTINUAL_AND_USB_BACKUP_GUIDE.md)
- [پلگ ایبل رن ٹائم ایکسٹینشنز اور آف لائن نقشہ جات گائیڈ](https://github.com/ORNL/oscar/blob/main/docs/PLUGGABLE_EXTENSIONS_GUIDE.md)
- [کارگو غیر مداخلتی معائنہ (WCO UFF 2.0 اور 3.0) گائیڈ](https://github.com/ORNL/oscar/blob/main/docs/CARGO_UFF_INTEGRATION.md)
- [عملی ٹریننگ سینڈ باکس اور گائیڈڈ اکیڈمی گائیڈ](https://github.com/ORNL/oscar/blob/main/docs/TRAINING_SANDBOX_GUIDE.md)
- [ملٹی-ٹیننٹ OSCAR اکیڈمی گائیڈ](https://github.com/ORNL/oscar/blob/main/docs/OSCAR_ACADEMY_GUIDE.md)
- [آپریشنل ویوز اور اختیاری کسٹم وجیٹ ڈیش بورڈز (`/dashboards`)](https://github.com/ORNL/oscar/blob/main/docs/OPERATIONAL_VIEWS.md)
- [ریڈی ایشن ڈیٹیکٹر اور موبائل ڈیٹیکٹر سسٹم گائیڈ](https://github.com/ORNL/oscar/blob/main/docs/RADIATION_DETECTOR_DRIVER_GUIDE.md)
- [فی لین فزیکل RPM لائٹس اور ساؤنڈ (`WebRelay-Quad`) گائیڈ](https://github.com/ORNL/oscar/blob/main/docs/LANE_WEBRELAY_GUIDE.md)
- [مقامی UPS مانیٹرنگ اور منظم شٹ ڈاؤن گائیڈ](https://github.com/ORNL/oscar/blob/main/docs/UPS_MONITORING_GUIDE.md)
- [اسٹیٹس آف ہیلتھ اور پیش گوئی پر مبنی سب سسٹم ہیلتھ گائیڈ](https://github.com/ORNL/oscar/blob/main/docs/STATUS_OF_HEALTH.md)
- [Predictive Subsystem Health ڈیولپر گائیڈ](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md)
- [Predictive Subsystem Health آرکیٹیکچر تفصیلات](https://github.com/ORNL/oscar/blob/main/docs/PREDICTIVE_SUBSYSTEM_HEALTH_SPEC.md)
- [سائیڈ بائی سائیڈ CAS Rapiscan RPM ایج پراکسی (`oscar-rpm-proxy`) گائیڈ](https://github.com/ORNL/oscar/blob/main/docs/RPM_EDGE_PROXY_GUIDE.md)
- [OSCAR ترجمہ-سسٹم گائیڈ](https://github.com/ORNL/oscar/blob/main/docs/TRANSLATION_SYSTEM.md)
- [Lane System ماڈیول](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-system-lane)
- [OSCAR Service ماڈیول](https://github.com/ORNL/osh-oakridge-modules/tree/main/services/sensorhub-service-oscar)

---

دستاویز بیس لائن: OSCAR 4.6.9 (Empanada) سورس طرزِ عمل، جائزہ تاریخ 2026-12-06۔ اگر بعد کی کوئی ریلیز فیلڈز یا طریقہ کار تبدیل کرے تو مرکزی انگریزی مینوئل اور تمام تراجم کو ایک ساتھ اپ ڈیٹ کریں۔
