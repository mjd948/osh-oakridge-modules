# Détecteur téléphonique OSCAR-MIKE

Ce pilote reçoit ce qu'un téléphone OSCAR-MIKE envoie à ce nœud : les mesures en direct du
détecteur lu par le téléphone (D3S, bipeur STE ou Polimaster, RS-350), sa position GPS et chaque
alarme avec son spectre. Le téléphone se connecte en HTTPS ; il n'y a donc ni hôte ni port à
configurer.

N'ajoutez pas ce pilote seul. Ajoutez un **Système de détecteur mobile** et choisissez
**Téléphone OSCAR-MIKE** comme type de détecteur ; la voie crée et configure ce pilote.

## Configuration

- **Clé de voie** : définie par le système de détecteur mobile à l'identifiant unique de la
  voie. Le téléphone envoie vers `/sensorhub/buckets/mobile/<clé de voie>`.
- **Utilisateurs autorisés** : identifiants des utilisateurs autorisés à envoyer vers cette
  voie. Laisser vide pour autoriser tout utilisateur pouvant créer des objets dans le bucket
  `mobile`.
- **Délai de silence** : secondes sans envoi en direct avant que le téléphone soit affiché hors
  ligne (30).
- **Web-ID automatique** et **DRF Web-ID** : envoient chaque spectre d'alarme à Web-ID.
  Désactivé par défaut.

## Sorties

`gammaCounts`, `neutronCounts`, `location`, `connectionStatus`, `status`, `dailyFile` et
`occupancy`, nommées comme celles des pilotes de portique et du RS-350.
