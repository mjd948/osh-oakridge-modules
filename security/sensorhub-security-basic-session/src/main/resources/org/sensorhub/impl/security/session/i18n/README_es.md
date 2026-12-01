# Autenticación por sesión y llaves de acceso (Passkeys)

El módulo **Autenticación por sesión y llaves de acceso** autentica solicitudes del navegador, llaves Passkey/FIDO2, SSO corporativo OpenID Connect (OIDC) opcional, túneles Zero Trust verificados y tokens de federación mediante sesiones persistentes en el servidor (`OSCAR_SESSION`).

## Términos en lenguaje claro

| Término | Significado |
| --- | --- |
| **Mantener sesión iniciada (Tiempo `0`)** | Configurar **Inactividad máx.** y **Duración máx.** en `0` mantiene la sesión activa tras cerrar el navegador, reiniciar el servidor o ejecutar `oscar upgrade` hasta pulsar **Cerrar sesión** o deshabilitar la cuenta. |
| **Llaves de acceso (Passkeys / FIDO2)** | Inicio de sesión resistente a suplantación mediante Windows Hello, Touch ID, Face ID o llaves físicas USB/NFC (YubiKey) — funciona 100 % sin internet en redes aisladas. |
| **Invitaciones masivas por QR (`/login/enroll?token=oscar_inv_...`)** | Enlaces y códigos QR de un solo uso generados en **Usuarios y acceso -> Usuarios y roles -> Inscripción masiva (CSV / Pegar)** para activar Passkeys o contraseñas en un toque (con códigos alternativos para sitios sin teléfonos). |
| **Independencia entre contraseñas OSCAR y el centro Zero-Trust** | Las contraseñas/Passkeys locales de OSCAR y las credenciales del centro Zero-Trust autohospedado (`ORNL/oscar-federation-hub` con Headscale + Caddy + Authentik en Docker Compose) son capas independientes (los nodos de campo se conectan mediante `oscar.sh remote-access enable` / `oscar.bat remote-access enable`). Cambiar su contraseña local de OSCAR **no** requiere cambiar la de Authentik, y deshabilitar o eliminar un usuario en Authentik revoca el acceso remoto inmediatamente en Caddy mientras las Passkeys locales sin conexión siguen 100 % independientes en la red LAN. |
| **Respaldo local + OIDC SSO corporativo** | Permite integrar Okta, Microsoft Entra ID, Keycloak o el centro autohospedado [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub) (Headscale + Caddy + Authentik en Docker Compose: `./oscar-hub.sh init --domain hub.example.org` y `./oscar-hub.sh add-site <slug>`) mediante OIDC o forward-auth manteniendo activas las contraseñas locales PBKDF2 y llaves Passkey en la LAN ante cortes de internet o instalaciones sin teléfonos. |
| **Tokens de federación (`oscar_fed_...`)** | Credenciales revocables (`Viewer` u `Operator`): **(1)** créelas en el sitio remoto en **Usuarios y acceso (`/users`) -> Tokens de federación** y **(2)** péguelas en el sitio de monitoreo en **Servidores (`/servers`) -> Añadir servidor -> Token de servicio de federación**. |

## Referencia de configuración

- **Cookie de sesión (`OSCAR_SESSION`)**: Nombre de la cookie opaca en el navegador.
- **Inactividad máx. / Duración máx. (s)**: `0` por defecto para mantener la sesión hasta cerrar sesión manualmente.
- **Persistir sesiones tras reinicios**: Almacena resúmenes `SHA-256` en `.moduledata/oscar-identity.json` (`0600`).
- **Dominio WebAuthn (RP ID)**: Dominio opcional para Passkeys (en blanco usa el host HTTPS activo, ej. `oscar.local`).
- **SSO corporativo OIDC / Túnel confiable**: Opciones para proveedores OpenID Connect (incluida CA PEM privada opcional y acceso directo a la consola externa de usuarios federados en `/users`) y cabeceras verificadas de túnel / forward-auth de Authentik (predeterminadas `X-Authentik-Username`, `X-Authentik-Groups` con soporte de barra vertical `|`, coma, punto y coma o JSON, y `X-Oscar-Tunnel-Secret`, configurables para cualquier proxy inverso de confianza).
