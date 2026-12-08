# টেকসই OSCAR দৈনিক ফাইল জার্নাল সার্ভিস

**টেকসই OSCAR দৈনিক ফাইল জার্নাল সার্ভিস** কাঁচা রেডিয়েশন পোর্টাল মনিটর (RPM) বার্তাগুলো একটি ক্র্যাশ-পুনরুদ্ধারযোগ্য বাইনারি জার্নালে রেকর্ড করে এবং ক্রিপ্টোগ্রাফিক অখণ্ডতা ম্যানিফেস্ট (`SHA-256`)-সহ যাচাইকৃত দৈনিক CSV ফাইল (`dailyfiles/`) প্রকাশ করে।

## সহজ ভাষায় পরিভাষা

| পরিভাষা | অর্থ |
| --- | --- |
| **দৈনিক ফাইল (Daily File)** | একটি স্ট্যান্ডার্ড CSV লগ যাতে একটি লেনের এক ক্যালেন্ডার দিনের কাঁচা RPM অবস্থা, ব্যাকগ্রাউন্ড (`GB`, `NB`), অকুপ্যান্সি শুরু/শেষ (`GS`, `GX`), গামা/নিউট্রন কাউন্ট (`GC`, `NC`) এবং অ্যালার্ম (`GA`, `NA`, `NS`) লাইন থাকে। |
| **জার্নাল সেগমেন্ট** | একটি কেবল-সংযোজনযোগ্য বাইনারি ফাইল যা দৈনিক CSV প্রকাশের আগে প্রতিটি আগত RPM লাইনকে `CRC32C` চেকসামসহ ধারণ করে। দিনের মাঝপথে বিদ্যুৎ চলে গেলে, OSCAR পুনরায় চালুর সময় জার্নালটি রিপ্লে করে যাতে কোনো লেন বার্তা না হারায়। |
| **ম্যানিফেস্ট ও লেজার** | একটি ক্যালেন্ডার দিন শেষ হলে লিখিত যাচাইকরণ ফাইল। এগুলো প্রকাশিত CSV-এর নির্ভুল লাইন সংখ্যা, বাইট আকার এবং `SHA-256` চেকসাম সংরক্ষণ করে যাতে অপারেটর ও নিরীক্ষকরা নিশ্চিত হতে পারেন যে ফাইলটি সম্পূর্ণ এবং অপরিবর্তিত। |
| **Fsync** | বাফারকৃত অপারেটিং-সিস্টেম রাইটগুলোকে ফিজিক্যাল ডিস্কে ফ্লাশ করা যাতে অপ্রত্যাশিত হোস্ট রিবুটের পরেও গৃহীত RPM বার্তাগুলো টিকে থাকে। |

## কনফিগারেশন নির্দেশিকা

- **স্টোরেজ রুট**: ব্যক্তিগত বাইনারি জার্নাল এবং প্রকাশিত দৈনিক CSV ফাইল উভয়ই ধারণকারী মূল ফোল্ডার।
- **জার্নাল ডিরেক্টরি**: **স্টোরেজ রুট**-এর ভেতরের সাবফোল্ডার যেখানে সক্রিয় ও সিল করা বাইনারি জার্নাল সেগমেন্ট এবং দৈনিক লেজার সংরক্ষিত থাকে।
- **প্রকাশনা ডিরেক্টরি**: **স্টোরেজ রুট**-এর ভেতরের সাবফোল্ডার যেখানে সম্পূর্ণ দৈনিক CSV ফাইল এবং তাদের `.manifest.json` অখণ্ডতা ফাইল প্রকাশিত হয়।
- **দৈনিক ফাইল সময় অঞ্চল**: দৈনিক ফাইলের মধ্যরাত রোলওভার নির্ধারণের জন্য ব্যবহৃত স্থানীয় IANA সময় অঞ্চল (উদাহরণস্বরূপ, `UTC` বা `America/New_York`)।
- **দৈনিক ফাইল পর্যবেক্ষণ মোড**:
  - `LATEST` *(`PARQUET_PRIMARY` এবং `liveOnlyOutputNames: ["dailyFile"]`-এর সাথে সুপারিশকৃত OSCAR 4.0 ডিফল্ট)*: PostgreSQL, WAL বা Parquet-এ সারি অনুলিপি না করেই সরাসরি টেকসই CRC32C জার্নাল এবং মধ্যরাত CSV/ম্যানিফেস্টে লেখার পাশাপাশি ConSys MQTT-এর মাধ্যমে লাইভ `dailyFile` বার্তা স্ট্রিম করে; `/buckets/dailyfiles/dailyfile-slice` আজকের অসিলকৃত লাইভ জার্নাল রেকর্ড এবং সম্পূর্ণ-দিনের CSV উভয়ই পরিবেশন করে।
  - `FULL`: লিগ্যাসি স্থাপনার জন্য সামঞ্জস্যপূর্ণ `dailyFile` পর্যবেক্ষণ প্রকাশ করে এবং দিনের CSV ও ম্যানিফেস্ট যাচাই হলে সম্পূর্ণ ডেটাবেস সারিগুলো পরিষ্কার করে।
  - `NONE`: লাইভ `dailyFile` ConSys পর্যবেক্ষণ প্রকাশ না করেই শুধুমাত্র টেকসই বাইনারি জার্নাল ও দৈনিক CSV ফাইল লেখে।
- **Fsync বিরতি (মিলিসেকেন্ড)**, **সর্বোচ্চ আনফোর্সড রেকর্ড** এবং **সর্বোচ্চ আনফোর্সড বাইট**: গৃহীত RPM লাইনগুলো কত ঘন ঘন ফিজিক্যাল ডিস্কে ফ্লাশ হবে তা নিয়ন্ত্রণ করে (ডিফল্টভাবে `1000 ms`, `256 রেকর্ড` বা `262144 বাইট`)।
- **সর্বোচ্চ সেগমেন্ট বাইট** এবং **সর্বোচ্চ সেগমেন্ট বয়স (সেকেন্ড)**: কখন একটি সক্রিয় জার্নাল ফাইল নতুন সেগমেন্ট ফাইলে রোলওভার করবে তা নিয়ন্ত্রণ করে।
- **সর্বোচ্চ রেকর্ড বাইট**: UTF-8 বাইটে একটি একক কাঁচা RPM বার্তার অনুমোদিত সর্বোচ্চ আকার।
- **সিল করা জার্নাল সংরক্ষণ (দিন)**: একটি দিন শেষ হওয়ার এবং এর প্রকাশিত CSV যাচাইকরণের পর সিল করা বাইনারি জার্নাল সেগমেন্ট কত দিন রাখা হবে (`0` সিল করা সেগমেন্টগুলো অনির্দিষ্টকাল ধরে রাখে)।
- **সিল করা জার্নাল মোছার আগে ব্যাকআপ আবশ্যিক করুন**: সক্রিয় থাকলে, কোনো বাহ্যিক ব্যাকআপ যাচাইকরণ মার্কার দিনটি অফ-হোস্টে আর্কাইভ হয়েছে বলে নিশ্চিত না করা পর্যন্ত OSCAR মেয়াদোত্তীর্ণ সিল করা জার্নাল দিন মুছে ফেলবে না।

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

<details class="oscar-video-guide">
  <summary>ভিডিও গাইড (#03, 11.4s): Parquet কোল্ড-টায়ার আর্কাইভ ও একক-স্ন্যাপশট ব্যাকআপ যাচাইকরণ</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/03-archive-and-snapshot-backup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/03-archive-and-snapshot-backup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/03-archive-and-snapshot-backup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/03-archive-and-snapshot-backup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/03-archive-and-snapshot-backup.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/bn/03-archive-and-snapshot-backup.vtt" srclang="bn" label="বাংলা" default>
  </video>
</details>
