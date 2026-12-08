# FFmpeg ভিডিও ড্রাইভার

**FFmpeg ভিডিও ড্রাইভার** একটি IP ক্যামেরা স্ট্রিম (RTSP/HTTP) বা ভিডিও ফাইলের সাথে সংযুক্ত হয়, OSCAR Viewer-এ কম-বিলম্বের লাইভ ভিডিও সরবরাহ করে এবং অকুপ্যান্সি অ্যালার্ম ঘটলে সংরক্ষিত JPEG প্রমাণ ফ্রেম (`frame-01.jpg` থেকে `frame-05.jpg`) নিষ্কাশন করে।

## সহজ ভাষায় পরিভাষা

| পরিভাষা | অর্থ |
| --- | --- |
| **কীফ্রেম / GOP বিরতি (`1–2 s`)** | একটি সম্পূর্ণ রেফারেন্স ভিডিও ফ্রেম (`I-frame`)। ক্যামেরাগুলোকে প্রতি `1–2 সেকেন্ড` পরপর একটি কীফ্রেম পাঠানোর জন্য কনফিগার করা উচিত (`30 fps`-এ `GOP 30–60`), যাতে লাইভ স্ট্রিম তাৎক্ষণিকভাবে শুরু হয় এবং অ্যালার্ম স্ন্যাপশটগুলো যানবাহনের অতিক্রমণের সাথে নিখুঁতভাবে মিলে যায়। |
| **সংরক্ষিত 5-ফ্রেম মিডিয়া** | প্রতিটি অ্যালার্ম অকুপ্যান্সির জন্য OSCAR অকুপ্যান্সি উইন্ডোজুড়ে সমান ব্যবধানে 5টি JPEG ফ্রেম নিষ্কাশন করে। 30 দিন পর (`retainedSecondaryFramesDays = 30`), মাধ্যমিক ফ্রেমগুলো (`01`, `02`, `04`, `05`) ছাঁটাই করা হয় এবং মধ্যবর্তী কীফ্রেম (`frame-03.jpg`) সম্পূর্ণ মিডিয়া সংরক্ষণ সময়কাল জুড়ে সংরক্ষিত থাকে। |
| **লুপব্যাক RTSP প্রক্সি (`mediamtx`)** | OSCAR সার্ভিসে **লাইভ স্ট্রিম মোড** `RTSP_PROXY` বা `HYBRID` নির্ধারিত থাকলে, OSCAR স্থানীয় `mediamtx` লুপব্যাক সার্ভারে (`127.0.0.1:8554`) H.264 ফ্রেম প্রকাশ করে যাতে ফিজিক্যাল লেন ক্যামেরায় একাধিক সংযোগ না খুলেই একাধিক অপারেটর ব্রাউজার লাইভ ভিডিও দেখতে পারে। |

## সংযোগ

- **সংযোগ স্ট্রিং** / **ফাইল পাথ**: লাইভ RTSP/HTTP ক্যামেরা স্ট্রিমের জন্য **সংযোগ স্ট্রিং**, অথবা রেকর্ড করা ভিডিও প্লেব্যাকের জন্য **ফাইল পাথ** নির্ধারণ করুন।
- **কম-ব্যান্ডউইথ সাবস্ট্রিম URL (ঐচ্ছিক)** (`lowBitrateConnectionString`): মোবাইল বা দুর্বল সেলুলার সংযোগে চাহিদা অনুযায়ী অ্যাডাপ্টিভ বিটরেট (ABR) HLS (`master.m3u8` → `live.m3u8` + `low.m3u8`) চালানোর জন্য ঐচ্ছিক সেকেন্ডারি H.264 RTSP সাবস্ট্রিম (সাধারণত `480×360` বা `640×360`, `10–15 fps`, `300–450 kbps`, 1-সেকেন্ড ক্লোজড GOP)। এটি নিষ্ক্রিয় অবস্থায় কোনো সাবস্ট্রিম সকেট খোলে না, সার্ভার-সাইড সফটওয়্যার ট্রান্সকোডিং করে না এবং নাগালের বাইরে থাকলে স্বয়ংক্রিয়ভাবে মূল স্ট্রিমে ফিরে যায়।
- **TCP ব্যবহার করুন**: প্যাকেট-ক্ষতিগ্রস্ত বা ফায়ারওয়ালযুক্ত নেটওয়ার্কে RTSP ক্যামেরার জন্য TCP ট্রান্সপোর্ট সক্রিয় করুন; অন্যথায় UDP ব্যবহৃত হয়।
- **ডেটা টাইমস্ট্যাম্প উপেক্ষা করুন**: ক্যামেরার অভ্যন্তরীণ ঘড়ি নির্ধারিত না থাকলে বা অনির্ভরযোগ্য হলে এটি সক্রিয় করুন যাতে OSCAR সার্ভারের ঘড়ি ব্যবহার করে ফ্রেমে টাইমস্ট্যাম্প যুক্ত করে।

## আউটপুটসমূহ

- **ভিডিও ফ্রেম**: লাইভ MJPEG/WebRTC/HLS দর্শন এবং সংরক্ষিত 5-ফ্রেম অ্যালার্ম নিষ্কাশনের জন্য এনকোড করা H.264 ভিডিও ফ্রেম প্রকাশ করে।
- **HLS**: ফাইল-ব্যাকড HLS আউটপুট প্রয়োজন হলে একটি HTTP Live Streaming প্লেলিস্ট প্রকাশ করে।
- প্রয়োজন অনুযায়ী স্ট্রিম ID, সংযোগ সময়সীমা এবং স্বয়ংক্রিয় পুনঃসংযোগ বিরতি কনফিগার করুন।

<details class="oscar-video-guide">
  <summary>ভিডিও গাইড (#11, 12.0s): লাইভ লেন ক্যামেরা স্ট্রিম ও গামা/নিউট্রন তরঙ্গরূপ পরিদর্শন</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/11-live-lane-video-and-charts.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/11-live-lane-video-and-charts.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/11-live-lane-video-and-charts.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/11-live-lane-video-and-charts.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/11-live-lane-video-and-charts.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/bn/11-live-lane-video-and-charts.vtt" srclang="bn" label="বাংলা" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>ভিডিও গাইড (#13, 19.4s): সংরক্ষিত 5-ফ্রেম মিডিয়া, দৈনিক ফাইল আউটপুট পর্যালোচনা ও নিষ্পত্তি</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/13-event-details-adjudication-and-daily-file.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/13-event-details-adjudication-and-daily-file.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/13-event-details-adjudication-and-daily-file.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/13-event-details-adjudication-and-daily-file.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/13-event-details-adjudication-and-daily-file.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/bn/13-event-details-adjudication-and-daily-file.vtt" srclang="bn" label="বাংলা" default>
  </video>
</details>
