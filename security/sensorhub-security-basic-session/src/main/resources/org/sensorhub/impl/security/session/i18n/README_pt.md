# Autenticação por Sessão e Passkey

O módulo **Autenticação por Sessão e Passkey** autentica solicitações de navegador, Passkey/FIDO2, SSO corporativo opcional OpenID Connect (OIDC), túnel Zero Trust verificado e Tokens de Federação com escopo usando sessões no servidor persistidas em disco (`OSCAR_SESSION`).

## Termos em linguagem simples

| Termo | Significado |
| --- | --- |
| **Permanecer conectado (tempo limite `0`)** | Definir **Tempo limite de inatividade** e **Tempo limite absoluto** como `0` mantém as estações de trabalho conectadas entre reinicializações do navegador, reinicializações do servidor e `oscar upgrade` até que o usuário clique em **Sair** ou um Administrador desative a conta. |
| **Passkeys (WebAuthn / FIDO2)** | Login resistente a phishing usando Windows Hello, Touch ID, Face ID ou chaves de segurança USB/NFC FIDO2 (como YubiKey) — funciona 100% offline em redes LAN isoladas (air-gapped) sem acesso à internet. |
| **Convites QR em lote (`/login/enroll?token=oscar_inv_...`)** | Links de integração de uso único e códigos QR imprimíveis emitidos em **Usuários e Acesso -> Usuários e Funções -> Cadastro em Lote (CSV / Colar)** para que novos operadores e auditores configurem uma Passkey ou senha local com um toque (com códigos legíveis alternativos para instalações sem telefones). |
| **Separação de credenciais OSCAR vs. Zero-Trust Hub** | As senhas locais/Passkeys do OSCAR e as credenciais do Zero-Trust Hub auto-hospedado (`ORNL/oscar-federation-hub` executando Headscale + Caddy + Authentik no Docker Compose) são camadas independentes (os nós de campo conectam-se de saída via `oscar.sh remote-access enable` / `oscar.bat remote-access enable`). Alterar sua senha local do OSCAR **não** exige alterar sua senha do Authentik, e desativar/remover um usuário no Authentik revoga imediatamente o acesso remoto no Caddy enquanto as Passkeys locais offline permanecem 100% independentes na LAN. |
| **Fallback local + OIDC SSO organizacional** | As organizações podem opcionalmente vincular Okta, Microsoft Entra ID, Keycloak ou um [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub) auto-hospedado (Headscale + Caddy + Authentik no Docker Compose: `./oscar-hub.sh init --domain hub.example.org` e `./oscar-hub.sh add-site <slug>`) via OIDC ou forward-auth, mantendo contas locais por senha e Passkey 100% independentes na LAN para resiliência imediata em quedas de WAN e instalações sem telefones. |
| **Tokens de serviço de federação (`oscar_fed_...`)** | Tokens revogáveis de menor privilégio `Viewer` ou `Operator`: **(1)** crie no local de destino em **Usuários e Acesso (`/users`) -> Tokens de Federação**, depois **(2)** cole no local de monitoramento em **Servidores (`/servers`) -> Adicionar Servidor -> Método de Autenticação: Token de Serviço de Federação** para alimentar a **Visão Nacional** e a **Pesquisa de Veículos Multi-Passagem** sem compartilhar senhas humanas. |

## Referência de configuração

- **Nome do cookie de sessão**: Nome do cookie do navegador que armazena o token opaco de sessão (`OSCAR_SESSION`).
- **Tempo limite de inatividade / Tempo limite absoluto (segundos)**: Defina como `0` (padrão) para permanecer conectado até o encerramento explícito da sessão ou configure segundos positivos para expiração automática em quiosques compartilhados.
- **Persistir sessões entre reinicializações**: Armazena resumos `SHA-256` das sessões em `.moduledata/oscar-identity.json` (`0600`) para que reinicializações não desconectem operadores.
- **ID da Parte Confiável WebAuthn (RP ID)**: Domínio explícito opcional para Passkeys (em branco usa o nome de host HTTPS ativo, por exemplo `oscar.local`).
- **OIDC SSO organizacional**: URL HTTPS opcional do emissor, ID/segredo do cliente, escopos, caminho opcional de certificado CA PEM personalizado (`oidcTrustedCaCertificatePath` para PKI privada/de laboratório), mapeamentos grupo-função (`oscar-admins`, `oscar-operators`, reserva `viewer`) e **URL do console administrativo de SSO externo** opcional (`externalIdentityConsoleUrl`, exibido como **Abrir console de usuários federados** em `/users`).
- **SSO de túnel confiável**: Cabeçalhos opcionais verificados de túnel ou forward-auth Authentik para usuário (`X-Authentik-Username`) e grupos (`X-Authentik-Groups`, delimitados por barra vertical, vírgula, ponto e vírgula ou array JSON) protegidos por um segredo compartilhado `X-Oscar-Tunnel-Secret` de `>= 16` caracteres (configurável para qualquer proxy reverso confiável) sem sobrescrever contas `local`.
