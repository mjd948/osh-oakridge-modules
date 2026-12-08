# লেন সেন্সর সিস্টেম

**লেন সেন্সর সিস্টেম** একটি রেডিয়েশন পোর্টাল মনিটর (RPM), এর অকুপ্যান্সি ডেটা প্রসেস এবং সর্বোচ্চ চারটি লেন ক্যামেরার জন্য একটি মূল লেন কন্টেইনার তৈরি করে।

## সহজ ভাষায় পরিভাষা

| পরিভাষা | অর্থ |
| --- | --- |
| **অপারেশনাল ভিউ কী** | একটি ঐচ্ছিক ট্যাগ (উদাহরণস্বরূপ, `north-gate` বা `cargo-inbound`) যা এই লেনটিকে OSCAR Viewer-এ একটি নামযুক্ত অপারেটর ওয়ার্কস্পেসে গোষ্ঠীবদ্ধ করে। |
| **দীর্ঘায়িত অকুপ্যান্সি থ্রেশহোল্ড (মিনিট)** | কোনো সক্রিয় অকুপ্যান্সি `Fault - Extended Occupancy` ইভেন্ট হিসেবে লগ হওয়ার আগে মিনিটে সময়কাল (`1`–`1440`, ডিফল্ট `1`)। দীর্ঘায়িত অকুপ্যান্সির সময় যেকোনো শুধু-গামা অ্যালার্ম (কোনো নিউট্রন অ্যালার্ম ছাড়া) স্বয়ংক্রিয়ভাবে `Code 9998: Extended Occupancy Gamma Alarm` হিসেবে নিষ্পত্তি করা হয়। |
| **বর্ধিত মেশিন লার্নিং (EML)** | ঐচ্ছিক Rapiscan অ্যালগরিদম যা নিম্ন-, মধ্য- এবং উচ্চ-শক্তির গামা কাউন্ট তুলনা করে প্রাকৃতিক কার্গো বিকিরণ (**NORM**, যা স্বয়ংক্রিয়ভাবে `Code 9999: EML Non-Threat` হিসেবে নিষ্পত্তি হয়) এবং ঘনীভূত হুমকির উৎসের মধ্যে পার্থক্য করে। |
| **যানবাহন OCR (`ocrConfig`)** | ঐচ্ছিক প্রতি-লেন ব্যাকগ্রাউন্ড OCR (ডিফল্টভাবে `Enable Vehicle OCR = false`) যা CPU ও হিপ রিসোর্স উপলব্ধ থাকা সাপেক্ষে অকুপ্যান্সি ক্যামেরা ক্লিপ থেকে অ্যাসিঙ্ক্রোনাসভাবে ISO 6346 শিপিং কন্টেইনার কোড (চেক-ডিজিট যাচাইসহ) ও লাইসেন্স প্লেট পড়ে, `vehicleOcr` (`PARQUET_PRIMARY`) পরামর্শ, তারিখ-বিভক্ত ক্রপ থাম্বনেইল (`files/ocr/crops/<YYYY-MM-DD>/`, সংরক্ষিত `frame-03.jpg` মিডিয়া এবং `ocrCropRetentionDays = 365`-এর সাথে সমন্বিত) এবং নিষ্পত্তির সময় **যানবাহন ID** স্বয়ংক্রিয়-পূরণ প্রকাশ করে। `Alarms Only` আনচেক করা থাকলে, অ-অ্যালার্ম ক্লিপগুলো অস্থায়ীভাবে স্ক্যান করে OCR-এর পরপরই মুছে ফেলা হয় এবং `occupancy.videoPaths` ফাঁকা (`[]`) থাকে। |
| **RPM লাইট ও সাউন্ড (`webRelayConfig`)** | ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) HTTP/XML ইউনিটের (`stateFull.xml` / `state.xml`) জন্য ঐচ্ছিক প্রতি-লেন নেটওয়ার্ক রিলে নিয়ন্ত্রণ (ডিফল্টভাবে `Enable WebRelay Control = false`)। এটি **স্বয়ংক্রিয় (`AUTO`)** অকুপ্যান্সি/EML গেটকিপিং (অকুপ্যান্সির সময় `R1=1, R2=1` আর্ম করা, `Code 9999: EML Non-Threat` এবং ঐচ্ছিকভাবে `Code 9998: Extended Occupancy Gamma Alarm`-এ ফিজিক্যাল লাইট ও সাউন্ড দমন করা, এবং কার্যকর অ্যালার্মে `R3` গামা লাল বাতি + সাইরেন এবং/অথবা `R4` নিউট্রন নীল বাতি পালস করা), **পাস-থ্রু (`PASS_THROUGH`)**, **নিঃশব্দ (`MUTED`)**, এবং প্রাথমিক পিলার ইউনিট ও ঐচ্ছিক সহায়ক ড্রাই-কন্টাক্ট ইউনিটজুড়ে ম্যানুয়াল প্রশাসক ওভাররাইড সমর্থন করে। |
| **Modbus ঠিকানার পরিসর** | TCP/IP-এর মাধ্যমে Aspect RPM কন্ট্রোলার দ্বারা ব্যবহৃত রেজিস্টার পরিসর (`শুরু` এবং `শেষ`)। |

## সাধারণ কনফিগারেশন

- **মডিউলের নাম** এবং **লেন UID**: লেনটির একটি অনন্য প্রদর্শিত নাম এবং অনন্য ID দিন (`urn:osh:system:lane:`-এর শেষে `id` প্রত্যয় যুক্ত হয়)।
- **অপারেশনাল ভিউ কী**: OSCAR সার্ভিসে এই লেনটিকে একটি অপারেশনাল ভিউ-তে নির্ধারণ করতে ব্যবহৃত ঐচ্ছিক ভিউ কী।
- **দীর্ঘায়িত অকুপ্যান্সি থ্রেশহোল্ড (মিনিট)**: সক্রিয় অকুপ্যান্সি দীর্ঘায়িত অকুপ্যান্সি ত্রুটি লগ করার এবং শুধু-গামা দীর্ঘায়িত অকুপ্যান্সি স্বয়ংক্রিয়-নিষ্পত্তি সক্রিয় করার আগে মিনিটে সময়কাল (ডিফল্ট `1` মিনিট)।
- **যানবাহন OCR**: ঐচ্ছিক প্রতি-লেন OCR সেটিংস (`Enable Vehicle OCR`, `Alarms Only`, `Model Directory`, `Read Container Numbers`, `Read License Plates`, `Camera UIDs`, `Frames Per Clip`, `Container Min Confidence`, `Plate Min Confidence`, `Ignore Top Band Fraction`, `Ignore Bottom Band Fraction`)। ডিফল্টভাবে নিষ্ক্রিয় এবং বন্ধ থাকলে রানটাইম ওভারহেড শূন্য।
- **RPM লাইট ও সাউন্ড (WebRelay-Quad)**: ঐচ্ছিক প্রতি-লেন WebRelay-Quad সেটিংস (`Enable WebRelay Control`, `Operating Mode`, `Suppress Extended Occupancy Gamma (Code 9998)`, `Primary Host / IP`, `HTTP Port`, ঐচ্ছিক `Username` / `Password`, `Gamma Pulse Duration (s)`, `Neutron Pulse Duration (s)`, `Poll Interval (s)`, `HTTP Timeout (ms)`, এবং ঐচ্ছিক `Ancillary Dry-Contact Unit`)। এতে SensorHub Admin এবং OSCAR Viewer (`Status of Health` এবং `Lane View`)-এ লাইভ প্রশাসক নিয়ন্ত্রণ বাটন অন্তর্ভুক্ত রয়েছে।
- **অবস্থান**: লেনের স্থির অক্ষাংশ ও দ্রাঘিমাংশ লিখুন (অথবা OSCAR সার্ভিসের সাইট ডায়াগ্রামে লেন পিনটি বসান)।
- **লেন অপসারণের সময় ডেটা মুছুন**: এটি **শুধুমাত্র** তখনই সক্রিয় করুন যখন এই লেনটি মুছে ফেললে এর ঐতিহাসিক সংরক্ষিত রেকর্ডগুলোও স্থায়ীভাবে মুছে ফেলা উচিত।

## লেন বিকল্পসমূহ

- **প্রাথমিক RPM কনফিগারেশন**:
  - **Rapiscan**, **Aspect**, অথবা **RS-350** নির্বাচন করুন এবং ডিভাইসের IP/হোস্ট ও TCP পোর্ট লিখুন (Rapiscan-এর জন্য সাধারণত `10001`, Aspect Modbus-এর জন্য `502`, RS-350-এর জন্য `1627`)।
  - **Aspect**-এর জন্য Modbus ঠিকানার পরিসর (`শুরু` এবং `শেষ`) লিখুন।
  - **Rapiscan**-এর জন্য, নোডে একটি আপলোড করা `.jar` EML প্লাগইন থাকলে **EML কনফিগারেশন** (`EML Enabled`, `One Panel Mode`, `Custom Parameters`, এবং `Use Auto Accumulate Time`) কনফিগার করুন।
- **প্রাথমিক ক্যামেরা কনফিগারেশন**:
  - প্রতি লেনে সর্বোচ্চ **4**টি **Sony**, **Axis**, অথবা **কাস্টম** ক্যামেরা যোগ করুন।
  - **Axis** ক্যামেরার জন্য স্ট্রিম কোডেক (`H.264`) নির্বাচন করুন। **কাস্টম** ক্যামেরার জন্য হোস্ট ও পোর্টের পর RTSP/HTTP স্ট্রিম পাথ লিখুন।
  - **কম-ব্যান্ডউইথ সাবস্ট্রিম পাথ (ঐচ্ছিক)** (`lowBitrateStreamPath`): একটি আপেক্ষিক RTSP পাথ (যেমন `/cam_01_low` বা `/Streaming/Channels/102`), পূর্ণ `rtsp://` URL, অথবা ঐচ্ছিক ৭ম CSV কলাম `LowBitrateStreamPath0` / `SubstreamPath0` লিখুন। এটি ক্যামেরার নিজস্ব নিম্ন-বিটরেট H.264 সাবস্ট্রিম ব্যবহার করে মোবাইল ও সেলুলার সংযোগে অ্যাডাপ্টিভ লাইভ HLS (Viewer-এ **ভিডিও মান**: `স্বয়ংক্রিয় / উচ্চ / নিম্ন`) সক্রিয় করে—কোনো নিষ্ক্রিয় সকেট ও সার্ভার-সাইড সফটওয়্যার ট্রান্সকোডিং ছাড়াই।
- উপরের টুলবারে **প্রয়োগ করুন (Apply)** এবং **সংরক্ষণ করুন (Save)** ক্লিক করুন যাতে SensorHub অধীনস্থ RPM, অকুপ্যান্সি প্রসেস এবং ক্যামেরা মডিউলগুলো তৈরি করে চালু করে।

<details class="oscar-video-guide">
  <summary>ভিডিও গাইড (#06, 14.9s): লেন সিস্টেম ও জিওরেফারেন্সযুক্ত সাইট ডায়াগ্রাম কনফিগার করুন</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/bn/06-admin-manual-lane-and-site-diagram.vtt" srclang="bn" label="বাংলা" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>ভিডিও গাইড (#07, 11.8s): বাহ্যিক EML VM-250 প্লাগইন আপলোড ও প্রতি-লেন EML সক্রিয়করণ</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/bn/07-admin-eml-plugin-setup.vtt" srclang="bn" label="বাংলা" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>ভিডিও গাইড (#17, 32.4s): যানবাহন OCR কনফিগার, বহু-অতিক্রমণ তুলনা ও নিষ্পত্তি</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/bn/17-vehicle-ocr-and-adjudication.vtt" srclang="bn" label="বাংলা" default>
  </video>
</details>

## যানবাহন OCR ঘূর্ণন পুনঃচেষ্টা

যানবাহন OCR-এ `uprightContainerConfidence` (ঘূর্ণন পুনঃচেষ্টার আগে সোজা কন্টেইনার আস্থা) ডিফল্টভাবে `0.85` নির্ধারিত থাকে এবং `0.0` থেকে `1.0` পর্যন্ত মান গ্রহণ করে। উচ্চতর মান আরও অনিশ্চিত সোজা কন্টেইনার রিডগুলোকে 180 ডিগ্রি ঘুরিয়ে পুনরায় চেষ্টা করে। এই সেটিংটি প্রতিটি লেনের জন্য স্বাধীনভাবে উভয় রেজোলিউশনে অন্তর্নির্মিত DBNet পাথে প্রযোজ্য; এটি প্রার্থী গ্রহণযোগ্যতা, দ্রুত-মডেল বা বহু-ফ্রেম আর্লি-স্টপ থ্রেশহোল্ড পরিবর্তন করে না। কাস্টম ইঞ্জিন প্লাগইনগুলো এটি উপেক্ষা করতে পারে। ক্ষেত্রটি অনুপস্থিত থাকলে বিদ্যমান সংরক্ষিত কনফিগারেশনগুলো ডিফল্ট মান বজায় রাখে। প্রচলিত Admin কর্মপ্রবাহ ব্যবহার করে লেন কনফিগারেশন সংরক্ষণ ও প্রয়োগ করুন।
