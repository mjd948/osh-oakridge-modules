# Système de capteurs de voie

Le **Système de capteurs de voie** crée un système parent regroupant un portique de détection de rayonnement (RPM), son processus d'occupation et jusqu'à quatre caméras de voie.

## Termes expliqués simplement

| Terme | Signification |
| --- | --- |
| **Clé de vue opérationnelle (`Operational View Key`)** | Étiquette facultative (par exemple `north-gate` ou `cargo-inbound`) qui regroupe cette voie dans un espace de travail opérateur nommé dans le Visualiseur OSCAR. |
| **Apprentissage automatique amélioré (`EML`, Enhanced Machine Learning)** | Algorithme Rapiscan facultatif comparant les comptages gamma de basse, moyenne et haute énergie pour distinguer la radioactivité naturelle du fret (**NORM**, auto-adjugée en `Code 9999: EML Non-Threat`) des sources menaçantes. |
| **OCR des véhicules (`ocrConfig`)** | Lecture optique facultative par voie (`Activer l'OCR des véhicules = false` par défaut) qui analyse de façon asynchrone les numéros de conteneur ISO 6346 (avec chiffre de contrôle) et les plaques d'immatriculation selon les ressources CPU et mémoire disponibles, publie des suggestions `vehicleOcr` (`PARQUET_PRIMARY`), des vignettes partitionnées par date (`files/ocr/crops/<YYYY-MM-DD>/`, alignées sur `frame-03.jpg` et `ocrCropRetentionDays = 365`) et préremplit l'**ID véhicule** lors de l'adjudication. Lorsque `Alarmes uniquement` est décoché, les séquences hors alarme sont analysées de manière transitoire puis supprimées immédiatement tout en conservant `occupancy.videoPaths` vide (`[]`). |
| **Feux et sirène du RPM (`webRelayConfig`)** | Commande réseau facultative par voie (`Activer le contrôle WebRelay = false` par défaut) pour modules ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) via HTTP/XML (`stateFull.xml` / `state.xml`). Prend en charge le mode **Automatique (`AUTO`)** (armement `R1=1, R2=1` pendant l'occupation, suppression des feux et de la sirène pour `Code 9999: EML Non-Threat` et en option `Code 9998: Extended Occupancy Gamma Alarm`, impulsion `R3` feu rouge gamma + sirène et/ou `R4` feu bleu neutron sur alarme réelle), **Passage direct (`PASS_THROUGH`)**, **Muet (`MUTED`)** et les commandes manuelles administrateur sur unité primaire et unité auxiliaire facultative. |
| **Plage d'adresses Modbus** | Plage de registres (`De` et `À`) utilisée par les contrôleurs Aspect sur TCP/IP. |

## Configuration générale

- **Nom du module** et **ID unique** : Attribuez à la voie un nom unique et un identifiant unique.
- **Clé de vue opérationnelle** : Clé facultative associant la voie à une vue opérationnelle du Service OSCAR.
- **OCR des véhicules** : Réglages facultatifs par voie (`Activer l'OCR des véhicules`, `Alarmes uniquement`, `Répertoire des modèles`, `Lire les numéros de conteneur`, `Lire les plaques d'immatriculation`, `UID des caméras`, `Images par séquence`, `Confiance minimale conteneur`, `Confiance minimale plaque`, `Fraction supérieure ignorée`, `Fraction inférieure ignorée`). Désactivé par défaut sans surcharge lorsqu'il est inactif.
- **Feux et sirène du RPM (WebRelay-Quad)** : Réglages facultatifs par voie (`Activer le contrôle WebRelay`, `Mode de fonctionnement`, `Masquer l'alarme gamma d'occupation prolongée (Code 9998)`, `Hôte / IP primaire`, `Port HTTP`, `Utilisateur` / `Mot de passe` facultatifs, durées d'impulsion gamma/neutron et unité auxiliaire à contacts secs), avec boutons de commande en direct pour administrateurs.
- **Emplacement** : Saisissez la latitude et la longitude fixes de la voie.
- **Supprimer les données lors du retrait de la voie** : Activez cette option **uniquement** si la suppression de la voie doit aussi effacer ses enregistrements historiques.

## Options de voie

- **Configuration initiale du RPM** :
  - Sélectionnez **Rapiscan**, **Aspect** ou **RS-350** et saisissez l'hôte et le port TCP.
  - Pour **Aspect**, renseignez la plage d'adresses Modbus.
  - Pour **Rapiscan**, configurez les options **EML** lorsqu'un module d'extension `.jar` EML est chargé sur le nœud.
- **Configuration initiale des caméras** :
  - Ajoutez jusqu'à **4** caméras **Sony**, **Axis** ou **Custom** par voie.
  - Pour **Axis**, sélectionnez le codec de flux (`H.264`). Pour **Custom**, saisissez le chemin du flux après l'hôte et le port.
  - **Chemin du sous-flux bas débit (optionnel)** (`lowBitrateStreamPath`) : Saisissez un chemin RTSP relatif (par exemple `/cam_01_low` ou `/Streaming/Channels/102`), une URL `rtsp://` complète ou la 7e colonne CSV optionnelle `LowBitrateStreamPath0` / `SubstreamPath0`. Active le HLS en direct adaptatif sur mobile/cellulaire (**Qualité vidéo** : `Auto / Élevée / Basse` dans le Viewer) via le sous-flux H.264 natif bas débit de la caméra, sans socket inactif ni transcodage logiciel côté serveur.
- Cliquez sur **Appliquer** puis **Enregistrer** dans la barre d'outils supérieure pour générer et démarrer les modules enfants.

<details class="oscar-video-guide">
  <summary>Guide vidéo (#06, 14.9s) : Configurer un système de voie et un plan du site géoréférencé</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά">
  </video>
</details>

<details class="oscar-video-guide">
  <summary>Guide vidéo (#07, 11.8s) : Charger le module externe EML VM-250 et activer l’EML par voie</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά">
  </video>
</details>

<details class="oscar-video-guide">
  <summary>Guide vidéo (#17, 32.4s) : Configurer l’OCR véhicules, comparer les passages multiples et adjuger</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά">
  </video>
</details>

## Nouvelle tentative OCR des véhicules avec rotation

Dans OCR des véhicules, `uprightContainerConfidence` (Confiance avant nouvelle tentative avec rotation) vaut `0.85` par défaut et accepte les valeurs de `0.0` à `1.0`. Une valeur supérieure relance à 180 degrés davantage de lectures incertaines de conteneurs en position normale. Ce réglage concerne DBNet intégré aux deux résolutions, indépendamment pour chaque voie ; il ne modifie pas la validation des candidats ni les seuils du modèle rapide ou de fin anticipée entre images. Les moteurs personnalisés peuvent ignorer ce réglage. Les configurations enregistrées sans ce champ conservent la valeur par défaut. Enregistrez et appliquez la configuration de la voie selon la procédure Admin habituelle.
