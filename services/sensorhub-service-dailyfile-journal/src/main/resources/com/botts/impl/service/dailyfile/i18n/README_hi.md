# स्थायी OSCAR दैनिक फ़ाइल जर्नल सेवा

**स्थायी OSCAR दैनिक फ़ाइल जर्नल सेवा** रॉ रेडिएशन पोर्टल मॉनिटर (RPM) संदेशों को क्रैश-रिकवरेबल बाइनरी जर्नल में रिकॉर्ड करती है और क्रिप्टोग्राफ़िक अखंडता मैनिफ़ेस्ट (`SHA-256`) के साथ सत्यापित दैनिक CSV फ़ाइलें (`dailyfiles/`) प्रकाशित करती है।

## सरल भाषा में शब्दावली

| शब्द | अर्थ |
| --- | --- |
| **दैनिक फ़ाइल** | एक मानक CSV लॉग जिसमें किसी लेन के लिए एक कैलेंडर दिन की रॉ RPM स्थिति, बैकग्राउंड (`GB`, `NB`), ऑक्यूपेंसी प्रारंभ/समाप्ति (`GS`, `GX`), गामा/न्यूट्रॉन काउंट (`GC`, `NC`), और अलार्म (`GA`, `NA`, `NS`) पंक्तियाँ होती हैं। |
| **जर्नल सेगमेंट** | एक अपेंड-ओनली बाइनरी फ़ाइल जो दैनिक CSV प्रकाशन से पहले `CRC32C` चेकसम के साथ प्रत्येक आने वाली RPM पंक्ति को कैप्चर करती है। यदि दिन के मध्य में बिजली चली जाए, तो OSCAR स्टार्टअप पर जर्नल को रीप्ले करता है ताकि कोई भी लेन संदेश न खोए। |
| **मैनिफ़ेस्ट और लेजर** | कैलेंडर दिन बंद होने पर लिखी जाने वाली सत्यापन फ़ाइलें। ये प्रकाशित CSV की सटीक पंक्ति संख्या, बाइट आकार और `SHA-256` चेकसम रिकॉर्ड करती हैं ताकि ऑपरेटर और ऑडिटर पुष्टि कर सकें कि फ़ाइल पूर्ण और अपरिवर्तित है। |
| **Fsync** | बफ़र्ड ऑपरेटिंग-सिस्टम लेखन को भौतिक डिस्क पर फ़्लश करना ताकि स्वीकृत RPM संदेश अप्रत्याशित होस्ट रीबूट के बाद भी सुरक्षित रहें। |

## कॉन्फ़िगरेशन संदर्भ

- **स्टोरेज रूट**: आधार फ़ोल्डर जिसमें निजी बाइनरी जर्नल और प्रकाशित दैनिक CSV फ़ाइलें दोनों रहती हैं।
- **जर्नल निर्देशिका**: **स्टोरेज रूट** के अंदर उप-फ़ोल्डर जो सक्रिय और सीलबंद बाइनरी जर्नल सेगमेंट तथा दैनिक लेजर संग्रहीत करता है।
- **प्रकाशन निर्देशिका**: **स्टोरेज रूट** के अंदर उप-फ़ोल्डर जहाँ पूर्ण दैनिक CSV फ़ाइलें और उनकी `.manifest.json` अखंडता फ़ाइलें प्रकाशित की जाती हैं।
- **दैनिक फ़ाइल समय क्षेत्र**: स्थानीय IANA समय क्षेत्र (उदाहरण के लिए, `UTC` या `America/New_York`), जिसका उपयोग दैनिक फ़ाइलों के मध्यरात्रि रोलओवर को निर्धारित करने के लिए किया जाता है।
- **दैनिक फ़ाइल अवलोकन मोड**:
  - `LATEST` *(`PARQUET_PRIMARY` और `liveOnlyOutputNames: ["dailyFile"]` के साथ अनुशंसित OSCAR 4.0 डिफ़ॉल्ट)*: PostgreSQL, WAL या Parquet में पंक्तियों की प्रतिकृति बनाए बिना सीधे स्थायी CRC32C जर्नल और मध्यरात्रि CSV/मैनिफ़ेस्ट में लिखते हुए ConSys MQTT पर लाइव `dailyFile` संदेश स्ट्रीम करता है; `/buckets/dailyfiles/dailyfile-slice` आज के बिना-सील वाले लाइव जर्नल रिकॉर्ड और पूर्ण दिनों के CSV दोनों की सेवा करता है।
  - `FULL`: लीगेसी परिनियोजन के लिए संगतता `dailyFile` अवलोकन प्रकाशित करता है और दिन के CSV तथा मैनिफ़ेस्ट सत्यापित होने पर पूर्ण डेटाबेस पंक्तियों को साफ़ करता है।
  - `NONE`: लाइव `dailyFile` ConSys अवलोकन प्रकाशित किए बिना केवल स्थायी बाइनरी जर्नल और दैनिक CSV फ़ाइलें लिखता है।
- **Fsync अंतराल (मिलीसेकंड)**, **अधिकतम अनफ़ोर्स्ड रिकॉर्ड**, और **अधिकतम अनफ़ोर्स्ड बाइट्स**: नियंत्रित करते हैं कि स्वीकृत RPM पंक्तियाँ भौतिक डिस्क पर कितनी बार फ़्लश की जाती हैं (डिफ़ॉल्ट रूप से `1000 ms`, `256 रिकॉर्ड`, या `262144 बाइट्स`)।
- **अधिकतम सेगमेंट बाइट्स** और **अधिकतम सेगमेंट आयु (सेकंड)**: नियंत्रित करते हैं कि कोई सक्रिय जर्नल फ़ाइल नई सेगमेंट फ़ाइल पर कब रोलओवर करती है।
- **अधिकतम रिकॉर्ड बाइट्स**: UTF-8 बाइट्स में किसी एकल रॉ RPM संदेश का अनुमत अधिकतम आकार।
- **सीलबंद जर्नल प्रतिधारण (दिन)**: दिन बंद होने और उसकी प्रकाशित CSV का सत्यापन सफल होने के बाद सीलबंद बाइनरी जर्नल सेगमेंट रखने के दिनों की संख्या (`0` सीलबंद सेगमेंट को अनिश्चित काल तक रखता है)।
- **सीलबंद जर्नल हटाने से पहले बैकअप अनिवार्य करें**: सक्षम होने पर, OSCAR किसी समाप्त सीलबंद जर्नल दिन को तब तक नहीं हटाता जब तक कोई बाहरी बैकअप सत्यापन मार्कर यह पुष्टि न कर दे कि वह दिन ऑफ़-होस्ट संग्रहीत किया जा चुका है।

<details class="oscar-video-guide">
  <summary>वीडियो गाइड (#13, 19.4s): प्रतिधारित 5-फ़्रेम मीडिया, दैनिक फ़ाइल आउटपुट की समीक्षा करें और अधिनिर्णय करें</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/13-event-details-adjudication-and-daily-file.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/13-event-details-adjudication-and-daily-file.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/13-event-details-adjudication-and-daily-file.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/13-event-details-adjudication-and-daily-file.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/13-event-details-adjudication-and-daily-file.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/hi/13-event-details-adjudication-and-daily-file.vtt" srclang="hi" label="हिन्दी" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>वीडियो गाइड (#03, 11.4s): Parquet कोल्ड-टियर अभिलेखागार और सिंगल-स्नैपशॉट बैकअप सत्यापित करें</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/03-archive-and-snapshot-backup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/03-archive-and-snapshot-backup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/03-archive-and-snapshot-backup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/03-archive-and-snapshot-backup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/03-archive-and-snapshot-backup.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/hi/03-archive-and-snapshot-backup.vtt" srclang="hi" label="हिन्दी" default>
  </video>
</details>
