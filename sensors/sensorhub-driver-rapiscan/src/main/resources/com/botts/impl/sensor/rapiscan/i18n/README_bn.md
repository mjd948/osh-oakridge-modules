# Rapiscan রেডিয়েশন পোর্টাল মনিটর

Rapiscan ড্রাইভারটি TCP-এর মাধ্যমে একটি RPM-এর সাথে সংযুক্ত হয় এবং গামা, নিউট্রন, অকুপ্যান্সি ও সংশ্লিষ্ট ডেটা প্রকাশ করে।

## কনফিগারেশন

- একটি অনন্য সিরিয়াল নম্বর এবং লেন ID লিখুন।
- **যোগাযোগ সেটিংস**-এর অধীনে একটি TCP প্রোভাইডার যোগ করুন এবং RPM হোস্ট ও পোর্ট লিখুন।
- সংযোগ সময়সীমা, পুনঃচেষ্টা আচরণ এবং নাগালযোগ্যতা পরীক্ষা কনফিগার করুন।
- লেন সিস্টেম থেকে স্বয়ংক্রিয়ভাবে উত্তরাধিকারসূত্রে না পেলে সেন্সরের অবস্থান লিখুন।
- গামা ও নিউট্রন হার্ডওয়্যার প্যারামিটারগুলোর জন্য **RPM গামা হার্ডওয়্যার সেটআপ** এবং **RPM নিউট্রন হার্ডওয়্যার সেটআপ** ব্যবহার করুন; যখন RPM দৈনিক-ফাইল স্ট্রিমে এর দৈনিক সেটআপ বার্তা (`SG1`–`SG3` এবং `SN1`–`SN2`) প্রকাশ করে, তখন ড্রাইভারটি স্বয়ংক্রিয়ভাবে মেমোরিতে এই প্যারামিটারগুলো আপডেট করে এবং রিয়েল-টাইম স্ট্রিম বাধাগ্রস্ত না করেই যেকোনো পরিবর্তন একটি অ্যাসিঙ্ক্রোনাস `config.json` আপডেটে একত্রিত করে।
- **সার্ভিসসমূহ > OSCAR সার্ভিস মডিউল > EML প্লাগইন পাথ**-এ বাহ্যিক EML প্লাগইন আর্কাইভ আপলোড করার পর শুধুমাত্র VM250 EML লেনের জন্য **EML বিশ্লেষণ** সক্রিয় করুন, তারপর এর কলিমেশন অবস্থা ও প্রস্থ লিখুন। অ-হুমকি EML অ্যালার্মগুলো (`RELEASE`) ড্যাশবোর্ড থেকে দমন করা হয় এবং অনুসন্ধানযোগ্য EML মেটাডেটাসহ স্বয়ংক্রিয়ভাবে **EML অ-হুমকি** (কোড `9999`) হিসেবে নিষ্পত্তি করা হয়।
- নোডের সাথে ড্রাইভারটি চালু করতে **স্বয়ংক্রিয় সূচনা (Auto Start)** সক্রিয় করুন।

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
