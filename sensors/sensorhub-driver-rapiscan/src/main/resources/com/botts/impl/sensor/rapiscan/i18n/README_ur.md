# Rapiscan ریڈی ایشن پورٹل مانیٹر

Rapiscan ڈرائیور TCP کے ذریعے ایک RPM سے منسلک ہوتا ہے اور گیما، نیوٹران، آکیوپینسی، اور متعلقہ ڈیٹا شائع کرتا ہے۔

## کنفیگریشن

- ایک منفرد سیریل نمبر اور لین ID درج کریں۔
- **کمیونیکیشن ترتیبات (Communication Settings)** کے تحت ایک TCP پرووائیڈر شامل کریں اور RPM کا ہوسٹ اور پورٹ درج کریں۔
- کنکشن ٹائم آؤٹ، دوبارہ کوشش کا طرزِ عمل، اور رسائی کی جانچ (reachability checks) ترتیب دیں۔
- جب سینسر کا مقام کسی لین سسٹم سے وراثت میں نہ ملے تو اسے دستی طور پر درج کریں۔
- گیما اور نیوٹران ہارڈویئر پیرامیٹرز کے لیے **RPM گیما ہارڈویئر سیٹ اپ** اور **RPM نیوٹران ہارڈویئر سیٹ اپ** استعمال کریں؛ جب RPM ڈیلی فائل اسٹریم میں اپنے روزانہ سیٹ اپ پیغامات (`SG1`–`SG3` اور `SN1`–`SN2`) شائع کرتا ہے تو ڈرائیور میموری میں ان پیرامیٹرز کو خودکار طور پر اپ ڈیٹ کر دیتا ہے اور ریئل ٹائم اسٹریم کو روکے بغیر کسی بھی تبدیلی کو غیر ہم وقت (asynchronous) `config.json` اپ ڈیٹ میں یکجا کر دیتا ہے۔
- **Services > OSCAR Service Module > EML Plugin Path** میں بیرونی EML پلگ اِن آرکائیو اپ لوڈ کرنے کے بعد صرف VM250 EML لین کے لیے **EML تجزیہ (EML Analysis)** فعال کریں، پھر اس کی کولیمیشن حالت اور چوڑائی درج کریں۔ غیر خطرناک EML الارمز (`RELEASE`) ڈیش بورڈ سے روک دیے جاتے ہیں اور قابلِ تلاش EML میٹاڈیٹا کے ساتھ خودکار طور پر **EML Non-Threat** (کوڈ `9999`) کے طور پر ایڈجوڈیکیٹ ہو جاتے ہیں۔
- نوڈ کے ساتھ ڈرائیور شروع کرنے کے لیے **آٹو اسٹارٹ (Auto Start)** فعال کریں۔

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
