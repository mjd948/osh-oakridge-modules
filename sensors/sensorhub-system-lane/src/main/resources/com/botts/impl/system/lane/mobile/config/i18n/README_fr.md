# Système de détecteur mobile

Déploie un détecteur de rayonnement mobile — un **sac à dos RS-350**, un détecteur portable **Kromek D5** ou un **téléphone OSCAR-MIKE** — sous forme de système suivi dans OSCAR. Utilisez ce type de module plutôt que les pilotes bruts RS-350/D5/téléphone ou un **Système de voie** fixe (qui affiche des options de caméras, WebRelay et OCR véhicules inadaptées à une unité mobile).

Le détecteur apparaît dans OSCAR Viewer avec suivi GPS en direct sur la carte, marqueurs d'alarme en temps réel, identification spectroscopique des isotopes (`WebID` pour RS-350) et adjudication des épisodes d'alarme dans le tableau des événements.

## Termes expliqués simplement

| Terme | Signification |
| --- | --- |
| **Sac à dos RS-350** | Détecteur spectroscopique portable gamma/neutrons diffusant des spectres `N42`, des alarmes et des positions GPS sur TCP. |
| **Kromek D5 portable** | Détecteur spectroscopique portatif interrogé à 1 Hz sur TCP pour l'état radiométrique, les spectres à 4 096 canaux et la position GPS. |
| **Téléphone OSCAR-MIKE** | Téléphone Android qui lit son propre détecteur (Kromek D3S, bipeur STE ou Polimaster, RS-350) et envoie à ce nœud en HTTPS les mesures en direct, les positions GPS et les alarmes terminées (avec leurs spectres `N42`). OSCAR ne s'y connecte jamais. |
| **Connexion du détecteur (`Detector Connection`)** | Hôte et port TCP faisant foi pour le détecteur mobile, synchronisés automatiquement avec le pilote enfant. Un téléphone n'en a pas. |

## Référence de configuration

- **Nom du module (`Module Name`)** : Nom affiché du détecteur mobile (12 caractères maximum).
- **Identifiant unique (`Unique ID`)** : Suffixe d'identifiant unique (par exemple `backpack-01`), associé à `urn:osh:system:lane:<uniqueID>`. L'onglet **Détecteurs mobiles** de la console d'administration le crée à partir du nom lors de l'ajout d'un détecteur (« Phone 1 » devient `phone-1`) et, pour un téléphone, l'affiche comme la **clé de voie** à saisir dans OSCAR-MIKE.
- **Clés de vue opérationnelle (`Operational View Keys`)** : Étiquettes facultatives en minuscules limitant les opérateurs ayant accès à cette unité mobile.
- **Connexion du détecteur (`Detector Connection`)** : Sélectionnez **Sac à dos RS-350** ou **Kromek D5**, puis renseignez l'**Hôte distant** et le **Port distant** ; ou sélectionnez **Téléphone OSCAR-MIKE** (ni hôte ni port) et réglez **Utilisateurs autorisés**, **Délai de silence** et, si besoin, **Web-ID automatique**.

## Téléphone OSCAR-MIKE

Le téléphone envoie vers `/sensorhub/buckets/mobile/<uniqueID>` avec un compte qui n'a que le rôle `mobile-ingest` (dans la page Utilisateurs du visualiseur, choisissez le rôle **Envoi téléphone OSCAR-MIKE** ; le compte n'a aucune vue opérationnelle et on ne lui demande jamais de changer son mot de passe, ce que le téléphone ne pourrait pas faire). Ajoutez ce compte aux **Utilisateurs autorisés**. Chaque alarme du téléphone devient un événement à l'endroit où elle a commencé, avec son spectre dans les détails de l'événement lorsque le détecteur en fournit un, et la voie passe hors ligne après le **Délai de silence** sans envoi en direct. Le pilote du téléphone est `urn:osh:sensor:phone:<uniqueID>` et n'a besoin d'aucun processus d'occupation. Voir `docs/PHONE_DETECTORS.md` dans le dépôt OSCAR.
