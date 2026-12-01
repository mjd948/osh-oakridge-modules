# Authentification par session et clés d'accès (Passkeys)

Le module **Authentification par session et clés d'accès** authentifie les requêtes du navigateur, les clés Passkey/FIDO2, le SSO d'organisation OpenID Connect (OIDC) facultatif, les tunnels Zero Trust vérifiés et les jetons de fédération à l'aide de sessions persistantes côté serveur (`OSCAR_SESSION`).

## Termes expliqués simplement

| Terme | Signification |
| --- | --- |
| **Rester connecté (Délai `0`)** | Régler **Expiration d'inactivité** et **Durée maximale** sur `0` maintient la session active après fermeture du navigateur, redémarrage serveur ou `oscar upgrade` jusqu'à clic sur **Déconnexion** ou désactivation du compte. |
| **Clés d'accès (Passkeys / FIDO2)** | Connexion résistante à l'hameçonnage via Windows Hello, Touch ID, Face ID ou clés matérielles USB/NFC (YubiKey) — fonctionne 100 % hors ligne sur réseau isolé. |
| **Invitations QR groupées (`/login/enroll?token=oscar_inv_...`)** | Liens et codes QR à usage unique générés dans **Utilisateurs et accès -> Utilisateurs et rôles -> Inscription groupée (CSV / Coller)** pour configurer une clé Passkey ou un mot de passe en un geste. |
| **Séparation entre mots de passe OSCAR et hub Zero-Trust** | Les mots de passe/Passkeys locaux d'OSCAR et les identifiants du hub Zero-Trust auto-hébergé (`ORNL/oscar-federation-hub` exécutant Headscale + Caddy + Authentik sous Docker Compose) forment deux couches indépendantes (les nœuds de terrain se raccordent via `oscar.sh remote-access enable` / `oscar.bat remote-access enable`). Changer votre mot de passe local OSCAR **n'exige pas** de modifier celui d'Authentik, et désactiver ou supprimer un utilisateur dans Authentik révoque l'accès distant immédiatement au niveau de Caddy tandis que les Passkeys hors ligne restent 100 % indépendantes sur le LAN. |
| **Secours local + SSO OIDC** | Reliez Okta, Microsoft Entra ID, Keycloak ou le hub auto-hébergé [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub) (Headscale + Caddy + Authentik sous Docker Compose : `./oscar-hub.sh init --domain hub.example.org` et `./oscar-hub.sh add-site <slug>`) via OIDC ou forward-auth tout en conservant les mots de passe PBKDF2 et clés Passkey locaux 100 % indépendants sur le LAN en cas de coupure WAN ou de site sans téléphone. |
| **Jetons de fédération (`oscar_fed_...`)** | Jetons révocables (`Viewer` ou `Operator`) : **(1)** créez-les sur le site cible dans **Utilisateurs et accès (`/users`) -> Jetons de fédération**, puis **(2)** collez-les sur le site de supervision dans **Serveurs (`/servers`) -> Ajouter un serveur -> Jeton de service de fédération**. |

## Référence de configuration

- **Cookie de session (`OSCAR_SESSION`)** : Nom du témoin opaque stocké dans le navigateur.
- **Expiration d'inactivité / Durée maximale (s)** : `0` par défaut pour rester connecté jusqu'à déconnexion explicite.
- **Persister les sessions aux redémarrages** : Stocke les empreintes `SHA-256` dans `.moduledata/oscar-identity.json` (`0600`).
- **Domaine WebAuthn (RP ID)** : Domaine facultatif pour Passkeys (vide utilise l'hôte HTTPS actif, ex. `oscar.local`).
- **SSO OIDC / Tunnel de confiance** : Paramètres facultatifs pour OpenID Connect (certificat CA PEM privé facultatif et raccourci vers la console d'administration SSO externe sur `/users`) et en-têtes vérifiés de tunnel / forward-auth Authentik (par défaut `X-Authentik-Username`, `X-Authentik-Groups` séparé par `|`, virgule, point-virgule ou JSON, et `X-Oscar-Tunnel-Secret`, configurables pour tout proxy inverse de confiance).
