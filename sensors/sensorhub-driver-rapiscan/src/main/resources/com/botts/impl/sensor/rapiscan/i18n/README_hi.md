# Rapiscan रेडिएशन पोर्टल मॉनिटर

Rapiscan ड्राइवर TCP पर RPM से जुड़ता है और गामा, न्यूट्रॉन, ऑक्यूपेंसी और संबंधित डेटा प्रकाशित करता है।

## कॉन्फ़िगरेशन

- एक विशिष्ट सीरियल नंबर और लेन ID दर्ज करें।
- **संचार सेटिंग्स** के अंतर्गत, एक TCP प्रदाता जोड़ें और RPM होस्ट व पोर्ट दर्ज करें।
- कनेक्शन समय-सीमा, पुनः प्रयास व्यवहार और पहुँच-योग्यता जांच कॉन्फ़िगर करें।
- जब सेंसर की स्थिति किसी लेन सिस्टम से विरासत में न मिली हो, तो उसे दर्ज करें।
- गामा और न्यूट्रॉन हार्डवेयर पैरामीटर के लिए **RPM गामा हार्डवेयर सेटअप** और **RPM न्यूट्रॉन हार्डवेयर सेटअप** का उपयोग करें; जब RPM दैनिक-फ़ाइल स्ट्रीम में अपने दैनिक सेटअप संदेश (`SG1`–`SG3` और `SN1`–`SN2`) प्रकाशित करता है, तो ड्राइवर मेमोरी में इन पैरामीटर को स्वचालित रूप से अद्यतन करता है और रीयल-टाइम स्ट्रीम को अवरुद्ध किए बिना किसी भी परिवर्तन को असिंक्रोनस `config.json` अद्यतन में समेकित करता है।
- **सेवाएँ > OSCAR सेवा मॉड्यूल > EML प्लगइन पथ** में बाहरी EML प्लगइन संग्रह अपलोड करने के बाद ही किसी VM250 EML लेन के लिए **EML विश्लेषण** सक्षम करें, फिर इसकी कोलिमेशन स्थिति और चौड़ाई दर्ज करें। गैर-खतरा EML अलार्म (`RELEASE`) डैशबोर्ड से दबा दिए जाते हैं और क्वेरी करने योग्य EML मेटाडेटा के साथ **EML गैर-खतरा** (कोड `9999`) के रूप में स्वतः अधिनिर्णित हो जाते हैं।
- नोड के साथ ड्राइवर शुरू करने के लिए **ऑटो स्टार्ट** सक्षम करें।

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
