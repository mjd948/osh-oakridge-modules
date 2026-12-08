# سیشن اور Passkey تصدیق

**سیشن اور Passkey تصدیق** ماڈیول ڈسک پر محفوظ سرور سائیڈ سیشنز (`OSCAR_SESSION`) کا استعمال کرتے ہوئے براؤزر، Passkey/FIDO2، اختیاری OpenID Connect (OIDC) کارپوریٹ SSO، تصدیق شدہ Zero Trust ٹنل، اور محدود دائرہ کار والے فیڈریشن ٹوکن درخواستوں کی تصدیق کرتا ہے۔

## سادہ زبان میں اصطلاحات

| اصطلاح | مفہوم |
| --- | --- |
| **سائن اِن رہیں (`0` ٹائم آؤٹ)** | **غیر فعالی کا ٹائم آؤٹ (Idle timeout)** اور **مکمل ٹائم آؤٹ (Absolute timeout)** کو `0` مقرر کرنے سے ورک اسٹیشنز براؤزر ری اسٹارٹ، ہوسٹ ریبوٹ، اور `oscar upgrade` کے دوران بھی سائن اِن رہتے ہیں جب تک صارف **Log Out** پر کلک نہ کرے یا کوئی ایڈمنسٹریٹر اکاؤنٹ غیر فعال نہ کر دے۔ |
| **Passkeys (WebAuthn / FIDO2)** | Windows Hello، Touch ID، Face ID، یا USB/NFC FIDO2 سیکیورٹی کیز (مثلاً YubiKey) کے ذریعے فشنگ-مقاوم سائن اِن — یہ انٹرنیٹ رسائی کے بغیر ایئر گیپڈ LANs پر 100% آف لائن کام کرتا ہے۔ |
| **بلک QR دعوت نامے (`/login/enroll?token=oscar_inv_...`)** | یک بار استعمال ہونے والے آن بورڈنگ لنکس اور پرنٹ کے قابل QR کوڈز جو **Users & Access -> Users & Roles -> Bulk Enroll (CSV / Paste)** میں تیار کیے جاتے ہیں تاکہ نئے آپریٹرز اور آڈیٹرز ایک ٹیپ میں Passkey یا مقامی پاس ورڈ ترتیب دے سکیں (فون سے پاک سہولیات کے لیے قابلِ مطالعہ متبادل کوڈز کے ساتھ)۔ |
| **OSCAR بمقابلہ Zero-Trust ہب اسناد کی علیحدگی** | OSCAR کے مقامی پاس ورڈز/Passkeys اور خود-میزبان Zero-Trust ہب اسناد (`ORNL/oscar-federation-hub` جو Docker Compose پر Headscale + Caddy + Authentik چلاتا ہے) دو الگ تہیں ہیں (فیلڈ نوڈز `oscar.sh remote-access enable` / `oscar.bat remote-access enable` کے ذریعے آؤٹ باؤنڈ منسلک ہوتے ہیں)۔ اپنا مقامی OSCAR پاس ورڈ تبدیل کرنے کے لیے Authentik پاس ورڈ تبدیل کرنا **لازمی نہیں**، اور Authentik میں کسی صارف کو غیر فعال/حذف کرنے سے Caddy پر ریموٹ رسائی فوری منسوخ ہو جاتی ہے جبکہ مقامی آف لائن Passkeys LAN پر 100% آزاد رہتے ہیں۔ |
| **مقامی متبادل + تنظیمی OIDC SSO** | تنظیمیں اختیاری طور پر Okta، Microsoft Entra ID، Keycloak، یا خود-میزبان [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub) (Docker Compose پر Headscale + Caddy + Authentik: `./oscar-hub.sh init --domain hub.example.org` اور `./oscar-hub.sh add-site <slug>`) کو OIDC یا forward-auth کے ذریعے منسلک کر سکتی ہیں جبکہ WAN بندش کی صورت میں فوری بحالی اور فون سے پاک سہولیات کے لیے مقامی پاس ورڈ اور Passkey اکاؤنٹس کو LAN پر 100% آزاد برقرار رکھ سکتی ہیں۔ |
| **فیڈریشن سروس ٹوکنز (`oscar_fed_...`)** | قابلِ منسوخی، کم از کم اختیارات والے `Viewer` یا `Operator` ٹوکنز: **(1)** ہدف سائٹ پر **Users & Access (`/users`) -> Federation Tokens** میں بنائیں، پھر **(2)** مانیٹرنگ سائٹ پر **Servers (`/servers`) -> Add Server -> Authentication Method: Federation Service Token** میں پیسٹ کریں تاکہ انسانی پاس ورڈز شیئر کیے بغیر **National View** اور **Multi-Pass Vehicle Search** کو ڈیٹا فراہم کیا جا سکے۔ |

## کنفیگریشن حوالہ

- **سیشن کوکی کا نام (Session cookie name)**: مبہم سیشن ٹوکن رکھنے والی براؤزر کوکی کا نام (`OSCAR_SESSION`)۔
- **غیر فعالی / مکمل ٹائم آؤٹ (سیکنڈ)**: واضح لاگ آؤٹ تک سائن اِن رہنے کے لیے `0` (ڈیفالٹ) مقرر کریں، یا مشترکہ کیوسک پر خودکار میعاد ختم ہونے کے لیے مثبت سیکنڈز درج کریں۔
- **ری اسٹارٹ کے دوران سیشنز برقرار رکھیں**: `.moduledata/oscar-identity.json` (`0600`) میں `SHA-256` سیشن ڈائجسٹس محفوظ کرتا ہے تاکہ ری اسٹارٹس پر آپریٹرز لاگ آؤٹ نہ ہوں۔
- **WebAuthn Relying Party ID**: Passkeys کے لیے اختیاری واضح ڈومین (خالی ہونے پر فعال HTTPS ہوسٹ نام استعمال ہوتا ہے، مثلاً `oscar.local`)۔
- **تنظیمی OIDC SSO**: اختیاری HTTPS اشاعت کار (issuer) URL، کلائنٹ ID/سیکرٹ، اسکوپس، اختیاری کسٹم PEM CA سرٹیفکیٹ پاتھ (نجی/لیب PKI کے لیے `oidcTrustedCaCertificatePath`)، گروپ-تا-کردار میپنگز (`oscar-admins`، `oscar-operators`، متبادل `viewer`)، اور اختیاری **بیرونی SSO ایڈمن کنسول URL** (`externalIdentityConsoleUrl`، جو `/users` پر **Open Federated User Console** کے طور پر ظاہر ہوتا ہے)۔
- **مصدقہ ٹنل SSO (Trusted Tunnel SSO)**: اختیاری تصدیق شدہ ٹنل یا Authentik forward-auth صارف (`X-Authentik-Username`) اور گروپس (`X-Authentik-Groups`، پائپ، کوما، سیمی کولن سے الگ کردہ، یا JSON ارے) ہیڈرز جو `>= 16` حروف کے مشترکہ سیکرٹ `X-Oscar-Tunnel-Secret` کے ذریعے محفوظ ہوتے ہیں (کسی بھی قابلِ اعتماد ریورس پراکسی کے لیے قابلِ ترتیب) اور `local` اکاؤنٹس کو اوور رائٹ نہیں کرتے۔
