# Manuel d'administration et d'exploitation d'OSCAR 4.6.9 (Empanada)

Ce manuel couvre la première utilisation et l'exploitation complète : certificat, connexion, plan géoréférencé, import/création des voies, adjudication et preuves, événements, statistiques nationales, rapports et fédération de nœuds.

L'interface d'administration sélectionne automatiquement le manuel correspondant à la langue active :

- [English](README.md)
- [Español](README_es.md)
- [Ελληνικά](README_el.md)
- [中文](README_zh.md)
- [हिन्दी](README_hi.md)
- [العربية](README_ar.md)
- [বাংলা](README_bn.md)
- [Português](README_pt.md)
- [Русский](README_ru.md)
- [اردو](README_ur.md)

> **Portée et sécurité.** Les valeurs visibles dans les captures ne sont que des exemples. Utilisez le nom d'hôte, les coordonnées, adresses, ports, identifiants, mots de passe, règles de conservation et base de données du site réel. Les changements nécessitent un compte administrateur OSCAR. Vérifiez l'empreinte du certificat auprès de l'administrateur du déploiement avant de lui faire confiance. N'importez jamais un certificat non vérifié et ne réutilisez pas les identifiants d'exemple.

## Sommaire

1. [Avant de commencer](#1-avant-de-commencer)
2. [Approuver le certificat OSCAR](#2-approuver-le-certificat-oscar)
3. [Se connecter et comprendre l'enregistrement](#3-se-connecter-et-comprendre-lenregistrement)
4. [Configurer le module de service OSCAR](#4-configurer-le-module-de-service-oscar)
5. [Créer et téléverser un plan géoréférencé](#5-créer-et-téléverser-un-plan-géoréférencé)
6. [Importer ou exporter les voies avec `config.csv`](#6-importer-ou-exporter-les-voies-avec-configcsv)
7. [Créer manuellement un Système de voie](#7-créer-manuellement-un-système-de-voie)
8. [Utiliser OSCAR Viewer](#8-utiliser-oscar-viewer)
9. [Statistiques nationales](#9-statistiques-nationales)
10. [Génération de rapports](#10-génération-de-rapports)
11. [Fédération de nœuds](#11-fédération-de-nœuds)
12. [Conservation des données et stockage](#12-conservation-des-données-et-stockage)
13. [Liste de validation](#13-liste-de-validation)
14. [Dépannage](#14-dépannage)
15. [Documentation associée](#15-documentation-associée)

## 1. Avant de commencer

Vous avez besoin :

- d'un déploiement OSCAR 4.6.9 installé et démarré ;
- de l'URL OSCAR, généralement `https://oscar.local/` sauf si un autre hôte a été choisi ;
- d'un compte administrateur pour `/admin/` ;
- de l'image de site approuvée et des coordonnées des coins inférieur gauche et supérieur droit ;
- de l'adresse IP ou DNS et du port de chaque RPM ;
- de l'adresse IP/DNS, des identifiants, du fabricant et des informations de flux de chaque caméra ; et
- d'un navigateur pris en charge sur un poste capable de résoudre et de joindre l'hôte OSCAR.

Consultez le [Guide de démarrage rapide](https://github.com/ORNL/oscar/blob/main/dist/release/QUICKSTART.md) pour l'installation. Le [Guide de déploiement](https://github.com/ORNL/oscar/blob/main/dist/release/DEPLOYMENT.md) couvre l'initialisation, le DNS, les certificats, les commandes de cycle de vie, les contrôles de sécurité et les mises à niveau. OSCAR ne fournit aucun mot de passe administrateur par défaut ; il est défini pendant `oscar init`.

Pour tout nouveau site en production, l'**installation automatique sur serveur physique Ubuntu Server par clé USB (Bare-Metal Autoinstall USB)** (Ubuntu Server 24.04 ou 26.04 LTS) constitue la **méthode de déploiement privilégiée et recommandée**. L'installation manuelle Docker sur Ubuntu Server (`oscar.sh`) et Windows 11 + WSL 2 (`oscar.bat`) demeurent des alternatives prises en charge.

### Conventions de coordonnées et de réseau

- Latitude et longitude sont exprimées en degrés décimaux WGS 84. La latitude est positive au nord et négative au sud ; la longitude est positive à l'est et négative à l'ouest.
- Un rectangle valide exige `latitude inférieur gauche < latitude supérieur droit` et `longitude inférieur gauche < longitude supérieur droit`. La latitude doit être comprise entre -90 et 90, la longitude entre -180 et 180.
- Pour un RPM, hôte et port ont des champs séparés. La caméra n'a pas de champ de port séparé ; ajoutez un port non standard à l'hôte, par exemple `192.0.2.25:8554`.
- N'ajoutez pas `rtsp://` à l'hôte d'une caméra de voie. Le Système de voie génère l'URL RTSP.

### Termes clés expliqués

| Terme | Signification en langage clair |
| --- | --- |
| **Occupation (`Occupancy`)** | Un passage complet d'un véhicule, d'un conteneur ou d'un piéton dans une voie de détection entre le déclencheur d'entrée (`GS`) et celui de sortie (`GX`). |
| **CPS (Coups par seconde)** | Taux de comptage brut du détecteur de rayonnement mesuré à chaque intervalle d'échantillonnage pendant le bruit de fond ou l'occupation. |
| **NSIGMA (`N-Sigma`)** | Nombre d'écarts-types (`σ`) dont le taux de comptage gamma actuel dépasse la moyenne récente du bruit de fond ; permet un déclenchement cohérent des alarmes lorsque le fond varie. |
| **NORM (Matière radioactive d'origine naturelle)** | Cargaison bénigne contenant des radio-isotopes naturels (tels que le potassium-40 dans les engrais, la litière, la céramique ou les bananes, ou les séries thorium/uranium dans le granit et le carrelage). |
| **EML (Apprentissage automatique amélioré / Enhanced Machine Learning) et Code `9999`** | Algorithme pour portiques Rapiscan comparant les fenêtres gamma de basse, moyenne et haute énergie pour distinguer le fret **NORM** bénin des sources menaçantes. Lorsqu'une alarme est classée non menaçante, OSCAR enregistre une décision automatique (`Code 9999: EML Non-Threat`). |
| **Occupation prolongée (`Fault - Extended Occupancy`) et Code `9998`** | Lorsqu'un véhicule occupe une voie pendant au moins son **Seuil d'occupation prolongée (min)** (`extendedOccupancyThresholdMinutes`, `1`–`1440` min, défaut `1` min), OSCAR publie `Fault - Extended Occupancy` et comptabilise le défaut dans les rapports et statistiques jusqu'à la libération de la voie. Si cette occupation prolongée se termine par une **alarme gamma seule** (`gammaAlarm = true`, `neutronAlarm = false`), OSCAR la masque de la file active du tableau de bord et enregistre une décision automatique (`Code 9998: Extended Occupancy Gamma Alarm`). Toute occupation prolongée comportant une alarme neutron n'est jamais adjugée automatiquement. |
| **WebID et DRF (Fonction de réponse du détecteur)** | **WebID** est le service Sandia Full Spectrum d'identification isotopique des spectres téléversés (`.n42`, `.spe` ASCII Ortec, `.spc` binaire Ortec/Canberra et `.xml`), avec repli local automatique par photopics hors ligne ; les spectrogrammes gamma utilisent par défaut l'échelle logarithmique `Coups (Log)` avec bascule en un clic vers `Linéaire`. Une **DRF** indique à WebID le modèle physique et la géométrie du détecteur utilisé. |
| **Fichier quotidien et codes (`GB`, `GS`, `GA`, `NS`, `GX`, `SG1`–`SG3`, `SN1`–`SN2`)** | Journal CSV quotidien par voie contenant les messages RPM bruts enregistrés de façon synchrone dans le journal récupérable après incident (sans dupliquer les lignes dans PostgreSQL ni dans Parquet) et servis sans coupure sur l'activité du jour comme sur les journées clôturées. Codes clés : `GB`/`NB` = bruit de fond gamma/neutrons, `GS` = début d'occupation, `GC`/`NC` = profil de comptage, `GA`/`NA`/`NS` = alarme gamma/neutrons, `GX` = fin d'occupation, `TT`/`TC` = défaut/rétablissement de sabotage, et `SG1`–`SG3`/`SN1`–`SN2` = paramètres quotidiens de configuration matérielle (appliqués automatiquement au pilote Rapiscan). |
| **UUID d'événement (`Event UUID`)** | Identifiant unique global attribué à chaque événement d'occupation pour la recherche, l'exportation QR et le suivi dans les rapports et nœuds fédérés. |
| **Vue opérationnelle (`Operational View`)** | Filtre nommé sélectionnable depuis le menu déroulant **Vue opérationnelle** de la barre supérieure (ou via `?view=<clé>` / `/view/<clé>`) limitant le Tableau de bord, les Événements, l'État de santé, la Carte et le Générateur de rapports à un groupe de voies précis dans le respect des droits d'accès de chaque utilisateur. |
| **Niveau froid Parquet (`PARQUET_PRIMARY`)** | Mode de stockage unique d'OSCAR 4.6.9 sur PostgreSQL et PostGIS. PostgreSQL conserve une fenêtre active de 30 minutes avant que l'archivage automatique n'exporte les partitions terminées en archives Apache Parquet compressées — séparant la télémétrie en écriture unique des archives d'événements compactées et consultables — tandis que le fichier quotidien alimente directement le journal sans triple stockage. |
| **Médias conservés à 5 images** | Pour chaque occupation avec alarme, OSCAR extrait 5 instantanés JPEG (`frame-01.jpg` à `frame-05.jpg`). Après 30 jours, les images secondaires (`01`, `02`, `04`, `05`) sont purgées et l'image centrale (`frame-03.jpg`) est conservée. |
| **OCR des conteneurs et plaques (`OCR des véhicules`)** | Lecture optique facultative par voie (désactivée par défaut) analysant de façon asynchrone les codes conteneur ISO 6346 (avec chiffre de contrôle) et les plaques d'immatriculation selon les ressources disponibles du serveur. Elle conserve des vignettes JPEG classées par date avec `frame-03.jpg` (365 jours par défaut) et préremplit l'**ID véhicule** pour les conteneurs vérifiés ou les plaques `>= 85%` ; si **Alarmes uniquement** est décoché, les séquences hors alarme sont analysées puis supprimées immédiatement. |
| **Fret NII (`WCO UFF 2.0` et `3.0.0`)** | Intégration facultative (désactivée par défaut) pour les archives d'inspection radiographique du fret (`.uff`). Les opérateurs peuvent téléverser des fichiers `.uff` locaux dans **Inspection secondaire** à tout moment, ou les administrateurs peuvent connecter un partage réseau en lecture seule avec indexation asynchrone fragmentée du plus récent au plus ancien, visionnage radiographique 16 bits et corrélation exacte ou tolérante à 1 caractère. |
| **SAN (Nom alternatif du sujet)** | Liste des noms d'hôtes et adresses IP (tels que `oscar.local` et `192.0.2.10`) inscrits dans un certificat HTTPS que le navigateur vérifie avant d'établir la connexion. |
| **Clés d'accès (WebAuthn / FIDO2) et sessions persistantes** | Connexion résistante à l'hameçonnage via Windows Hello, Touch ID, Face ID ou clés matérielles USB/NFC (comme YubiKey), vérifiée localement par OSCAR sans internet. Les postes dédiés restent connectés après redémarrage du navigateur, du serveur et mises à niveau jusqu'au clic sur **Déconnexion** ou révocation administrative ; les sites sans téléphones peuvent utiliser des mots de passe locaux robustes individuels (indépendants de tout hub Zero-Trust ou SSO d'entreprise). |
| **Jetons de service de fédération (`oscar_fed_...`)** | Identifiants révocables à privilège minimal (`Lecteur` ou `Opérateur`) créés sur un nœud supervisé dans **Utilisateurs et accès (`/users`) -> Jetons de fédération** et collés dans **Serveurs (`/servers?auth=bearer`)** sur le poste de supervision afin de fédérer données et alertes sans partager de mots de passe personnels. |
| **Sauvegardes USB (`/usb-backups`)** | Sauvegarde incrémentale optionnelle sans interruption sur SSD NVMe USB 3.x externe (`NTFS` par défaut) gérée depuis **OSCAR Viewer -> Sauvegardes USB** ou `oscar usb-backup`, avec modes `continual` ou `occasional`, éjection sécurisée (`SAFE_TO_UNPLUG`) et restauration `usb-backup restore`. |
| **Extensions enfichables (`/extensions`)** | Espace d'administration (**OSCAR Viewer -> Extensions d'exécution**) permettant de téléverser des packs OCR régionaux, des fonds de carte hors ligne Leaflet `.pmtiles`, des bibliothèques de spectroscopie, des certificats d'AC d'entreprise (`.pem`/`.crt`), des packs de politiques d'adjudication, des modules d'Apprentissage automatique amélioré (`EML`), des partages SMB Fret NII et des packs/modules de **Maintenance prédictive** — ainsi que l'**Éditeur visuel des seuils des 20 règles** dans le navigateur (`/extensions?tab=diagnostics`, conservé dans `/var/lib/oscar/extensions/diagnostics/`) — avec retour en un clic aux valeurs par défaut. |
| **Bac à sable de formation pratique (`oscar-sandbox`, `:8444`)** | Environnement temporaire isolé (`sudo bash oscar.sh sandbox start` / `.\oscar.bat sandbox start`) sur le port HTTPS `:8444` (mode `PARQUET_PRIMARY` avec archivage froid désactivé), équipé de simulateurs intégrés de RPM Rapiscan, sac à dos RS-350, caméra RTSP et `WebRelay-Quad`. Il propose 23 ateliers guidés en 4 langues pour Opérateur, Superviseur et Administrateur (incluant État prédictif des sous-systèmes et tri groupé), appose le filigrane `TRAINING SANDBOX — NON-OPERATIONAL` sur chaque export et efface toutes les données d'exercice à l'arrêt sans toucher aux données réelles. |
| **Feux et sirène du RPM (`WebRelay-Quad`)** | Intégration réseau facultative par voie (désactivée par défaut) pour modules ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) primaire et auxiliaire à contacts secs. Prend en charge le mode **Automatique (`AUTO`)** (suppression des feux et de la sirène sur `Code 9999: EML Non-Threat` et en option `Code 9998`, impulsion des indicateurs gamma/neutron sur alarme réelle, retour de sécurité à l'arrêt), **Passage direct (`PASS_THROUGH`)**, **Muet (`MUTED`)** et commandes manuelles en direct pour administrateurs. |
| **Proxy de périphérie RPM en parallèle avec une CAS (`oscar-rpm-proxy`)** | Service conteneurisé isolé facultatif (`sudo bash oscar.sh rpm-proxy` / `.\oscar.bat rpm-proxy`) pour exploiter OSCAR en parallèle d'une station centrale d'alarmes (CAS) existante. Il diffuse `1–50` flux TCP Rapiscan RPM en temps réel (`< 1 ms`) en mode ports mappés (`11601..11650`) ou IP virtuelle transparente `:1600`, rejoue les trames de configuration en cache, maintient la CAS connectée lors des redémarrages/mises à niveau et propage les déconnexions physiques en `<= 4,0 s`. |
| **Tableaux personnalisés (`/dashboards`)** | Espace de travail multi-widgets optionnel accessible depuis le menu latéral gauche sans modifier les vues standard d'OSCAR. Propose des modèles de départ (**Mur multi-voies**, **Vue alarmes et carte**, **Vue d'ensemble statistique**, **Tableau de bord** et **Tableau vierge**), l'isolation par opérateur et par vue opérationnelle, l'import/export JSON validé (`<= 512 KiB`), la surveillance sonore globale des alarmes et des garde-fous pour 50 voies (`<= 4` widgets vidéo en direct, `<= 6` graphiques en direct et actualisation statistique automatique `>= 60 s`). |
| **Système de détecteur mobile** | Module dédié dans la Console d’Administration (`/admin/`) pour les détecteurs portables **sac à dos RS-350** (spectres à 1 024 canaux + `WebID`) et téléphones **OSCAR-MIKE**, nettement séparé des portiques fixes de véhicules. Il affiche les traces GPS et points d'alarme sur **Carte (`/map`)**, maintient l'état en ligne en intérieur sans GPS sur **État de santé (`/health`)** et présente les spectres en temps réel sur **Vue de voie (`/lane-view`)**. |
| **Onduleur (UPS) et arrêt contrôlé ordonné** | Surveillance électrique native facultative côté hôte (`oscar.sh ups` sous Linux ; `oscar.bat ups` sous Windows 11), masquée lorsqu'elle n'est pas configurée. Une fois activée, **État de santé (`/health`)** affiche la batterie, l'autonomie et la charge en direct, une bannière globale **Alerte alimentation onduleur** apparaît en cas de coupure secteur ou de défaut, et l'atteinte des seuils de batterie faible déclenche un arrêt ordonné sûr pour la base de données (vidage d'OSCAR puis validation PostgreSQL avant extinction). |
| **État de santé à long terme (Santé prédictive des sous-systèmes)** | Moteur borné `O(1)` de synthèses horaires et tendances sur plusieurs mois surveillant les détecteurs de portique, caméras, OCR, unités mobiles, réseau, stockage/thermique hôte, onduleur et contrôleurs dans des fragments mensuels compressés (`<stateDir>/subsystem-health/`), sans index SQL croissant ni requête DuckDB lors des chargements d'interface. |
| **Indicateur de maintenance (`DTC`)** | Code de diagnostic structuré (`DIAG-...`) émis aux niveaux `ADVISORY`, `MAINTENANCE` ou `CRITICAL` lorsque la télémétrie durable dépasse des règles calibrées. Chaque carte présente les preuves observées, l'impact opérateur, les causes probables, les vérifications terrain et la provenance (`Diagnosed by:` / `ruleId@version`), avec réarmement intelligent (**Reporter**, **Ignorer**, **Marquer comme résolu**). |
| **Remplissage historique des résumés** | Indexation d'arrière-plan automatique et reprenable (du mois le plus récent au plus ancien) reconstituant jusqu'à `120` mois (`10` ans) de résumés horaires depuis les archives Parquet scellées sur un seul thread plafonné à `256 Mo`, en cédant la priorité à la supervision en direct et aux requêtes interactives. |
| **Règles d'évaluation et conseillers** | Architecture modulaire de diagnostic en deux couches consultable sur `/health`. La couche 1 (**Règles d'évaluation**, `SubsystemAssessmentRule` : 20 règles intégrées calibrées plus modules complémentaires) détecte les dérives avec seuils bornés ; la couche 2 (**Conseillers enregistrés**, `EquipmentDiagnosticAdvisor`) fournit des vérifications propres au matériel et des notes d'escalade technique. |
| **Export fiabilité de flotte** | Export JSON volontaire et adapté aux sites isolés contenant des indicateurs de fiabilité dé-identifiés (`30`, `90` ou `365` jours), des pseudonymes de site éphémères ou stables, des étiquettes climatiques/de trafic agrégées et une provenance anonyme des règles. Un contrôle intégré de confidentialité vérifie et prévisualise le JSON exact en lecture seule avant téléchargement, garantissant qu'aucune IP, nom d'hôte, coordonnée ou donnée opérationnelle ne quitte le site. |
| **Agent de santé hôte (`oscar host-health`)** | Collecteur de télémétrie hôte en lecture seule (`sudo bash oscar.sh host-health` sous Linux ; `.\oscar.bat host-health` sous Windows 11) publiant un instantané JSON atomique (`/run/oscar-host-health/status.json`) sur l'usure SMART NVMe/USB, l'occupation disque, la thermique CPU, le lien/les erreurs NIC et le décalage NTP sans accorder de privilèges hôte aux conteneurs. |
| **Évaluation et supervision des opérateurs (`OPERATOR_ASSESSMENT`)** | Synthèses mensuelles compactes par opérateur suivant la latence de tri initial, la répartition des décisions, les garde-fous d'adjudication groupée et les ré-adjudications ou revues de superviseurs (`0` session DuckDB). Alimente le Panneau de supervision local et de Vue nationale ainsi que les rapports en flux `OPERATOR_ASSESSMENT` en 4 formats. |
| **Analytique opérationnelle pluriannuelle instantanée (`OPERATIONAL_ANALYTICS`)** | Analytique pluriannuelle (`GET /sensorhub/oscar/diagnostics/operational-analytics`) adossée à des synthèses mensuelles clôturées en cache (`0` croissance d'index SQL, `0` session DuckDB). Produit des cartes thermiques de postes `24×7`, des SLA de disponibilité RPM/caméras à 3 décimales (`99.x%`), la conformité vitesse `> 8 kph` (hors artefacts `> 100 kph`) et des rapports en flux `OPERATIONAL_ANALYTICS`. |
| **Vérification automatique avant/après maintenance** | Comparaison automatique des 7 jours précédant et des 7 jours suivant chaque marqueur d'intervention consigné sur les voies, unités mobiles, l'hôte et le réseau. Affiche des pastilles de résultat vérifié (`VERIFIED_IMPROVED`, `UNCHANGED_ESCALATE`, `WORSENED_ESCALATE`, `PENDING_POST_WINDOW`, `INSUFFICIENT_DATA`) et des conseils d'escalade dans `/health` et les rapports `SUBSYSTEM_HEALTH`. |
| **Étalonnage multi-sites des équipements et micrologiciels** | Agrégateur hors ligne soumis à la porte de confidentialité obligatoire (`POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate`, zéro PII, IP, coordonnée GPS, média ou texte libre) associé aux tendances normalisées de fiabilité de flotte dans `/national-summary`. |
| **Administration hôte sans SSH (`/sensorhub/oscar/host-admin/*`)** | Passerelle administrative détachée sans `docker.sock` (`HostAdminServlet`) autorisant l'exécution depuis le navigateur de 19 opérations hôte sur liste blanche (politique et essai UPS, téléchargement CA racine TLS et renouvellement SAN, vérification d'archive et gels légaux, pré-contrôle et santé hôte, journaux expurgés, découverte capteurs en lecture seule, enrôlement Hub Zero-Trust et proxy RPM CAS). |

## 2. Approuver le certificat OSCAR

OSCAR utilise HTTPS. Un déploiement muni de son certificat autosigné affiche un avertissement de confidentialité jusqu'à ce que le poste lui fasse confiance. Un certificat émis par une autorité publique ou d'entreprise déjà approuvée ne nécessite pas cette procédure.

![Avertissement de certificat dans Chrome](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/01-certificate-warning.png)

### 2.1 Vérifier avant d'approuver

1. Vérifiez que la barre d'adresse contient exactement le nom d'hôte OSCAR communiqué par l'administrateur.
2. Demandez l'empreinte SHA-256 du certificat OSCAR ou de son autorité émettrice.
3. Ouvrez les détails du certificat dans le navigateur et comparez l'empreinte. Arrêtez si elle ne correspond pas.

Les captures utilisent Chrome sous Windows ; le libellé peut varier selon la version.

### 2.2 Exporter depuis Chrome sous Windows

1. Ouvrez `https://<hote-oscar>/admin/`.
2. À l'avertissement, utilisez **Paramètres avancés** uniquement après avoir confirmé le serveur attendu.
3. Ouvrez les informations du site à côté de l'adresse et sélectionnez **Détails du certificat**.

![Ouvrir les détails du certificat](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/02-certificate-details.png)

4. Dans la visionneuse, sélectionnez le certificat, ouvrez **Détails**, puis **Exporter**.

![Exporter le certificat](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/03-certificate-export.png)

5. Enregistrez-le au format X.509 codé Base-64, de préférence avec l'extension `.cer` ou `.crt`. L'extension `.download` de l'exemple peut être importée si Windows la reconnaît, mais `.cer` est plus explicite.

![Enregistrer le certificat](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/04-certificate-save.png)

Si une autorité privée est utilisée, importez le **certificat d'AC** fourni par l'administrateur, et non un certificat de serveur obtenu sur une page non vérifiée.

### 2.3 Importer dans le magasin de confiance Windows

1. Ouvrez le certificat et sélectionnez **Installer le certificat**, ou exécutez `certmgr.msc`, ouvrez **Autorités de certification racines de confiance > Certificats**, puis **Importer**.
2. Choisissez **Utilisateur actuel** pour ce seul utilisateur. Choisissez **Ordinateur local** uniquement si la politique exige une confiance globale et que vous êtes autorisé à l'administrer.
3. Sélectionnez **Placer tous les certificats dans le magasin suivant**, puis **Autorités de certification racines de confiance**.
4. Sélectionnez le fichier exporté et terminez l'assistant.

![Choisir le certificat à importer](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/05-certificate-import.png)

5. Fermez toutes les fenêtres du navigateur, relancez-le et rechargez OSCAR. L'avertissement doit avoir disparu et le certificat doit être valide pour l'hôte.

Sur un poste administré, distribuez la confiance par le mécanisme de l'organisation. Sous macOS, importez le certificat ou l'AC vérifiée dans Trousseaux d'accès. Sous Linux, utilisez le magasin du navigateur ou du système prévu par la distribution. Le Guide de déploiement reste la référence pour créer ou remplacer le certificat côté serveur.

### 2.4 Approuver le certificat sur Android (11–17 / Pixel et Samsung) et appareils mobiles

Les navigateurs Android et iOS exigent une chaîne CA Racine approuvée (`CA:TRUE`) ou un tunnel Zero-Trust public Let's Encrypt avant d'autoriser les Passkeys. Sur un LAN privé, connectez-vous par mot de passe, ouvrez **Utilisateurs et accès** (`/users`) ou **Aide (`?`) → Manuel et guides vidéo** et appuyez sur **Télécharger le Certificat CA Racine HTTPS (`.crt`)** :

1. Ouvrez **Paramètres → Sécurité et confidentialité → Autres paramètres** (sur Android 17 / Pixel) **→ Plus de sécurité et de confidentialité → Sécurité → Chiffrement et identifiants**.
2. Appuyez sur **Installer un certificat → Certificat CA → Installer quand même**, déverrouillez l'appareil et choisissez `oscar-ca-certificate.crt` dans **Téléchargements** (sur Samsung : **Paramètres → Sécurité et confidentialité → Plus de paramètres de sécurité → Installer depuis le stockage → Certificat CA**).
3. **Actualisation obligatoire du cache Chrome :** Ouvrez **Paramètres → Applications → Chrome → Forcer l'arrêt**, rouvrez OSCAR dans un nouvel onglet et vérifiez que l'icône d'avertissement (`⚠️`) a disparu avant d'ajouter une Passkey.

![Installation du certificat CA Racine sur Android 11–17 (Pixel) et arrêt forcé de Chrome](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/59-android-17-ca-certificate-import-steps.png)

## 3. Se connecter et comprendre l'enregistrement

Ouvrez `https://<hote-oscar>/admin/` et saisissez les identifiants créés lors du déploiement.

![Connexion à l'administration OSCAR](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/06-login.png)

### 3.1 Langue

Utilisez le sélecteur de langue (ou **Paramètres**, repéré par l’**icône d’engrenage**) en haut de l’administration ou d’OSCAR Viewer. Sur les écrans de téléphone étroits (`< 900 px`), la barre supérieure d’OSCAR Viewer affiche un bouton compact associant globe et code langue (par exemple `FR`) pour ouvrir le menu complet, tout en conservant le sélecteur dans le tiroir de navigation et dans **Paramètres**. Anglais, espagnol, français et grec sont pris en charge. Le choix est partagé entre les deux interfaces et s’applique au chargement ou rechargement. Cet onglet README ouvre automatiquement le manuel localisé, et les 44 guides vidéo hors ligne `1080p` à `30 i/s` intègrent des pistes natives de sous-titres en anglais (`en`), espagnol (`es`), français (`fr`) et grec (`el`) qui basculent automatiquement selon la langue choisie par l’opérateur. Après toute mise à niveau d’OSCAR, ouvrez **Aide (`?`) → Nouveautés** pour consulter les changements de commandes et accéder directement aux rubriques d’aide et guides vidéo mis à jour.

### 3.2 Console d’Administration Unifiée (`/admin/`), Avertissements, Zone de Danger et Journal d’Audit

OSCAR `4.5.0+` remplace l’ancienne interface Vaadin `/sensorhub/admin` (redirigée `302 -> /admin/`) par la **Console d’Administration** native Next.js en 11 langues (`/admin/`). Chaque enregistrement écrit de manière atomique dans `config.json` en une seule action (**Enregistrer et appliquer**) :

- **Configuration par onglets :** Gérez **Voies et CSV**, **Service OSCAR**, **Détecteurs Mobiles** (`RS-350` et `Téléphone OSCAR-MIKE`), **Plan du Site**, **Tous les Modules**, **Référence du Site** et **Journal d’Audit** via `/sensorhub/oscar/admin/...`.
- **Masquage des secrets (`hasSecret`) :** Les mots de passe enregistrés ne sont jamais renvoyés au navigateur ; laisser un champ masqué vide préserve le secret existant.
- **Avertissements, Zone de Danger et Champs Verrouillés (`4.5.5+`) :** Les panneaux sensibles et actions destructrices affichent des avertissements clairs et une **Zone de Danger** encadrée en rouge. Les chemins système et ports réseau des modules d’infrastructure critiques sont verrouillés côté serveur.
- **Journal d’Audit en Ajout Seul (`/admin?tab=auditLog`) :** Chaque modification administrative est consignée dans un journal JSONL borné et expurgé (`<= 10 Mio`, aucun secret), avec filtres, comparatif avant/après, export CSV/JSON et inclusion dans le **Pack de Support**.

![Zone de Danger, Avertissements et Champs Verrouillés dans /admin](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/73-admin-danger-zone-and-locked-fields.png)

![Journal d’Audit des Paramètres dans /admin?tab=auditLog](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/74-admin-settings-audit-log.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#44) : Avertissements, Zone de Danger, Champs Verrouillés et Journal d’Audit</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/44-admin-danger-zone-locked-fields-and-audit-log.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="el" label="Ελληνικά">

    <track kind="captions" src="/video-guides/captions/zh/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="zh" label="中文">
    <track kind="captions" src="/video-guides/captions/hi/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="hi" label="हिन्दी">
    <track kind="captions" src="/video-guides/captions/ar/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ar" label="العربية">
    <track kind="captions" src="/video-guides/captions/bn/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="bn" label="বাংলা">
    <track kind="captions" src="/video-guides/captions/pt/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="pt" label="Português">
    <track kind="captions" src="/video-guides/captions/ru/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ru" label="Русский">
    <track kind="captions" src="/video-guides/captions/ur/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ur" label="اردو">
  </video>

</details>

### 3.3 Utilisateurs et accès (`/users`), clés Passkey hors ligne, sessions persistantes et inscription groupée par QR

Ouvrez **Utilisateurs et accès** (`/users`, repéré par l’**icône personne et engrenage**) depuis le menu latéral d’OSCAR Viewer (ou cliquez sur votre nom d’utilisateur en haut) pour gérer les comptes sans ligne de commande :

![Utilisateurs, clés Passkey et contrôle d'accès OSCAR](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/36-users-and-passkeys.png)

- **Rester connecté jusqu'à Déconnexion :** Par défaut, cocher **Rester connecté jusqu'à la déconnexion** sur `/login` maintient la session des postes dédiés après redémarrage du navigateur, du serveur et mises à niveau jusqu'au clic sur **Déconnexion** ou révocation administrative. Les postes partagés peuvent choisir le préréglage `30 min` d'inactivité / `8 h` maximum dans **Politique de connexion et SSO**.
- **Clés Passkey hors ligne et mots de passe locaux (`Mon compte et Passkeys`) :** Chaque utilisateur peut enregistrer Windows Hello, Touch ID, Face ID ou une clé YubiKey USB/NFC pour se connecter hors ligne, ou mettre à jour son mot de passe local (`>= 14` caractères) sur les sites sans téléphone.
  - **Indépendance vis-à-vis du SSO distant :** Modifier votre mot de passe local OSCAR n'affecte jamais les identifiants Authentik ni le hub Zero-Trust et n'interrompt pas le tunnel d'accès distant ; les Passkeys locales continuent de fonctionner sur le LAN même en cas de coupure WAN.
  - **Prérequis uniques pour les Passkeys sur le LAN :** Le mot de passe fonctionne par nom de domaine ou par adresse IP locale, tandis que les navigateurs exigent pour les Passkeys **(1)** d'ouvrir OSCAR via un nom d'hôte (par exemple `https://oscar.local` ou des noms distincts par nœud dans le DNS local / fichier `hosts`) et **(2)** d'approuver le certificat serveur ou l'AC racine du site sur le poste client (voir section 2 et `DEPLOYMENT.md`). Les Passkeys étant liées au nom d'hôte, ajoutez une Passkey supplémentaire une fois si vous accédez aussi via une URL distante Zero-Trust.
- **Inscription individuelle ou groupée (`Utilisateurs et rôles`) :** Les administrateurs attribuent les rôles (`Administrateur`, `Opérateur` ou `Lecteur`) et peuvent limiter les comptes à des **Vues opérationnelles** précises. **Inscription groupée (CSV / Coller)** importe une liste CSV/Excel (`username, role, display_name, views`) et génère le pack **Messages de démarrage et codes QR** contenant un message prêt à envoyer, des fiches imprimables, des codes QR à usage unique (`/login/enroll?token=oscar_inv_...`) et des codes de secours lisibles pour les postes sans téléphone.
- **Jetons de service de fédération (`Jetons de fédération` -> `Serveurs`) :** Dans **Utilisateurs et accès -> Jetons de fédération**, générez un jeton révocable `Viewer` ou `Operator` (`oscar_fed_...`) sur le site supervisé. Sur le poste de supervision/QG, ouvrez **Serveurs** (`/servers?auth=bearer`, **icône nuage**) ou cliquez sur **Ouvrir la page Serveurs (Mode jeton de fédération)**, saisissez le nom d'hôte en HTTPS (`443`) et collez le jeton dans **Jeton de service de fédération**.
- **Hub auto-hébergé de fédération et SSO centralisé (`Politique de connexion et SSO`) :** Les déploiements multi-sites nécessitant un accès distant HTTPS sortant et un annuaire central peuvent déployer [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub) (`./oscar-hub.sh init --domain hub.example.org` et `./oscar-hub.sh add-site <slug>`). Raccordez chaque nœud de terrain avec `oscar.sh remote-access enable` (ou `oscar.bat remote-access enable`) et saisissez les paramètres OIDC ou de tunnel de confiance (ainsi que l'**URL de la console SSO externe** facultative pour le raccourci direct sur `/users`), tout en gardant les Passkeys et mots de passe locaux totalement indépendants sur le LAN.

![Inscription groupée et invitations QR](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/37-bulk-enroll-qr-invites.png)

![Activation du compte en un geste par Passkey ou mot de passe](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/38-login-enroll-passkey.png)

![Jetons de service de fédération et accès direct à la page Serveurs](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/39-federation-tokens-and-servers.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#19, 24.4s) : Gérer les utilisateurs, les invitations QR groupées, les Passkeys hors ligne et les jetons de fédération</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/19-viewer-users-passkeys-and-access.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/19-viewer-users-passkeys-and-access.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/19-viewer-users-passkeys-and-access.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/19-viewer-users-passkeys-and-access.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/19-viewer-users-passkeys-and-access.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 3.4 Référence d'Architecture et Réseau du Site sans Secrets en 4 Niveaux (`/admin?tab=siteReference`)

OSCAR `4.5.0+` génère en direct une **Référence d'Architecture et Réseau du Site** (`HTML` imprimable/PDF ou `JSON` structuré dans les 11 langues) depuis `/admin/?tab=siteReference`, `/health`, **Aide (`?`)** et la CLI (`sudo bash oscar.sh site-reference` / `.\oscar.bat site-reference`), en purgeant automatiquement tous les mots de passe, jetons et identifiants RTSP `user:pass@` :

- **Niveau 1 — Vue d'Ensemble du Site :** Identité, version, mode de déploiement, schéma de topologie SVG automatique, inventaire global et santé.
- **Niveau 2 — Vues Opérationnelles / Portails et Voies :** Cartographie de chaque vue avec ses RPM, caméras, WebRelay, OCR et état en direct.
- **Niveau 3 — Inventaire Réseau Complet des Capteurs et Périphériques :** Tous les RPM, caméras (URL assainie), WebRelay, détecteurs mobiles (`RS-350` / `Téléphone OSCAR-MIKE`), partages Cargo UFF et découverte automatique des modules `ModuleRegistry`.
- **Niveau 4 — Infrastructure, Stockage, Matrice des Ports et Mémento Opérateur :** Matériel hôte, géométrie `PARQUET_PRIMARY` + PostgreSQL, sauvegarde USB/UPS, matrice des ports, comptes par rôle (noms et rôles uniquement) et mémento opérateur.

![Référence d'Architecture et Réseau du Site sans Secrets en 4 Niveaux dans /admin](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/71-unified-admin-site-reference.png)

## 4. Configurer le module de service OSCAR

Ouvrez **`/admin/`** et sélectionnez l’onglet **Service OSCAR**.

![Configuration générale du service OSCAR](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/14-service-general.png)

### 4.1 Onglet Général

| Champ | Signification et recommandations |
| --- | --- |
| Classe du module | Implémentation Java choisie ; laissez-la gérée par le système. |
| Nom du module | Nom lisible affiché dans l'arborescence. |
| ID du module | Identifiant local unique. Conservez celui généré sauf migration contrôlée. |
| Description | Description administrative facultative. |
| Chemin de configuration de feuille de calcul | Téléverse immédiatement un CSV de voies. **Télécharger** exporte les voies chargées dans `config.csv` ; indisponible s'il n'y a aucune voie. |
| Chemin du module EML | Téléverse une archive externe du module LLNL EML ou un module d'algorithme d'évaluation d'alarme personnalisé (`.jar`, `.tar.gz`, `.tgz` ou `.zip`) dans l'état privé d'OSCAR (`/var/lib/oscar/eml-plugin/`) et l'active à chaud sur les voies Rapiscan avec **Analyse EML** (`EMLEnabled=true`) activée. OSCAR ne distribue pas EML ; empaquetez l'archive autorisée `EML-VM250-*.tar.gz` avec `tools/package-eml-jar.sh` (ou `tools/package-eml-jar.ps1`), téléversez-la directement ou téléversez un JAR d'algorithme personnalisé (voir `docs/EML_INTEGRATION.md`). |
| ID du nœud | Identifiant obligatoire et unique de ce nœud OSCAR. Ne le réutilisez pas sur un autre nœud. |
| ID de base de données | Base d'observations utilisée. Vide, les statistiques utilisent la base fédérée ; les tâches de purge/export propres à une base ne démarrent qu'avec une sélection explicite. |
| Racine de l'API WebID | URL de Sandia Full Spectrum Web ID. Valeur par défaut : `https://full-spectrum.sandia.gov/api/v1`. Utilisez un service local approuvé en environnement isolé ou laissez vide pour ne pas créer le client Web ID. |
| Fréquence des statistiques (min) | Intervalle de publication, 60 minutes par défaut. |
| Déléguer le cycle de vie des observations à la base de données | Activez lorsque la base à niveaux gère la conservation active/archivée. OSCAR maintient encore l'état de connexion et le nettoyage des fichiers quotidiens validé par manifeste. |
| Limite de travail de purge des fichiers quotidiens | Nombre maximal de fenêtres voie/jour par invocation planifiée de rattrapage, y compris la relance horaire. Valeur par défaut : 50. |
| Démarrage automatique | Démarre le service au chargement du nœud. À activer normalement en exploitation. |

Le service requiert un Service de stockage par compartiments démarré. S'il est introuvable, démarrez et vérifiez **Services > Bucket Storage Service**, puis réinitialisez ou redémarrez le service OSCAR.

### 4.2 Onglet Configuration du plan de site

Il associe une image PNG/JPG/JPEG à ses limites inférieur gauche et supérieur droit. La section 5 détaille la procédure.

### 4.3 Onglet Conservation vidéo

| Champ | Défaut | Comportement |
| --- | ---: | --- |
| Âge avant conservation de cinq images (jours) | 0 | Âge minimal à partir duquel la vidéo source d'une occupation peut être convertie en exactement cinq JPEG conservés. Zéro rend les clips terminés immédiatement éligibles à la conversion asynchrone. |
| Période de requête vidéo (minutes) | 5 | Intervalle de recherche des vidéos nouvellement éligibles ; c'est aussi la largeur maximale en temps d'événement de chaque requête à la base. |
| Rattrapage maximal de conservation (heures) | 6 | Plage maximale de temps d'événement historique traitée par cycle. Le reliquat reprend depuis un curseur durable. |
| Tolérance des arrivées tardives (heures) | 24 | Délai avant que le curseur contigu des arrivées tardives ne finalise un instant d'événement. Les validations dans cette tolérance ne peuvent pas être omises. |
| Période de balayage des arrivées tardives (minutes) | 360 | Délai minimal entre les recherches d'une nouvelle limite sûre retardée. Un balayage figé interrompu reprend au cycle de cinq minutes suivant. |
| Rattrapage des arrivées tardives par cycle (heures) | 2 | Portion maximale d'un balayage retardé actif traitée en un cycle ; le travail est divisé en fenêtres de base de données de cinq minutes. |
| Rapprochement historique par cycle (heures) | 24 | Portion maximale d'un balayage complet et figé de l'historique traitée en un cycle. La progression active et la fin figée survivent au redémarrage. |
| Période de rapprochement historique (heures) | 24 | Délai après un balayage historique complet avant de recommencer à l'occupation éligible la plus ancienne. Ceci récupère les validations postérieures à la tolérance. |
| Période de rafraîchissement des flux d'occupation (minutes) | 15 | Fréquence de résolution des noms de sortie d'occupation en identifiants de flux mis en cache et utilisés directement par les requêtes. |
| Limite de travail de maintenance des médias | 200 | Nombre maximal d'entrées de rapprochement du catalogue, de nouvelle tentative et de cycle de vie source examinées par cycle. |
| Limite de récupération des métadonnées multimédias | 200 | Nombre maximal d'heures UTC d'observations traitées récupérées par cycle, y compris les heures absentes. La récupération ne dépasse jamais le curseur retardé durable ni la limite courante imposée par l'horloge. Chaque heure utilise douze accès fixes de cinq minutes ; ce n'est pas un nombre d'occupations. |
| Activer la conservation d'images | activé | Activé : convertit les anciens clips en un ensemble exact de cinq JPEG. Désactivé : utilise la suppression historique. |
| Nombre d'images conservées | 5 | Le schéma v1 exige exactement cinq images lorsque la conservation est activée. |
| Qualité JPEG conservée | 85 | Qualité d'encodage JPEG sRGB de base de 1 à 100. |
| Délai de retour arrière de la source (heures) | 24 | Durée minimale de conservation du clip original après validation des cinq JPEG et de leur manifeste. |

Ces paramètres concernent la vidéo historique d'occupation, pas le direct. L'analyseur emploie un
curseur avant durable et ne reparcourt pas tout l'historique à chaque intervalle. Les travaux en
échec et le nettoyage de la source après le délai utilisent des index durables et bornés distincts.
Le curseur retardé et le rapprochement répété, complet et figé de l'historique rendent finalement
visibles les occupations tardives ou précédemment non cataloguées, sans balayage illimité au
redémarrage ni limite mobile pouvant distancer la réparation. Après une correction arrière de
l'horloge, les balayages figés actifs s'arrêtent à la limite d'éligibilité courante sans perdre leur
fin durable. Un flux sans plage temporelle de résultats exploitable est sondé directement ; la
découverte initiale revient prudemment au début de l'époque uniquement si ce flux contient une
occupation éligible, au lieu de se fier à la plage plus récente d'un autre flux. Un flux vide sans
plage ne force pas ce retour. Avec les valeurs par défaut, un clip terminé est immédiatement éligible
et le traitement planifié de conservation le convertit de manière asynchrone. Le MP4 source est
conservé pendant au moins 24 heures après une publication réussie ; la suppression normale de la
source ne peut donc pas survenir avant cette échéance relative à la publication. Les cinq JPEG
restent la représentation probatoire conservée. Choisissez des valeurs conformes à la politique de
conservation des preuves du site avant d'activer le nettoyage.

Les environnements de régression jetables peuvent volontairement réduire la période de requête à 1
minute afin d'accélérer les tests déterministes. Cette valeur est réservée aux tests ; la période de
requête de production reste de 5 minutes par défaut.

### 4.4 Onglet Conservation sous pression de stockage

| Champ | Défaut | Comportement |
| --- | ---: | --- |
| Seuil d'élagage précoce des images secondaires (%) | 75 | À ce seuil (avant le démarrage de la purge complète à 85%), OSCAR supprime les images secondaires (`frame-01`, `frame-02`, `frame-04`, `frame-05`) tout en préservant l'image centrale principale (`frame-03.jpg`) et les vignettes OCR (`0` désactive l'élagage précoce). |
| Seuil de déclenchement (%) | 85 | Déclenche la purge à ce taux. Doit être supérieur à la cible et au plus égal à 100. |
| Utilisation cible (%) | 80 | La purge continue jusqu'à cette cible ou jusqu'à épuisement des fichiers éligibles. |
| Période de contrôle (minutes) | 1 | Fréquence des contrôles ; doit être positive. |
| Âge minimal de l'objet (minutes) | 10 | Protège les fichiers plus récents ; ne peut pas être négatif. |
| Nombre maximal d'ensembles multimédias par cycle | 200 | Limite les entrées de l'index direct inspectées pendant un cycle. La file durable reprend le travail restant après redémarrage ou au cycle suivant. |
| Chemin de stockage | `files` | Système de fichiers dont l'usage commande la purge. Doit viser le volume de fichiers OSCAR réel. |

La purge sous pression supprime uniquement les objets éligibles du compartiment `videos` dans l'ordre de publication sans parcourir toute l'arborescence. En complément, l'archive froide Parquet protège automatiquement l'espace disque : à `85%` (cible `80%`), les plus anciennes archives de télémétrie brute âgées de plus de `365 jours` (ou `30 jours` dès `>= 92%` critique) sont récupérées en toute sécurité tout en protégeant **100% des événements, adjudications, gels légaux, CSV quotidiens et enregistrements d'état récent**. Les sauvegardes automatiques `config.json.bak.*` sont limitées à `25` fichiers tout en conservant les sauvegardes nommées manuellement. Surveillez également l'espace disque au niveau du système d'exploitation : ce mécanisme d'urgence ne remplace pas une politique de sauvegarde.

OSCAR suit les observations traitées et les médias purgés sous pression grâce à des index internes compacts et vérifiés par somme de contrôle dans `videos/retained-media/v1`, empêchant la réconciliation historique de recréer des médias supprimés. Sauvegardez et restaurez toujours l'ensemble du dossier `videos/retained-media/v1` avec la base de données comme une seule unité et n'exécutez jamais une version antérieure d'OSCAR sur un stockage 4.4.5.

### 4.5 Onglet Configuration du diagnostic des sous-systèmes

Sous **Services > Module de service OSCAR > Diagnostic des sous-systèmes** (`subsystemDiagnosticsConfig`), les administrateurs pilotent la santé prédictive (`enabled = true`), la mémoire chaude (`hotRingDays = 90`, bornée `7..365`), l'évaluation (`evaluationIntervalMinutes = 15`), l'écriture disque (`flushIntervalMinutes = 5`) et le seuil de voies de référence (`peerNormalizationMinLanes = 4`). Le remplissage historique Parquet se règle via `backfillEnabled = true`, `backfillMaxMonths = 120`, `backfillInitialDelaySeconds = 45` et `backfillInterBatchPauseMs = 750`.

Pour ajuster les seuils visuellement sans éditer de JSON, utilisez l'**Éditeur visuel des seuils des 20 règles** dans **OSCAR Viewer -> Extensions d'exécution -> Maintenance prédictive** (`/extensions?tab=diagnostics`). Les administrateurs peuvent également renseigner **IDs de règles d'évaluation désactivées** (`disabledRuleIds`) ou **Surcharges de paramètres de règles (JSON)** (`ruleParameterOverridesJson`), toute valeur hors plage étant bornée automatiquement. Consultez la section 8.7 pour les 20 règles intégrées et le [Guide développeur de santé prédictive des sous-systèmes](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md) pour les bornes exactes et les interfaces `ServiceLoader`.

### Codes de disposition personnalisés

Dans la configuration du module de service OSCAR, ajoutez des entrées à **Custom Disposition Codes** (`customAdjudicationCodes`). Chaque entrée nécessite un entier `code` unique supérieur à 11 (à l'exception de `9998`, réservé aux adjudications automatiques **Alarme gamma d'occupation prolongée**, et de `9999`, réservé aux adjudications automatiques **Sans menace EML**) et un libellé `label` non vide. Les codes 0–11 sont intégrés et ne peuvent pas être remplacés. Exemple :

```json
"customAdjudicationCodes": [{"code": 12, "label": "Examen local terminé"}]
```

Appliquez la configuration du service avant d'envoyer `adjudicationCode: 12`. Les voies consultent la configuration actuelle à chaque soumission et rejettent les codes non configurés. Supprimer un code empêche les nouvelles soumissions avec ce code et conserve les adjudications existantes. Le service publie ces choix après l'enregistrement du système et de la base de données, y compris après modification de la configuration. Le Viewer lit le flux `adjudicationCodes` et propose les choix avec les codes intégrés dans les détails, l'aperçu du tableau de bord et l'adjudication en masse. Le Viewer s'abonne à la sortie de disposition via le client MQTT partagé et lit une seule fois la dernière observation pour l'état initial. Les ajouts, modifications et suppressions publiés actualisent immédiatement les listes ouvertes, sans interrogation périodique ni rechargement. Les abonnements sont déconnectés au retrait du composant ou au changement des nœuds cibles. La réouverture de la liste retente les abonnements échoués ou les flux absents. Les sélections sur plusieurs nœuds proposent uniquement les codes personnalisés dont le numéro et le libellé correspondent sur tous les nœuds cibles.

<details class="oscar-video-guide">
  <summary>Guide vidéo (#04, 12.3s) : Configurer la rétention du Service OSCAR et les codes personnalisés</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/04-admin-oscar-service-and-custom-codes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/04-admin-oscar-service-and-custom-codes.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/04-admin-oscar-service-and-custom-codes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/04-admin-oscar-service-and-custom-codes.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/04-admin-oscar-service-and-custom-codes.vtt" srclang="el" label="Ελληνικά">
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

## 5. Créer et téléverser un plan géoréférencé

Le plan est une image rectangulaire orientée au nord, interpolée linéairement entre deux coins géographiques. OSCAR affiche OSM par défaut lorsqu'il est joignable et qu'aucun plan n'est configuré. Avec un plan valide, Viewer ajuste l'étendue à ses limites, place le plan comme couche raster supérieure et conserve les marqueurs de voie au-dessus.

### 5.1 Ouvrir le formulaire

1. Ouvrez **Services > Module de service OSCAR > Configuration du plan de site**.
2. Si la configuration facultative n'existe pas, sélectionnez **Ajouter**.

![Configuration vide du plan](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/07-site-diagram-empty.png)

Le formulaire contient le téléversement et deux paires de coordonnées.

![Champs du plan](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/08-site-diagram-fields.png)

### 5.2 Préparer l'image

1. Ouvrez une source cartographique ou un plan approuvé. Si vous utilisez Google Maps, respectez ses conditions et la politique de l'organisation.
2. Utilisez une vue nord en haut, sans rotation ni inclinaison ; le modèle OSCAR est un rectangle aligné sur les axes.
3. Cadrez le plus petit rectangle contenant la zone d'exploitation et les voies. Un cadrage serré améliore le zoom initial.
4. Capturez uniquement ce rectangle et enregistrez-le en `.png`, `.jpg` ou `.jpeg`.

![Carte source cadrée](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/09-source-map.png)

![Plan recadré](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/10-cropped-site-diagram.png)

Évitez les menus, le curseur, les contrôles du navigateur et les grandes marges. Les étiquettes ou épingles déjà présentes sont des pixels de l'image, pas des marqueurs OSCAR.

### 5.3 Relever les limites

Notez les coordonnées exactes des coins de l'image :

- **Limite inférieur gauche** : coin sud-ouest (`latitude`, `longitude`).
- **Limite supérieur droit** : coin nord-est (`latitude`, `longitude`).

Dans Google Maps, cliquez avec le bouton droit sur un point pour afficher et copier ses coordonnées décimales. Répétez aux deux coins opposés du recadrage.

![Copier les coordonnées d'un coin](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/11-corner-coordinate.png)

Vérifiez que :

- la latitude supérieure droite est supérieure à la latitude inférieure gauche ;
- la longitude supérieure droite est supérieure (plus à l'est) ; sur le site américain illustré, elle est moins négative ;
- aucune paire n'est `0, 0` ; et
- le rectangle n'est pas si large que le site n'en occupe qu'une petite partie.

### 5.4 Téléverser et rendre persistant

1. Choisissez l'image avec **Choisir un fichier**.
2. Saisissez les quatre limites avant **Téléverser**.

![Limites saisies](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/12-site-bounds-entered.png)

3. Sélectionnez **Téléverser** et attendez le message vert.

![Téléversement réussi](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/13-site-upload-success.png)

4. Sélectionnez **Enregistrer et appliquer**.
5. Ouvrez ou rechargez Viewer et vérifiez l'alignement ainsi que l'étendue initiale.

Un nouveau téléversement valide remplace la référence active sans modifier les coordonnées des voies. Si les limites sont invalides, corrigez leur ordre et leur plage.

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

## 6. Importer ou exporter les voies avec `config.csv`

L'importation en masse est recommandée pour de nombreuses voies. Sur un site existant, utilisez d'abord **Télécharger** afin d'obtenir un modèle exact. Le fichier est sensible : les noms d'utilisateur et mots de passe des caméras sont exportés en clair.

### 6.1 Téléverser le CSV

1. Ouvrez **Services > Module de service OSCAR > Général**.
2. Sous **Chemin de configuration de feuille de calcul**, choisissez un `.csv`.

![Choisir un CSV de voies](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/15-csv-selected.png)

3. Sélectionnez **Téléverser** et attendez la confirmation.

![CSV téléversé](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/16-csv-upload-success.png)

4. Ouvrez **Capteurs** et inspectez chaque voie et ses sous-modules RPM/caméra. Le chargement est asynchrone ; attendez l'apparition de toutes les lignes.
5. Corrigez les valeurs par voie, appliquez les changements, utilisez l'action globale **Enregistrer**, confirmez **Oui**, puis attendez **Configuration de SensorHub enregistrée**. Ouvrir la boîte sans sélectionner **Oui** n'enregistre rien. Tant que cet enregistrement global n'a pas réussi, les voies importées n'existent qu'en mémoire et peuvent disparaître au redémarrage.
6. Pendant la fenêtre de vérification planifiée, redémarrez OSCAR avec la commande de déploiement prise en charge, reconnectez-vous et vérifiez que toutes les voies attendues et leurs enfants RPM/caméra réapparaissent sous **Capteurs**. Ne considérez pas l'importation comme terminée avant la réussite de ce contrôle après redémarrage.

![Voies importées](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/17-sensors-overview.png)

Une ligne est ignorée si son `UniqueID` appartient déjà à un Système de voie chargé ; les voies existantes ne sont pas écrasées. Assurez aussi l'unicité dans le fichier lui-même. L'analyse précède le chargement, mais l'initialisation des enfants est asynchrone : la panne d'un appareil peut toucher une voie sans annuler les autres déjà acceptées.

<details class="oscar-video-guide">
  <summary>Guide vidéo (#05, 10.6s) : Synchroniser la feuille de calcul multivoie (config.csv)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/05-admin-lane-spreadsheet-sync.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/05-admin-lane-spreadsheet-sync.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/05-admin-lane-spreadsheet-sync.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/05-admin-lane-spreadsheet-sync.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/05-admin-lane-spreadsheet-sync.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 6.2 Schéma exact

Le schéma actuel comporte 14 en-têtes principaux obligatoires, sensibles à la casse et dans cet ordre exact. `OperationalViews` est la sixième colonne :

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth
```

L'import reste compatible avec l'ancien schéma à 13 en-têtes sans `OperationalViews` ; ces voies ne sont affectées à aucune vue opérationnelle. Les nouveaux exports utilisent toujours les 14 en-têtes. Avec l'en-tête actuel, chaque ligne doit contenir la cellule `OperationalViews`, même si sa valeur est vide.

Incluez ensuite au moins un groupe de six colonnes de caméra. Utilisez un groupe `CameraType0` vide si la voie n'a aucune caméra ; les index supplémentaires doivent rester continus :

```csv
CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0
CameraType1,CameraHost1,CameraPath1,Codec1,Username1,Password1
```

Chaque groupe de caméra peut également comporter une 7e colonne optionnelle, `LowBitrateStreamPath0` (ou son alias `SubstreamPath0`, avec indexation séquentielle par caméra), pour activer le HLS à débit adaptatif (ABR) double flux. Les exports CSV n'incluent cette colonne que lorsqu'au moins une caméra configure un sous-flux.

L'analyseur CSV n'impose pas de nombre maximal de groupes séquentiels, mais l'hôte doit être dimensionné pour le nombre total de flux du site. La galerie de médias conservés à cinq images plafonne chaque événement à `8` caméras, `120` mégapixels et `64 MiB` pour les cinq images par caméra (jusqu'à `8` caméras par voie en `1080p`, `4` en `5 MP` `3072×1728` ou `2` en `4K` `3840×2160`). Chaque ligne doit comporter exactement autant de cellules que l'en-tête. L'analyseur sépare simplement sur les virgules : n'insérez ni virgule ni saut de ligne dans une valeur, même entre guillemets. Utilisez des cellules vides non citées.

### 6.3 Colonnes de voie et RPM

| Colonne | Obligatoire | Valeur et effet |
| --- | --- | --- |
| `Name` | oui | Nom affiché, limité à 12 caractères. |
| `UniqueID` | oui | Identifiant stable non réutilisable. Un suffixe simple devient une URN de voie. |
| `AutoStart` | oui | `true` ou `false` ; seul `true`, sans distinction de casse, vaut vrai. |
| `Latitude` / `Longitude` | ensemble | Degrés WGS 84. Laissez les deux vides pour omettre l'emplacement fixe. |
| `OperationalViews` | non | Clés de vue de poste séparées par des points-virgules, par exemple `north-gate;secondary`. Chaque clé doit compter 1 à 63 lettres ASCII minuscules (`a`–`z`), chiffres ou tirets, sans tiret initial ni final. Laissez vide pour ne pas affecter la voie à une vue limitée. |
| `RPMConfigType` | non | Vide, `Aspect`, `Rapiscan` ou `RS350`, sans distinction de casse. |
| `RPMHost` | avec RPM | Adresse IP ou DNS du RPM. |
| `RPMPort` | avec RPM | Port TCP entier. |
| `AspectAddressStart` / `AspectAddressEnd` | Aspect | Plage Modbus inclusive, deux entiers. Valeurs du formulaire : 1 à 32. |
| `EMLEnabled` | Rapiscan | `true` uniquement pour une voie VM250/EML, sinon `false`. |
| `EMLCollimated` | Rapiscan | État de collimation `true` ou `false`. |
| `LaneWidth` | Rapiscan | Largeur en mètres. Fournissez un nombre même si EML est désactivé ; défaut 4.82. |

### 6.4 Colonnes de caméra

| Colonne | Valeur et effet |
| --- | --- |
| `CameraTypeN` | Vide, `Sony`, `Axis` ou `Custom`, sans distinction de casse. |
| `CameraHostN` | IP/DNS non vide ; ajoutez `:port` si nécessaire. N'incluez pas `rtsp://`. |
| `CameraPathN` | Custom uniquement. Commence par `/`, par exemple `/stream1`. Sony et Axis génèrent leur chemin. |
| `CodecN` | Axis uniquement. `H264`/`H.264` choisit H.264 ; `MJPEG`/`JPEG` choisit Motion JPEG. |
| `UsernameN` / `PasswordN` | Identifiants de caméra. Protégez le CSV et supprimez les copies non sécurisées. |
| `LowBitrateStreamPathN` (optionnel ; alias `SubstreamPathN`) | 7e colonne optionnelle indiquant le chemin RTSP du sous-flux H.264 bas débit natif de la caméra (par exemple `/cam_01_low` ou `/Streaming/Channels/102`) ou une URL `rtsp://` complète. Active le HLS ABR à la demande sans connexion inactive ni transcodage logiciel serveur ; laissez vide ou omettez-la pour les caméras mono-flux. |

Le CSV n'expose pas la **Longueur du tampon vidéo** ; les caméras importées utilisent `0`. Modifiez ensuite le module enfant si nécessaire.

### 6.5 Exemples minimaux

Une voie Rapiscan avec une caméra Axis :

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth,CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0
Lane01,lane01,true,35.8858,-84.2121,north-gate,Rapiscan,192.0.2.10,1601,,,false,false,4.82,Axis,192.0.2.20,,H264,operator,replace-me
```

Une voie Aspect avec deux caméras :

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth,CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0,CameraType1,CameraHost1,CameraPath1,Codec1,Username1,Password1
Lane02,lane02,true,35.8859,-84.2119,north-gate;secondary,Aspect,192.0.2.11,502,1,32,,,,Sony,192.0.2.21,,,operator,replace-me,Custom,192.0.2.22:8554,/stream1,,operator,replace-me
```

Remplacez toutes les adresses et tous les identifiants. Empêchez le tableur de reformater identifiants, booléens ou coordonnées.

### 6.6 Proxy de périphérie Rapiscan RPM facultatif en parallèle d’une CAS (`oscar-rpm-proxy`)

Les portiques exploitant OSCAR aux côtés d'une station centrale d'alarmes (CAS) peuvent diffuser en temps réel de `1` à `50` flux TCP de RPM Rapiscan (`< 1 ms` de latence) via le conteneur isolé `oscar-rpm-proxy` (`sudo bash oscar.sh rpm-proxy` sous Ubuntu Server 24.04 / 26.04 LTS ou `.\oscar.bat rpm-proxy` sous Windows 11 + WSL 2). Les redémarrages ou mises à niveau d'OSCAR n'interrompent jamais la CAS. Le proxy prend en charge le **mode à ports mappés** (`11601..11650`) et le **mode transparent IP virtuelle `:1600` sous Ubuntu**, la relecture `SG1..SG3` / `SN1..SN2`, le découpage par ligne et la détection de déconnexion en `<= 4 s` :

- **Ubuntu Server 24.04 :** `sudo bash oscar.sh rpm-proxy configure --from-csv config.csv --emit-oscar-csv oscar-proxied-lanes.csv && sudo bash oscar.sh rpm-proxy start`
- **Windows 11 + WSL 2 :** `.\oscar.bat rpm-proxy configure --from-csv config.csv --emit-oscar-csv oscar-proxied-lanes.csv` suivi de `.\oscar.bat rpm-proxy start`

Téléversez le fichier généré `oscar-proxied-lanes.csv` dans OSCAR (**`/admin/` → Voies et CSV → Importer CSV → Confirmer et importer**) pour connecter OSCAR aux écouteurs locaux `oscar-rpm-proxy` sans interrompre la CAS existante.

## 7. Créer manuellement un Système de voie

La création manuelle convient à une voie, à un matériel inhabituel ou au dépannage. Pour un grand site, importez le CSV puis contrôlez chaque voie.

### 7.1 Ajouter, configurer ou retirer une voie dans `/admin/`

Dans la **Console d’Administration** (`/admin/`), ouvrez **Voies et CSV** et cliquez sur **Ajouter une voie** (ou **Tous les Modules** → **Ajouter un module**) :

- **Ajouter une voie / Ajouter un module** crée le module et enregistre `config.json` atomiquement en une étape.
- **Démarrer / Arrêter / Redémarrer** contrôle l’exécution en direct depuis les boutons de la ligne.
- **Modifier** ouvre le formulaire localisé avec masquage des secrets, avertissements, **Zone de Danger** et documentation intégrée.
- **Retirer / Supprimer une voie (`4.5.5+`) :** Supprimer une voie la masque immédiatement de la **Carte** (`/map`), du **Tableau de bord** (`/`) et de l’**État de Santé** (`/health`) tout en conservant 100 % de son historique (événements, alarmes, spectres N42 et rapports) consultable dans le **Journal d’Événements** et les **Rapports**.

![Menu contextuel de capteur](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/20-lane-context-menu.png)

Sélectionnez **Système de voie**.

![Sélecteur de type de module](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/21-module-picker.png)

Le sélecteur montre tous les types compatibles installés. La version illustrée comprend :

| Type | Utilisation |
| --- | --- |
| Système de voie | Parent d'un RPM et d'une ou plusieurs caméras ; choix normal pour OSCAR. |
| Système de détecteur mobile | Détecteur portable sac à dos RS-350 ou téléphone OSCAR-MIKE avec traces GPS sur carte, marqueurs d'alarme et spectroscopie (masque les options caméras, OCR, occupation prolongée et WebRelay des portiques fixes). |
| Pilote Aspect | Pilote RPM direct, normalement généré dans une voie. |
| Pilote Rapiscan | Pilote RPM direct, normalement généré dans une voie. |
| Pilote RS-350 | Pilote direct ; la voie crée aussi le processus d'occupation. |
| Pilote vidéo FFmpeg | Caméra FFmpeg, normalement générée dans une voie. |
| Caméra RTSP/RTP | Intégration générique, distincte du modèle constructeur de la voie. |
| Pilote téléphone OSCAR-MIKE | Pilote d’ingestion HTTPS pour unités Android OSCAR-MIKE (généré normalement dans un Système de détecteur mobile). |
| Capteur virtuel SWE | Capteur générique à partir de données SWE/OSH existantes. |
| Système de capteurs | Parent générique sans le comportement OSCAR d'une voie. |

La liste varie selon les paquets installés. Pour une voie ordinaire, choisissez **Système de voie** puis sa configuration initiale.

### 7.2 Onglet Général

![Champs généraux d'une voie](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/22-lane-general.png)

| Champ | Recommandation |
| --- | --- |
| Classe du module | Implémentation gérée par le système. |
| Nom du module | Obligatoire, 12 caractères maximum ; utilisez une convention stable comme `Lane01`. |
| ID du module | ID local généré ; ne copiez pas celui d'un autre module. |
| Description | Facultative. |
| URL SensorML | URL facultative d'une description SensorML de base. Laissez vide si le site n'en maintient pas. |
| ID unique | Identifiant stable obligatoire. `lane01` devient `urn:osh:system:lane:lane01` ; une URN complète est acceptée. Évitez espaces et réutilisation. |
| Dernière mise à jour | Horodatage SensorML, normalement vide/géré par le système. |
| Démarrage automatique | Démarre la voie au chargement. Activez après vérification. |
| Clés de vue opérationnelle | Liste facultative des clés de poste autorisées à afficher cette voie. Ajoutez chaque clé séparément ; utilisez 1 à 63 lettres ASCII minuscules (`a`–`z`), chiffres ou tirets, sans tiret initial ni final. Laissez vide si la voie ne doit appartenir à aucune vue limitée. |
| Seuil d'occupation prolongée (min) | Durée en minutes (`1`–`1440`, défaut `1`) avant qu'une occupation active ne publie `Fault - Extended Occupancy` et n'incrémente le compteur de défauts `Ext-Occ`. Lorsqu'une occupation prolongée se termine par une alarme gamma seule (sans alarme neutron), OSCAR la masque du tableau de bord actif et l'adjuge automatiquement comme **Code 9998 : Alarme gamma d'occupation prolongée**. |
| OCR des véhicules | Reconnaissance facultative par voie des conteneurs et plaques (désactivée par défaut, sans surcoût lorsqu'elle est inactive). Voir la section 7.5 pour ses paramètres. |
| Feux et sirène du RPM (`WebRelay-Quad`) | Réglages facultatifs par voie pour ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`, désactivé par défaut) : modes `AUTO`, `PASS_THROUGH` et `MUTED`, masquage configurable du `Code 9998`, connexion et durées de relais primaire/auxiliaire, commandes manuelles **Feux et son** (**icône mégaphone**) dans Admin Console (`/admin/`) et Viewer, et conservation dans `config.csv`. |
| Supprimer les données avec la voie | Désactivé par défaut afin que le retrait d'une voie préserve tout son historique (journal des événements, alarmes, spectres N42 et rapports). Ne l'activez que si vous souhaitez délibérément effacer les données historiques lors de la suppression. |
| Informations de source de données | Métadonnées héritées facultatives, seulement si le modèle SensorML du site les exige. |

![Contrôle des feux et de la sirène physique du RPM par voie (WebRelay-Quad)](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/53-lane-webrelay-lights-and-sound.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#29) : Configurer et commander les feux et la sirène physique du RPM par voie (WebRelay-Quad)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/29-lane-webrelay-lights-and-sound.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/29-lane-webrelay-lights-and-sound.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/29-lane-webrelay-lights-and-sound.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/29-lane-webrelay-lights-and-sound.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/29-lane-webrelay-lights-and-sound.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 7.3 Onglet Emplacement fixe

Saisissez latitude, longitude et altitude facultative (hauteur au-dessus de l'ellipsoïde WGS 84, en mètres).

Si un plan valide existe, il apparaît dans le formulaire. Cliquez à l'emplacement précis de la voie : OSCAR calcule latitude et longitude depuis les limites du plan. Vérifiez les valeurs avant d'enregistrer. Vous pouvez aussi les saisir directement.

![Choisir l'emplacement sur le plan](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/23-lane-location.png)

### 7.4 Onglet Orientation fixe

L'orientation utilise le repère local Nord-Est-Bas :

- **Cap** (lacet) : rotation autour de Z, en degrés ;
- **Tangage** : rotation autour de Y ;
- **Roulis** : rotation autour de X.

Laissez-la non définie si le site ne l'utilise pas. Elle ne remplace pas l'emplacement et ne géoréférence pas le plan.

### 7.5 Onglet Options de la voie

Sélectionnez **Ajouter** sous **Configuration RPM initiale** et le bouton plus/**Ajouter** sous **Configuration initiale de caméra**.

![Options initiales vides](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/24-lane-options-empty.png)

Ces options génèrent les modules enfants à l'initialisation. Elles ne constituent pas une seconde copie dynamique de tous leurs réglages. Ensuite, inspectez et gérez les enfants RPM/caméra dans l'arborescence Capteurs.

#### Types de RPM

Tous exigent **Hôte distant** et **Port distant**. Options supplémentaires :

| Type | Champs supplémentaires |
| --- | --- |
| Aspect | **Rechercher l'appareil dans la plage — De/À**. Plage Modbus inclusive obligatoire, 1 à 32 par défaut. |
| Rapiscan | **Activer l'analyse EML** uniquement pour VM250/EML ; **Est collimaté** ; **Largeur de voie (m)**, 4.82 par défaut. Lorsque le RPM publie ses messages quotidiens de configuration (`SG1`–`SG3` et `SN1`–`SN2`) dans le flux de fichier quotidien, le pilote met automatiquement à jour ses paramètres gamma et neutron en mémoire et regroupe les modifications dans une mise à jour asynchrone de `config.json` sans affecter la latence ni les performances. |
| RS350 | Aucun champ initial supplémentaire. La voie crée le pilote et le processus d'occupation au démarrage. |

Ne devinez pas le port ni la plage Aspect. La panne d'un RPM ne doit pas arrêter les voies indépendantes, mais cette voie n'aura pas d'occupations normales avant correction.

#### Types de caméra

Tous exposent **Hôte distant**, **Nom d'utilisateur**, **Mot de passe**, **Longueur du tampon vidéo** (défaut `0`) et **Chemin du sous-flux bas débit (optionnel)**. Conservez zéro pour le tampon sauf tests concluants : l'augmenter peut consommer de la mémoire et ajouter de la latence. Renseignez **Chemin du sous-flux bas débit (optionnel)** avec un chemin RTSP relatif (par exemple `/cam_01_low` ou `/Streaming/Channels/102`) ou une URL `rtsp://` complète pour activer le HLS ABR double flux à la demande sur liaisons cellulaires ou WAN, sans connexion inactive, sans transcodage logiciel serveur et avec repli automatique sur le flux principal s'il est inaccessible.

| Type | Comportement du flux |
| --- | --- |
| Sony | Génère `rtsp://[identifiants@]<hote>:554/media/video1`. Saisissez l'hôte sans schéma ni port en double. |
| Axis | **H264** (défaut, 640×480, intervalle d'image clé 15) ou **MJPEG** (JPEG 640×480). |
| Personnalisée | Saisissez un **Chemin de flux** commençant par `/`. Génère `rtsp://[identifiants@]<hote><chemin>` ; incluez le port personnalisé dans l'hôte. Un chemin vide retombe sur le chemin Axis H.264 et ne doit pas être utilisé volontairement. |

Les enfants FFmpeg générés utilisent TCP, demandent 24 i/s, activent HLS, désactivent les images individuelles, utilisent un délai de connexion de cinq secondes et des reconnexions. Le résultat réel dépend de la caméra et du réseau.

![RPM et caméras configurés](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/25-lane-options-filled.png)

**OCR véhicule optionnel par voie :** Ouvrez l'onglet **OCR véhicule** uniquement sur les voies nécessitant une reconnaissance asynchrone des conteneurs ou des plaques (**Activer l'OCR des véhicules** est désactivé par défaut, sans aucune surcharge sur les voies inactives). Réglez **Alarmes uniquement** (recommandé `true` ; décoché, les séquences hors alarme sont analysées de manière transitoire puis supprimées immédiatement), **Images par clip** (`6`), **Confiance minimale conteneur** (`0.5`) et **Confiance minimale plaque** (`0.6`). Les résultats OCR sont archivés dans `PARQUET_PRIMARY` et les vignettes JPEG classées par date sont conservées avec `frame-03.jpg` (`365` jours par défaut, tout en protégeant les événements sous rétention ou adjugés).

![Configuration optionnelle de l'OCR véhicule par voie](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/33-lane-vehicle-ocr.png)

### 7.6 Terminer et vérifier

1. Vérifiez chaque onglet.
2. Ajoutez le module ou appliquez les modifications d'une voie existante.
3. Attendez l'initialisation de la voie et des enfants.
4. Développez la voie : confirmez un RPM, toutes les caméras et, pour RS350, le processus d'occupation.
5. Corrigez les enfants si nécessaire et confirmez l'état **Démarré**.
6. Sélectionnez **Enregistrer** globalement.

Consultez la documentation [Rapiscan](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-rapiscan), [Aspect](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-aspect), [RS-350](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-rs350) et [FFmpeg](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-ffmpeg).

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

### 7.7 Créer un Système de détecteur mobile (sac à dos `RS-350` et téléphone `OSCAR-MIKE`)

Pour superviser un **sac à dos RS-350** ou un téléphone Android **OSCAR-MIKE** sans portique fixe de véhicules, cliquez avec le bouton droit sur **Capteurs -> Ajouter un nouveau module** et sélectionnez **Système de détecteur mobile** :

1. Renseignez **Nom du module** (`12` caractères ou moins, par ex. `Walker01`), **ID unique** (par ex. `backpack-01`, converti en `urn:osh:system:lane:backpack-01`) et les **Clés de vue opérationnelle** facultatives.
2. Sous **Connexion du détecteur**, choisissez **RS-350 Backpack** (flux XML ANSI N42.42, par ex. `198.51.100.40` port `10110`) ou **Kromek D5** (protocole SLIP interrogé à 1 Hz, par ex. `198.51.100.41` port `10111`), cliquez sur **Enregistrer et appliquer**, démarrez le module puis cliquez sur **Enregistrer** globalement.
3. Le **Système de détecteur mobile** active automatiquement le suivi GPS tout en séparant les portiques fixes RS-350 et en masquant caméras, OCR véhicules, Occupation prolongée (`Code 9998`) et WebRelay. Tous les flux de position, d'alarme et de radiométrie s'archivent automatiquement dans `PARQUET_PRIMARY`.
4. Dans OSCAR Viewer, **Carte** (`/map`) trace le sillage GPS à `1 Hz` et les info-bulles d'alarmes géolocalisées, **État de santé** (`/health`) maintient l'état `En ligne` en intérieur sans GPS (`Intérieur / GPS indisponible`), et **Vue de voie** (`/lane-view`) affiche les spectres en temps réel à **1 024 canaux** RS-350 (`WebID`) ou **4 096 canaux** Kromek D5 ainsi que l'adjudication des alarmes.

![Suivi GPS sur carte, points d’alarme et spectroscopie du Système de détecteur mobile](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/57-mobile-detector-map-and-lane-view.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#33) : Configurer et suivre des détecteurs de rayonnement mobiles (sac à dos RS-350 et téléphone OSCAR-MIKE)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/33-mobile-radiation-detectors.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/33-mobile-radiation-detectors.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/33-mobile-radiation-detectors.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/33-mobile-radiation-detectors.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/33-mobile-radiation-detectors.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>


#### Détecteurs Téléphone Android OSCAR-MIKE (`4.5.5+`) et Rôle `mobile-ingest`

Dans `/admin/` → **Détecteurs Mobiles** → **Ajouter un détecteur mobile**, choisissez **Téléphone OSCAR-MIKE** (sans hôte ni port ; le téléphone pousse ses mesures en HTTPS vers `/sensorhub/buckets/mobile/<laneKey>`). Créez un compte dédié **`mobile-ingest`** dans `/users` (téléversement uniquement, aucun accès web) et ajoutez-le aux **Utilisateurs autorisés** de la voie. Sur les sites connectés au **Federation Hub**, activez optionnellement la route L7 via `sudo ./oscar-hub.sh mobile-ingest on <site-slug>`.

![Détecteur Téléphone OSCAR-MIKE dans /admin et télémétrie en direct sur /map](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/72-oscar-mike-phone-admin-and-map.png)

![QR code d'appairage OSCAR-MIKE et cycle de vie du jeton Bearer oscar_mob_*](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/76-phone-qr-pairing-and-token-lifecycle.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#43) : Détecteurs Téléphone OSCAR-MIKE, Rôle mobile-ingest et Hub</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/43-oscar-mike-phone-detectors-and-mobile-ingest.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="el" label="Ελληνικά">

    <track kind="captions" src="/video-guides/captions/zh/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="zh" label="中文">
    <track kind="captions" src="/video-guides/captions/hi/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="hi" label="हिन्दी">
    <track kind="captions" src="/video-guides/captions/ar/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ar" label="العربية">
    <track kind="captions" src="/video-guides/captions/bn/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="bn" label="বাংলা">
    <track kind="captions" src="/video-guides/captions/pt/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="pt" label="Português">
    <track kind="captions" src="/video-guides/captions/ru/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ru" label="Русский">
    <track kind="captions" src="/video-guides/captions/ur/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ur" label="اردو">
  </video>

</details>

## 8. Utiliser OSCAR Viewer

Ouvrez `https://<hote-oscar>/`. Le **Tableau de bord** (`/`, repéré par l’**icône de grille à quatre carreaux**) affiche l’état des voies, la table des événements et la **Carte** (`/map` ou carte intégrée, repérée par l’**icône d’épingle de carte**). Avec un plan configuré, il est l’image supérieure et l’étendue initiale correspond à ses limites. Les marqueurs OSCAR restent interactifs au-dessus ; une épingle dessinée dans la capture n’est qu’une partie de l’image.

Chaque page et outil d'OSCAR Viewer possède un symbole visuel distinct dans la navigation ou la barre supérieure. **Parcours guidé** (**icône de toque universitaire**) et **Aide (`?`)** (**icône de point d'interrogation cerclé (`?`)**) proposent tous deux des boutons en 1 clic **Mettre l'icône en évidence** pour **État de santé** et chaque outil :

| Page ou contrôle | Route / emplacement | Symbole d’icône visuelle |
| --- | --- | --- |
| **Tableau de bord** | `/` | Icône de grille à quatre carreaux |
| **Tableaux personnalisés** | `/dashboards` | Icône de mosaïque personnalisable (`+` en grille) |
| **Événements** | `/event-log` | Icône de triangle d’avertissement (`!`) |
| **État de santé** | `/health` | Icône de moniteur de pouls cardiaque |
| **Carte** | `/map` | Icône d’épingle de carte |
| **National** | `/national-view` | Icône de réseau de nœuds connectés |
| **Générateur de rapports** | `/report` | Icône de graphique à barres |
| **Transfert d’alarme** | `/alarm-transfer` | Icône de lecteur QR |
| **Utilisateurs et accès** | `/users` | Icône personne et engrenage |
| **Sauvegardes USB** | `/usb-backups` | Icône de trident USB |
| **Extensions d’exécution** | `/extensions` | Icône de pièce de puzzle |
| **Serveurs** | `/servers` | Icône de nuage |
| **Parcours guidé / Coach** | Barre supérieure et Aide (`?`) | Icône de toque universitaire |
| **Aide opérateur (`?`)** | Barre supérieure | Icône de point d’interrogation cerclé (`?`) |
| **Paramètres** | Barre supérieure / navigation | Icône d’engrenage |
| **Feux et son (`WebRelay-Quad`)** | `/health` et `/lane-view` | Icône de mégaphone |

![Tableau de bord OSCAR Viewer](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/18-viewer-dashboard.png)

### 8.1 Tableau de bord et file d'alarmes

1. Confirmez toutes les voies dans **État des voies**. Utilisez **Personnaliser le tableau de bord** dans l'en-tête lorsqu'un poste ou une Vue opérationnelle doit afficher, masquer ou réorganiser les cartes (**État des voies**, **Carte**, **Table des événements**). Lorsque **État des voies** est replié sur un site multi-voies, le **bandeau compact d'exceptions du tableau de bord** reste visible — affichant des pastilles cliquables (`portiques hors ligne`, `caméras hors ligne`, `sabotages actifs` et `maintenance`) ou `Tous les sous-systèmes nominaux` lorsque tout est normal — pour ouvrir la liste des voies touchées et accéder directement à **Vue de voie** (`/lane-view`) ou **État de santé** (`/health`).
2. Vérifiez la position de chaque marqueur. La carte ajuste automatiquement son zoom aux limites des marqueurs de voie actifs.
3. Utilisez les couches pour comparer le plan à OSM ou Esri.
4. Vérifiez que les nouvelles occupations arrivent et que heures, gamma, neutrons et état sont plausibles.
5. La table d'alarmes contient les occupations en alarme non encore adjugées. Deux catégories d'adjudication automatique sont masquées de la file active du tableau de bord et des notifications navigateur :
   - **Alarme gamma d'occupation prolongée (`Code 9998`)** : Lorsqu'un véhicule occupe une voie pendant au moins son `extendedOccupancyThresholdMinutes` (`1`–`1440` min, défaut `1` min), OSCAR publie `Fault - Extended Occupancy` sur `occupancyStatus`. Si cette occupation prolongée se termine par une **alarme gamma seule** (`gammaAlarm = true`, `neutronAlarm = false`), OSCAR la masque de la file active du tableau de bord et l'adjuge automatiquement comme **Alarme gamma d'occupation prolongée** (code `9998`, `username = "AUTO"`). Toute occupation prolongée comportant une alarme neutron n'est jamais adjugée automatiquement et reste dans la file active.
   - **Sans menace EML (`Code 9999`)** : Sur les voies Rapiscan VM250 avec **Analyse EML** activée et un module EML actif, les alarmes classées sans menace (`RELEASE`) par EML sont masquées du tableau de bord et des notifications navigateur et adjugées automatiquement comme **Sans menace EML** (code `9999`) avec métadonnées EML consultables. Les alarmes `INVESTIGATE` apparaissent normalement dans la file.
   - **Aperçu et suivi lu/non lu** : Sélectionnez une ligne une fois pour ouvrir l'aperçu et une seconde fois pour le fermer ; l'état colore Gamma, Neutron ou Gamma et Neutron. Les alarmes non lues s'affichent en gras avec un point indicateur et l'état lu est partagé par voie entre postes (sans modifier **Événements**). Utilisez **Non lues uniquement** ou les préréglages rapides (`15m`, `1h`, `24h`, `15j` par défaut) pour filtrer la file.
   - **Acquittement et alerte sonore** : Ouvrir l'aperçu ou les détails, adjuger ou cliquer sur **Acquitter la sélection** / **Tout acquitter** (dans la limite de la Vue opérationnelle, de la fenêtre et des filtres actifs) marque les alarmes comme lues. Dans **Paramètres** (**icône d'engrenage**), les opérateurs peuvent activer **Bandeau d'alarmes non lues** (décompte complet sur l'ensemble des pages) et **Audio d'alarme continu** (coupé dès l'acquittement).
   - **Bandeau global d'alarme active** : Dès qu'une voie du périmètre termine une alarme Gamma ou Neutrons non déclassée par EML (`Code 9999`) ni par occupation prolongée (`Code 9998`), un bandeau temporaire très visible s'affiche sur toutes les pages d'OSCAR Viewer (et déclenche l'alerte sonore des voies fixes). Les alarmes simultanées apparaissent sous forme de pastilles cliquables `<Voie> · <Type>` triées Neutrons en premier : cliquer ouvre directement `/event-details` et retire cette pastille, le survol ou le focus met en pause le délai de 30 secondes, tout excédent au-delà de cinq pastilles renvoie vers `/event-log`, et les opérateurs peuvent fermer une pastille, tout fermer ou désactiver **Bannière d'alarme** dans **Paramètres** (**icône d'engrenage**) à côté des notifications et du volume d'alarme.
6. Vérifiez les onglets CPS/NSIGMA, la bande interactive de 5 images JPEG retenues (`FIRST`, `QUARTER`, `MIDDLE`, `THREE_QUARTERS`, `LAST`) et chaque vidéo; les flèches changent de média.
7. Agrandissez ou double-cliquez la ligne pour ouvrir **Détails de l'événement**.

<details class="oscar-video-guide">
  <summary>Guide vidéo (#09, 12.9s) : Surveiller le tableau de bord 50 voies en direct et inspecter les alarmes</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/09-dashboard-monitoring-and-quick-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.2 Adjudication rapide depuis le tableau de bord

![Adjudication dans le tableau de bord](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/26-dashboard-adjudication.png)

Utilisez-la lorsque graphiques et vidéo suffisent, sans preuve ni WebID:

1. Saisissez l'**ID véhicule** s'il est connu (sur les voies où l'**OCR conteneur / plaque** est activé, OSCAR préremplit automatiquement les codes ISO 6346 valides ou les plaques de confiance `>= 85%` sauf modification par l'opérateur, et propose des puces de suggestion cliquables).
2. Choisissez un code **Adjuger** dans la liste groupée de 8.5.
3. Réglez **Inspection secondaire** sur **Aucune**, **Demandée** ou **Terminée**.
4. Ajoutez des **Notes** justifiant la décision.
5. Sélectionnez **Envoyer**. Le succès identifie l'occupation et retire l'alarme de la file. **Réinitialiser** efface le formulaire local sans envoi.

L'envoi ajoute un enregistrement sans modifier l'observation d'origine. Pour preuves, isotopes, QR, WebID ou historique, ouvrez les Détails.

### 8.3 Page Événements

![Liste des événements](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/27-event-list.png)

**Événements** (`/event-log`, repéré par l’**icône de triangle d’avertissement (`!`)** dans la navigation) est l'historique de tous les nœuds locaux et fédérés configurés, pas seulement des alarmes en attente. Il affiche voie/nœud, ID d'occupation, début/fin, maxima gamma/neutron, état et présence d'une adjudication. Les filtres, décomptes, pages et la sélection groupée s'appliquent à l'ensemble complet des résultats correspondants côté serveur, pas seulement à la page visible.

- Utilisez la barre de recherche **ID de véhicule** (`Est égal à`, `Contient` ou `Commence par`) pour rechercher des codes de conteneur ISO 6346 et plaques normalisés dans les adjudications et lectures OCR sur les nœuds locaux et fédérés (insensible à la casse, aux espaces et aux tirets), puis cliquez sur **Comparer les passages (`N`)** pour ouvrir la **Comparaison des passages du véhicule** avec adjudication liée et export `VEHICLE_INCIDENT`.
- Dépliez **Co-occurrence des catégories d'alarme (UpSet)** pour explorer et filtrer les occupations par catégorie ou combinaison exacte sur la fenêtre active. Les catégories peuplées (`Unknown`, `SNM`, `NORM`, `Medical`, `Industrial`, `Gamma`, `Neutron`) s'affichent en premier ; cliquez sur une catégorie ou une barre pour filtrer. Les intersections `SNM` rares sont regroupées dans une colonne cramoisie **`Autre SNM`** cliquable afin d'égaler exactement le total `SNM` à gauche.
- Utilisez **Rechercher un événement par UUID** pour coller l'identifiant durable affiché dans les Détails de l'événement, un PDF ou un transfert d'alarme. OSCAR recherche exactement cette observation et ouvre l'événement sans reconstruire une suite de filtres. Il s'agit de l'ID public codé de l'observation OSCAR ; il est présenté comme UUID de l'événement aux opérateurs mais n'est pas tenu d'utiliser la ponctuation RFC-4122.
- **Colonnes** masque/affiche les champs, **Filtres** ouvre les filtres serveur, **Requêtes enregistrées** met en favori les recherches réutilisables, **Réinitialiser la requête** efface la requête active et **Densité** règle l'espacement.
- Créez des groupes avec **Toutes les conditions (ET)** ou **Une condition au choix (OU)** et imbriquez-les si les deux logiques sont nécessaires. Jusqu'à 20 règles et trois niveaux de groupes sont admis. Les conditions de nœud et de voie choisissent les flux ; celles d'ID d'occupation, d'heure, de maxima gamma/neutron, d'état, d'adjudication et de code d'adjudication sont envoyées au serveur pour chaque voie concernée. L'application revient à la première page.
- Utilisez les opérateurs proposés pour chaque champ. Les heures acceptent avant, après et entre ; les nombres, des limites inclusives, entre et l'égalité ; l'état, Aucun, Gamma, Neutron ou Gamma et Neutron ; l'adjudication, Oui, Non, **Sans menace EML** (pour interroger les alarmes adjugées automatiquement par EML) et vide/non vide ; et **Code d'adjudication** prend en charge est égal à, est différent de, fait partie de, est vide et n'est pas vide pour les codes intégrés `1–11`, **Code 9998 : Alarme gamma d'occupation prolongée**, **Code 9999 : EML sans menace** et les **Codes de disposition personnalisés** configurés.
- Cochez séparément des alarmes non adjugées ou choisissez **Sélectionner toutes les alarmes filtrées** pour figer l'ensemble admissible au moment du chargement, y compris les autres pages. Vous pouvez ensuite décocher des lignes. L'adjudication groupée applique à la sélection un code, un état d'inspection secondaire, un ID véhicule facultatif et des notes, avec au plus six événements traités simultanément. Elle ne joint ni preuves ni choix d'isotopes ; utilisez les Détails de l'événement lorsque ceux-ci sont nécessaires.
- Vérifiez le nombre et l'avertissement avant l'envoi. Les succès quittent la file d'alarmes ou apparaissent adjugés. Les échecs restent visibles et sélectionnés ; **Réessayer les échecs** ne relance qu'eux. Si OSCAR ne peut pas énumérer tout le résultat filtré, il ne sélectionne rien plutôt que d'adjuger silencieusement un sous-ensemble.
- **Garde-fous d'adjudication groupée et provenance multi-acteurs :** Chaque décision consigne le mode d'envoi (`EVENT_DETAILS`, `QUICK_VIEW` ou `BULK_UI`), l'identifiant et la taille du lot ainsi que le temps d'examen sans modifier le schéma de détection. OSCAR sépare le tri initial des ré-adjudications ou revues de superviseurs ultérieures, et signale les taux groupés élevés, rafales rapides ou acquittements groupés de neutrons dans l'Évaluation des opérateurs.
- Résultats du plus récent, par pages de 15. Sélection = aperçu; double-clic ou **Détails** = page complète.
- Un nœud fédéré indisponible peut rendre lignes/comptes incomplets; vérifiez la connexion avant d'interpréter zéro.

![Graphique UpSet avec filtres par catégorie principale et colonne Autre SNM](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/40-upset-category-filters-and-other-snm.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#12, 27.0s) : Filtrer le journal des événements par catégories UpSet, véhicule, code d’adjudication et UUID</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/12-event-log-filtering-and-adjudication-codes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/12-event-log-filtering-and-adjudication-codes.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/12-event-log-filtering-and-adjudication-codes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/12-event-log-filtering-and-adjudication-codes.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/12-event-log-filtering-and-adjudication-codes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.4 Détails de l'événement

![Résumé, graphiques et vidéo de l'événement](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/28-event-details-summary.png)

La page peut contenir :

- UUID de l'événement, voie, occupation, heures, alarme, vitesse et autres champs ;
- graphiques gamma, seuil, neutrons et RS-350 pris en charge, y compris **Afficher les détecteurs individuels** (combinant les détecteurs gamma `G1`–`G4+` sur un graphique et les détecteurs neutrons `N1`–`N4+` sur un second, avec un commutateur **Graphiques séparés (Accessibilité)** pour le daltonisme) ;
- la bande de 5 images JPEG retenues (`FIRST`, `QUARTER`, `MIDDLE`, `THREE_QUARTERS`, `LAST`) et la vidéo enregistrée pendant l'événement ;
- les messages de **Sortie de fichier quotidien** (servis sans rupture depuis le journal actif du jour et les CSV publiés, y compris à cheval sur minuit), les métadonnées d'**Analyse automatisée EML**, les résultats WebID et l'historique complet des **Adjudications consignées** (en ajout seul) ;
- preuves téléversées ou lues par QR ;
- analyse Web ID et choix d'isotopes facultatifs ;
- ID véhicule, notes, inspection secondaire et code ; et
- **Exporter en PDF**.

Utilisez **Copier l'UUID** pour permettre à un autre opérateur de rechercher le même événement. **Copier le lien direct** crée une URL qualifiée par le nœud qui ouvre l'événement sans répéter les filtres et conserve la vue opérationnelle active. Le lien fonctionne seulement tant que l'observation est conservée, que le nœud reste joignable et que la vue actuelle autorise cette voie. OSCAR rejette les identifiants d'un autre flux ou d'une voie hors périmètre.

**Retour** (ou **Retour aux événements filtrés** / **Tous les événements** depuis une recherche filtrée) revient à la liste sans reconstruire la requête. **CPS/NSIGMA** choisit la présentation gamma prise en charge; les flèches parcourent les vidéos. **Exporter en PDF** ouvre l'impression navigateur de la page rendue et inclut l'UUID visible. Pour un événement en direct qui vient d'arriver, les exports PDF et QR restent indisponibles pendant qu'OSCAR résout l'UUID enregistré ; si la résolution automatique échoue, sélectionnez **Réessayer** ou rouvrez l'événement depuis **Événements**. Cela diffère des rapports serveur de la section 10.

Les données disponibles dépendent du détecteur, de la caméra, de la conservation, de l'ancienneté, des droits et de WebID. Un panneau vide ne prouve pas l'absence de données: vérifiez voie, flux, caméra et conservation.

<details class="oscar-video-guide">
  <summary>Guide vidéo (#13, 40.5s) : Examiner les 5 images conservées, le fichier quotidien et adjuger</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/13-event-details-adjudication-and-daily-file.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/13-event-details-adjudication-and-daily-file.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/13-event-details-adjudication-and-daily-file.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/13-event-details-adjudication-and-daily-file.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/13-event-details-adjudication-and-daily-file.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.5 Adjudication complète et preuves

![Preuves et adjudication complète](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/29-event-details-adjudication.png)

- **Résultats d'analyse WebID** affiche heure, nom/type d'isotope, confiance, taux, texte/nombre d'isotopes, avertissements, khi carré, DRF, erreur et dose estimée ; **Lire plus** développe le texte.
- **Adjudications consignées** affiche occupation, heure, utilisateur, code, commentaire, isotopes, chemins, inspection secondaire et ID véhicule. Un nouvel envoi ajoute une ligne sans réécrire les anciennes.
- **Collecte de preuves** et le formulaire créent la nouvelle décision.

#### Preuves

1. **Téléverser des fichiers** ajoute un ou plusieurs fichiers. Aucun filtre de type navigateur : respectez la politique du site.
2. Pour analyser un spectre, activez **WebID**, choisissez une DRF fournie par Sandia Full Spectrum, **Premier plan** ou **Arrière-plan**, puis éventuellement **Synthétiser l'arrière-plan** pour un premier plan. Une paire premier/arrière-plan est envoyée ensemble.
3. **Scanner QR** utilise la caméra pour un texte spectroscopique. Autorisez-la, scannez/révisez/supprimez les codes, réglez WebID/DRF/type, puis **Terminé**. Les captures deviennent des preuves texte.
4. **Téléverser vers WebID** traite les preuves WebID non encore envoyées (`.n42`, `.spe`, `.spc` ou `.xml`) et reste désactivé sans élément éligible. L'accès au bucket est requis ; si Sandia Full Spectrum est hors ligne ou isolé, OSCAR bascule automatiquement sur l'identification locale des nucléides par photopics.
5. Dans **Preuve WebID**, sélectionnez des résultats puis **Utiliser le résultat sélectionné** pour appliquer leurs isotopes. L'opérateur reste responsable.

Supprimer avant envoi retire seulement l'élément en attente. Après téléversement, suivez le chemin consigné et la politique de conservation ; le retrait du formulaire ne garantit pas la suppression serveur.

#### Formulaire

1. Saisissez l'ID véhicule si connu et exactement un code.
2. Choisissez zéro ou plusieurs isotopes. **Inconnu** exclut les isotopes nommés : Neptunium, Plutonium, Uranium-233/235/238, Américium, Baryum, Bismuth, Californium, Césium-134/137, Cobalt-57/60, Europium-152, Iridium, Manganèse, Sélénium, Sodium, Strontium, Fluor, Gallium, Iode-123/131, Indium, Palladium, Technétium, Xénon, Potassium, Radium et Thorium.
3. Ajoutez les notes et choisissez inspection **Aucune**, **Demandée** ou **Terminée** (présélectionnée automatiquement sur **Terminée** lorsqu'un fichier spectroscopique `.n42`/`.spe`/`.spc`/`.xml` ou une capture QR est joint, sauf modification manuelle, et comptabilisée comme inspection secondaire spectroscopique).
4. Sélectionnez **Envoyer**, relisez la confirmation complète puis **Confirmer et envoyer**. Vérifiez le succès et la nouvelle ligne. En cas d'échec, conservez le formulaire et corrigez nœud/flux de commande/téléversement avant de réessayer.

**Recherche par ID de véhicule, comparaison multi-passages et adjudication liée :** Lorsqu'un véhicule repasse dans un portique primaire ou est dirigé vers une voie spectroscopique secondaire RS-350 — sur le même nœud ou entre nœuds fédérés —, utilisez la **Comparaison des passages du véhicule**. Ouvrez-la depuis la barre **ID de véhicule** dans **Événements** (insensible à la casse, aux espaces et aux tirets sur les adjudications et lectures OCR) ou depuis la bannière **Passages associés du véhicule** dans **Détails de l'événement** :

- **Graphique UpSet multi-passages :** Synthétise les intersections d'alarmes et catégories de sources sur tous les passages en alarme ; cliquez sur un sous-ensemble pour filtrer la liste.
- **Comparaison chronologique :** Aligne les écarts temporels, pics gamma/neutrons, résultats EML et RS-350/WebID, images clés et vignettes OCR, ainsi que les profils radiologiques superposés à la demande.
- **Adjudication liée et rapport d'incident :** Adjugez plusieurs alarmes ouvertes simultanément (avec application en 1 clic des isotopes confirmés par spectroscopie) et exportez le **Rapport d'incident véhicule (`VEHICLE_INCIDENT`)**.

![Comparaison multi-passages du véhicule, profils radiologiques superposés et adjudication liée](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/35-vehicle-pass-comparison.png)

#### Codes d'adjudication

| Groupe | Codes |
| --- | --- |
| Alarme réelle | 1 Contrebande trouvée ; 2 Autre |
| Alarme innocente | 3 Isotope médical ; 4 NORM ; 5 Expédition déclarée de matière radioactive |
| Fausse alarme | 6 Inspection physique négative ; 7 RIID/ASP indique uniquement le fond ; 8 Autre |
| Test/Maintenance | 9 Activité autorisée de test, maintenance ou formation |
| Sabotage/Défaut | 10 Activité non autorisée |
| Autre | 11 Autre |
| Automatisé | 9998 Alarme gamma d'occupation prolongée (généré par le système lorsqu'une occupation atteint ou dépasse le seuil d'occupation prolongée de la voie et se termine par une alarme gamma seule sans alarme neutron) ; 9999 Sans menace EML (généré par le système lorsqu'EML classe une alarme sans menace ; inclut probabilités, modèle/collimation et détail des sources dans **Détails de l'événement**) |

Choisissez selon la procédure du site, jamais par commodité.

### 8.6 Transférer une alarme par code QR dans un environnement isolé

OSCAR peut placer un résumé compact d'alarme dans un seul QR sans service Internet. L'export contient le nœud et la voie d'origine, l'UUID de l'événement et l'ID d'occupation lisible, les heures, l'état et les maxima, les métadonnées compactes d'adjudication présentes, ainsi que les courbes gamma, neutron et seuil sous-échantillonnées. Il **n'inclut pas** la vidéo, les fichiers de preuve, les spectres ni tous les échantillons d'origine. Les nouveaux exports exigent un UUID résolu ; les anciens paquets version 1 qui n'en contiennent pas restent lisibles et sont signalés comme tels.

Pour exporter :

1. Ouvrez l'aperçu de l'alarme sur le tableau de bord ou **Détails de l'événement**, puis sélectionnez **Exporter l'alarme en QR**.
2. Attendez la lecture des observations de l'intervalle. La boîte indique le nombre de points gamma/neutron exportés et d'origine.
3. Faites scanner le code, utilisez **Télécharger l'image QR** pour un PNG, **Télécharger le fichier d'alarme** pour un `.oscar-alarm.json`, ou **Partager l'alarme**. Si le navigateur ne partage pas les fichiers, OSCAR le télécharge.

L'échantillonnage conserve les deux extrémités, minima/maxima globaux, points gamma de part et d'autre des franchissements de seuil et minima/maxima locaux. Les valeurs sont arrondies à trois décimales. Le paquet conserve l'empreinte SHA-256 des séries complètes pour une comparaison ultérieure avec la source, mais les échantillons omis ne sont pas reconstructibles depuis le QR.

Pour recevoir :

1. Ouvrez **Transfert d'alarme** (`/alarm-transfer`, repéré par l’**icône de lecteur QR**) dans la navigation du Viewer.
2. Utilisez **Démarrer le scan caméra**, **Scanner une image QR**, **Importer le fichier d'alarme**, ou collez le texte `OSCAR-ALARM:1:`. La caméra exige une autorisation et un contexte HTTPS sécurisé; l'image ou le fichier reste utilisable lorsque la caméra est interdite.
3. OSCAR décompresse, applique les limites de taille et de données, vérifie l'empreinte SHA-256 de transfert et redessine les courbes sous-échantillonnées.
4. Confirmez nœud, voie, UUID de l'événement, occupation, heures, état et courbes, puis téléchargez ou partagez le fichier reçu uniquement si vous y êtes autorisé. L'UUID ne retrouve l'original que sur un système OSCAR qui conserve encore cette observation et en autorise l'accès ; l'import du paquet ne crée pas un nouvel événement serveur.

> **Limite de sécurité.** Le paquet est comprimé et son intégrité est vérifiée, mais il n'est ni chiffré ni signé numériquement. L'empreinte détecte une corruption; elle n'identifie pas l'expéditeur, car une personne modifiant le contenu peut la recalculer. Considérez-le comme un aperçu portable, confirmez indépendamment sa source avant tout usage opérationnel et utilisez uniquement les supports et appareils autorisés.

<details class="oscar-video-guide">
  <summary>Guide vidéo (#14, 25.2s) : Exporter un QR d’alarme signé et le vérifier hors ligne</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/14-airgapped-alarm-qr-transfer.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/14-airgapped-alarm-qr-transfer.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/14-airgapped-alarm-qr-transfer.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/14-airgapped-alarm-qr-transfer.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/14-airgapped-alarm-qr-transfer.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.7 Surveiller l'État de santé

Ouvrez **État de santé** (`/health`) avec l’**icône de moniteur de pouls cardiaque** dans la navigation (ou utilisez **Mettre l’icône en évidence** depuis **Parcours guidé** ou **Aide (`?`)** pour la cibler à l’écran). La page affiche une ligne pour chaque voie visible dans la portée actuelle ; `/health?view=<clé>` la limite à la vue opérationnelle affectée, et les voies équipées de WebRelay affichent également l’action **Feux et son** (**icône de mégaphone**).

- **Connexions** indique le RPM et chaque caméra configurée comme **En ligne**, **Hors ligne** ou **En attente**. En attente signifie qu'aucune valeur de connexion exploitable n'est encore arrivée et n'est pas considérée comme saine.
- **État des défauts** affiche gamma élevé, gamma faible, neutron élevé, sabotage et occupation prolongée comme **Défaut**, **Normal** ou **Inconnu**. Une télémétrie absente ou en échec reste à l'état **Inconnu** ; elle n'est jamais considérée saine ni affichée comme normale.
- **Occupation actuelle** utilise le flux canonique `occupancyStatus` du Système de voie pour afficher une durée stable avec les RPM Rapiscan, Aspect et RS350.
- **Dernière mise à jour** utilise l'heure locale du navigateur pour la dernière mise à jour de connexion ou de défaut.
- **Bannière d'expiration du certificat TLS de la passerelle** s'affiche automatiquement en haut de `/health` (via `GET /sensorhub/oscar/diagnostics/tls-status`) uniquement lorsque le certificat HTTPS expire dans `30 jours` ou moins (avertissement), `7 jours` ou moins (critique) ou est expiré, invitant les administrateurs à le renouveler via `sudo bash oscar.sh refresh-tls` (Ubuntu) ou `.\oscar.bat refresh-tls` (Windows 11).

Chaque voie configure un **Seuil d'occupation prolongée (min)** côté serveur (`extendedOccupancyThresholdMinutes`, de `1` à `1440` minutes, défaut `1` minute) dans Admin Console (`/admin/`) (**Lane Sensor System > General > Extended Occupancy Threshold (min)**). Lorsqu'un véhicule occupe une voie pendant au moins ce seuil, la voie publie `Fault - Extended Occupancy` sur `occupancyStatus`, active l'indicateur **Occupation prolongée** et incrémente le compteur de défauts `Ext-Occ` dans les Statistiques nationales et les Rapports de voie jusqu'à la libération de la voie. Si cette occupation prolongée se termine par une **alarme gamma seule** (`gammaAlarm = true`, `neutronAlarm = false`), OSCAR la masque de la file active du tableau de bord et l'adjuge automatiquement comme **Code 9998 : Alarme gamma d'occupation prolongée** (`username = "AUTO"`), tandis que toute occupation prolongée comportant une alarme neutron reste active pour adjudication par l'opérateur. Sur `/health`, vous pouvez également saisir de 1 à 1440 minutes dans **Seuil d'occupation prolongée** pour réévaluer l'affichage dans ce navigateur sans modifier les observations, adjudications ni rapports du serveur.

Les messages de sabotage Rapiscan signalent des transitions, et non un instantané répété périodiquement. Le [guide de maintenance Rapiscan du DOE/PNNL](https://d5.pnnl.gov/sites/default/files/2023-02/RPM_Maint_Guide_Drawings.pdf) précise que le RPM envoie `TT` une fois à l'entrée en sabotage et `TC` une fois au retour à la normale. Selon la politique OSCAR, chaque nouvelle connexion Rapiscan publie une valeur initiale **Normal** avant de traiter les messages de l'appareil. Un `TT` ultérieur la remplace immédiatement par **Défaut** et un `TC` ultérieur rétablit **Normal**. Un flux de sabotage absent ou illisible reste **Inconnu**.

Après la mise à niveau, confirmez que chaque Système de voie publie `occupancyStatus` et que chaque RPM et caméra FFmpeg publie son état de connexion. Arrêtez puis redémarrez une caméra de test autorisée et vérifiez Hors ligne puis En ligne. Confirmez qu'une télémétrie de défaut indisponible reste à l'état Inconnu ; testez gamma, neutron, sabotage et occupation longue uniquement selon les procédures matérielles approuvées du site.

<details class="oscar-video-guide">
  <summary>Guide vidéo (#15, 10.2s) : Surveiller l’État de santé RPM/caméras et la Carte du site</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/15-status-of-health-and-site-map.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/15-status-of-health-and-site-map.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/15-status-of-health-and-site-map.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/15-status-of-health-and-site-map.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/15-status-of-health-and-site-map.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

#### Santé prédictive des sous-systèmes (« État de santé à long terme »)

En complément des connexions en direct et défauts actifs, **État de santé** (`/health`) intègre la console **Santé des sous-systèmes** pour détecter les dégradations sur plusieurs jours ou mois touchant les détecteurs de portique, caméras, OCR, unités mobiles, réseau, stockage/thermique hôte, onduleur et contrôleurs. Tous les panneaux et rapports `SUBSYSTEM_HEALTH` lisent exclusivement des fragments mensuels bornés dans `<stateDir>/subsystem-health/` (`0` requête DuckDB sur les requêtes HTTP et `0` index SQL croissant).

- **Cartes KPI des sous-systèmes et onglets de domaine :** Des indicateurs résument les voies saines, en défaut, déconnectées et en attente de télémétrie dans la Vue opérationnelle active. Filtrez la console **Santé des sous-systèmes** sur **Tous**, **Détecteurs et voies**, **Réseau et intégrations** et **Hôte et stockage** (le widget **Maintenance des sous-systèmes** est aussi disponible dans `/dashboards`). Lorsqu'un épisode de pluie bénigne survient dans les `6` dernières heures, un bandeau météo informatif apparaît tout en rappelant que les procédures d'inspection secondaire restent applicables pendant les défauts actifs.
- **Bandeau de remplissage historique des résumés :** Sur les déploiements pluriannuels ou mis à niveau, OSCAR indexe automatiquement jusqu'à `120` mois (`10` ans) d'archives Parquet scellées du plus récent au plus ancien sur un seul thread plafonné (`256 Mo`). Les diagnostics des 90 derniers jours apparaissent en premier pendant que l'historique plus ancien se complète en arrière-plan ; les administrateurs peuvent **Mettre en pause**, **Reprendre**, **Réessayer** ou **Reconstruire les résumés historiques** sans perturber l'exploitation.
- **Matrice de santé de la flotte (50 voies) :** Carte thermique quotidienne sur `30` ou `90` jours pour chaque voie du périmètre, combinant couleurs et symboles accessibles (`·` OK, `i` Avis, `!` Maintenance, `×` Critique, `–` Hors ligne) afin de repérer immédiatement les voies dégradées sur 50 voies.
- **Diagnostics en langage clair en 4 langues :** Chaque avis de maintenance intégré affiche un titre traduit, la télémétrie observée, l'impact opérateur, les causes possibles et les vérifications recommandées dans la langue choisie (`en`, `es`, `fr`, `el`). Le code technique (`DIAG-*`) figure dans une pastille discrète en pied de carte pour l'assistance technique.
- **Indicateurs de maintenance actifs et provenance (`Diagnosed by:`) :** Chaque carte affiche la gravité (`ADVISORY`, `MAINTENANCE` ou `CRITICAL`), la voie ou l'hôte ciblé, la famille d'équipement, le conseiller de couche 2 et la provenance de règle (`Diagnosed by:` / `ruleId@version`, par ex. `oscar.builtin.gamma.baseline-drift@4.1.0`). Elle inclut une courbe comparative sur 72 heures face à la médiane du site et des liens directs (**Voir les tendances de la voie** et **Ouvrir le journal des événements** pour les voies fixes ; hôte, réseau et mobiles restent sur `/health`). Les coupures réseau simultanées se regroupent dans **Pannes réseau corrélées**.
- **Tri groupé par sélection multiple :** Cochez des lignes individuelles ou la case **Tout sélectionner** d'un groupe (jusqu'à `100` avis à la fois) pour ouvrir la barre d'actions groupées fixe. Appliquez **Différer en maintenance**, **Reporter** (`24h`, `7j`, `30j`), **Ignorer au niveau actuel**, **Résoudre** ou **Rouvrir** en un seul lot avec une note partagée et des marqueurs d'intervention facultatifs par cible.
- **Actions individuelles et réarmement intelligent :** Cliquez sur **Acquitter / Résoudre** sur une carte pour appliquer les mêmes états et consigner un marqueur d'intervention (`Étalonnage`, `Remplacement matériel`, `Nettoyage et alignement`, `Correction réseau`, `Mise à jour micrologiciel`, `Autre`). **Différer en maintenance** masque indéfiniment l'avis du Tableau de bord principal tout en le gardant visible sur `/health` jusqu'à sa réparation (`RESOLVED`). **Marquer comme résolu** fixe une coupure de télémétrie post-résolution afin que l'historique antérieur ne réactive pas l'alerte, tandis que toute nouvelle récurrence la réarme en `ACTIVE`. Activez **Inclure reportés / ignorés / résolus** pour consulter l'historique (`RESOLVED` reste visible `90` jours) ; les avis différés, reportés et ignorés se réarment dès que la gravité augmente ou que le taux double (`>= 2.0x`).
- **Tiroir de tendances de voie (`Ligne de base et diagnostics long terme` sur `/lane-view`) :** Cliquez sur **Voir les tendances de la voie** pour ouvrir l'analyse `7j / 30j / 90j` comprenant trois graphiques synchronisés — ligne de base gamma face à l'enveloppe interquartile du site (`p25–p75`) avec marqueurs Avant/Après intervention, carte thermique horaire diurne sur 24 heures et code-barres de rafales d'événements — plus le bouton **Consigner une maintenance**. Sous les tendances à court terme, le panneau **Analyse saisonnière et interannuelle** trace jusqu'à `120` mois (`10` ans) de lignes de base mensuelles propres pré-aube (`02:00–05:00` local) face aux heures chaudes (`12:00–16:00` local), les ratios de Fano stationnaires à 1 Hz intra-horaires et les comparaisons interannuelles du même mois calendaire alimentant la règle n° 20 (`DIAG-GAMMA-SEASONAL`).
- **Panneaux Unités mobiles et Santé hôte :** **Unités spectroscopiques mobiles** suit la perte d'autonomie batterie, la stabilisation/dérive `K-40`, la résolution FWHM, le décalage RTC et la perte GPS des unités `RS-350` et `Kromek D5` (sans lien vers les vues de voies fixes). **Santé matériel et stockage de l'hôte** lit `/run/oscar-host-health/status.json` — publié par l'agent en lecture seule (`sudo bash oscar.sh host-health install|snapshot|status` sous Linux ; `.\oscar.bat host-health install|snapshot|status` sous Windows 11) — affichant l'usure SMART NVMe/USB, la prévision disque avant `85%`, le bridage thermique CPU, le débit/les erreurs NIC, le décalage NTP, l'âge de la sauvegarde vérifiée et l'expiration du certificat TLS.
- **Règles d'évaluation, conseillers et Éditeur visuel des 20 règles (Domaine d'extension n° 8) :** Dépliez **Règles d'évaluation et conseillers** en bas de `/health` pour consulter toutes les règles de couche 1 enregistrées (`Intégrée` ou `Module`), leur priorité, leur état actif et leurs plages de paramètres ainsi que les conseillers de couche 2. Les administrateurs peuvent activer/désactiver les règles et régler visuellement les 20 seuils intégrés dans l'**Éditeur visuel des seuils des 20 règles**, ou remplacer à chaud des packs `.json` (`org.oscar.diagnostics-pack` v1), plugins SPI `.jar` ou bundles hybrides `.zip` dans **Extensions d'exécution** (`/extensions?tab=diagnostics`, **icône de pièce de puzzle**) **-> Maintenance prédictive**. Chaque téléversement applique une validation stricte sans coupure, persiste dans `/var/lib/oscar/extensions/diagnostics/` et offre **Réinitialiser par défaut** en un clic.
- **Vérification automatique avant/après maintenance :** Chaque marqueur d'intervention consigné compare automatiquement les `7` jours précédents aux `7` jours suivants sur les voies, unités mobiles, l'hôte et le réseau. OSCAR affiche des pastilles de résultat vérifié (`VERIFIED_IMPROVED`, `UNCHANGED_ESCALATE`, `WORSENED_ESCALATE`, `PENDING_POST_WINDOW` ou `INSUFFICIENT_DATA`) et des conseils d'escalade sur `/health` et dans les rapports `SUBSYSTEM_HEALTH`.
- **Analytique opérationnelle pluriannuelle instantanée :** Adossé aux synthèses mensuelles clôturées en cache (`0` croissance d'index SQL, `0` session DuckDB), `GET /sensorhub/oscar/diagnostics/operational-analytics` fournit le trafic pluriannuel, la décomposition exclusive des alarmes, des SLA de disponibilité RPM et caméras à 3 décimales (`99.x%`), une carte thermique de postes `24×7` et la conformité vitesse `> 8 kph` (hors artefacts `> 100 kph`). Exportez classeurs et PDF complets avec le rapport en flux `OPERATIONAL_ANALYTICS` (section 10).
- **Évaluation et supervision des opérateurs :** Des synthèses mensuelles compactes par opérateur (`0` session DuckDB) alimentent les Panneaux de supervision local et de Vue nationale présentant la latence de tri initial, la répartition des décisions, les garde-fous d'adjudication groupée, la distinction entre tri initial et ré-adjudication/revue de superviseur et les indicateurs d'attention, avec rapports `OPERATOR_ASSESSMENT` en 4 formats.
- **Rapports `SUBSYSTEM_HEALTH`, Export fiabilité de flotte et Étalonnage multi-sites :** Générez des rapports officiels **Santé des sous-systèmes et historique de maintenance (`SUBSYSTEM_HEALTH`)** (`PDF`, `CSV`, `JSON`, `Excel (.xlsx)`) dans le **Générateur de rapports (`/report`)** (section 10). Les administrateurs peuvent aussi ouvrir **Export fiabilité de flotte** depuis `/health` ou `/report` pour télécharger un fichier JSON volontaire dé-identifié (`30`, `90` ou `365` jours) après contrôle de la porte de confidentialité et de l'aperçu JSON en lecture seule. Pour comparer modèles d'équipements et micrologiciels mobiles hors ligne entre plusieurs sites, agrégez jusqu'à `50` exports volontaires via `POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate` (soumis à la porte de confidentialité obligatoire sans fuite de PII, IP, GPS, média ou texte libre) et consultez les tendances normalisées dans `/national-summary`.
- **Transfert de maintenance (NMT / QR hors ligne et Reçus d'intervention en boucle fermée) :** Exportez des paquets de transfert de maintenance signés en Ed25519 (`org.oscar.maintenance-handoff` v1) au format JSON, CSV protégé contre l'injection de formules ou QR alphanumérique multitrame (`OSCAR-MH:1:`) via `/sensorhub/oscar/diagnostics/handoff/package`, ainsi que la clé publique vérifiable du site (`/handoff/public-key`, JSON ou PEM), vers des outils externes de suivi tels que NMT. Après l'intervention terrain, les opérateurs ou administrateurs peuvent prévisualiser (`dryRun`) et importer de manière idempotente des Reçus d'intervention (`org.oscar.service-receipt` v1 JSON ou QR `OSCAR-SR:1:`) via `/handoff/import-receipt` pour consigner les marqueurs d'intervention et résoudre ou différer les indicateurs correspondants sans doublon.

##### Indicateurs de maintenance intégrés (les 20 règles)

OSCAR normalise chaque voie par rapport à la médiane horaire du site dès que `4` portiques ou plus publient des données gamma (`SELF_BASELINE` sur les petits sites) et exclut automatiquement les épisodes de pluie des alertes matérielles gamma ainsi que les coupures secteur de site des alertes de sabotage individuelles :

| Code DTC et gravité | Ce qu'il détecte (langage clair) | Seuils et fenêtres par défaut clés |
| --- | --- | --- |
| `DIAG-WEATHER-RAINFALL` (`ADVISORY`) | Hausse gamma simultanée sur tous les canaux due au lessivage du radon (`Rn-222 -> Pb-214`) avec neutrons stables et retour en quelques heures ; supprime les fausses alertes gamma sous la pluie. | Gamma `>= 1,15x` médiane préalable `6h` ; neutrons dans `10%` ; retour `<= 8h` (fenêtre `24h`). |
| `DIAG-GAMMA-DIURNAL` (`MAINTENANCE`) | Oscillation diurne thermique/PMT répétée sur 24 h lors des journées sans pluie au-delà du seuil ou `>= 3x` la médiane des pairs. | Amplitude pic-moyenne `> 20%` ; `>= 3` jours consécutifs ou `>= 5` jours sur `7j`. |
| `DIAG-GAMMA-DRIFT` (`ADVISORY` / `MAINTENANCE`) | Dérive de ligne de base gamma hors pluie sur deux horizons : décalage soutenu sur 14 jours (supprimé face aux pairs en cas de variation globale, corrélé au sabotage `6h` avant) ou rampe lente de vieillissement PMT/HT sur 45–180 jours par quartiles. | Décalage `14j` `>= 15%` (`25%` Maintenance) ; rampe `45–180j` `>= 8%` (`15%` Maintenance), `>= 45` jours sains. |
| `DIAG-GAMMA-ALIGNMENT` (`MAINTENANCE`) | Divergence durable d'un canal gamma (`g1..g4`) face à ses 3 voisins ou déséquilibre entre pilier Maître (`g1+g2`) et Esclave (`g3+g4`) hors pluie. | Divergence `> 20%` soutenue `>= 12h` sur `24h`. |
| `DIAG-GAMMA-HV-SHORT` (`MAINTENANCE` / `CRITICAL`) | Variations bidirectionnelles HT calibrées Poisson (`5,5σ`/`4,5σ`) filtrées par le ratio de Fano, excès de Fano, compteur bloqué/mort validé face aux pairs (`Fano < 0,05`) ou défauts répétés Gamma Faible (`GL`). | `highFano > 6,0` (ou `> 3,0` avec variations), `>= 6` heures anormales sur `24h` ; `GL >= 3` (`24h`) ou `>= 5` (`7j`). |
| `DIAG-GAMMA-SUPPRESSION` (`ADVISORY`) | Baisses répétées `>= 10%` du bruit de fond associées à des alarmes gamma sous le seuil nominal, dues à des véhicules stationnés faisant écran. | `>= 3` baisses de fond ET `>= 3` alarmes sous-seuil sur `7j`. |
| `DIAG-GAMMA-HIGH-REPEAT` (`ADVISORY`) | Défauts répétés Gamma Élevé (`GH`) hors pluie à rétablissement rapide, regroupés par poste UTC de 8 heures (ex. scanner rayons X/NII voisin). | `GH >= 3` (`24h`) ou `>= 5` (`7j`) revenant à `+-5%` en `<= 5 min`. |
| `DIAG-NEUTRON-CORONA` (`MAINTENANCE`) | Rafales de pics d'effet couronne HT sur un canal He-3 (plancher `>= 8` coups et `>= 5x` voisins) ou hausse matinale par humidité (`04:00–08:00 UTC`) face à midi. | `>= 5` pics sur `>= 2h` (ou `>= 8` en `1h`) ; ratio matin/midi `>= 1,35x` sur `>= 2j` (`7j`). |
| `DIAG-NEUTRON-DRIFT` (`ADVISORY` / `MAINTENANCE`) | Dérive soutenue du taux neutron sur 14 jours (supprimée face aux pairs sur les sites `>= 4` voies, avec plancher absolu `nps`) ou ratio de Fano neutron anormal prolongé (`> 3,0` ou `< 0,15`). | Écart `>= 25%` (`40%` Maintenance) ET `>= 0,30 nps` ; ou `>= 24` heures à Fano anormal sur `14j`. |
| `DIAG-RF-GAMMA-NEUTRON` (`MAINTENANCE`) | Alarmes simultanées (`<= 5 s`) gamma + neutron concentrées dans le pilier Maître (`(n1+n2) >= 4 * (n3+n4)`), signe de diaphonie RF/relais. | `>= 3` événements simultanés exclusifs au Maître sur `7j`. |
| `DIAG-TAMPER-FLAP` (`ADVISORY`) | Battement rapide d'un contact de sabotage d'armoire sur une voie avec durée active brève ; supprimé automatiquement lors d'une coupure secteur de site. | `>= 5` transitions avec durée médiane `< 30 s` sur `24h`. |
| `DIAG-POWER-LOSS-TAMPER` (`CRITICAL`) | Coupure secteur CA du site (`>= 2` voies en sabotage en `<= 30 s`), épuisement batterie de secours en 5–9 h ou autonomie réduite. | `>= 2` voies simultanées ; survie batterie `< 120 min` (fenêtre `7j`). |
| `DIAG-OCC-SPEED-ANOMALY` (`ADVISORY` / `MAINTENANCE`) | Capteur d'occupation muet (`0` en 48 h face aux pairs), alarme bloquée (`MAINTENANCE`), passages fantômes `< 1 s`, vitesse absente, vitesse modale élevée (`> 100 km/h` exclus) ou taux gamma élevé normalisé NORM. | Alarme bloquée `>= 85%` (`24h`), fantômes `>= 20` (`24h`), sans vitesse `>= 40%` (`7j`), vitesse modale `> 16 km/h`, taux gamma `>= 3%` (`7j`). |
| `DIAG-CAM-OPTICS-OCR` (`MAINTENANCE`) | Déconnexions ou indisponibilité RTSP caméra (filtrant les redémarrages simultanés multi-voies), faible luminance IR nocturne (`>= 80%` sur `>= 2` nuits), chute de confiance OCR P50 ou rafales d'erreurs WebRelay. | `>= 6` coupures ou `>= 900 s` hors ligne (`24h`), ratio OCR `<= 0,75` vs `6j`, erreurs WebRelay `>= 5` (`24h`). |
| `DIAG-MOBILE-STAB-BATT` (`ADVISORY` / `MAINTENANCE`) | Perte d'autonomie des unités mobiles `RS-350`/`Kromek D5`, stabilisation `K-40` lente ou pertes de verrouillage, dérive `K-40`/FWHM, décalage RTC ou perte GPS `>= 50%`. | Autonomie `< 480 min` ou baisse `>= 30%` sur `30j` ; `stabP95 > 300 s` ; `|K-40| >= 2%` ; `|RTC| > 30 s`. |
| `DIAG-NET-CORRELATED-DROP` (`MAINTENANCE` / `CRITICAL`) | Coupures corrélées de `>= 3` voies en `<= 3 s` (`CRITICAL` dès `>= 5` voies ou défaut NIC), baisse de débit ou erreurs matérielles RX/TX NIC (séparées des pertes RX bénignes), décalage NTP, blocages SMB Cargo UFF ou instabilité de tunnel. | Erreurs matérielles NIC `>= 100` (`24h`), `|NTP| > 500 ms`, latence UFF `> 5000 ms`, coupures tunnel `>= 6` (`24h`). |
| `DIAG-HOST-STORAGE-THERMAL` (`MAINTENANCE` / `CRITICAL`) | Usure SMART ou erreurs média SSD NVMe/USB, bridage thermique CPU, saturation ou projection disque à `85%`, sauvegarde obsolète (`> 48h`) ou expiration TLS. | Usure SMART `>= 80%`, disque `>= 85%`, projection `<= 30j`, bridage `>= 3h` (`24h`), TLS `<= 30j`. |
| `DIAG-UPS-POWER-QUALITY` (`MAINTENANCE` / `CRITICAL`) | Défaut `replaceBattery` de l'onduleur (`CRITICAL`), baisses de tension (`< 105 V`), passages répétés sur batterie ou perte d'autonomie sur `30j` (`CRITICAL` à `>= 50%`). | `>= 5` baisses de tension (`30j`), `>= 3` coupures (`7j`) ou `>= 5` (`30j`), baisse d'autonomie `>= 30%` (`30j`). |
| `DIAG-CONFIG-OR-REBOOT` (`ADVISORY` / `MAINTENANCE`) | Réduction du masque de canaux `SG2` (`MAINTENANCE`), modification de paramètres, redémarrages isolés en journée ou décalage d'horloge à minuit ; filtre les bascules coordonnées de `>= 3` voies. | Bascule site `>= 3` voies, décalage horloge `15–120 min`, `>= 3` redémarrages isolés (`7j`) passe en `MAINTENANCE`. |
| `DIAG-GAMMA-SEASONAL` (`ADVISORY` / `MAINTENANCE`) | Stabilité saisonnière et interannuelle (jusqu'à `120` mois) : dérive interannuelle sur créneau calme pré-aube (`02:00–05:00` local), amplitude saisonnière annuelle excessive ou croissante, ou hausse interannuelle du ratio de Fano stationnaire 1 Hz aux heures chaudes (`12:00–16:00` local) avec normalisation par les pairs. | Dérive YoY `>= 10%` (`18%` Maintenance) ; amplitude annuelle `> 25%` (`35%` ou `>= 3x` pairs Maintenance) ou élargissement YoY `>= 8 pp` ; delta Fano pic YoY `>= +0,40` et `>= 1,60` (`>= 9` mois sains / `>= 2` mois YoY appariés). |

Pour les formules complètes, les garde-fous contre les faux positifs, les bornes réglables `[min, max]` et les modèles `ServiceLoader` de couches 1 et 2, consultez le [Guide développeur de santé prédictive des sous-systèmes](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md). OSCAR valide en continu ces règles intégrées en CI via un **Vérificateur Monte Carlo de Poisson de vérité terrain** sur 24 voies simulées et 9 archétypes de pannes (`100%` de rappel des défauts injectés et `0` faux positif sur les voies saines).

![Onglet Problèmes de maintenance dans État de santé affichant les commandes de tri groupé, une carte détaillée de dérive du bruit de fond gamma avec la pastille Amélioration vérifiée et le tableau de vérification avant/après maintenance](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/62-predictive-subsystem-health-issues.png)

![Onglet Matrice de flotte et mobiles affichant la matrice de santé sur 50 voies sur 14 jours](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/63-predictive-subsystem-health-fleet-matrix.png)

![Onglet Hôte, alimentation et règles affichant la télémétrie en lecture seule du matériel et du stockage avec détail ext4 actif et espace récupérable du VHDX WSL 2 sous Windows 11, le bandeau d’orientation de maintenance Windows, l’état du certificat HTTPS et la Console d’administration hôte sans SSH](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/64-predictive-subsystem-health-infrastructure.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#37, 70s) : Trier la santé prédictive des sous-systèmes, la vérification après maintenance et la matrice de flotte</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/37-predictive-subsystem-health.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/37-predictive-subsystem-health.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/37-predictive-subsystem-health.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/37-predictive-subsystem-health.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/37-predictive-subsystem-health.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

#### Surveillance native d’onduleur (UPS) et alertes actives de coupure secteur

Lorsque la surveillance d'onduleur de l'hôte est configurée, **État de santé** (`/health`) affiche une carte en direct **Alimentation onduleur (UPS)** qui lit les instantanés électriques publiés par l'hôte via un montage sécurisé en lecture seule (sans élévation de privilèges des conteneurs). Les déploiements sans onduleur configuré restent en état `UNCONFIGURED` et **n'affichent rien** sur `/health` ni dans la barre supérieure.

- **`ONLINE` (`En ligne (secteur CA)`) :** Affiche une carte discrète sur `/health` présentant le pourcentage de batterie, l'autonomie estimée, le pourcentage de charge et la section dépliable **Détails de télémétrie et de politique d’arrêt de l’onduleur** (modèle, nom de l'onduleur, pilote, tension d'entrée, arrêt automatique, seuils batterie/autonomie, extinction de l'hôte et dernier signal).
- **États d'alerte active (`ON_BATTERY`, `LOW_BATTERY`, `SHUTTING_DOWN`, `COMMS_LOST`, `STALE`) :** Déclenchent une bannière globale compacte **Alerte alimentation onduleur** en haut de chaque page d'OSCAR Viewer et mettent en évidence la carte **Alimentation onduleur (UPS)** sur `/health` (avec les indicateurs **Surcharge** ou **Remplacer la batterie** lorsqu'ils sont signalés par l'onduleur). Si la télémétrie de l'hôte cesse de se mettre à jour pendant plus de `90 s`, OSCAR passe automatiquement à l'état `STALE` (`Télémétrie obsolète`), tout en conservant un avis `SHUTTING_DOWN` actif.
- **CLI hôte et arrêt contrôlé sûr pour la base de données :** Configurez et testez la surveillance depuis le répertoire de déploiement avec `sudo bash oscar.sh ups configure|status|shutdown --dry-run|simulate` (Ubuntu/Linux) ou `.\oscar.bat ups configure|status|shutdown -DryRun|simulate` (Windows 11). Les commandes `shutdown --dry-run` / `-DryRun` et `simulate` sont sans risque et n'arrêtent jamais les conteneurs ni le serveur. Lors d'un arrêt réel sur batterie faible, l'agent publie `SHUTTING_DOWN`, arrête les services auxiliaires et la passerelle, vide proprement OSCAR pendant que PostgreSQL reste disponible, exécute `CHECKPOINT;` sur PostgreSQL, arrête PostgreSQL, synchronise les disques et éteint facultativement l'hôte. L'état expurgé de l'onduleur est également inclus automatiquement dans les archives d'assistance.

![Panneau d’état Alimentation onduleur (UPS) et détails de télémétrie dans État de santé](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/60-ups-health-status-panel.png)

![Bannière globale Alerte alimentation onduleur lors d’un passage sur batterie](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/61-ups-power-loss-alert-banner.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#36) : Configurer la surveillance native d’onduleur (UPS), les alertes de coupure et l’arrêt contrôlé</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/36-ups-monitoring-and-controlled-shutdown.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.8 Utiliser un poste avec vue opérationnelle

Ouvrez `https://<hote-oscar>/?view=<cle>` ou `https://<hote-oscar>/view/<cle>`. OSCAR conserve la clé pendant la navigation et limite les voies, événements, cartes, notifications, rapports, transferts d'alarme et l'État de santé aux voies affectées. L'URL racine non limitée charge toutes les voies. Les clés invalides et les vues sans voie échouent en mode fermé sans charger de données.

Les vues opérationnelles séparent la présentation des postes; elles ne constituent pas une limite d'autorisation. Utilisez l'authentification OSCAR et les contrôles réseau lorsque l'accès doit être restreint.

<details class="oscar-video-guide">
  <summary>Guide vidéo (#10, 11.4s) : Restreindre les voies d’un poste avec les Vues Opérationnelles sécurisées</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/10-operational-views-scoping.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/10-operational-views-scoping.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/10-operational-views-scoping.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/10-operational-views-scoping.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/10-operational-views-scoping.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.9 Afficher la vidéo en direct d'une voie

Ouvrez les **Détails de la voie** pour une voie dotée d'une caméra configurée. Le panneau affiche d'abord **Préparation de la vidéo en direct… en attente d’une image clé.** pendant qu'OSCAR crée une liste de lecture HLS décodable (amorcée immédiatement depuis un cache GOP aligné sur image clé lorsque le flux amont est déjà actif). Avec une caméra conforme, la lecture commence normalement dans l'intervalle entre images clés de la caméra — une à deux secondes — auquel s'ajoute la latence normale du réseau et du navigateur. À côté de la vidéo en direct, vous pouvez activer **Afficher les détecteurs individuels** pour combiner les détecteurs gamma (`G1`–`G4+`) sur un graphique et les détecteurs neutrons (`N1`–`N4+`) sur un second, ou activer **Graphiques séparés (Accessibilité)** pour séparer chaque détecteur.

La caméra doit fournir une vidéo H.264 avec un GOP fermé et une image IDR/clé toutes les une à deux secondes. Un GOP ouvert ou plus long peut retarder le démarrage ou empêcher le décodage indépendant du premier segment.

Lorsqu'une caméra expose un sous-flux bas débit configuré, le lecteur en direct affiche le sélecteur **Qualité vidéo** (**Auto** / **Élevée** / **Basse**). **Auto** bascule de manière fluide entre le flux principal et le sous-flux sur les liaisons cellulaires ou WAN faibles sans transcodage logiciel serveur, et revient automatiquement au flux principal si le sous-flux est inaccessible. Lors des micro-coupures cellulaires ou WAN, OSCAR conserve la dernière image affichée sous le badge non bloquant **Mise en mémoire tampon de la vidéo en direct…** au lieu d'effacer le lecteur.

L'enregistrement d'une alarme applique la même exigence d'image clé. Une commande `OPEN` reste en attente pendant cinq secondes au maximum, jusqu'à ce que la génération d'enregistrement courante ait correctement multiplexé sa première image clé ; les paquets commençant au milieu d'un GOP sont rejetés. Une commande `CLOSE` pour une occupation très courte attend derrière cette commande `OPEN` et, si nécessaire, la décision limitée d'alarme/enregistrement d'OSCAR. Le délai de surveillance des commandes de chaque caméra ne commence qu'après ces deux attentes et l'envoi effectif de l'opération à la caméra ; aucune de ces périodes d'attente n'est considérée comme une panne de caméra. Si l'image clé n'arrive pas, ou si l'enregistreur s'arrête ou échoue, OSCAR annule cette génération et supprime son fichier partiel caché au lieu d'associer à l'événement un MP4 vide ou indécodable. Lorsqu'une alarme n'a pas de vidéo, vérifiez que l'intervalle d'images clés H.264 ne dépasse pas cinq secondes.

Si la récupération automatique limitée est épuisée, le panneau affiche **La vidéo en direct n’a pas pu être lue.** Vérifiez que la caméra et le réseau sont accessibles, puis sélectionnez **Réessayer**. Cette action arrête la tentative précédente et en lance une nouvelle ; elle ne nécessite ni réinitialisation ni redémarrage d'OSCAR, ni réimportation des voies, ni suppression de l'état de l'application ou des volumes Docker.

<details class="oscar-video-guide">
  <summary>Guide vidéo (#11, 12.0s) : Inspecter le flux caméra en direct et les courbes gamma/neutrons</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/11-live-lane-video-and-charts.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/11-live-lane-video-and-charts.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/11-live-lane-video-and-charts.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/11-live-lane-video-and-charts.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/11-live-lane-video-and-charts.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.10 Tableaux de bord personnalisés à widgets (`/dashboards`)

Sélectionnez **Tableaux personnalisés** (`/dashboards`, repéré par l’**icône de mosaïque personnalisable (`+` en grille)** dans le tiroir de navigation gauche) pour composer un espace multi-widgets optionnel tout en laissant intactes les routes canoniques d’OSCAR (`/`, `/event-log`, `/event-details`, `/lane-view`, `/health`, `/map`, `/national-view`, `/report`) :

1. **Modèles de départ et édition de la grille :** Créez une page à partir de **Mur multi-voies**, **Vue alarmes et carte**, **Vue d’ensemble statistique**, **Tableau de bord** ou **Tableau vierge** (ou cliquez sur **Ajouter un tableau**), puis activez **Modifier la disposition** pour déplacer, redimensionner, configurer et verrouiller les widgets sur une grille adaptative de `12`/`8`/`4` colonnes.
2. **Isolation par portée et portabilité JSON :** Les dispositions sont enregistrées séparément pour chaque opérateur connecté et chaque **Vue opérationnelle** active. Utilisez **Importer / Exporter** pour exporter des configurations JSON ou importer des fichiers JSON validés de `<= 512 KiB` (**Fusionner** ou **Remplacer tous**).
3. **Garde-fous d’échelle pour 50 voies :** Chaque tableau limite les flux en direct à `<= 4` widgets vidéo et `<= 6` graphiques de comptage. Les widgets **Statistiques d’alarmes** proposent un rafraîchissement manuel (`0 s`) ou automatique `>= 60 s` (`300 s` par défaut), les tables d’alarmes/événements personnalisées isolent leur état de lecture du Tableau de bord principal et la surveillance sonore globale reste active sur `/dashboards` et sur toutes les routes.

![Espace de travail et modèles de départ des Tableaux personnalisés à widgets](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/56-custom-dashboards-workspace.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#32) : Créer, filtrer et exporter des Tableaux personnalisés à widgets (/dashboards)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/32-custom-widget-dashboards.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/32-custom-widget-dashboards.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/32-custom-widget-dashboards.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/32-custom-widget-dashboards.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/32-custom-widget-dashboards.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 9. Statistiques nationales

![Statistiques nationales](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/30-national-statistics.png)

Sur la page **National** (`/national-view`, repérée par l’**icône de réseau de nœuds connectés**), une ligne par nœud donne **ID nœud**, alarmes Gamma, Neutron, combinées, occupations, sabotage, défauts Gamma, défauts Neutron et défauts totaux. Colonnes/Filtres/Densité ajustent la grille.

1. Choisissez **Tout le temps**, **30 derniers jours**, **7 derniers jours**, **24 dernières heures** ou **Plage personnalisée**.
2. Pour une plage, saisissez début et fin; la fin ne peut précéder le début.
3. **Actualiser les statistiques** commande chaque flux de contrôle du Service OSCAR. Les dates explicites ne sont envoyées que pour Personnalisée.
4. Attendez et vérifiez chaque nœud. Zéro ne prouve pas qu'il a répondu; examinez toute erreur de connexion/commande.

Les plages prédéfinies sont mises en cache et rechargées après actualisation. Les résultats dépendent du calendrier, des données conservées, des horloges et du réseau de chaque nœud.

- **Onglet Analytique opérationnelle (`/national-view?tab=analytics`) :** Consultez jusqu'à `120` mois (`10` ans) de trafic, taux exclusifs d'alarmes, SLA de disponibilité RPM et caméras à 3 décimales (`99.x%`), cartes thermiques de postes `24×7` et conformité vitesse `> 8 kph` depuis les synthèses mensuelles clôturées en cache (export complet en Section 10).
- **Onglet Supervision des opérateurs (`/national-view?tab=oversight`) :** Les administrateurs et comptes de service de fédération autorisés consultent la synthèse par port, six cartes KPI (dont les **Validations groupées de neutrons**), la latence de tri initial par opérateur, les comptes actifs et historiques, les garde-fous d'adjudication groupée et les indicateurs d'attention via `GET /sensorhub/oscar/diagnostics/operator-assessment`.
- **Onglet Comparaison de flotte (`/national-view?tab=benchmark`) :** La charge `/sensorhub/oscar/diagnostics/national-summary` de chaque site inclut des tendances normalisées de fiabilité des équipements et micrologiciels mobiles, complétées par l'agrégation multi-sites volontaire hors ligne (`POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate`, vérifiée par la porte d'anonymisation zéro PII).

![Onglet Supervision des opérateurs dans Vue nationale affichant la synthèse de supervision par port, six cartes KPI dont les validations groupées de neutrons et le tableau de bord par opérateur avec comptes actifs et historiques et indicateurs d’attention](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/65-operator-assessment-oversight.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#38, 44s) : Auditer l’évaluation des opérateurs, les garde-fous d’adjudication groupée et les rapports de supervision</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/38-operator-assessment-and-bulk-oversight.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/38-operator-assessment-and-bulk-oversight.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/38-operator-assessment-and-bulk-oversight.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/38-operator-assessment-and-bulk-oversight.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/38-operator-assessment-and-bulk-oversight.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Onglet Analytique opérationnelle dans Vue nationale affichant la vue sur 10 ans (120 mois) avec le total des occupations et le taux d’alarmes, les SLA de disponibilité RPM et caméras, ainsi que le graphique d’évolution du trafic et du taux d’alarmes (2017-01 à 2026-12)](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/66-operational-analytics-multi-year.png)

![Onglet Comparaison de flotte dans Vue nationale affichant le chargement volontaire hors ligne de fichiers JSON pairs validé par la porte d’anonymisation zéro PII et les tableaux comparatifs de fiabilité par modèle de portique et micrologiciel mobile pour 1 000 heures](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/67-fleet-benchmark-cross-site.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#39, 51.5s) : Analyser l’analytique opérationnelle pluriannuelle, les SLA de disponibilité et les comparaisons de flotte inter-sites</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/39-multi-year-operational-analytics-and-fleet-benchmarking.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 10. Génération de rapports

![Générateur de rapports](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/31-report-generator.png)

Le **Générateur de rapports** (`/report`, repéré par l'**icône de graphique à barres**) crée un rapport actualisé dans le bucket `reports` du nœud choisi (`PDF`, `CSV`, `JSON` ou `Excel (.xlsx)`). Le volet droit affiche le PDF intégré ou un aperçu tabulaire interactif avec téléchargement direct, et les administrateurs disposent du raccourci **Export fiabilité de flotte**.

1. Choisissez **Nœud** et **Portée du rapport** (**Nœud entier**, **Vue opérationnelle** ou **Voies spécifiques**).
2. Choisissez le **Type de rapport** :
   - **RDS Site (`RDS_SITE`)** : synthèse exécutive du site, taux d'occupation et d'alarmes, répartition des dispositions automatiques (`EML Suppressed (9999)`, `Extended Occupancy Gamma Alarm (9998)` et `Operator Review Required`), répartition des défauts, capacité de stockage et tableau récapitulatif par voie (sans tableaux redondants).
   - **Lane (`LANE`)** : indicateurs opérationnels par voie, taux d'alarmes et de dispositions automatiques (`9998`/`9999`), répartition des défauts et série temporelle quotidienne pour la portée choisie.
   - **Event (`EVENT`)** : choisissez **Alarmes et occupations**, **Alarmes** ou **État de santé** (`Gamma High`, `Gamma Low`, `Neutron High`, `Tamper`) pour produire les graphiques, tableaux temporels et matrices **UpSet**. Les catégories peuplées apparaissent en premier et les intersections `SNM Present` rares sont regroupées dans une colonne cramoisie **`Other SNM`** afin d'égaler exactement le total `SNM`.
   - **Adjudication (`ADJUDICATION`)** : commence par les tableaux cumulés **Toutes les voies sélectionnées (`ALL_LANES`)** (**Disposition** et **Résultats isotopiques**) pour l'ensemble des voies sélectionnées, suivis des sections **Disposition** et **Résultats isotopiques** propres à chaque voie.
   - **Adjudication Details Extract (`ADJUDICATION_DETAILS`)** : extraction d'audit ligne par ligne des décisions soumises (`Heure de soumission`, `Voie`, `Utilisateur`, `Compteur d'occupation`, `Code d'adjudication`, `Commentaires`, `Inspection secondaire`, `Isotopes`, `ID de véhicule`, `Chemins de fichiers` et `ID d'occupation`).
   - **Vehicle Incident Report (`VEHICLE_INCIDENT`)** : dossier consolidé multi-passages pour un ID de véhicule normalisé (conteneur ISO 6346 ou plaque dans les adjudications et lectures OCR, y compris les passages facultatifs sur nœuds distants fédérés). Réunit indicateurs clés, comparaison chronologique entre comptage global et contrôle spectroscopique RS-350, courbes superposées gamma/neutrons, résultats EML et WebID, images clés/vignettes OCR et historique complet des adjudications.
   - **Santé des sous-systèmes et historique de maintenance (`SUBSYSTEM_HEALTH`)** : rapport de fiabilité à long terme synthétisant les indicateurs de maintenance actifs et historiques (`DIAG-...`), la disponibilité et les indicateurs de ligne de base par voie, les unités mobiles, l'état hôte/onduleur, les annotations d'intervention et la **Vérification automatique avant/après maintenance** avec écarts et conseils d'escalade. Lit directement les fragments mensuels bornés sans requête DuckDB en `PDF`, `CSV`, `JSON` et `Excel (.xlsx)`.
   - **Évaluation des opérateurs (`OPERATOR_ASSESSMENT`)** : rapport de supervision en flux en 4 formats (onglets `Summary`, `Operators` et `Bulk Batches` en `.xlsx`) synthétisant la latence de tri initial par opérateur, les distributions de dispositions, les garde-fous d'adjudication groupée, les indicateurs d'attention et le tri initial face aux ré-adjudications et revues de superviseurs. Lit les synthèses mensuelles compactes sans ouvrir DuckDB.
   - **Analytique opérationnelle pluriannuelle (`OPERATIONAL_ANALYTICS`)** : rapport analytique pluriannuel en flux en 4 formats (onglets `Site Summary`, `Trend Series`, `Lane SLA &amp; Speed`, `24x7 Shift Heatmap` et `Speed Distribution` en `.xlsx`) couvrant le trafic, la décomposition exclusive des alarmes, les SLA de disponibilité RPM/caméras à 3 décimales (`99.x%`), la carte thermique de postes `24×7` et la conformité vitesse `> 8 kph` (hors artefacts `> 100 kph`). Lit les synthèses mensuelles clôturées en cache sans croissance d'index SQL ni session DuckDB.
3. Choisissez le **Format d'exportation** : **PDF**, **CSV**, **JSON** ou **Excel (`.xlsx`)**.
4. Choisissez **24 heures**, **7 jours**, **30 jours**, **Ce mois** ou **Plage personnalisée** avec deux dates valides.
5. Cliquez sur **Générer** et gardez la page ouverte jusqu'à la fin. Consultez le PDF intégré ou l'aperçu tabulaire interactif (`CSV`, `JSON`, `Excel (.xlsx)`) et utilisez **Télécharger** (pour les exports pluriannuels volumineux, un avis de taille s'affiche sur l'aperçu tandis que **Télécharger** fournit toujours le fichier complet).

### Limites pluriannuelles et comportement par format

- **Exports complets pluriannuels (`CSV`, `JSON` et `Excel (.xlsx)`) :** Diffusent en continu toutes les lignes correspondantes sur plusieurs années (y compris des extractions sur 10 ans `ADJUDICATION` et `ADJUDICATION_DETAILS`) avec **zéro troncature**.
- **Plafond imprimable des tableaux détaillés `PDF` (`10 000` lignes) :** Pour préserver la lisibilité et l'impression des fichiers PDF, les tableaux détaillés en PDF sont plafonnés à **`10 000` lignes**. Au-delà de ce seuil, le PDF affiche un encadré d'avertissement invitant l'opérateur à exporter en **`CSV`**, **`JSON`** ou **`Excel (.xlsx)`** pour obtenir l'ensemble complet.
- **Regroupement mensuel automatique des `PDF` pluriannuels `Event` (`EVENT`) :** Lorsqu'un rapport `EVENT` en PDF couvre plusieurs années, OSCAR agrège automatiquement les séries quotidiennes en **synthèses mensuelles** afin de garder graphiques et tableaux concis et lisibles.

Chaque demande génère un nouveau fichier et remplace tout rapport antérieur portant les mêmes paramètres afin d'inclure immédiatement les dernières occupations ou adjudications. Seules les données conservées sont rapportées.

<details class="oscar-video-guide">
  <summary>Guide vidéo (#16, 19.6s) : Analyser les statistiques nationales et générer des rapports multiformats</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/16-national-statistics-and-reports.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/16-national-statistics-and-reports.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/16-national-statistics-and-reports.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/16-national-statistics-and-reports.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/16-national-statistics-and-reports.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 11. Fédération de nœuds

![Fédération de nœuds](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/32-node-federation.png)

**Serveurs / Nœuds** (`/servers`, repéré par l’**icône de nuage**) interroge plusieurs serveurs. Le nœud local dérivé du navigateur est par défaut et non supprimable ; les distants peuvent être ajoutés, modifiés ou retirés.

### 11.1 Ajouter ou modifier un nœud

1. Saisissez un **Nom** unique et l'**Adresse** du nœud (nom d'hôte ou IP, sans `http://` ni `https://`).
2. Indiquez le **Port** (`443` via la passerelle HTTPS standard ou en mode Jeton de fédération ; `8282` pour une connexion directe à un écouteur HTTP sans proxy).
3. Indiquez l'**Endpoint Connected Systems API** (par défaut `/api`, ajouté à `/sensorhub`).
4. Activez **Connexion sécurisée** pour HTTPS/WSS/MQTTS dès que la cible prend en charge TLS ; le certificat doit correspondre à l'adresse.
5. Choisissez la **Méthode d'authentification** (ou cliquez sur **Utiliser un jeton de fédération (`oscar_fed_...`)**, ou ouvrez `/servers?auth=bearer` depuis **Utilisateurs et accès -> Jetons de fédération**) :
   - **Session navigateur interactive (Cookie / Passkey / SSO)** (par défaut) : saisissez utilisateur et mot de passe une fois pour établir un cookie `HttpOnly` opaque ; le mot de passe est aussitôt effacé après authentification.
   - **Jeton de service de fédération (`oscar_fed_...`)** (recommandé pour la Vue nationale et la recherche multi-passages sans intervention) : créez un jeton `Viewer` ou `Operator` sur le nœud distant et collez-le ici. Coller un jeton `oscar_fed_...` bascule automatiquement le formulaire en mode Jeton + HTTPS `443` et authentifie les requêtes HTTP comme les flux MQTT sans partager de mots de passe personnels.
   - **Nœud Basic uniquement** : réservé aux anciens serveurs OpenSensorHub sans sessions ni jetons ; les identifiants restent en mémoire jusqu'au rechargement.
6. Cliquez sur **Ajouter un nœud** ou **Enregistrer**. OSCAR teste d'abord l'endpoint complet ; un nœud inaccessible ou non autorisé n'est pas sauvegardé. **Annuler** abandonne les modifications.

Nom, réseau, TLS/mode et carte sont enregistrés, jamais utilisateur ni mot de passe ; les anciennes entrées sont nettoyées au chargement. Les noms et couples adresse/port en doublon sont refusés. **Supprimer** retire seulement la configuration de ce navigateur, pas le serveur ni ses données.

### 11.2 Vérifier la fédération

1. Vérifiez que le nœud apparaît dans **Nœuds** sans erreur.
2. Ouvrez Tableau de bord/Événements et confirmez que les voies et occupations affichent le nom du nœud distant.
3. Ouvrez National et actualisez les statistiques ; chaque nœud joignable doit disposer de sa ligne.
4. Générez un rapport du nœud et ouvrez un événement avec médias pour valider API, commandes, bucket et médias.
5. Après rechargement du navigateur, confirmez la reconnexion des nœuds à session ; ressaisissez les identifiants uniquement pour les nœuds Basic. Le nœud distant doit autoriser origine, CORS, chemins, WebSocket/MQTT, droits et confiance TLS.

<details class="oscar-video-guide">
  <summary>Guide vidéo (#08, 16.9s) : Se connecter à OSCAR Viewer, changer la langue et gérer les nœuds</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/08-viewer-signin-language-and-nodes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/08-viewer-signin-language-and-nodes.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/08-viewer-signin-language-and-nodes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/08-viewer-signin-language-and-nodes.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/08-viewer-signin-language-and-nodes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 11.3 Recherche multi-nœuds de véhicules, rapports consolidés et révocation SSO

- **Recherche et rapports multi-sites :** Une fois les portails distants connectés via des jetons `oscar_fed_...`, **Événements -> Comparer les passages** corrèle les conteneurs ISO 6346 et plaques sur tous les nœuds joignables. Dans **Générateur de rapports**, cocher **Inclure les passages corrélés des nœuds fédérés** sur **Rapport d'incident véhicule (`VEHICLE_INCIDENT`)** produit un dossier unique (`PDF`, `CSV`, `JSON` ou `Excel (.xlsx)`) mentionnant le nœud et la voie de chaque passage.
- **Révocation centralisée immédiate :** Sur un déploiement utilisant [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub), désactivez ou supprimez le compte dans Authentik (**Directory -> Users**). L'accès distant est bloqué immédiatement au niveau de la passerelle sans délai de synchronisation, et vous pouvez retirer toute ligne en cache dans **Utilisateurs et accès -> Utilisateurs et rôles** (les Passkeys locales restent indépendantes sur le LAN).

![Recherche et comparaison multi-nœuds de véhicules](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/41-multi-node-vehicle-search.png)

![Rapport consolidé multi-nœuds d'incident véhicule](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/42-multi-node-incident-report.png)

![Révocation complète des utilisateurs SSO](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/43-sso-user-revocation.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#20, 28.4s) : Fédérer plusieurs sites, rechercher des véhicules multi-nœuds et générer des rapports</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/20-multi-node-federation-vehicle-search-and-report.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Guide vidéo (#21, 24.0s) : Intégrer des utilisateurs SSO Passkey dans Authentik et révoquer tout accès</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/21-federated-sso-passkey-onboarding-and-revocation.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 12. Conservation des données et stockage

OSCAR 4.6.9 (Empanada) repose sur une architecture de stockage à niveaux sur PostgreSQL 19.0 + PostGIS 3.7.0 et Apache Parquet V2 conçue pour 10 ans d'exploitation continue sur 50 voies :

- **Stockage hiérarchisé PostgreSQL et Parquet (`PARQUET_PRIMARY`) :** `PARQUET_PRIMARY` est l'unique mode de stockage d'OSCAR 4.6.9 (le bac à sable éphémère fonctionne également en `PARQUET_PRIMARY` avec archivage froid désactivé). Les sorties opérationnelles, probantes et de détecteurs mobiles arrivent dans des fenêtres actives PostgreSQL de 30 minutes puis sont archivées automatiquement en fichiers Apache Parquet V2 compressés cinq minutes après la clôture de chaque fenêtre — séparant la télémétrie en écriture unique des archives d'événements compactées et consultables (`RAW_EVENTS` -> `DAILY_EVENTS` -> `MONTHLY_EVENTS`). Après vérification exacte des lignes et de l'intégrité, les partitions temporaires sont supprimées automatiquement pour garder la base compacte. Les adjudications et ré-adjudications d'événements archivés s'appliquent sans réécrire les archives Parquet historiques, et chaque suppression vérifie au préalable la propriété, l'intégrité et les gels légaux actifs en mode fermé.
- **Journal direct des fichiers quotidiens :** Chaque pilote RPM enregistre les messages bruts de façon synchrone dans un journal binaire récupérable après incident et publie chaque journée clôturée en CSV immuable avec manifeste SHA-256. Le fichier quotidien alimente directement le journal sans triple stockage dans PostgreSQL ni Parquet, et **Détails de l'événement** comme **Vue de voie** affichent sans rupture l'activité du jour et les journées clôturées (y compris à cheval sur minuit). Les segments scellés sont conservés 30 jours après publication vérifiée, avec contrôle facultatif de confirmation de sauvegarde (`requireBackupBeforeSealedJournalDeletion`). La conservation en base ne remplace jamais ce journal.
- **Vidéos d'alarme et médias conservés à 5 images :** Chaque enregistrement est lié à sa voie, sa caméra, son horodatage et sa génération exacts ; les enregistrements en échec, hors alarme ou partiels sont supprimés proprement au lieu d'être réutilisés. Les clips d'alarme éligibles sont convertis en arrière-plan en cinq JPEG vérifiés (voir sections 4.3 et 4.4 pour les délais et seuils de pression), conservent le MP4 source pendant 24 heures de grâce et suppriment les images secondaires après 30 jours tout en préservant l'image centrale (`frame-03.jpg`). La purge sous pression ne retire que des ensembles complets éligibles et ne supprime jamais les fichiers quotidiens, rapports, adjudications, gels légaux ni archives Parquet.
- **Résumés de santé prédictive, d'opérateurs et d'analytique (`<stateDir>/subsystem-health/`) :** Les résumés horaires bornés `O(1)`, le cache mensuel clôturé d'analytique opérationnelle (`operational-analytics-cache.v1.json.gz`), les synthèses mensuelles compactes d'opérateurs, les annotations de maintenance et l'état des indicateurs sont conservés en JSON atomiques et fragments NDJSON compressés (`YYYY-MM.ndjson.gz`), avec zéro index SQL croissant et zéro ouverture DuckDB sur les requêtes interactives ou les rapports.
- **Sauvegardes, mises à niveau et arrêt contrôlé :** Les sauvegardes gérées par OSCAR sont désactivées par défaut ; les sites souhaitant un instantané géré peuvent activer le mode `single` sur un chemin absolu dédié (en protégeant la clé de chiffrement séparément). Utilisez uniquement le lanceur de la version (`archive status`, `archive verify`, gels, export portable, purge avec jeton et `backup`/`backup-verify` en mode `single`) ; ne supprimez jamais manuellement les fichiers catalogués. Les sites pilotes antérieurs à 4.0 effectuent une installation propre avec `oscar init`, tandis que toutes les versions `4.0.x -> 4.x -> 5.x` se mettent à niveau sur place avec retour arrière automatique. Utilisez toujours le lanceur pour `stop` et `restart` (jamais `docker compose stop`/`restart` global) afin d'arrêter d'abord la passerelle, de laisser OSCAR se vider pendant que PostgreSQL reste actif, puis d'arrêter PostgreSQL en dernier ; l'arrêt contrôlé par onduleur suit la même séquence plus un `CHECKPOINT;` PostgreSQL explicite.
- **Listages de compartiments sûrs à grande échelle :** Le Service de compartiments applique une pagination bornée par curseur et expose les en-têtes de taille et de troncature (`X-OSCAR-Truncated`, `X-OSCAR-Object-Size`), rejetant par HTTP `400` les listages complets sans préfixe sur les compartiments à forte cardinalité (`videos`, `dailyfiles`, `ocr`) afin d'éviter toute saturation mémoire.

Avant de modifier conservation, base, chemins, mode de sauvegarde ou **Supprimer les données avec la voie**, confirmez les exigences de preuve, confidentialité, gel juridique, reprise et destruction des documents. Les guides de stockage de `documentation/` constituent les procédures de référence.

<details class="oscar-video-guide">
  <summary>Guide vidéo (#01, 11.2s) : Initialiser le déploiement OSCAR, les identifiants administrateur et TLS</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/01-deployment-init-and-credentials.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/01-deployment-init-and-credentials.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/01-deployment-init-and-credentials.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/01-deployment-init-and-credentials.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/01-deployment-init-and-credentials.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Guide vidéo (#02, 12.8s) : Mettre à niveau OSCAR dans un répertoire de version propre</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/02-clean-directory-upgrade.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/02-clean-directory-upgrade.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/02-clean-directory-upgrade.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/02-clean-directory-upgrade.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/02-clean-directory-upgrade.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Guide vidéo (#03, 11.4s) : Vérifier les archives froides Parquet et la sauvegarde instantanée unique</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/03-archive-and-snapshot-backup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/03-archive-and-snapshot-backup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/03-archive-and-snapshot-backup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/03-archive-and-snapshot-backup.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/03-archive-and-snapshot-backup.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

Ouvrez **Sauvegardes USB** (`/usb-backups`, repéré par l'**icône de trident USB**) pour gérer les sauvegardes USB NVMe continues et occasionnelles ainsi que l'éjection sécurisée. Ouvrez **Extensions d'exécution** (`/extensions`, **icône de pièce de puzzle**) pour gérer les packs OCR, fonds de carte `.pmtiles` dans **Carte** (`/map`, **icône d'épingle de carte**), partages Fret NII et packs `.json` ou plugins SPI `.jar`/`.zip` de **Maintenance prédictive**. Vous pouvez aussi régler visuellement les 20 règles dans l'**Éditeur visuel des seuils des 20 règles** (`/extensions?tab=diagnostics`, conservé dans `/var/lib/oscar/extensions/diagnostics/` avec réinitialisation en un clic).

**Administration hôte sans SSH (`/health?tab=infrastructure` et `/sensorhub/oscar/host-admin/*`) :** Lorsque l'agent hôte détaché (`oscar-host-admin.sh` sous Ubuntu 24.04/26.04 LTS ou `oscar-host-admin.ps1` sous Windows 11 + WSL 2) est activé, les administrateurs exécutent **19 opérations hôte sur liste blanche** directement depuis **État de santé -> Hôte, alimentation et règles** sans SSH et avec **zéro accès à `docker.sock`**. Elles couvrent la politique et l'essai UPS (`ups-status`, `ups-configure`, `ups-disable`, `ups-dry-run`), le téléchargement CA racine TLS et le renouvellement SAN (`tls-refresh`), ainsi que la vérification d'archive et les gels légaux (`archive-status`, `archive-verify`, `archive-hold-list`, `archive-hold-create`, `archive-hold-release`). Elles incluent aussi le pré-contrôle et la santé hôte (`host-check`, `host-health-refresh`), les journaux expurgés (`container-logs`), la découverte capteurs en lecture seule (`discover-devices`), l'enrôlement Hub Zero-Trust (`remote-access-status`, `remote-access-enroll` avec isolation éphémère `0600`) et le pilotage du proxy RPM CAS (`rpm-proxy-status`, `rpm-proxy-restart`, `rpm-proxy-stop`). Sur les hôtes Ubuntu Linux, `/health?tab=infrastructure` affiche également l'espace libre `/boot`, les mises à jour de sécurité Ubuntu et Docker CE en attente, l'état de redémarrage requis, l'âge du cache APT et la date de fin de vie Ubuntu LTS, et propose les actions Linux `os-patch-check`, `os-patch-apply` (attente d'inactivité annulable, confirmation `PATCH` et garde-fou LUKS2/TPM2) et `os-patch-export-manifest` adossées à `sudo bash oscar.sh os-patch` (avec paquets hors ligne vérifiés par GPG pour les sites isolés). Les opérations destructives ou d'amorçage restent strictement réservées à la CLI hôte.

![Gestionnaire de sauvegardes USB NVMe continues et occasionnelles](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/45-usb-backups-manager.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#24, 16.7s) : Gérer les sauvegardes USB NVMe continues et occasionnelles et l’éjection sécurisée</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/24-continual-and-occasional-usb-backups.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/24-continual-and-occasional-usb-backups.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/24-continual-and-occasional-usb-backups.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/24-continual-and-occasional-usb-backups.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/24-continual-and-occasional-usb-backups.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Centre d’extensions d’exécution et packs régionaux](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/46-runtime-extensions-hub.png)

![Fond de carte régional .pmtiles hors ligne sur la vue Carte](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/47-offline-pmtiles-basemap.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#25, 20.7s) : Remplacer à chaud les packs OCR et fonds de carte régionaux .pmtiles hors ligne</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/25-pluggable-runtime-extensions-and-pmtiles.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Éditeur visuel des règles et seuils de maintenance prédictive dans Extensions d’exécution affichant les 20 règles intégrées, les commutateurs d’activation par règle et les champs de paramètres bornés](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/68-diagnostics-visual-rule-editor.png)

![Console d’administration hôte sans SSH dans État de santé affichant le badge Connecté du pont, l’indicateur zéro docker.sock dans les conteneurs, les six sections d’administration autorisées incluant le compactage du disque virtuel WSL sous Windows et les tâches récentes](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/69-host-admin-zero-ssh-console.png)

![Correctifs de sécurité Ubuntu et Docker dans la console d'administration hôte sans SSH affichant l'espace libre /boot, les mises à jour en attente, les paquets Docker gelés, la fin de vie LTS, la vérification, l'export de manifeste hors ligne, l'application et les journaux expurgés](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/75-ubuntu-os-docker-security-patching.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#40, 69s) : Régler visuellement les règles de maintenance prédictive et exécuter l’administration hôte sans SSH</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/40-visual-diagnostic-rule-editor-and-host-admin-console.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Interface graphique de l’Utilitaire de Maintenance OSCAR sous Windows 11 affichant la délégation Multi-Admin S4U Broker sans mot de passe partagé, l’état en direct de l’invité OSCAR-Linux et l’espace récupérable du VHDX non clairsemé, le bandeau WAITING_FOR_BACKUP avec Annuler l’attente, les huit boutons guidés et la console en direct](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/70-windows-maintenance-utility-gui.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#23, 53s) : Préparer les hôtes Windows 11 WSL 2, utiliser l’utilitaire GUI de maintenance et dimensionner l’OCR à 100 %</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/23-windows-wsl2-host-readiness-and-ocr-scaling.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Guide vidéo (#26, 15.6s) : Préparer Ubuntu 24.04 hors site et basculer sur le sous-réseau isolé du portail</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/26-ubuntu-hotel-staging-and-airgapped-cutover.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### Inspection non intrusive du fret (OMD UFF 2.0 et 3.0) et radiographie 16 bits

L'intégration du partage UFF fret est **désactivée par défaut** (`enabled = false`) afin de ne présenter aucun bouton superflu, aucune tâche d'arrière-plan ni aucune requête réseau sur les portiques RPM autonomes. Même lorsque l'intégration est désactivée, les opérateurs peuvent inspecter des fichiers `.uff` locaux (`jusqu'à 200 Mo`) via **Téléverser des fichiers** dans **Inspection secondaire** (avec extraction automatique du spectre `.n42` vers WebID et remplissage des champs véhicule vides).

Sur les sites équipés de scanners rayons X NII (`UFF 2.0` ou `UFF 3.0.0`) :

- **Configuration du partage SMB en lecture seule :** Ouvrez **Extensions d'exécution** (`/extensions`, **icône de pièce de puzzle**) **-> Fret NII (OMD UFF)**, connectez un partage SMBv2/SMBv3 en lecture seule (identifiants chiffrés au repos et masqués dans les archives d'assistance), cliquez sur **Tester la connexion**, puis sur **Enregistrer et appliquer**.
- **Indexation fragmentée asynchrone du plus récent au plus ancien :** La découverte et l'actualisation s'exécutent en arrière-plan sans bloquer l'interface, en parcourant les dossiers **du plus récent au plus ancien** sur de volumineux NAS portuaires (plafond par défaut de `500 000` fichiers via `OSCAR_UFF_MAX_INDEXED_FILES`, configurable de `1` à `2 000 000`, avec jusqu'à `50 000` résumés récents conservés en mémoire). OSCAR conserve des fichiers d'index mensuels fragmentés avec filtrage par ID de conteneur afin de garantir des recherches rapides sur plusieurs années.
- **Bannière d'avertissement de troncature :** Si le partage contient davantage d'archives `.uff` que la limite configurée, OSCAR affiche une bannière d'avertissement claire dans **Extensions d'exécution -> Fret NII (OMD UFF)** et dans l'**Explorateur UFF fret**, indiquant le nombre de fichiers indexés par rapport au total découvert afin que les opérateurs sachent que les scans plus anciens sont exclus.
- **Corrélation, radiographies 16 bits et liaison sans téléchargement :** Les opérateurs peuvent corréler les scans automatiquement par conteneur ou plaque (avec **tolérance OCR à 1 caractère** `OCR ±1`), parcourir par scanner et fenêtre horaire (**Parcourir UFF fret**) ou rechercher un scan non étiqueté par UUID ou chemin `.uff` dans **Événements** (`/event-log`). La visionneuse intégrée affiche les radiographies TIFF 16 bits avec bandes de matériaux **HEMD** (`Z_eff`) alignées sur le profil gamma/neutrons du RPM et lie les scans aux adjudications sans télécharger d'archives volumineuses depuis le NAS.

![Configuration du partage SMB en lecture seule Fret NII dans Extensions d’exécution](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/48-cargo-uff-smb-share-extension.png)

![Explorateur UFF fret et corrélation OCR tolérante à 1 caractère](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/50-cargo-uff-smb-picker-and-fuzzy-ocr.png)

![Radiographie fret 16 bits, superposition HEMD et alignement RPM](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/49-cargo-uff-16bit-xray-inspector.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#27, 24.5s) : Connecter un partage SMB UFF fret, chercher par UUID et inspecter les rayons X 16 bits</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/27-cargo-uff-smb-and-xray-inspection.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 13. Liste de validation

### Certificat et accès

- [ ] Le bon hôte s'ouvre sans avertissement et l'empreinte correspond.
- [ ] Le compte administrateur fonctionne sans mot de passe partagé/par défaut.
- [ ] La langue affiche les contrôles et l'aide correspondants.

### Service OSCAR

- [ ] ID de nœud unique ; base, Web ID, statistiques et démarrage automatique vérifiés.
- [ ] Conservation vidéo et pression examinées avant toute purge.
- [ ] Une base/configuration OSCAR 4.6.9 neuve ou une mise à niveau sur place 4.x approuvée est utilisée ; l'état et l'intégrité de l'archive sont valides.
- [ ] Le mode de sauvegarde est consigné. Le mode désactivé ne crée aucune sauvegarde gérée par OSCAR ; si `single` est activé, son instantané courant est vérifié, sa clé externe est séquestrée séparément et un exercice de restauration isolé a réussi.
- [ ] Une voie témoin publie CSV/manifeste depuis le journal ; les événements retenus montrent cinq JPEG et les anciens restent lisibles.
- [ ] Services de compartiments et OSCAR démarrés.

### Plan

- [ ] Image nord en haut, bien recadrée, PNG/JPG/JPEG.
- [ ] Limites valides, ordonnées et non nulles.
- [ ] Téléversement réussi, modifications appliquées, Enregistrer confirmé avec Oui et message d'enregistrement affiché.
- [ ] Viewer utilise l'étendue du plan et les marqueurs sont alignés.

### Voies et appareils

- [ ] Noms d'au plus 12 caractères et IDs uniques.
- [ ] Type/hôte/port/options RPM corrects.
- [ ] Type, hôte/port, identifiants, chemin/codec et tampon des caméras corrects.
- [ ] Enfants attendus démarrés ; une panne matérielle ne bloque pas la validation des autres voies.
- [ ] Enregistrement global confirmé avec Oui après import ou création ; le message d'enregistrement s'est affiché.

### Viewer

- [ ] États et marqueurs se mettent à jour.
- [ ] Une occupation de test affiche des valeurs plausibles.
- [ ] Vidéo en direct et enregistrée fonctionne, y compris après actualisation.
- [ ] Détails s'ouvre sans exception côté client.
- [ ] Une adjudication contrôlée peut être vérifiée et envoyée.
- [ ] Les filtres ET/OU imbriqués d'Événements, la sélection de tout le résultat filtré, une adjudication groupée contrôlée, l'actualisation Nationale et les rapports requis ont été testés.
- [ ] Un QR d'alarme contrôlée s'exporte, se scanne/importe, passe le contrôle d'intégrité et redessine des courbes gamma/neutron plausibles.
- [ ] **État de santé** répertorie toutes les voies attendues ; RPM et caméras affichent correctement En ligne/Hors ligne/En attente, les défauts affichent correctement Défaut/Normal/Inconnu et les tests autorisés gamma, neutron, sabotage et occupation prolongée d'une minute donnent l'état prévu.
- [ ] **État de santé** affiche la console **Santé des sous-systèmes**, la **Matrice de santé de la flotte**, les pastilles de vérification avant/après maintenance et **Règles d'évaluation et conseillers** ; si configuré, **Santé matériel et stockage de l'hôte** (`oscar host-health status`) remonte des données récentes et les exports `SUBSYSTEM_HEALTH`, `OPERATOR_ASSESSMENT` et `OPERATIONAL_ANALYTICS` réussissent.
- [ ] Dans **Extensions d'exécution -> Maintenance prédictive** (`/extensions?tab=diagnostics`), l'Éditeur visuel affiche les 20 règles et, lorsqu'elle est activée, la passerelle d'administration hôte sans SSH signale un battement récent.
- [ ] L'URL non limitée affiche toutes les voies, et chaque URL approuvée `?view=<clé>` ou `/view/<clé>` n'affiche que ses voies affectées dans Tableau de bord, Événements, rapports, Transfert d'alarme et État de santé.
- [ ] Chaque nœud fédéré a été revérifié après rechargement; aucun identifiant n'est stocké par le navigateur.

### Parcours guidé de révision (`:443`) et bac à sable éphémère de formation pratique (`:8444`)

- **Mode révision en lecture seule (`:443`) :** Tout utilisateur connecté peut cliquer sur **Parcours guidé** (**icône de toque universitaire** dans la barre supérieure, ou dans **Aide (`?`)**, **icône de point d'interrogation cerclé (`?`)**) sur la console opérationnelle sans créer de fausses alarmes ni modifier les données réelles. Il propose les **23 ateliers par rôle** en `en`, `es`, `fr` et `el` (avec glossaire, points d'attention, guide des rôles et suivi d'avancement), les **42 guides vidéo hors ligne `1080p` à `30 i/s`** avec sous-titres automatiques, des captures annotées et des boutons **Mettre l'icône en évidence** pour repérer **État de santé** ou tout contrôle à l'écran.
- **Lancer le Bac à sable de formation pratique (`oscar-sandbox`, `:8444`) :** Entraînez-vous à injecter des alarmes, téléverser des échantillons ou configurer des voies sans toucher aux capteurs réels. Lancez-le en 1 clic depuis **Parcours guidé** / **Aide (`?`)** (lorsque `sudo bash oscar.sh sandbox enable-ui-bridge` est activé sous Ubuntu) ou via CLI (tout utilisateur connecté peut le démarrer ; `stop`/`reset` anticipé est réservé aux **Administrateurs**) :
  - **Ubuntu Server 24.04 / 26.04 LTS :** `sudo bash oscar.sh sandbox start` (arrêt et purge avec `sudo bash oscar.sh sandbox stop`).
  - **Windows 11 + WSL 2 :** `.\oscar.bat sandbox start` (arrêt et purge avec `.\oscar.bat sandbox stop`).
- **Isolation et simulateurs intégrés :** Le bac à sable réutilise les images OSCAR installées sur `https://<hôte>:8444` avec volumes jetables, copie unidirectionnelle des identifiants/Passkeys (aucune écriture vers `:443`), contrôle préalable de `>= 3,5 Gio` de RAM libre, mode `PARQUET_PRIMARY` sans archivage froid, extinction automatique après `120 min` (2 heures) avec effacement total à l'expiration et filigrane `TRAINING SANDBOX — NON-OPERATIONAL` sur chaque export.
- **23 ateliers guidés et attestation PDF :** Des simulateurs intégrés de RPM Rapiscan, sac à dos RS-350, caméra RTSP et `WebRelay-Quad` alimentent les **23 ateliers** (`8` Opérateur/Lecteur, `6` Superviseur — incluant État prédictif des sous-systèmes et tri groupé — et `9` Administrateur : alarmes, `Code 9999`/`9998`, Tableaux personnalisés, EML/OCR/Proxy, WebRelay, Détecteur mobile, Sauvegardes USB, canaux de mise à jour et vue scindée `/admin/`). Téléchargez l'attestation PDF d'une page avant la fin du minuteur.
- **Présence de session partagée (`:8444`) et OSCAR Academy multi-locataires :** Lorsque plusieurs participants ouvrent simultanément le bac à sable partagé sur `:8444`, un indicateur de présence en mémoire (`POST /sensorhub/oscar/sandbox/presence`, sans aucune écriture SQL ni disque) avertit les stagiaires avant l'injection d'alarmes ou la réinitialisation de l'état partagé. Pour les salles de classe dédiées ou la formation à distance, les administrateurs peuvent déployer en option **OSCAR Academy multi-locataires** (`sudo bash oscar-academy.sh`) afin de fournir à la demande un bac à sable éphémère isolé par utilisateur.

![Coach de formation et atelier opérateur dans le bac à sable isolé](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/51-training-sandbox-coach-and-operator-lab.png)

![Vue scindée Admin Console (`/admin/`) et coach de formation](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/52-training-sandbox-admin-split-pane.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#28) : S’entraîner en sécurité dans le bac à sable éphémère et l’académie guidée (:8444)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/28-hands-on-training-sandbox.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/28-hands-on-training-sandbox.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/28-hands-on-training-sandbox.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/28-hands-on-training-sandbox.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/28-hands-on-training-sandbox.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### Mise à jour système sans compte GitHub et créateur USB d'installation automatique

Les administrateurs peuvent mettre à niveau OSCAR directement depuis **OSCAR Viewer -> Utilisateurs et accès (`/users?tab=update`) -> Mise à jour système** (ou via `sudo bash oscar.sh update check|apply` sous Ubuntu 24.04 / 26.04 LTS et `.\oscar.bat update check|apply` sous Windows 11) **sans compte ni jeton GitHub** :

- **Canaux de diffusion :** OSCAR suit **`Production (Stable — Officielle)`** par défaut. Les sites d'évaluation peuvent activer volontairement **`Développement (Pré-version — Optionnel)`** dans le même panneau (ou via `--channel dev` / `update channel dev`) puis repasser proprement sur Production dès la sortie stable.
- **Vérification et retour arrière automatique :** OSCAR vérifie la signature et l'empreinte SHA-256 avant l'extraction dans un répertoire propre parallèle, préserve `.env`, `secrets/`, `tls/` et les volumes de données, et effectue un retour arrière automatique si les contrôles de démarrage échouent.
- **Mises à jour hors ligne :** Les portails isolés sans internet peuvent téléverser `oscar-<version>.zip` directement dans le même panneau **Mise à jour système**.

![Mise à jour système GitHub sans compte et hors ligne](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/54-zero-login-github-system-update.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#30) : Mettre à jour OSCAR depuis l’interface sans compte GitHub (GitHub et .zip hors ligne)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/30-zero-login-github-system-update.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/30-zero-login-github-system-update.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/30-zero-login-github-system-update.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/30-zero-login-github-system-update.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/30-zero-login-github-system-update.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

Pour les nouveaux déploiements en production, l’application native **OSCAR Installer & Imager en 11 langues** et la **Clé USB d’Installation Automatique Ubuntu 26.04 / 24.04 LTS** constituent la **méthode privilégiée et recommandée** (avec `oscar.sh`, Windows 11 + WSL 2 `oscar.bat` et macOS Lima VM en alternatives prises en charge). Téléchargez l’application native **OSCAR Installer & Imager** (`.exe` pour Windows 11, `.dmg` pour macOS ou `.deb` / `.AppImage` pour Ubuntu Linux) ou utilisez l’outil CLI Go statique intégré (`oscar-ctl image` / `oscar.sh create-autoinstall-usb`) :

- **Installation guidée native en 11 langues en mode moindre privilège (`server`, `desktop` ou `local`) :** S’exécute sans privilèges en **mode moindre privilège** dans les 11 langues d’OSCAR (y compris RTL arabe/ourdou) et propose **Clé USB Serveur Dédié** (`server`, par défaut), **Clé USB Poste de Travail** (`desktop`, avec compte non privilégié `oscarop` et TLS Firefox pré-approuvé) ou **Installer OSCAR sur Cet Ordinateur** (`local`). Sur les postes connectés, l’application suit en direct les versions OSCAR et les ISO Ubuntu LTS via **`imager-manifest.json` signé par Ed25519** et vérifie les sommes `SHA-256` avant une seule élévation système pour l’assistant signé `oscar-ctl` (avec mode fichiers locaux hors ligne ou `oscar-ctl image` / `oscar.sh create-autoinstall-usb`). Les disques système internes et `OSCAR_BACKUP` restent masqués et protégés.
- **Premier démarrage sans intervention, Console d’Appliance et diagnostic automatique :** Préconfigurez des mots de passe Linux SHA-512, le chiffrement LUKS2 optionnel, `--require-sudo-password`, `--ssh-keys-only`, un mot de passe `admin` OSCAR haché PBKDF2 (`14+` caractères, aucun secret en clair sur la clé USB), `lanes.csv` et `-AutoInitOscar` / `--auto-init-oscar`. Les serveurs affichent sur `tty1` la **Console d’Appliance** avec progression en direct, URL `https://<IP>/`, QR code, changement de langue/clavier `[L]` sans connexion et outils d’administration protégés par PAM ; en cas d’erreur matérielle/BIOS (ex. Intel VMD), une archive expurgée `oscar-install-failure-<timestamp>.zip` est enregistrée automatiquement sur `OSCAR_MEDIA`.
- **Guide Interactif 11 langues HTML et Fiche Technique PDF de 2 pages :** Une copie publique sans secret de `OSCAR-Handover-Guide.html` est copiée sur la clé USB pour permettre aux techniciens sur site de basculer dans leur langue hors ligne, tandis que la copie confidentielle locale et le PDF recto-verso de 2 pages (identifiants + liste BIOS sûre et dépannage) sont enregistrés uniquement sur le poste de préparation avec des droits restreints au propriétaire.

- **Wi-Fi optionnel pour la préparation sur banc ou sans écran (`oscar.sh configure-wifi`) :** Développez les champs Wi-Fi optionnels à l'étape 3 de l'installateur guidé (le mode `wpa2-psk` écrit uniquement une clé `WIFI_PSK` hachée PBKDF2 dans `OSCAR_MEDIA/seed/wifi.env`, jamais de mot de passe en clair) ou appuyez sur `[W]` sur la console de l'appliance lorsqu'une interface Wi-Fi est présente. Ethernet filaire (métrique `100`) reste toujours prioritaire sur le Wi-Fi (métrique `600`), le démarrage hors ligne ne bloque jamais (`optional: true`) et `sudo bash oscar.sh configure-wifi --disable` supprime proprement le Wi-Fi avant la mise en site.

![OSCAR Installer & Imager natif en 11 langues (installation locale et clé USB d’autoinstallation bare-metal)](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/55-bare-metal-autoinstall-usb-creator.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#31) : Déployer OSCAR localement ou créer une clé USB d’autoinstallation (OSCAR Installer &amp; Imager natif en 11 langues)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/31-bare-metal-autoinstall-usb-creator.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/31-bare-metal-autoinstall-usb-creator.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/31-bare-metal-autoinstall-usb-creator.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/31-bare-metal-autoinstall-usb-creator.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/31-bare-metal-autoinstall-usb-creator.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 14. Dépannage

| Symptôme | Vérifications et correction |
| --- | --- |
| Avertissement TLS persistant | Vérifiez hôte/SAN, dates, magasin et portée utilisateur/machine, puis redémarrez le navigateur. Ne contournez jamais une empreinte différente. |
| Limites invalides | Ajoutez les deux objets, quatre nombres finis, puis vérifiez plage et ordre inférieur/supérieur. |
| Téléversement réussi mais plan absent | Appliquez et enregistrez, confirmez les services démarrés, rechargez Viewer et vérifiez l'objet du compartiment. |
| Plan trop petit | Recadrez plus serré et saisissez les coordonnées exactes des coins. |
| Marqueur absent | Vérifiez l'emplacement fixe enregistré et inclus dans les limites. Une épingle de la capture n'est pas un marqueur OSCAR. |
| Tuiles OSM 403/bloquées | N'utilisez pas directement des serveurs bénévoles contrairement à leur politique. Configurez un fournisseur/proxy OSM approuvé ou utilisez Esri pendant la correction. |
| CSV refusé | Vérifiez en-tête/ordre, groupes de six, index continus, nombre de cellules, nombres, cellules vides non citées et absence de virgules internes. |
| Voie manquante après CSV | Cherchez un UniqueID déjà chargé, un nom trop long, des erreurs d'enfants et attendez le chargement asynchrone. |
| **Capteurs** est vide après un redémarrage suivant le téléversement du CSV | Le téléversement a créé des modules en mémoire, mais la configuration complète n'a pas été persistée. Téléversez de nouveau si nécessaire, attendez toutes les voies et tous les enfants, utilisez l'action globale **Enregistrer**, redémarrez OSCAR et vérifiez encore **Capteurs**. Si un nœud OSCAR 4.6.9 perd toujours les voies, consultez les journaux OSCAR et vérifiez que le propriétaire peut écrire dans `/var/lib/oscar/config.json`. |
| Vue opérationnelle vide ou clé rejetée | Vérifiez que les **Clés de vue opérationnelle** de la voie contiennent exactement la clé en minuscules, appliquez et enregistrez globalement, redémarrez la voie si nécessaire, puis utilisez `?view=<clé>` ou `/view/<clé>`. Une affectation vide ne correspond jamais à une vue limitée. |
| RPM ne démarre pas | Testez hôte, port, pare-feu, plage Aspect et disponibilité ; consultez l'erreur du pilote enfant. |
| Caméra ne démarre pas | Testez RTSP/identifiants, retirez `rtsp://` de l'hôte, évitez un port en double, vérifiez codec Axis ou chemin Custom depuis l'hôte OSCAR. |
| Vidéo perdue après actualisation | Vérifiez que la caméra et HLS restent démarrés et consultez les journaux. Actualiser ne doit pas imposer de recréer la voie. |
| Événement sans média | Vérifiez voie disponible, flux sur l'intervalle, conservation et droits. |
| Voie/appareil absent dans État de santé, ou connexion En attente ou Hors ligne | Vérifiez que la voie appartient à la vue actuelle, que la voie et l'appareil enfant sont démarrés, et que le RPM ou la caméra FFmpeg publie son état de connexion. En attente s'applique à la télémétrie de connexion et signifie qu'aucune valeur de connexion exploitable n'est encore arrivée ; testez la connexion et examinez les journaux de l'enfant. |
| Alerte alimentation onduleur affiche Télémétrie obsolète ou Communication perdue | Sur l'hôte OSCAR, exécutez `sudo bash oscar.sh ups status` (Ubuntu/Linux) ou `.\oscar.bat ups status` (Windows 11) pour vérifier le câble/pilote de l'onduleur (NUT, `apcupsd`, sysfs ou agent batterie Windows) et confirmer que la télémétrie de l'hôte se met à jour en moins de `90 s`. Utilisez `ups shutdown --dry-run` / `-DryRun` ou `ups simulate` pour tester les alertes sans éteindre le serveur. |
| Santé matériel et stockage de l'hôte n'affiche aucune donnée ou est obsolète | Sur l'hôte OSCAR, exécutez `sudo bash oscar.sh host-health status` (Ubuntu/Linux) ou `.\oscar.bat host-health status` (Windows 11). Exécutez `host-health install` (ou `host-health snapshot`) et vérifiez que le montage en lecture seule expose `/run/oscar-host-health/status.json` au conteneur OSCAR. |
| L'administration hôte sans SSH signale indisponible ou battement obsolète | Vérifiez que l'agent hôte détaché (`oscar-host-admin.sh` sous Ubuntu ou `oscar-host-admin.ps1` sous Windows 11) est démarré et actualise `/var/lib/oscar/.moduledata/host-admin-control/status.json` toutes les `90 s`. Les commandes destructives ou d'amorçage restent réservées à la CLI hôte. |
| L'étalonnage de flotte hors ligne rejette un export avec HTTP `422` | La porte de confidentialité obligatoire a bloqué un export contenant une IP, un nom d'hôte, une coordonnée GPS, un chemin média ou du texte libre non expurgé. Régénérez le fichier via **Export fiabilité de flotte** puis réessayez. |
| Un indicateur reporté ou ignoré est réapparu, ou le remplissage est encore en cours | Le réarmement intelligent réactive intentionnellement l'indicateur si la gravité augmente ou si le taux de défaut double (`>= 2.0x` le niveau acquitté). Lors du remplissage pluriannuel, les diagnostics sur 90 jours apparaissent d'abord pendant que les mois Parquet plus anciens s'indexent en arrière-plan ; les administrateurs peuvent **Mettre en pause**, **Reprendre** ou **Reconstruire les résumés historiques** sur `/health`. |
| Un défaut ou l'état de sabotage est Inconnu | Vérifiez que son flux de données existe et que sa dernière observation est lisible. Un pilote Rapiscan actuel publie une valeur initiale Normal à chaque connexion ; confirmez que le pilote enfant s'est reconnecté et que l'observation est lisible. Un `TT` ultérieur du matériel doit toujours faire passer l'état à Défaut. |
| L'occupation prolongée n'apparaît pas | Vérifiez que le Système de voie publie `occupancyStatus`, que l'entrée fichier quotidien/état du RPM signale l'entrée et la sortie, vérifiez le **Seuil d'occupation prolongée (min)** (`extendedOccupancyThresholdMinutes`, 1–1440 min) de la voie dans Admin Console (`/admin/`) ainsi que le seuil de 1 à 1440 minutes dans ce navigateur, et attendez que la durée stable le dépasse. |
| L'adjudication groupée échoue partiellement | Gardez les lignes en échec sélectionnées, vérifiez la connexion voie/nœud et le flux de commande d'adjudication, puis choisissez **Réessayer les échecs**. Les succès ne sont pas renvoyés. |
| Échec d'adjudication | Choisissez un code; vérifiez nœud/voie, flux de commande et téléversement. Ne renvoyez pas avant de connaître le premier résultat. |
| WebID sans DRF/résultat | Vérifiez Full Spectrum, DRF, premier/arrière-plan et colonnes avertissement/erreur. La décision reste humaine. |
| Nationale vide/zéro | Actualisez la plage et vérifiez commande statistique, données conservées et authentification du nœud. |
| Rapport absent ou PDF plafonné sur les lignes détaillées | Complétez nœud, portée, type de rapport, format (`PDF`, `CSV`, `JSON` ou `XLSX`), plage et voie/type d'événement ; vérifiez dates, commande et bucket `reports`. Si un `PDF` affiche l'avertissement de plafond de `10 000` lignes, réexportez en `CSV`, `JSON` ou `Excel (.xlsx)` pour obtenir toutes les lignes sans troncature. |
| Fret UFF affiche une bannière de troncature d'index | Le partage connecté contient davantage d'archives `.uff` que la limite configurée (par défaut `500 000`, du plus récent au plus ancien). Restreignez le sous-dossier configuré, archivez les anciens scans hors du partage actif ou augmentez `OSCAR_UFF_MAX_INDEXED_FILES` (`1`–`2 000 000`) puis actualisez. |
| Nœud distant refusé après rechargement | La session exige un cookie valide; Basic exige de ressaisir les secrets. Vérifiez TLS, CORS, chemins, port et droits. |
| QR d'alarme impossible à générer | Vérifiez la voie et les observations gamma/neutron conservées sur l'intervalle. Si un seul QR ne suffit pas, utilisez le fichier d'alarme téléchargeable. |
| QR impossible à scanner/importer | Augmentez la luminosité ou utilisez le PNG à sa taille d'origine; sinon importez `.oscar-alarm.json`. Un échec d'intégrité impose un nouvel export, jamais le contournement du contrôle. |
| Modifications perdues au redémarrage | Appliquez le formulaire, utilisez Enregistrer globalement, confirmez Oui et attendez le message d'enregistrement avant de redémarrer. |

Pour l'assistance technique, exportez une archive de diagnostic expurgée (`.zip`) :
- **Depuis la Visionneuse OSCAR (lorsque l'interface est accessible) :** Ouvrez **Aide (`?`)** (**icône de point d’interrogation cerclé (`?`)** dans la barre supérieure, qui offre également des boutons en 1 clic **Mettre l’icône en évidence** pour **État de santé** et pour chaque page ou outil) et sélectionnez **Exporter le pack d'assistance** (également disponible sous **Dépannage et FAQ**). OSCAR regroupe les avertissements/erreurs récents du navigateur, les requêtes API lentes ou en échec, l'état des modules et des voies, le résumé JVM et stockage, la configuration expurgée et les journaux serveur rotatifs (`oscar-support-<UTC>.zip`), ou télécharge une archive client seul (`oscar-client-support-<UTC>.zip`) si le serveur est injoignable.
- **Depuis la CLI de l'hôte (si OSCAR est dégradé ou ne démarre pas) :** Exécutez `sudo bash oscar.sh support-bundle` sous Ubuntu ou `.\oscar.bat support-bundle` sous Windows (options `--tail`/`-Tail` et `--output`/`-Destination`) pour collecter l'état hôte/Docker, les journaux de conteneurs, les métadonnées du certificat TLS et les journaux/configurations en lecture seule de `oscar_oscar_state` dans `oscar-host-support-<UTC>.zip`. Les mots de passe, jetons, témoins de session, courriels, `secrets/*` et clés privées TLS (`tls/server.key`) sont automatiquement masqués ou exclus ; vérifiez la politique du site avant tout partage externe.

![Guide rapide opérateur et exportation d'archive d'assistance expurgée](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/34-viewer-help-support-bundle.png)

<details class="oscar-video-guide">
  <summary>Guide vidéo (#18, 45.5s) : Utiliser le Guide rapide (?) et exporter l’archive d’assistance masquée</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/18-operator-help-and-support-bundle.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/18-operator-help-and-support-bundle.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/18-operator-help-and-support-bundle.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/18-operator-help-and-support-bundle.vtt" srclang="fr" label="Français" default>
    <track kind="captions" src="/video-guides/captions/el/18-operator-help-and-support-bundle.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 15. Documentation associée

- [Guides vidéo pratiques OSCAR](https://github.com/ORNL/oscar-video-guides)
- [Index des guides vidéo OSCAR](https://github.com/ORNL/oscar/blob/main/docs/VIDEO_GUIDES.md)
- [Démarrage rapide OSCAR](https://github.com/ORNL/oscar/blob/main/dist/release/QUICKSTART.md)
- [Guide de déploiement](https://github.com/ORNL/oscar/blob/main/dist/release/DEPLOYMENT.md)
- [Guide de préparation hors site et d’installation hors ligne Ubuntu](https://github.com/ORNL/oscar/blob/main/docs/UBUNTU_FIELD_SETUP_GUIDE.md)
- [Guide des sauvegardes USB NVMe continues et occasionnelles](https://github.com/ORNL/oscar/blob/main/docs/CONTINUAL_AND_USB_BACKUP_GUIDE.md)
- [Guide des extensions d’exécution et cartes hors ligne](https://github.com/ORNL/oscar/blob/main/docs/PLUGGABLE_EXTENSIONS_GUIDE.md)
- [Guide d’inspection non intrusive du fret (OMD UFF 2.0 et 3.0)](https://github.com/ORNL/oscar/blob/main/docs/CARGO_UFF_INTEGRATION.md)
- [Guide du bac à sable de formation pratique et de l’académie guidée](https://github.com/ORNL/oscar/blob/main/docs/TRAINING_SANDBOX_GUIDE.md)
- [Guide d'OSCAR Academy multi-locataires](https://github.com/ORNL/oscar/blob/main/docs/OSCAR_ACADEMY_GUIDE.md)
- [Guide des vues opérationnelles et des tableaux personnalisés à widgets (`/dashboards`)](https://github.com/ORNL/oscar/blob/main/docs/OPERATIONAL_VIEWS.md)
- [Guide des pilotes de détecteurs de rayonnement et du Système de détecteur mobile](https://github.com/ORNL/oscar/blob/main/docs/RADIATION_DETECTOR_DRIVER_GUIDE.md)
- [Guide des feux et de la sirène physiques du RPM par voie (`WebRelay-Quad`)](https://github.com/ORNL/oscar/blob/main/docs/LANE_WEBRELAY_GUIDE.md)
- [Guide de surveillance native d'onduleur (UPS) et d'arrêt contrôlé](https://github.com/ORNL/oscar/blob/main/docs/UPS_MONITORING_GUIDE.md)
- [Guide d'État de santé et de santé prédictive des sous-systèmes](https://github.com/ORNL/oscar/blob/main/docs/STATUS_OF_HEALTH.md)
- [Guide développeur de santé prédictive des sous-systèmes](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md)
- [Spécification d'architecture de santé prédictive des sous-systèmes](https://github.com/ORNL/oscar/blob/main/docs/PREDICTIVE_SUBSYSTEM_HEALTH_SPEC.md)
- [Guide du proxy de périphérie RPM Rapiscan en parallèle d’une CAS (`oscar-rpm-proxy`)](https://github.com/ORNL/oscar/blob/main/docs/RPM_EDGE_PROXY_GUIDE.md)
- [Guide du système de traduction](https://github.com/ORNL/oscar/blob/main/docs/TRANSLATION_SYSTEM.md)
- [Module Système de voie](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-system-lane)
- [Module de service OSCAR](https://github.com/ORNL/osh-oakridge-modules/tree/main/services/sensorhub-service-oscar)

---

Référence du document : comportement du code OSCAR 4.6.9 (Empanada), revu le 2026-12-06. Si une version ultérieure change les champs ou procédures, mettez à jour ensemble le manuel canonique anglais et les trois traductions.
