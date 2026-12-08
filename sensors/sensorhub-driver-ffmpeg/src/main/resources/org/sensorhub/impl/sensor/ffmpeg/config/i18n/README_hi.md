# FFmpeg वीडियो ड्राइवर

**FFmpeg वीडियो ड्राइवर** किसी IP कैमरा स्ट्रीम (RTSP/HTTP) या वीडियो फ़ाइल से जुड़ता है, OSCAR Viewer को कम-विलंबता वाला लाइव वीडियो उपलब्ध कराता है, और ऑक्यूपेंसी अलार्म होने पर प्रतिधारित JPEG साक्ष्य फ़्रेम (`frame-01.jpg` से `frame-05.jpg` तक) निकालता है।

## सरल भाषा में शब्दावली

| शब्द | अर्थ |
| --- | --- |
| **कीफ़्रेम / GOP अंतराल (`1–2 s`)** | एक पूर्ण संदर्भ वीडियो फ़्रेम (`I-frame`)। कैमरों को हर `1–2 सेकंड` (`30 fps` पर `GOP 30–60`) में एक कीफ़्रेम भेजने के लिए कॉन्फ़िगर किया जाना चाहिए ताकि लाइव स्ट्रीम तुरंत शुरू हों और अलार्म स्नैपशॉट वाहन के गुज़रने के साथ सटीक रूप से संरेखित हों। |
| **प्रतिधारित 5-फ़्रेम मीडिया** | प्रत्येक अलार्म ऑक्यूपेंसी के लिए, OSCAR ऑक्यूपेंसी विंडो में समान अंतराल पर 5 JPEG फ़्रेम निकालता है। 30 दिनों (`retainedSecondaryFramesDays = 30`) के बाद, द्वितीयक फ़्रेम (`01`, `02`, `04`, `05`) की छंटाई कर दी जाती है जबकि मध्यबिंदु कीफ़्रेम (`frame-03.jpg`) को संपूर्ण मीडिया प्रतिधारण अवधि तक रखा जाता है। |
| **लूपबैक RTSP प्रॉक्सी (`mediamtx`)** | जब OSCAR सेवा में **लाइव स्ट्रीम मोड** `RTSP_PROXY` या `HYBRID` पर सेट होता है, तो OSCAR स्थानीय `mediamtx` लूपबैक सर्वर (`127.0.0.1:8554`) पर H.264 फ़्रेम प्रकाशित करता है ताकि अनेक ऑपरेटर ब्राउज़र भौतिक लेन कैमरे से दोहरे कनेक्शन खोले बिना लाइव वीडियो देख सकें। |

## कनेक्शन

- **कनेक्शन स्ट्रिंग** / **फ़ाइल पथ**: लाइव RTSP/HTTP कैमरा स्ट्रीम के लिए **कनेक्शन स्ट्रिंग**, या रिकॉर्ड किए गए वीडियो प्लेबैक के लिए **फ़ाइल पथ** सेट करें।
- **कम-बैंडविड्थ सबस्ट्रीम URL (वैकल्पिक)** (`lowBitrateConnectionString`): मोबाइल या कमज़ोर सेल्युलर लिंक पर मांग के अनुसार अनुकूली बिटरेट (ABR) HLS (`master.m3u8` → `live.m3u8` + `low.m3u8`) के लिए वैकल्पिक द्वितीयक H.264 RTSP सबस्ट्रीम (सामान्यतः `480×360` या `640×360`, `10–15 fps`, `300–450 kbps`, 1-सेकंड बंद GOP)। यह निष्क्रिय अवस्था में कोई सबस्ट्रीम सॉकेट नहीं खोलता, सर्वर पर कोई सॉफ़्टवेयर ट्रांसकोडिंग नहीं करता, और अनुपलब्ध होने पर स्वचालित रूप से मुख्य स्ट्रीम पर लौट आता है।
- **TCP का उपयोग करें**: हानिपूर्ण या फ़ायरवॉल वाले नेटवर्क पर RTSP कैमरों के लिए TCP ट्रांसपोर्ट सक्षम करें; अन्यथा UDP का उपयोग किया जाता है।
- **डेटा टाइमस्टैम्प अनदेखा करें**: जब कैमरे की आंतरिक घड़ी सेट न हो या अविश्वसनीय हो तो इसे सक्षम करें ताकि OSCAR सर्वर घड़ी से फ़्रेम पर टाइमस्टैम्प लगाए।

## आउटपुट

- **वीडियो फ़्रेम**: लाइव MJPEG/WebRTC/HLS देखने और प्रतिधारित 5-फ़्रेम अलार्म निष्कर्षण के लिए प्रयुक्त एन्कोडेड H.264 वीडियो फ़्रेम प्रकाशित करता है।
- **HLS**: जब फ़ाइल-समर्थित HLS आउटपुट आवश्यक हो, तो HTTP Live Streaming प्लेलिस्ट प्रकाशित करता है।
- आवश्यकतानुसार स्ट्रीम ID, कनेक्शन समय-सीमा और स्वचालित पुनः कनेक्शन अंतराल कॉन्फ़िगर करें।

<details class="oscar-video-guide">
  <summary>वीडियो गाइड (#11, 12.0s): लाइव लेन कैमरा स्ट्रीम और गामा/न्यूट्रॉन वेवफ़ॉर्म की जांच करें</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/11-live-lane-video-and-charts.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/11-live-lane-video-and-charts.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/11-live-lane-video-and-charts.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/11-live-lane-video-and-charts.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/11-live-lane-video-and-charts.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/hi/11-live-lane-video-and-charts.vtt" srclang="hi" label="हिन्दी" default>
  </video>
</details>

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
