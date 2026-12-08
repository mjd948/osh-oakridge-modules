# लेन सेंसर सिस्टम

**लेन सेंसर सिस्टम** एक रेडिएशन पोर्टल मॉनिटर (RPM), उसके ऑक्यूपेंसी डेटा प्रोसेस और अधिकतम चार लेन कैमरों के लिए एक मूल लेन कंटेनर बनाता है।

## सरल भाषा में शब्दावली

| शब्द | अर्थ |
| --- | --- |
| **संचालन दृश्य कुंजी** | एक वैकल्पिक टैग (उदाहरण के लिए, `north-gate` या `cargo-inbound`) जो इस लेन को OSCAR Viewer में एक नामित ऑपरेटर कार्यक्षेत्र में समूहित करता है। |
| **विस्तारित ऑक्यूपेंसी सीमा (मिनट)** | किसी सक्रिय ऑक्यूपेंसी के `Fault - Extended Occupancy` ईवेंट के रूप में लॉग होने से पहले मिनटों में अवधि (`1`–`1440`, डिफ़ॉल्ट `1`)। विस्तारित ऑक्यूपेंसी के दौरान कोई भी केवल-गामा अलार्म (बिना न्यूट्रॉन अलार्म के) स्वचालित रूप से `Code 9998: Extended Occupancy Gamma Alarm` के रूप में अधिनिर्णित हो जाता है। |
| **एन्हांस्ड मशीन लर्निंग (EML)** | वैकल्पिक Rapiscan एल्गोरिद्म जो प्राकृतिक कार्गो विकिरण (**NORM**, जिसे `Code 9999: EML Non-Threat` के रूप में स्वतः अधिनिर्णित किया जाता है) को केंद्रित खतरा स्रोतों से अलग करने के लिए निम्न-, मध्य- और उच्च-ऊर्जा गामा काउंट की तुलना करता है। |
| **वाहन OCR (`ocrConfig`)** | वैकल्पिक प्रति-लेन पृष्ठभूमि OCR (`Enable Vehicle OCR = false` डिफ़ॉल्ट रूप से) जो CPU और हीप संसाधनों की उपलब्धता के अनुसार ऑक्यूपेंसी कैमरा क्लिप से ISO 6346 शिपिंग कंटेनर कोड (चेक-अंक सत्यापन सहित) और लाइसेंस प्लेट असिंक्रोनस रूप से पढ़ता है, तथा `vehicleOcr` (`PARQUET_PRIMARY`) सुझाव, दिनांक-विभाजित क्रॉप थंबनेल (`files/ocr/crops/<YYYY-MM-DD>/`, प्रतिधारित `frame-03.jpg` मीडिया और `ocrCropRetentionDays = 365` के अनुरूप), और अधिनिर्णय के दौरान **वाहन ID** ऑटो-फ़िल प्रकाशित करता है। जब `Alarms Only` अनचेक होता है, तो गैर-अलार्म क्लिप अस्थायी रूप से स्कैन किए जाते हैं और `occupancy.videoPaths` को खाली (`[]`) रखते हुए OCR के तुरंत बाद हटा दिए जाते हैं। |
| **RPM लाइट और साउंड (`webRelayConfig`)** | ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) HTTP/XML इकाइयों (`stateFull.xml` / `state.xml`) के लिए वैकल्पिक प्रति-लेन नेटवर्क रिले नियंत्रण (`Enable WebRelay Control = false` डिफ़ॉल्ट रूप से)। यह **स्वचालित (`AUTO`)** ऑक्यूपेंसी/EML गेटकीपिंग (ऑक्यूपेंसी के दौरान `R1=1, R2=1` को आर्म करना, `Code 9999: EML Non-Threat` और वैकल्पिक रूप से `Code 9998: Extended Occupancy Gamma Alarm` पर भौतिक लाइट और साउंड को दबाना, और कार्रवाई योग्य अलार्म पर `R3` गामा लाल लाइट + सायरन और/या `R4` न्यूट्रॉन नीली लाइट पल्स करना), **पास-थ्रू (`PASS_THROUGH`)**, **म्यूट (`MUTED`)**, और प्राथमिक पिलर इकाई तथा वैकल्पिक सहायक ड्राई-कॉन्टैक्ट इकाई पर मैनुअल प्रशासक ओवरराइड का समर्थन करता है। |
| **Modbus पता सीमा** | TCP/IP पर Aspect RPM कंट्रोलर द्वारा प्रयुक्त रजिस्टर सीमा (`से` और `तक`)। |

## सामान्य कॉन्फ़िगरेशन

- **मॉड्यूल नाम** और **लेन UID**: लेन को एक विशिष्ट प्रदर्शन नाम और विशिष्ट ID (`urn:osh:system:lane:` के अंत में जुड़ने वाला `id` प्रत्यय) दें।
- **संचालन दृश्य कुंजी**: OSCAR सेवा में इस लेन को किसी संचालन दृश्य को सौंपने के लिए प्रयुक्त वैकल्पिक दृश्य कुंजी।
- **विस्तारित ऑक्यूपेंसी सीमा (मिनट)**: सक्रिय ऑक्यूपेंसी के विस्तारित ऑक्यूपेंसी दोष लॉग करने और केवल-गामा विस्तारित ऑक्यूपेंसी स्वतः-अधिनिर्णय सक्षम करने से पहले मिनटों में अवधि (डिफ़ॉल्ट `1` मिनट)।
- **वाहन OCR**: वैकल्पिक प्रति-लेन OCR सेटिंग्स (`Enable Vehicle OCR`, `Alarms Only`, `Model Directory`, `Read Container Numbers`, `Read License Plates`, `Camera UIDs`, `Frames Per Clip`, `Container Min Confidence`, `Plate Min Confidence`, `Ignore Top Band Fraction`, `Ignore Bottom Band Fraction`)। डिफ़ॉल्ट रूप से अक्षम, और बंद होने पर शून्य रनटाइम ओवरहेड होता है।
- **RPM लाइट और साउंड (WebRelay-Quad)**: वैकल्पिक प्रति-लेन WebRelay-Quad सेटिंग्स (`Enable WebRelay Control`, `Operating Mode`, `Suppress Extended Occupancy Gamma (Code 9998)`, `Primary Host / IP`, `HTTP Port`, वैकल्पिक `Username` / `Password`, `Gamma Pulse Duration (s)`, `Neutron Pulse Duration (s)`, `Poll Interval (s)`, `HTTP Timeout (ms)`, और वैकल्पिक `Ancillary Dry-Contact Unit`)। इसमें SensorHub Admin और OSCAR Viewer (`Status of Health` तथा `Lane View`) में लाइव प्रशासक नियंत्रण बटन शामिल हैं।
- **स्थान**: लेन का निश्चित अक्षांश और देशांतर दर्ज करें (या OSCAR सेवा में साइट आरेख पर लेन पिन रखें)।
- **लेन हटाने पर डेटा मिटाएँ**: इसे **केवल तभी** सक्षम करें जब इस लेन को हटाने पर इसके संग्रहीत ऐतिहासिक रिकॉर्ड भी स्थायी रूप से मिटा दिए जाने हों।

## लेन विकल्प

- **प्रारंभिक RPM कॉन्फ़िगरेशन**:
  - **Rapiscan**, **Aspect**, या **RS-350** चुनें और उपकरण का IP/होस्ट व TCP पोर्ट दर्ज करें (Rapiscan के लिए सामान्यतः `10001`, Aspect Modbus के लिए `502`, RS-350 के लिए `1627`)।
  - **Aspect** के लिए, Modbus पता सीमा (`से` और `तक`) दर्ज करें।
  - **Rapiscan** के लिए, यदि नोड पर `.jar` EML प्लगइन अपलोड किया गया है, तो **EML कॉन्फ़िगरेशन** (`EML Enabled`, `One Panel Mode`, `Custom Parameters`, और `Use Auto Accumulate Time`) कॉन्फ़िगर करें।
- **प्रारंभिक कैमरा कॉन्फ़िगरेशन**:
  - प्रति लेन अधिकतम **4** **Sony**, **Axis**, या **कस्टम** कैमरे जोड़ें।
  - **Axis** कैमरों के लिए स्ट्रीम कोडेक (`H.264`) चुनें। **कस्टम** कैमरों के लिए होस्ट और पोर्ट के बाद का RTSP/HTTP स्ट्रीम पथ दर्ज करें।
  - **कम-बैंडविड्थ सबस्ट्रीम पथ (वैकल्पिक)** (`lowBitrateStreamPath`): सापेक्ष RTSP पथ (जैसे `/cam_01_low` या `/Streaming/Channels/102`), पूर्ण `rtsp://` URL, या वैकल्पिक 7वाँ CSV कॉलम `LowBitrateStreamPath0` / `SubstreamPath0` दर्ज करें। यह कैमरे के मूल कम-बिटरेट H.264 सबस्ट्रीम से मोबाइल/सेल्युलर अनुकूली लाइव HLS (Viewer में **वीडियो गुणवत्ता**: `स्वतः / उच्च / निम्न`) सक्षम करता है—बिना किसी निष्क्रिय सॉकेट या सर्वर-साइड सॉफ़्टवेयर ट्रांसकोडिंग के।
- शीर्ष टूलबार में **लागू करें (Apply)** और **सहेजें (Save)** पर क्लिक करें ताकि SensorHub चाइल्ड RPM, ऑक्यूपेंसी प्रोसेस और कैमरा मॉड्यूल बना व शुरू कर सके।

<details class="oscar-video-guide">
  <summary>वीडियो गाइड (#06, 14.9s): लेन सिस्टम और जियोरेफ़रेंस्ड साइट आरेख कॉन्फ़िगर करें</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/hi/06-admin-manual-lane-and-site-diagram.vtt" srclang="hi" label="हिन्दी" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>वीडियो गाइड (#07, 11.8s): बाहरी EML VM-250 प्लगइन अपलोड करें और प्रति-लेन EML सक्षम करें</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/hi/07-admin-eml-plugin-setup.vtt" srclang="hi" label="हिन्दी" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>वीडियो गाइड (#17, 32.4s): वाहन OCR कॉन्फ़िगर करें, बहु-पास पारगमन की तुलना करें और अधिनिर्णय करें</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/hi/17-vehicle-ocr-and-adjudication.vtt" srclang="hi" label="हिन्दी" default>
  </video>
</details>

## वाहन OCR घूर्णन पुनः प्रयास

वाहन OCR में, `uprightContainerConfidence` (घूर्णन पुनः प्रयास से पहले सीधा विश्वास स्तर) का डिफ़ॉल्ट मान `0.85` है और यह `0.0` से `1.0` तक के मान स्वीकार करता है। अधिक मान रखने पर 180 डिग्री पर अधिक अनिश्चित सीधे कंटेनर पठन पुनः आज़माए जाते हैं। यह सेटिंग प्रत्येक लेन के लिए स्वतंत्र रूप से दोनों रिज़ॉल्यूशन पर अंतर्निहित DBNet पथ पर लागू होती है; यह उम्मीदवार स्वीकृति, फ़ास्ट-मॉडल या बहु-फ़्रेम अर्ली-स्टॉप सीमा मानों को नहीं बदलती है। कस्टम इंजन प्लगइन इसे अनदेखा कर सकते हैं। फ़ील्ड अनुपस्थित होने पर मौजूदा सहेजे गए कॉन्फ़िगरेशन डिफ़ॉल्ट मान बनाए रखते हैं। सामान्य Admin कार्यप्रवाह का उपयोग करके लेन कॉन्फ़िगरेशन सहेजें और लागू करें।
