# Σύστημα αισθητήρων λωρίδας

Το **Σύστημα αισθητήρων λωρίδας** δημιουργεί ένα γονικό σύστημα για μία πύλη ανίχνευσης ακτινοβολίας (RPM), τη διεργασία διέλευσης και έως τέσσερις κάμερες λωρίδας.

## Επεξήγηση όρων σε απλή γλώσσα

| Όρος | Σημασία |
| --- | --- |
| **Κλειδί επιχειρησιακής προβολής (`Operational View Key`)** | Προαιρετική ετικέτα (π.χ. `north-gate` ή `cargo-inbound`) που ομαδοποιεί τη λωρίδα σε έναν επώνυμο χώρο εργασίας χειριστή στο OSCAR Viewer. |
| **Ενισχυμένη μηχανική μάθηση (`EML`, Enhanced Machine Learning)** | Προαιρετικός αλγόριθμος Rapiscan που συγκρίνει μετρήσεις γάμμα χαμηλής, μεσαίας και υψηλής ενέργειας για να διακρίνει τη φυσική ακτινοβολία φορτίων (**NORM**, αυτόματη αξιολόγηση ως `Code 9999: EML Non-Threat`) από πηγές απειλής. |
| **OCR οχημάτων (`ocrConfig`)** | Προαιρετική ασύγχρονη οπτική αναγνώριση ανά λωρίδα (`Ενεργοποίηση OCR οχημάτων = false` από προεπιλογή) που διαβάζει αριθμούς εμπορευματοκιβωτίων ISO 6346 (με επαλήθευση ψηφίου ελέγχου) και πινακίδες κυκλοφορίας ανάλογα με τους διαθέσιμους πόρους CPU/μνήμης, δημοσιεύοντας προτάσεις `vehicleOcr` (`PARQUET_PRIMARY`), αποκόμματα ανά ημερομηνία (`files/ocr/crops/<YYYY-MM-DD>/`, ευθυγραμμισμένα με το `frame-03.jpg` και `ocrCropRetentionDays = 365`) και αυτόματη συμπλήρωση του **ID οχήματος**. Όταν η επιλογή `Μόνο συναγερμοί` απενεργοποιηθεί, οι καταγραφές χωρίς συναγερμό σαρώνονται προσωρινά και διαγράφονται αμέσως μετά το OCR διατηρώντας το `occupancy.videoPaths` κενό (`[]`). |
| **Φώτα και ήχος RPM (`webRelayConfig`)** | Προαιρετικός δικτυακός έλεγχος ρελέ ανά λωρίδα (`Ενεργοποίηση ελέγχου WebRelay = false` από προεπιλογή) για μονάδες ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) μέσω HTTP/XML (`stateFull.xml` / `state.xml`). Υποστηρίζει **Αυτόματη λειτουργία (`AUTO`)** (όπλιση `R1=1, R2=1` κατά τη διέλευση, καταστολή φώτων/σειρήνας σε `Code 9999: EML Non-Threat` και προαιρετικά σε `Code 9998: Extended Occupancy Gamma Alarm`, και παλμό `R3` κόκκινου φωτός γάμμα + σειρήνας ή/και `R4` μπλε φωτός νετρονίων σε πραγματικούς συναγερμούς), **Άμεση διέλευση (`PASS_THROUGH`)**, **Σίγαση (`MUTED`)** και χειροκίνητο έλεγχο διαχειριστή σε κύρια και προαιρετική βοηθητική μονάδα. |
| **Εύρος διευθύνσεων Modbus** | Εύρος καταχωρητών (`Από` και `Έως`) που χρησιμοποιείται από τους ελεγκτές Aspect μέσω TCP/IP. |

## Γενικές ρυθμίσεις

- **Όνομα μονάδας** και **Μοναδικό ID**: Δώστε στη λωρίδα μοναδικό όνομα και μοναδικό αναγνωριστικό.
- **Κλειδί επιχειρησιακής προβολής**: Προαιρετικό κλειδί για την αντιστοίχιση της λωρίδας σε Επιχειρησιακή Προβολή στην Υπηρεσία OSCAR.
- **OCR οχημάτων**: Προαιρετικές ρυθμίσεις ανά λωρίδα (`Ενεργοποίηση OCR οχημάτων`, `Μόνο συναγερμοί`, `Κατάλογος μοντέλων`, `Ανάγνωση αριθμών εμπορευματοκιβωτίων`, `Ανάγνωση πινακίδων κυκλοφορίας`, `UID καμερών`, `Καρέ ανά κλιπ`, `Ελάχιστη βεβαιότητα εμπορευματοκιβωτίου`, `Ελάχιστη βεβαιότητα πινακίδας`, `Παράβλεψη άνω ζώνης`, `Παράβλεψη κάτω ζώνης`). Απενεργοποιημένο από προεπιλογή χωρίς καμία επιβάρυνση όταν είναι ανενεργό.
- **Φώτα και ήχος RPM (WebRelay-Quad)**: Προαιρετικές ρυθμίσεις ανά λωρίδα (`Ενεργοποίηση ελέγχου WebRelay`, `Λειτουργία ελέγχου`, `Καταστολή συναγερμού γάμμα παρατεταμένης διέλευσης (Κωδικός 9998)`, `Κύριο Host / IP`, `Θύρα HTTP`, προαιρετικό `Όνομα χρήστη` / `Κωδικός πρόσβασης`, διάρκειες παλμών γάμμα/νετρονίων και προαιρετική βοηθητική μονάδα ξηρών επαφών) με κουμπιά άμεσου ελέγχου για διαχειριστές.
- **Τοποθεσία**: Εισαγάγετε το σταθερό γεωγραφικό πλάτος και μήκος της λωρίδας.
- **Διαγραφή δεδομένων κατά την αφαίρεση λωρίδας**: Ενεργοποιήστε το **μόνο** όταν η αφαίρεση της λωρίδας πρέπει να διαγράψει και τα αποθηκευμένα ιστορικά δεδομένα της.

## Επιλογές λωρίδας

- **Αρχική ρύθμιση RPM**:
  - Επιλέξτε **Rapiscan**, **Aspect** ή **RS-350** και εισαγάγετε τη διεύθυνση host και τη θύρα TCP.
  - Για **Aspect**, συμπληρώστε επίσης το εύρος διευθύνσεων Modbus.
  - Για **Rapiscan**, ρυθμίστε τις επιλογές **EML** εάν έχει μεταφορτωθεί πρόσθετο `.jar` EML στον κόμβο.
- **Αρχική ρύθμιση κάμερας**:
  - Προσθέστε έως **4** κάμερες **Sony**, **Axis** ή **Custom** ανά λωρίδα.
  - Για κάμερες **Axis**, επιλέξτε τον κωδικοποιητή ροής (`H.264`). Για κάμερες **Custom**, εισαγάγετε τη διαδρομή μετά το host και τη θύρα.
  - **Διαδρομή υποροής χαμηλού εύρους ζώνης (προαιρετικό)** (`lowBitrateStreamPath`): Εισαγάγετε σχετική διαδρομή RTSP (π.χ. `/cam_01_low` ή `/Streaming/Channels/102`), πλήρες URL `rtsp://` ή την προαιρετική 7η στήλη CSV `LowBitrateStreamPath0` / `SubstreamPath0`. Ενεργοποιεί προσαρμοστικό ζωντανό HLS σε κινητά/δίκτυα κινητής (**Ποιότητα βίντεο**: `Αυτόματη / Υψηλή / Χαμηλή` στο Viewer) με την εγγενή υποροή H.264 χαμηλού ρυθμού της κάμερας, χωρίς ανενεργά sockets και χωρίς λογισμική διακωδικοποίηση στον διακομιστή.
- Πατήστε **Εφαρμογή** και **Αποθήκευση** στην επάνω γραμμή εργαλείων για τη δημιουργία και εκκίνηση των θυγατρικών μονάδων.

<details class="oscar-video-guide">
  <summary>Βιντεοοδηγός (#06, 14.9s): Ρύθμιση συστήματος λωρίδας &amp; γεωαναφερθέντος διαγράμματος εγκατάστασης</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>Βιντεοοδηγός (#07, 11.8s): Μεταφόρτωση εξωτερικού προσθέτου EML VM-250 &amp; ενεργοποίηση EML ανά λωρίδα</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>Βιντεοοδηγός (#17, 32.4s): Ρύθμιση OCR οχημάτων, σύγκριση πολλαπλών διελεύσεων &amp; αξιολόγηση</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά" default>
  </video>
</details>

## Επανάληψη OCR οχημάτων με περιστροφή

Στο OCR οχημάτων, το `uprightContainerConfidence` (Βεβαιότητα πριν από επανάληψη με περιστροφή) έχει προεπιλογή `0.85` και δέχεται τιμές από `0.0` έως `1.0`. Υψηλότερη τιμή επαναλαμβάνει στις 180 μοίρες περισσότερες αβέβαιες όρθιες αναγνώσεις εμπορευματοκιβωτίων. Ισχύει για το ενσωματωμένο DBNet και στις δύο αναλύσεις, ανεξάρτητα ανά λωρίδα· δεν αλλάζει την αποδοχή υποψηφίων ή τα όρια γρήγορου μοντέλου και πρόωρης διακοπής μεταξύ καρέ. Τα προσαρμοσμένα πρόσθετα μπορεί να το αγνοούν. Οι αποθηκευμένες διαμορφώσεις χωρίς αυτό το πεδίο διατηρούν την προεπιλογή. Αποθηκεύστε και εφαρμόστε τη διαμόρφωση της λωρίδας με τη συνήθη διαδικασία Admin.
