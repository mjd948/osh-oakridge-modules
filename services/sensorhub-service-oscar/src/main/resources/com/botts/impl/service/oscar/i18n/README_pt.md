# Manual de administração e operação do OSCAR 4.6.7 (Empanada)

Este manual cobre o fluxo completo de primeiro uso e operação, incluindo confiança em certificados, início de sessão, georreferenciamento do diagrama do site, importação/criação manual de faixas, adjudicação de alarmes e evidências, revisão de eventos, estatísticas nacionais, relatórios e federação de nós.

> Esta é uma tradução para o português do manual da interface de administração e operação integrada ao aplicativo OSCAR 4.6.7. As capturas de tela exibem a interface em inglês. O manual também está disponível nos seguintes idiomas:

- [English](README.md)
- [Español](README_es.md)
- [Français](README_fr.md)
- [Ελληνικά](README_el.md)
- [中文](README_zh.md)
- [हिन्दी](README_hi.md)
- [العربية](README_ar.md)
- [বাংলা](README_bn.md)
- [Русский](README_ru.md)
- [اردو](README_ur.md)

> **Escopo e segurança.** Os valores visíveis nas capturas de tela são exemplos. Utilize o nome de host, as coordenadas, os endereços de dispositivos, as portas, os nomes de usuário, as senhas, a política de retenção e o banco de dados selecionados para o site real. Alterações de configuração exigem um administrador do OSCAR. Verifique a impressão digital (fingerprint) do certificado com o administrador da implantação antes de confiar nele. Nunca importe um certificado não verificado nem reutilize as credenciais de exemplo.

## Sumário

1. [Antes de começar](#1-antes-de-começar)
2. [Confiar no certificado do OSCAR](#2-confiar-no-certificado-do-oscar)
3. [Iniciar sessão e compreender o salvamento](#3-iniciar-sessão-e-compreender-o-salvamento)
4. [Configurar o Módulo de Serviço do OSCAR](#4-configurar-o-módulo-de-serviço-do-oscar)
5. [Criar e enviar um diagrama de site georreferenciado](#5-criar-e-enviar-um-diagrama-de-site-georreferenciado)
6. [Importar ou exportar faixas com `config.csv`](#6-importar-ou-exportar-faixas-com-configcsv)
7. [Criar um Lane System manualmente](#7-criar-um-lane-system-manualmente)
8. [Operar o OSCAR Viewer](#8-operar-o-oscar-viewer)
9. [Estatísticas nacionais](#9-estatísticas-nacionais)
10. [Geração de relatórios](#10-geração-de-relatórios)
11. [Federação de nós](#11-federação-de-nós)
12. [Retenção de dados e comportamento de armazenamento](#12-retenção-de-dados-e-comportamento-de-armazenamento)
13. [Lista de verificação de validação](#13-lista-de-verificação-de-validação)
14. [Solução de problemas](#14-solução-de-problemas)
15. [Documentação relacionada](#15-documentação-relacionada)

## 1. Antes de começar

Você precisará de:

- uma implantação do OSCAR 4.6.7 instalada e em execução;
- a URL do OSCAR, normalmente `https://oscar.local/`, a menos que outro nome de host tenha sido definido na implantação;
- uma conta de administrador para `/admin/`;
- a imagem aprovada do site e a latitude/longitude dos seus cantos inferior esquerdo e superior direito;
- o endereço IP ou nome DNS e a porta de cada RPM (Monitor de Portal de Radiação);
- o endereço IP ou nome DNS, as credenciais, o fabricante e os detalhes de fluxo de cada câmera; e
- um navegador compatível em uma estação de trabalho capaz de resolver e alcançar o nome de host do OSCAR.

Use o [Guia de Início Rápido](https://github.com/ORNL/oscar/blob/main/dist/release/QUICKSTART.md) da versão para a instalação. O [Guia de Implantação](https://github.com/ORNL/oscar/blob/main/dist/release/DEPLOYMENT.md) aborda inicialização, DNS, certificados, comandos de ciclo de vida, verificações de segurança e atualizações. O OSCAR não vem com senha padrão de administrador; a senha é fornecida durante `oscar init`.

Para novos sites em produção, o **Ubuntu Server Bare-Metal Autoinstall USB** (Ubuntu Server 24.04 ou 26.04 LTS) é o **método de implantação preferencial e recomendado**. A instalação manual com Docker no Ubuntu Server (`oscar.sh`) e o Windows 11 + WSL 2 (`oscar.bat`) continuam sendo alternativas suportadas.

### Convenções de coordenadas e rede

- Latitude e longitude estão em graus decimais no sistema WGS 84. A latitude é positiva ao norte e negativa ao sul; a longitude é positiva a leste e negativa a oeste.
- Um retângulo de site válido deve satisfazer `latitude inferior esquerda < latitude superior direita` e `longitude inferior esquerda < longitude superior direita`. A latitude deve estar entre -90 e 90, e a longitude entre -180 e 180.
- Informe o host no formato esperado pelo campo. A configuração de RPM possui campos separados para host e porta. A configuração de câmera não possui campo separado para porta, portanto inclua uma porta não padrão junto ao host da câmera quando necessário, por exemplo `192.0.2.25:8554`.
- Não adicione `rtsp://` ao host de uma câmera de faixa. O Lane System gera a URL RTSP automaticamente.

### Principais termos explicados

| Termo | Significado em linguagem simples |
| --- | --- |
| **Ocupação (Occupancy)** | Uma passagem completa de veículo, contêiner ou pedestre por uma faixa de portal de radiação entre os gatilhos de entrada (`GS`) e saída (`GX`). |
| **CPS (Contagens por Segundo)** | Taxa bruta de contagem do detector de radiação medida em cada intervalo de amostragem durante o fundo ou a ocupação. |
| **NSIGMA (`N-Sigma`)** | Quantos desvios-padrão (`σ`) a taxa de contagem gama atual se eleva acima da média recente de fundo; usado para acionar alarmes gama de forma consistente conforme o fundo varia. |
| **NORM (Material Radioativo de Ocorrência Natural)** | Carga benigna contendo radioisótopos naturais (como potássio-40 em fertilizantes, areia sanitária para gatos, cerâmicas ou bananas, ou séries do tório/urânio em granito e azulejos). |
| **EML (Enhanced Machine Learning) e Código `9999`** | Algoritmo para portais Rapiscan que compara janelas de energia gama baixa, média e alta para distinguir carga **NORM** benigna de fontes de ameaça concentradas. Quando o EML classifica um alarme como não ameaça, o OSCAR registra uma adjudicação automática (`Code 9999: EML Non-Threat`). |
| **Ocupação Prolongada (`Fault - Extended Occupancy`) e Código `9998`** | Quando um veículo ocupa uma faixa por pelo menos o **Limite de Ocupação Prolongada (min)** configurado (`extendedOccupancyThresholdMinutes`, `1`–`1440` min, padrão `1` min), o OSCAR publica uma observação de status `Fault - Extended Occupancy` e contabiliza a falha em relatórios/estatísticas até que a faixa seja liberada. Se essa ocupação prolongada terminar com um **alarme somente gama** (`gammaAlarm = true`, `neutronAlarm = false`), o OSCAR a suprime da fila ao vivo do Painel e registra uma adjudicação automática (`Code 9998: Extended Occupancy Gamma Alarm`). Qualquer ocupação prolongada que inclua alarme de nêutrons nunca é adjudicada automaticamente. |
| **WebID e DRF (Função de Resposta do Detector)** | **WebID** é o serviço de identificação isotópica Sandia Full Spectrum usado para analisar espectros enviados de RIIDs portáteis e portais (`.n42`, Ortec ASCII `.spe`, Ortec/Canberra binário `.spc` e `.xml`), com contingência automática de identificação local por fotopico quando o Full Spectrum está offline ou isolado (air-gapped); espectrogramas de energia gama usam por padrão a escala logarítmica `Counts (Log)` com alternância em 1 clique para `Linear`. Uma **DRF** informa ao WebID o modelo físico e a geometria do detector usado para capturar o espectro. |
| **Arquivo Diário e Códigos de Registro (`GB`, `GS`, `GA`, `NS`, `GX`, `SG1`–`SG3`, `SN1`–`SN2`)** | O registro CSV diário por faixa das mensagens brutas do RPM gravadas de forma síncrona no diário recuperável contra falhas do OSCAR (com transmissão ao vivo sem duplicar linhas no PostgreSQL ou Parquet) e servido de maneira transparente tanto a partir do diário ativo de hoje quanto dos CSVs de dias concluídos. Códigos principais: `GB`/`NB` = fundo gama/nêutron, `GS` = início de ocupação, `GC`/`NC` = perfil de contagem gama/nêutron, `GA`/`NA`/`NS` = alarme gama/nêutron, `GX` = fim de ocupação, `TT`/`TC` = falha/limpeza de violação (tamper) e `SG1`–`SG3`/`SN1`–`SN2` = parâmetros diários de configuração de hardware gama/nêutron (aplicados automaticamente ao driver Rapiscan). |
| **UUID do Evento (Event UUID)** | Identificador globalmente único (`UUID`) atribuído a cada evento de ocupação para que os operadores possam pesquisar, exportar resumos em QR e rastrear o evento exato entre relatórios e nós federados. |
| **Visão Operacional (Operational View)** | Um filtro nomeado selecionável no menu suspenso **Scoped View** na barra superior (ou via URLs `?view=<key>` / `/view/<key>`) que restringe o Painel, Eventos, Estado de Saúde, Mapa e Gerador de Relatórios de uma estação de trabalho a um grupo específico de faixas, respeitando as permissões de visão atribuídas a cada usuário. |
| **Camada Fria Parquet (`PARQUET_PRIMARY`)** | Único modo de armazenamento do OSCAR 4.6.7 sobre PostgreSQL e PostGIS. O PostgreSQL mantém uma janela ativa de preparação (staging) de 30 minutos antes que o arquivamento em segundo plano exporte automaticamente partições concluídas para arquivos Apache Parquet compactados — separando telemetria de alta taxa gravada uma única vez de arquivos de eventos compactados e pesquisáveis — enquanto arquivos diários fluem ao vivo para o diário sem armazenamento triplicado. |
| **Mídia Retida de 5 Quadros** | Para cada ocupação com alarme, o OSCAR extrai 5 capturas JPEG igualmente espaçadas (`frame-01.jpg` a `frame-05.jpg`). Após 30 dias, os quadros secundários (`01`, `02`, `04`, `05`) são descartados enquanto o quadro-chave central (`frame-03.jpg`) é preservado. |
| **OCR de Contêineres e Placas (`Vehicle OCR`)** | OCR opcional por faixa em segundo plano (desativado por padrão) que lê de forma assíncrona códigos de contêineres marítimos ISO 6346 (com verificação de dígito verificador) e placas de veículos conforme a CPU e a memória do servidor permitem. Salva recortes JPEG de evidência organizados por data junto a `frame-03.jpg` (retenção padrão de 365 dias) e preenche automaticamente **Vehicle ID** para contêineres verificados ou placas de alta confiança (`>= 85%`); quando **Alarms Only** está desmarcado, clipes sem alarme são analisados e descartados imediatamente. |
| **Carga NII (`WCO UFF 2.0` e `3.0.0`)** | Integração opcional (desativada por padrão) para arquivos comerciais de inspeção de carga por raios X (`.uff`). Os operadores podem enviar arquivos `.uff` locais em **Secondary Inspection** a qualquer momento, ou os administradores podem conectar um compartilhamento de rede somente leitura para indexação assíncrona fragmentada do mais recente para o mais antigo, visualização de radiografias de 16 bits e correlação exata ou aproximada (1 caractere) de contêiner/placa. |
| **SAN (Subject Alternative Name)** | A lista de nomes de host e endereços IP (como `oscar.local` e `192.0.2.10`) incorporada em um certificado HTTPS que o navegador verifica antes de confiar na conexão. |
| **Passkeys (WebAuthn / FIDO2) e Sessões Persistentes** | Início de sessão resistente a phishing usando Windows Hello, Touch ID, Face ID ou chaves de segurança de hardware USB/NFC (como YubiKey), verificado localmente no servidor OSCAR sem acesso à internet. Estações dedicadas permanecem conectadas após reinicializações do navegador, reinicializações do host e atualizações até o **Log Out** explícito ou revogação pelo administrador; instalações sem telefones podem usar senhas locais fortes individuais (independentes de qualquer hub Zero-Trust remoto ou credenciais SSO corporativas). |
| **Tokens de Serviço de Federação (`oscar_fed_...`)** | Credenciais com escopo definido e revogáveis (`Viewer` somente leitura ou `Operator`) criadas em um nó monitorado em **Users & Access (`/users`) -> Federation Tokens** e coladas em **Servers (`/servers?auth=bearer`)** no nó de monitoramento/sede para que sites remotos federem dados e alertas sem compartilhar senhas humanas. |
| **Backups USB (`/usb-backups`)** | Backup incremental opcional sem tempo de inatividade em um SSD NVMe USB 3.x externo (`NTFS` padrão) gerenciado a partir de **OSCAR Viewer -> USB Backups** ou `oscar usb-backup`, suportando sincronização contínua (`continual`) em segundo plano, sincronização ocasional de visita (`occasional`), ejeção segura (`eject`, `SAFE_TO_UNPLUG`), cópia delta para notebook e restauração (`usb-backup restore`). |
| **Extensões Plugáveis (`/extensions`)** | Área de trabalho do administrador (**OSCAR Viewer -> Runtime Extensions**) para enviar pacotes regionais de OCR protegidos contra atualizações, mapas-base offline Leaflet `.pmtiles`, bibliotecas personalizadas de espectroscopia, certificados CA corporativos (`.pem`/`.crt`), pacotes de políticas de adjudicação, plugins Enhanced Machine Learning (EML), compartilhamentos SMB de Carga NII e pacotes de regras/plugins SPI de **Manutenção Preditiva** — além do **Editor Visual de Limites de 20 Regras** no navegador (`/extensions?tab=diagnostics`, armazenado em `/var/lib/oscar/extensions/diagnostics/`) com redefinição em 1 clique para os padrões originais. |
| **Sandbox Prático de Treinamento (`oscar-sandbox`, `:8444`)** | Ambiente temporário isolado de prática (`sudo bash oscar.sh sandbox start` / `.\oscar.bat sandbox start`) em execução na porta HTTPS `:8444` (modo `PARQUET_PRIMARY` com arquivamento frio desativado) usando dispositivos simulados integrados Rapiscan RPM, mochila RS-350, câmera RTSP e `WebRelay-Quad`. Inclui 23 laboratórios guiados em 4 idiomas nas trilhas Operador, Supervisor e Administrador (incluindo Saúde Preditiva de Subsistemas e Triagem de Manutenção em Lote), marca cada exportação com `TRAINING SANDBOX — NON-OPERATIONAL` e apaga todos os dados de prática ao encerrar sem tocar nos registros operacionais reais. |
| **Luzes e Som do RPM (`WebRelay-Quad`)** | Integração opcional de relé de rede por faixa (desativada por padrão) para unidades ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) de coluna luminosa e contatos secos auxiliares. Suporta controle automático (**Automatic (`AUTO`)**) de alarmes (suprimindo luzes e som físicos em `Code 9999: EML Non-Threat` e opcionalmente `Code 9998`, acionando indicadores gama/nêutron em alarmes acionáveis e entrando em modo seguro ao parar), modo direto (**Pass-Through (`PASS_THROUGH`)**), silenciado (**Muted (`MUTED`)**) e controles manuais ao vivo para administradores. |
| **Proxy de Borda RPM para CAS Lado a Lado (`oscar-rpm-proxy`)** | Serviço de contêiner isolado opcional (`sudo bash oscar.sh rpm-proxy` / `.\oscar.bat rpm-proxy`) para portais que executam o OSCAR lado a lado com uma Estação Central de Alarmes (CAS) existente. Distribui `1–50` fluxos TCP de RPMs Rapiscan com latência `< 1 ms` nos modos Port-Mapped (`11601..11650`) ou Transparent Virtual-IP `:1600`, reproduz quadros de configuração em cache, mantém a CAS conectada durante reinicializações/atualizações do OSCAR e propaga desconexões físicas de RPM em `<= 4.0 s`. |
| **Painéis Personalizados (`/dashboards`)** | Área de trabalho opcional com múltiplos widgets no menu lateral que mantém inalteradas todas as páginas padrão do OSCAR. Oferece modelos iniciais (**Multi-Lane Wallboard**, **Alarm & Map Overview**, **Statistics Overview**, **Dashboard** e **Blank dashboard**), isolamento por operador/visão, importação/exportação JSON validada (`<= 512 KiB`), monitoramento global de alarme sonoro e proteções de desempenho para 50 faixas (`<= 4` widgets de vídeo ao vivo, `<= 6` gráficos ao vivo e atualização automática de estatísticas `>= 60 s`). |
| **Sistema de Detector Móvel (Mobile Detector System)** | Módulo dedicado no Console de Administração (`/admin/`) para mochilas portáteis **RS-350** (espectros de 1.024 canais + `WebID`) e detectores manuais **Kromek D5** (espectros de 4.096 canais), mantendo unidades móveis claramente separadas dos portais veiculares fixos. Registra trilhas GPS de patrulha e focos de alarme no **Mapa (`/map`)**, mantém sinais de atividade (heartbeats) online em ambientes internos/sem GPS em **Estado de Saúde (`/health`)** e renderiza espectros ao vivo em **Visão de Faixa (`/lane-view`)**. |
| **UPS e Desligamento Controlado Seguro** | Monitoramento nativo opcional de proteção de energia do host (`oscar.sh ups` no Linux; `oscar.bat ups` no Windows 11), oculto quando não configurado. Quando ativado, **Estado de Saúde (`/health`)** exibe carga de bateria, autonomia e carga elétrica em tempo real, todas as páginas do OSCAR Viewer exibem um banner **UPS Power Alert** na barra superior em caso de queda ou falha da rede elétrica e o atingimento dos limites de bateria baixa aciona um desligamento seguro ordenado e protegido para o banco de dados (drenando o OSCAR e descarregando buffers do PostgreSQL antes de desligar). |
| **Estado de Saúde de Longo Prazo (Saúde Preditiva de Subsistemas)** | Mecanismo limitado `O(1)` de consolidação horária de saúde e tendências multimês que monitora detectores de portal, câmeras, OCR, unidades móveis, rede do site, armazenamento/temperatura do host, energia UPS e controladores em fragmentos mensais compactados (`<stateDir>/subsystem-health/`) com zero índices SQL e zero consultas DuckDB nas requisições da interface. |
| **Indicador de Manutenção (`DTC`)** | Um código de diagnóstico de falha (`DIAG-...`) emitido nas severidades `ADVISORY`, `MAINTENANCE` ou `CRITICAL` quando telemetria sustentada viola regras calibradas. Cada cartão lista evidências observadas, impacto operacional, causas prováveis, verificações em campo e proveniência da regra (`Diagnosed by:` / `ruleId@version`), além de suportar Rearme Inteligente (`Snooze`, `Dismiss at Baseline`, `Resolve`). |
| **Preenchimento Retroativo Histórico (Historical Rollup Backfill)** | Indexação automática, retomável e em segundo plano (do mais recente para o mais antigo) que preenche até `120` meses (`10` anos) de consolidações horárias históricas de saúde a partir de arquivos Parquet selados em uma única thread com limite de memória (`256 MB`), cedendo prioridade ao monitoramento ao vivo e às consultas interativas. |
| **Regras de Avaliação e Consultores (Assessment Rules & Advisors)** | Arquitetura diagnóstica plugável em duas camadas inspecionada em `/health`. As **Regras de Avaliação** da Camada 1 (`SubsystemAssessmentRule`: 20 regras calibradas integradas mais plugins opcionais) detectam anomalias com limites protegidos; os **Consultores de Diagnóstico** da Camada 2 (`EquipmentDiagnosticAdvisor`) anexam verificações em campo específicas do hardware e notas de suporte especializado (reachback). |
| **Exportação de Confiabilidade da Frota (Fleet Reliability Export)** | Exportação JSON voluntária e segura para ambientes isolados (air-gap) de métricas anonimizadas de confiabilidade de equipamentos (`30`, `90` ou `365` dias) com pseudônimos de site efêmeros ou estáveis, rótulos amplos de clima/fluxo e proveniência anônima de regras. Um Portal de Verificação de Privacidade integrado valida e pré-visualiza exatamente o JSON somente leitura antes do download, garantindo que zero IPs, nomes de host, coordenadas ou registros operacionais saiam do site. |
| **Agente de Saúde do Host (`oscar host-health`)** | Coletor somente leitura de telemetria do host (`sudo bash oscar.sh host-health` no Linux; `.\oscar.bat host-health` no Windows 11) que publica um instantâneo JSON atômico (`/run/oscar-host-health/status.json`) com desgaste SMART de SSD NVMe/USB, uso de disco, temperaturas de CPU, link/erros de placa de rede (NIC) e desvio de relógio NTP sem conceder acesso privilegiado do host aos contêineres. |
| **Avaliação e Supervisão de Operadores (`OPERATOR_ASSESSMENT`)** | Consolidações mensais compactas de operadores que acompanham latência inicial de triagem, distribuição de disposições, travas de adjudicação em lote e readjudicação multiator ou revisão de supervisor (`0` aberturas de DuckDB). Alimenta os Painéis de Supervisão Local e da Visão Nacional e relatórios em streaming `OPERATOR_ASSESSMENT` em 4 formatos. |
| **Análise Operacional Multianual (`OPERATIONAL_ANALYTICS`)** | Análises instantâneas de vários anos do site (`GET /sensorhub/oscar/diagnostics/operational-analytics`) sustentadas por resumos operacionais mensais fechados em cache (`0` crescimento de índice SQL, `0` aberturas de DuckDB). Relata mapas de calor de escala de turnos `24×7`, SLAs de disponibilidade de RPM/câmera com 3 casas decimais (`99.x%`), conformidade de velocidade `> 8 kph` (excluindo artefatos `> 100 kph`) e relatórios em streaming `OPERATIONAL_ANALYTICS`. |
| **Verificação Pós-Manutenção Antes/Depois** | Comparação automática das consolidações dos 7 dias anteriores versus os 7 dias posteriores ao serviço anexada a cada anotação de serviço registrada nos escopos Faixa, Móvel, Host e Rede. Exibe selos de resultado verificado (`VERIFIED_IMPROVED`, `UNCHANGED_ESCALATE`, `WORSENED_ESCALATE`, `PENDING_POST_WINDOW`, `INSUFFICIENT_DATA`) e orientações de escalonamento em `/health` e nos relatórios `SUBSYSTEM_HEALTH`. |
| **Benchmarking de Equipamentos e Firmware Entre Sites** | Agregador de confiabilidade multi-site offline e protegido por privacidade (`POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate`, zero dados pessoais, IPs, coordenadas GPS, mídia ou texto livre) em conjunto com tendências normalizadas de confiabilidade de frota em `/national-summary`. |
| **Administração de Host Sem SSH (`/sensorhub/oscar/host-admin/*`)** | Ponte administrativa desacoplada sem `docker.sock` (`HostAdminServlet`) que permite a execução pelo navegador de 19 operações rotineiras do host em lista de permissão (política e simulação de UPS, download de CA Raiz TLS e atualização de SAN, verificação de arquivo e Retenções Legais, prontidão do host, saúde do host, logs de contêiner censurados, descoberta somente leitura de Sensor-LAN, inscrição no Hub Zero-Trust e Proxy RPM de CAS). |

## 2. Confiar no certificado do OSCAR

O OSCAR utiliza HTTPS. Uma implantação que usa seu certificado autoassinado gerado produz um aviso de privacidade no navegador até que a estação de trabalho confie nesse certificado. Uma implantação com certificado emitido por uma autoridade certificadora organizacional ou pública já confiável não exige este procedimento.

![Aviso de certificado no Chrome](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/01-certificate-warning.png)

### 2.1 Verificar antes de confiar

1. Confirme se a barra de endereços contém exatamente o nome de host do OSCAR fornecido pelo administrador.
2. Solicite ao administrador da implantação a impressão digital SHA-256 do certificado do OSCAR ou da autoridade certificadora emissora.
3. Abra os detalhes do certificado no navegador e compare a impressão digital. Interrompa imediatamente se não corresponder.

As capturas de tela usam o Chrome no Windows. A redação dos menus do navegador varia conforme a versão.

### 2.2 Exportar o certificado no Chrome no Windows

1. Abra `https://<oscar-host>/admin/`.
2. No aviso de privacidade, utilize **Avançado (Advanced)** somente após verificar que este é o servidor OSCAR esperado.
3. Abra o controle de informações do site ao lado do endereço e selecione **Detalhes do certificado (Certificate details)**.

![Abrir detalhes do certificado](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/02-certificate-details.png)

4. No visualizador de certificados, selecione o certificado no qual confiar, abra **Detalhes (Details)** e escolha **Exportar (Export)**.

![Exportar o certificado](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/03-certificate-export.png)

5. Salve-o como um certificado X.509 codificado em Base-64. Prefira uma extensão `.cer` ou `.crt`. A extensão `.download` visível no exemplo ainda pode ser importada se o Windows a reconhecer como certificado, mas `.cer` é mais clara.

![Salvar o certificado exportado](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/04-certificate-save.png)

Se a implantação usar uma autoridade certificadora privada, importe o **certificado CA** fornecido pelo administrador, e não um certificado de servidor arbitrário baixado de uma página não verificada.

### 2.3 Importá-lo no repositório de confiança do Windows

1. Abra o certificado exportado e selecione **Instalar Certificado (Install Certificate)**, ou execute `certmgr.msc`, abra **Autoridades de Certificação Raiz Confiáveis > Certificados** e selecione **Importar**.
2. Escolha **Usuário Atual (Current User)** quando a confiança for necessária apenas para o usuário conectado. Escolha **Máquina Local (Local Machine)** somente quando a política organizacional exigir confiança em todo o computador e você tiver autorização administrativa.
3. Selecione **Colocar todos os certificados no repositório a seguir** e escolha **Autoridades de Certificação Raiz Confiáveis (Trusted Root Certification Authorities)**.
4. Selecione o arquivo exportado e conclua o assistente.

![Selecionar o certificado para importação](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/05-certificate-import.png)

5. Feche todas as janelas do navegador, reabra o navegador e recarregue o OSCAR. O aviso deve desaparecer e o certificado deve constar como válido para o nome de host selecionado.

Em estações de trabalho gerenciadas, distribua a confiança pelo processo corporativo normal de gerenciamento de certificados. No macOS, importe o certificado ou a CA verificada no Acesso às Chaves (Keychain Access) e defina a política de confiança aprovada. No Linux, utilize o processo de repositório de confiança do navegador ou do sistema operacional exigido pela distribuição. O guia de implantação continua sendo a referência oficial sobre como o próprio certificado do servidor é criado ou substituído.

### 2.4 Confiar no certificado no Android (11–17 / Pixel e Samsung) e dispositivos móveis

Navegadores no Android e iOS exigem uma cadeia de certificado de CA Raiz confiável (`CA:TRUE`) (ou um túnel remoto Zero-Trust publicamente confiável com HTTPS Let's Encrypt) antes de permitir Passkeys. Em LANs privadas, inicie sessão no OSCAR uma vez com sua senha, abra **Users & Access** (`/users`) ou **Ajuda (`?`) → Manual & Video Guides** e toque em **Download HTTPS Root CA Certificate (`.crt`)**:

1. Abra **Configurações → Segurança e privacidade → Outras configurações** (no Android 17 / Pixel) **→ Mais segurança e privacidade → Segurança → Criptografia e credenciais**.
2. Toque em **Instalar um certificado → Certificado CA → Instalar mesmo assim**, desbloqueie o dispositivo e selecione `oscar-ca-certificate.crt` em **Downloads** (na Samsung: **Configurações → Segurança e privacidade → Mais configurações de segurança → Instalar do armazenamento do dispositivo → Certificado CA**).
3. **Atualização obrigatória do cache do Chrome:** Abra **Configurações → Apps → Chrome → Forçar parada**, reabra o OSCAR em uma nova guia e verifique se o ícone de aviso (`⚠️`) na barra de endereços desapareceu antes de tocar em **Add a Passkey or Security Key**. (Se o Chrome ainda mantiver em cache um aviso ignorado anteriormente, a criação do Passkey será rejeitada imediatamente.)

![Etapas de instalação do certificado CA Raiz no Android 11–17 (Pixel) e Forçar parada do Chrome](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/59-android-17-ca-certificate-import-steps.png)

## 3. Iniciar sessão e compreender o salvamento

Abra `https://<oscar-host>/admin/` e informe as credenciais de administrador criadas durante a implantação.

![Tela de login de administrador do OSCAR](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/06-login.png)

### 3.1 Idioma

Use o seletor de idioma (ou **Configurações**, indicado pelo **ícone de engrenagem**) na parte superior da interface de administração ou do OSCAR Viewer. Em telas estreitas de celular (`< 900 px`), a barra superior do OSCAR Viewer exibe um botão compacto com globo e código do idioma (por exemplo, `PT`) que abre o menu completo, mantendo o seletor também na gaveta de navegação e em **Configurações**. Inglês, espanhol, francês e grego são suportados nativamente, e a escolha é compartilhada entre as duas interfaces, entrando em vigor quando a interface de destino é carregada ou recarregada. Esta guia README abre automaticamente o manual localizado correspondente, e todos os 40 guias de vídeo offline integrados em `1080p` `30 fps` incluem faixas nativas de legendas em inglês (`en`), espanhol (`es`), francês (`fr`) e grego (`el`) que alternam automaticamente com o idioma selecionado pelo operador. Após qualquer atualização do OSCAR, abra **Ajuda (`?`) → What's New** para revisar alterações de controle relevantes ao usuário e acessar diretamente as guias de Ajuda e vídeos atualizados.

### 3.2 Console de Administração Unificado (`/admin/`), Avisos, Zona de Perigo e Log de Auditoria

O OSCAR `4.5.0+` substitui a antiga interface Vaadin `/sensorhub/admin` (`302 -> /admin/`) pelo **Console de Administração** nativo em 11 idiomas (`/admin/`). Cada alteração persiste atomicamente em `config.json` com **Save & Apply**, incluindo ocultação de segredos (`hasSecret`), **Avisos de Atenção**, **Zona de Perigo**, campos de infraestrutura bloqueados no servidor e **Log de Auditoria de Configurações** (`/admin?tab=auditLog`, `<= 10 MiB`, exportação CSV/JSON e inclusão no Pacote de Suporte).

![Admin Caution Notices, Danger Zone and Server-Locked Infrastructure Fields](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/73-admin-danger-zone-and-locked-fields.png)

![Admin Settings Audit Log](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/74-admin-settings-audit-log.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#44): Avisos de Atenção, Zona de Perigo, Campos Bloqueados e Log de Auditoria</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/44-admin-danger-zone-locked-fields-and-audit-log.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="el" label="Ελληνικά">

    <track kind="captions" src="/video-guides/captions/zh/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="zh" label="中文">
    <track kind="captions" src="/video-guides/captions/hi/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="hi" label="हिन्दी">
    <track kind="captions" src="/video-guides/captions/ar/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ar" label="العربية">
    <track kind="captions" src="/video-guides/captions/bn/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="bn" label="বাংলা">
    <track kind="captions" src="/video-guides/captions/pt/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="pt" label="Português" default>
    <track kind="captions" src="/video-guides/captions/ru/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ru" label="Русский">
    <track kind="captions" src="/video-guides/captions/ur/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ur" label="اردو">
  </video>

</details>

### 3.3 Usuários e Acesso sem equipe de TI (`/users`), Passkeys Offline, Sessões Persistentes e Inscrição em Lote por QR

Abra **Users & Access** (`/users`, indicado pelo **ícone de pessoa com engrenagem**) no menu lateral do OSCAR Viewer (ou selecione seu nome de usuário conectado na barra superior) para gerenciar contas sem editar arquivos nem usar a linha de comando:

![Usuários, Passkeys e Controle de Acesso do OSCAR](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/36-users-and-passkeys.png)

- **Permanecer Conectado Até Sair (Stay Signed In Until Log Out):** Por padrão, marcar **Keep me signed in until I log out** em `/login` mantém estações dedicadas de guarita conectadas após reinicializações do navegador, reinicializações do host e atualizações até o **Log Out** explícito ou revogação pelo administrador. Quiosques compartilhados podem alternar para a predefinição de `30m` de inatividade / `8h` de duração máxima em **Sign-In & SSO Policy**.
- **Passkeys Offline e Senhas Locais (`My Account & Passkeys`):** Qualquer usuário autenticado pode cadastrar Windows Hello, Touch ID, Face ID ou uma YubiKey USB/NFC para início de sessão offline com 1 toque, ou atualizar sua senha local (`>= 14` caracteres) para instalações sem telefones.
  - **Independente do SSO remoto:** Alterar sua senha local do OSCAR nunca afeta credenciais do Authentik / Hub Zero-Trust nem um túnel ativo de acesso remoto, e os Passkeys locais offline continuam funcionando na LAN se a conectividade WAN cair.
  - **Pré-requisitos únicos de Passkey na LAN:** O login por senha funciona tanto com nomes de domínio quanto com endereços IP de LAN, enquanto Passkeys de navegador exigem **(1)** abrir o OSCAR pelo nome de host (por exemplo `https://oscar.local` ou nomes por nó mapeados no DNS local / arquivo `hosts`) e **(2)** confiar no certificado do servidor ou da CA Raiz do site na estação cliente (consulte a Seção 2 e `DEPLOYMENT.md`). Como os Passkeys ficam vinculados ao nome de host, cadastre um Passkey adicional uma única vez caso também se conecte por uma URL remota Zero-Trust.
- **Inscrição Individual e em Lote (`Users & Roles`):** Os administradores atribuem papéis `Administrator`, `Operator` ou `Viewer` (somente leitura) e opcionalmente restringem contas a **Visões Operacionais (Operational Views)** específicas (como `north-gate`). Selecionar **Bulk Enroll (CSV / Paste)** importa uma lista CSV ou Excel (`username, role, display_name, views`) e gera o pacote **Startup Messages & 1-Tap Setup QR Codes** — incluindo uma mensagem pronta para envio, cartões imprimíveis, QR codes de uso único `/login/enroll?token=oscar_inv_...` e códigos legíveis de contingência para estações sem telefone.
- **Tokens de Serviço de Federação com Escopo (`Federation Tokens` -> `Servers`):** Em **Users & Access -> Federation Tokens**, emita um token revogável `Viewer` ou `Operator` (`oscar_fed_...`) no site monitorado. No Viewer da sede/monitoramento, abra **Servers** (`/servers?auth=bearer`, indicado pelo **ícone de nuvem**) ou clique em **Open Servers Page (Federation Token Mode)**, informe o nome de host remoto via HTTPS (`443`) e cole o token em **Federation Service Token**.
- **Hub de Federação Multi-Site Auto-Hospedado e SSO Centralizado (`Sign-In & SSO Policy`):** Implantações multi-site que precisam de acesso remoto HTTPS somente de saída e um cadastro central único de usuários podem implantar o [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub) (`./oscar-hub.sh init --domain hub.example.org` e `./oscar-hub.sh add-site <slug>`). Conecte cada nó de campo via `oscar.sh remote-access enable` (ou `oscar.bat remote-access enable`) e insira as configurações impressas de OIDC ou túnel confiável (mais a **External SSO Admin Console URL** opcional para um atalho em 1 clique em `/users`), mantendo os Passkeys e senhas locais da LAN completamente independentes.

![Inscrição de Usuários em Lote e Convites QR de 1 Toque](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/37-bulk-enroll-qr-invites.png)

![Página de Ativação de Conta por Passkey e Senha em 1 Toque](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/38-login-enroll-passkey.png)

![Tokens de Serviço de Federação e Configuração de Servidores em 1 Clique](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/39-federation-tokens-and-servers.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#19, 24.4s): Gerenciar Usuários, Convites QR em Lote, Passkeys Offline e Tokens de Federação</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/19-viewer-users-passkeys-and-access.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/19-viewer-users-passkeys-and-access.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/19-viewer-users-passkeys-and-access.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/19-viewer-users-passkeys-and-access.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/19-viewer-users-passkeys-and-access.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 3.4 Referência Integrada de Arquitetura e Rede do Site sem Segredos em 4 Níveis (`/admin?tab=siteReference`)

O OSCAR `4.5.0+` gera ao vivo uma **Referência de Arquitetura e Rede do Site** (`HTML` imprimível/PDF ou `JSON` nos 11 idiomas) via `/admin/?tab=siteReference`, `/health`, **Ajuda (`?`)** e CLI (`sudo bash oscar.sh site-reference` / `.\oscar.bat site-reference`), removendo automaticamente senhas, tokens e credenciais `user:pass@` em URLs RTSP:

- **Nível 1 — Visão Geral do Site:** Identidade, versão, modo de implantação, diagrama SVG automático, totais de ativos e saúde geral.
- **Nível 2 — Visões Operacionais / Portões e Pistas:** Mapeamento de cada visão com seus RPMs, câmeras, WebRelay, OCR e status ao vivo.
- **Nível 3 — Inventário Completo de Rede e Sensores:** Todos os RPMs, câmeras (URL sanitizada), WebRelay, detectores móveis (`RS-350` / `OSCAR-MIKE`), compartilhamentos Cargo UFF e descoberta automática em `ModuleRegistry`.
- **Nível 4 — Infraestrutura, Armazenamento, Matriz de Portas e Referência Rápida:** Hardware do host, `PARQUET_PRIMARY` + PostgreSQL, backup USB/UPS, matriz de portas, contas por função (somente usuários e funções) e guia rápido de 1 página.

![Referência de Arquitetura e Rede do Site sem Segredos em 4 Níveis no /admin](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/71-unified-admin-site-reference.png)

## 4. Configurar o Módulo de Serviço do OSCAR

Abra **`/admin/`** e selecione a aba **Serviço OSCAR**.

![Configuração geral do Módulo de Serviço do OSCAR](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/14-service-general.png)

### 4.1 Guia Geral (General)

| Campo | Significado e orientação |
| --- | --- |
| Module Class | Implementação Java selecionada para o módulo. Trate como gerenciado pelo sistema. |
| Module Name | Nome legível exibido na árvore de administração. |
| Module ID | ID único no registro local. Mantenha o valor gerado, salvo em uma migração controlada. |
| Description | Descrição opcional do administrador. |
| Spreadsheet Config Path | Envia imediatamente uma configuração de faixas em CSV. **Download** exporta as faixas carregadas no momento como `config.csv`; fica indisponível quando nenhuma faixa está carregada. |
| EML Plugin Path | Envia um arquivo de plugin externo LLNL EML ou um plugin de algoritmo personalizado de avaliação de alarmes (`.jar`, `.tar.gz`, `.tgz` ou `.zip`) para o estado privado do OSCAR (`/var/lib/oscar/eml-plugin/`) e o ativa a quente nas faixas Rapiscan onde **EML Analysis** (`EMLEnabled=true`) está habilitado. O OSCAR não distribui o EML; empacote um arquivo `EML-VM250-*.tar.gz` autorizado pelo site em um único JAR enviável com `tools/package-eml-jar.sh` (ou `tools/package-eml-jar.ps1`), envie o arquivo diretamente ou envie um JAR de algoritmo personalizado (consulte `docs/EML_INTEGRATION.md`). |
| Node ID | Identificador único obrigatório para este nó OSCAR. Siga a convenção de nomenclatura do site e não o reutilize em outro nó. |
| Database ID | Banco de dados de sistema de observações utilizado pelo OSCAR. Se ficar em branco, as estatísticas usam o banco federado, mas as tarefas de limpeza/exportação específicas de banco só iniciam quando um banco de dados é selecionado explicitamente. |
| WebID API Root | URL base da API Sandia Full Spectrum Web ID. O padrão é `https://full-spectrum.sandia.gov/api/v1`. Use um endpoint local aprovado em implantações isoladas ou deixe em branco para desativar a criação do cliente Web ID. |
| Stats Frequency (min) | Intervalo, em minutos, no qual as estatísticas são publicadas. O padrão é 60. |
| Delegate Observation Lifecycle to Database | Ative quando o banco em camadas configurado gerenciar a retenção quente/fria de observações. O OSCAR ainda executa a manutenção de status de conexão e de arquivos diários controlada por manifesto. |
| Daily File Purge Work Limit | Número máximo de janelas de observação de compatibilidade faixa/dia processadas em cada execução agendada de recuperação, incluindo retentativa horária. Padrão: 50. |
| Auto Start | Inicia o Módulo de Serviço do OSCAR quando o nó é carregado. Normalmente deve permanecer ativado em implantações operacionais. |

O serviço requer um **Bucket Storage Service** iniciado. Se o módulo informar que não encontra o serviço de buckets, inicie e verifique **Services > Bucket Storage Service** e depois reinicialize ou reinicie o Módulo de Serviço do OSCAR.

### 4.2 Guia Site Diagram Config

Esta guia seleciona um arquivo PNG/JPG/JPEG e atribui seus limites geográficos inferior esquerdo e superior direito. A Seção 5 traz o procedimento completo.

### 4.3 Guia Video Retention Config

| Campo | Padrão | Comportamento |
| --- | ---: | --- |
| Age Before Five-Frame Retention (days) | 0 | Idade mínima antes de o vídeo de origem de uma ocupação tornar-se elegível para conversão em exatamente cinco JPEGs retidos. Zero torna clipes concluídos imediatamente elegíveis para conversão assíncrona. |
| Video Query Period (minutes) | 5 | Intervalo entre buscas por novos vídeos de ocupação elegíveis; também define a largura máxima de tempo de evento de cada consulta ao banco de dados. |
| Maximum Retention Catch-up (hours) | 6 | Amplitude máxima de tempo histórico de eventos processada em um ciclo. O backlog restante é retomado a partir de um cursor durável. |
| Late-arrival Allowance (hours) | 24 | Atraso antes que o cursor contíguo de chegada tardia finalize um carimbo de data/hora de evento. Gravações dentro dessa margem não podem ser puladas. |
| Late-arrival Sweep Period (minutes) | 360 | Atraso mínimo entre verificações por uma fronteira segura atrasada mais recente. Uma varredura congelada interrompida é retomada no ciclo seguinte de cinco minutos. |
| Late-arrival Catch-up per Cycle (hours) | 2 | Porção máxima de uma varredura atrasada ativa processada em um ciclo; o trabalho é dividido em janelas de banco de cinco minutos. |
| Historical Reconciliation per Cycle (hours) | 24 | Porção máxima de uma varredura completa congelada de histórico processada em um ciclo. O progresso ativo e o limite final congelado sobrevivem a reinicializações. |
| Historical Reconciliation Period (hours) | 24 | Atraso após uma varredura completa de histórico antes de reiniciar na ocupação elegível mais antiga. Isso recupera gravações mais tardias que a margem de chegada tardia. |
| Occupancy Stream Refresh Period (minutes) | 15 | Frequência para resolver nomes de saída de ocupação para IDs de datastream em cache usados diretamente pelas consultas de observação. |
| Media Maintenance Work Limit | 200 | Máximo de entradas de reconciliação de catálogo, retentativa fragmentada e ciclo de vida de origem inspecionadas em um ciclo. |
| Media Metadata Reclamation Work Limit | 200 | Máximo de blocos horários UTC de observações processadas com endereçamento direto recuperados em um ciclo, incluindo horas ausentes. A recuperação nunca ultrapassa o cursor atrasado durável nem o corte atual. Cada hora equivale a doze sondagens fixas de cinco minutos, não a uma contagem de ocupações. |
| Enable Frame Retention | ativado | Quando ativado, clipes antigos são convertidos no conjunto exato de cinco JPEGs retidos. Quando desativado, clipes elegíveis usam o comportamento legado de exclusão. |
| Retained Frame Count | 5 | O esquema v1 exige exatamente cinco quando a retenção de quadros está ativada. |
| Retained JPEG Quality | 85 | Qualidade de codificação JPEG sRGB de linha de base, de 1 a 100. |
| Source Rollback Grace (hours) | 24 | Tempo mínimo em que o clipe original permanece disponível depois que todos os cinco JPEGs e seu manifesto são confirmados. |

Essas configurações afetam o vídeo histórico de ocupações, não a configuração do fluxo ao vivo. O scanner utiliza um cursor de avanço durável e nunca reescaneia todo o histórico a cada intervalo. Tarefas de mídia com falha e limpeza de origem após a carência de reversão usam índices separados, limitados e duráveis. O cursor atrasado e a reconciliação completa congelada recorrente tornam ocupações tardias ou anteriormente não catalogadas eventualmente visíveis sem varredura ilimitada na reinicialização nem fronteira móvel que ultrapasse o reparo. Após um ajuste retroativo de relógio, varreduras congeladas ativas pausam no corte de elegibilidade atual sem perder seu término durável. Um fluxo sem intervalo utilizável de tempo de resultado é sondado diretamente; a descoberta inicial recua com segurança para a época apenas quando esse fluxo possui uma ocupação elegível, em vez de confiar no intervalo mais recente de outro fluxo. Um fluxo vazio sem intervalo não força esse recuo. Com os padrões, um clipe concluído fica imediatamente elegível e o trabalhador agendado de retenção o converte de forma assíncrona. O MP4 de origem é mantido por pelo menos 24 horas após a publicação bem-sucedida, de modo que a exclusão normal da origem não ocorre antes desse prazo relativo à publicação. Os cinco JPEGs permanecem como representação retida de evidência. Selecione valores que atendam à política de retenção de evidências do site antes de ativar a limpeza.

Fixtures descartáveis de regressão podem reduzir deliberadamente o período de consulta para 1 minuto para acelerar testes determinísticos. Trata-se de uma substituição exclusiva para testes; o padrão de produção do período de consulta permanece em 5 minutos.

### 4.4 Guia Storage Pressure Retention Config

| Campo | Padrão | Comportamento |
| --- | ---: | --- |
| Early secondary-frame prune usage (%) | 75 | Nesse limite (antes que a exclusão completa de mídia comece em 85%), o OSCAR descarta quadros não primários (`frame-01`, `frame-02`, `frame-04`, `frame-05`) preservando o quadro central primário de cada evento (`frame-03.jpg`) e os recortes de evidência de OCR (`0` desativa o descarte antecipado). |
| Trigger usage (%) | 85 | A limpeza começa quando o sistema de arquivos que contém **Storage path** atinge este percentual. Deve ser maior que o alvo e menor ou igual a 100. |
| Target usage (%) | 80 | A limpeza continua até que o uso atinja este percentual ou não restem arquivos elegíveis. |
| Check period (minutes) | 1 | Frequência das verificações do sistema de arquivos; deve ser maior que zero. |
| Minimum object age (minutes) | 10 | Arquivos mais recentes que este valor ficam protegidos contra limpeza por pressão; não pode ser negativo. |
| Maximum media sets per cycle | 200 | Limita as entradas de índice direto inspecionadas em um ciclo. A fila durável retoma o trabalho restante após reinicialização ou no próximo ciclo. |
| Storage path | `files` | Caminho do sistema de arquivos cujo uso controla a limpeza. Não pode estar vazio e deve identificar o volume real de arquivos do OSCAR. |

A limpeza por pressão remove objetos elegíveis apenas do bucket `videos` em ordem de publicação, sem percorrer toda a árvore de diretórios. Junto com a limpeza de mídia, o arquivo frio Parquet protege automaticamente a folga em disco quando o uso do disco de arquivo atinge `85%` (alvo `80%`). Ele recupera arquivos de telemetria bruta com mais de `365 dias` (ou `30 dias` em uso crítico `>= 92%`) protegendo **100% dos eventos, adjudicações, retenções legais, exportações CSV diárias e registros de último estado**. Backups automáticos com carimbo de data/hora `config.json.bak.*` rotacionam até o limite de `25` arquivos preservando backups nomeados manualmente. Configure também monitoramento de armazenamento no sistema operacional — este recurso é um controle emergencial de pressão, não uma política de backup.

O OSCAR rastreia observações processadas e mídias removidas por pressão usando índices internos compactos com soma de verificação armazenados em `videos/retained-media/v1`, de modo que a reconciliação histórica nunca recrie mídias excluídas intencionalmente. Faça sempre backup e restauração do diretório `videos/retained-media/v1` completo junto com o banco de dados como uma única unidade, e nunca execute um binário antigo do OSCAR sobre uma árvore de armazenamento 4.4.5.

### 4.5 Guia Subsystem Diagnostics Config

Em **Services > OSCAR Service Module > Subsystem Diagnostics Config** (`subsystemDiagnosticsConfig`), os administradores controlam o Estado de Saúde de Longo Prazo (`enabled = true`), a retenção quente em RAM das consolidações (`hotRingDays = 90`, limitado a `7..365`), a cadência de avaliação (`evaluationIntervalMinutes = 15`), a cadência de gravação em disco (`flushIntervalMinutes = 5`), o piso de normalização entre pares (`peerNormalizationMinLanes = 4`) e o preenchimento retroativo Parquet do mais recente para o mais antigo (`backfillEnabled = true`, `backfillMaxMonths = 120`, `backfillInitialDelaySeconds = 45`, `backfillInterBatchPauseMs = 750`).

Para ajustar ou suprimir visualmente indicadores da Camada 1 sem editar JSON, use o **Editor Visual de Limites de 20 Regras** no navegador em **OSCAR Viewer -> Runtime Extensions -> Predictive Maintenance** (`/extensions?tab=diagnostics`). Os administradores também podem inserir IDs de regras separados por vírgula em **Disabled Assessment Rule IDs** (`disabledRuleIds`) ou um mapa JSON validado de substituições em **Assessment Rule Parameter Overrides (JSON)** (`ruleParameterOverridesJson`); substituições numéricas fora do intervalo são ajustadas automaticamente para limites seguros. Consulte a Seção 8.7 para todos os 20 indicadores integrados e o [Guia do Desenvolvedor de Saúde Preditiva de Subsistemas](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md) para limites exatos e SPIs `ServiceLoader` personalizados.

### Códigos de disposição personalizados

Na configuração do Módulo de Serviço do OSCAR, adicione entradas em **Custom Disposition Codes** (`customAdjudicationCodes`). Cada entrada precisa de um inteiro `code` único maior que 11 (excluindo `9998`, reservado para adjudicações automáticas de **Extended Occupancy Gamma Alarm**, e `9999`, reservado para adjudicações automáticas de **EML Non-Threat**) e um `label` não vazio. Os códigos 0–11 permanecem integrados e não podem ser substituídos. Por exemplo:

```json
"customAdjudicationCodes": [{"code": 12, "label": "Local review completed"}]
```

Aplique a configuração do serviço antes de enviar `adjudicationCode: 12`. As faixas usam a configuração atual do serviço ao verificar cada envio; códigos não configurados são rejeitados. Remover um código personalizado impede novos envios com esse código e mantém inalteradas as adjudicações existentes. O serviço publica essas opções somente após a conclusão do registro do sistema e do banco de dados, inclusive após alterações de configuração. O Viewer lê o datastream `adjudicationCodes` e oferece as opções junto aos códigos integrados nos formulários de detalhes, pré-visualização do painel e adjudicação em lote. O Viewer inscreve-se na saída de disposições por meio do cliente MQTT compartilhado e lê a última observação uma única vez para o estado inicial. Adições, edições e remoções publicadas atualizam seletores abertos imediatamente, sem sondagem periódica (polling) nem recarregamento da página. As inscrições são desconectadas quando o componente é removido ou seus nós de destino mudam. Reabrir a lista tenta novamente inscrições com falha ou fluxos ausentes. Seleções em lote abrangendo vários nós oferecem apenas códigos personalizados cujos números e rótulos coincidam em todos os nós de destino.

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#04, 12.3s): Configurar Retenção do Serviço OSCAR e Códigos de Disposição Personalizados</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/04-admin-oscar-service-and-custom-codes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/04-admin-oscar-service-and-custom-codes.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/04-admin-oscar-service-and-custom-codes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/04-admin-oscar-service-and-custom-codes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/04-admin-oscar-service-and-custom-codes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#07, 11.8s): Enviar Plugin Externo EML VM-250 e Ativar EML por Faixa</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 5. Criar e enviar um diagrama de site georreferenciado

O diagrama do site é uma imagem retangular orientada para o norte mapeada linearmente entre dois cantos geográficos. O OSCAR exibe o OSM por padrão quando ele está acessível e nenhum diagrama está configurado. Quando um diagrama válido é configurado, o Viewer ajusta o mapa aos seus limites e renderiza o diagrama como a camada raster superior; os marcadores de faixa são renderizados acima dele.

### 5.1 Abrir o formulário

1. Abra **Services > OSCAR Service Module > Site Diagram Config**.
2. Se a configuração opcional estiver ausente, selecione **Add**.

![Configuração de diagrama de site vazia](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/07-site-diagram-empty.png)

O formulário contém o envio de imagem e dois pares de coordenadas.

![Campos do diagrama do site](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/08-site-diagram-fields.png)

### 5.2 Preparar a imagem

1. Abra uma fonte aprovada de mapeamento ou planta do site. Se usar o Google Maps, siga seus termos e a política da organização para imagens capturadas.
2. Use uma visualização orientada ao norte e sem inclinação. Não rotacione nem aplique inclinação em perspectiva ao mapa; o modelo de georreferenciamento do OSCAR é um retângulo alinhado aos eixos.
3. Enquadre o menor retângulo que inclua a área operacional e todas as faixas planejadas. Um retângulo ajustado proporciona o melhor zoom padrão.
4. Capture apenas o retângulo de mapa desejado e salve como `.png`, `.jpg` ou `.jpeg`.

![Mapa de origem enquadrado para captura](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/09-source-map.png)

![Diagrama de site recortado](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/10-cropped-site-diagram.png)

Evite bordas do navegador, menus, cursores e margens grandes no recorte. Rótulos e marcadores já presentes na imagem são pixels, não marcadores de faixa do OSCAR.

### 5.3 Obter os limites

Registre as coordenadas exatas dos cantos da imagem:

- **Site Lower Left Bound**: canto sudoeste (`latitude`, `longitude`).
- **Site Upper Right Bound**: canto nordeste (`latitude`, `longitude`).

No Google Maps, clique com o botão direito em um ponto para exibir e copiar sua coordenada em graus decimais. Repita nos dois cantos opostos que correspondem ao recorte.

![Copiar uma coordenada de canto](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/11-corner-coordinate.png)

Verifique a coerência dos valores antes de enviar:

- a latitude superior direita é maior (mais ao norte) que a latitude inferior esquerda;
- a longitude superior direita é maior (mais a leste) que a longitude inferior esquerda — no exemplo de um site nos EUA, é o número menos negativo;
- nenhum dos pares é `0, 0`; e
- o retângulo não é tão grande a ponto de a instalação ocupar apenas uma pequena porção dele.

### 5.4 Enviar e persistir

1. Selecione a imagem com **Choose File**.
2. Insira todos os quatro valores de limite antes de selecionar **Upload**.

![Limites do diagrama do site preenchidos](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/12-site-bounds-entered.png)

3. Selecione **Upload**. Aguarde a mensagem verde de sucesso.

![Envio bem-sucedido do diagrama do site](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/13-site-upload-success.png)

4. Selecione **Salvar e aplicar (`Save & Apply`)**.
5. Abra ou recarregue o OSCAR Viewer e verifique se a imagem se alinha ao mapa e preenche a extensão inicial do mapa.

Enviar outra imagem válida substitui a referência do diagrama ativo; isso não altera as coordenadas das faixas. Se o envio relatar limites inválidos ou ausentes, corrija a ordem e o intervalo das coordenadas antes de tentar novamente.

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#06, 14.9s): Configurar um Lane System e um Diagrama de Site Georreferenciado</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 6. Importar ou exportar faixas com `config.csv`

A importação em lote é o método preferencial para criar várias faixas. Para um site existente, utilize primeiro **Download** para obter um modelo exato gerado a partir das faixas carregadas. Trate o arquivo como confidencial, pois os nomes de usuário e senhas das câmeras exportados estão em texto simples.

### 6.1 Fluxo de envio

1. Abra **Services > OSCAR Service Module > General**.
2. Em **Spreadsheet Config Path**, selecione um arquivo `.csv`.

![Selecionar um CSV de faixas](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/15-csv-selected.png)

3. Selecione **Upload** e aguarde a mensagem de sucesso.

![Envio bem-sucedido de CSV](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/16-csv-upload-success.png)

4. Abra **Sensors** e inspecione cada nova faixa e seus submódulos de RPM/câmera gerados. O carregamento é assíncrono, portanto aguarde o tempo necessário para que todas as linhas apareçam.
5. Corrija eventuais valores por faixa, clique em **Salvar e aplicar (`Save & Apply`)** e aguarde **SensorHub Configuration Saved**. Abrir a caixa de confirmação sem selecionar **Yes** não salva. Até que o Save global seja concluído com sucesso, as faixas importadas existem apenas em memória e podem desaparecer na reinicialização.
6. Durante a janela planejada de verificação, reinicie o OSCAR com o comando de implantação suportado, inicie sessão novamente e confirme que cada faixa esperada e seus filhos RPM/câmera reaparecem em **Sensors**. Não considere a importação concluída até que ela passe por essa verificação de reinicialização.

![Faixas importadas em Sensors](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/17-sensors-overview.png)

Uma linha enviada é ignorada quando seu `UniqueID` já pertence a um Lane System carregado. Faixas existentes não são sobrescritas. Garanta também que `UniqueID` seja único dentro do arquivo enviado; linhas duplicadas no mesmo arquivo não são um mecanismo suportado de atualização. A análise sintática ocorre antes do carregamento dos módulos, mas a inicialização dos módulos filhos é assíncrona, de modo que uma falha em um dispositivo pode afetar uma faixa importada sem reverter faixas já aceitas.

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#05, 10.6s): Sincronizar Configuração de Planilha Multi-Faixa (config.csv)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/05-admin-lane-spreadsheet-sync.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/05-admin-lane-spreadsheet-sync.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/05-admin-lane-spreadsheet-sync.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/05-admin-lane-spreadsheet-sync.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/05-admin-lane-spreadsheet-sync.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 6.2 Esquema exato

O esquema atual possui 14 cabeçalhos principais obrigatórios, sensíveis a maiúsculas e minúsculas, exatamente nesta ordem. `OperationalViews` é a sexta coluna:

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth
```

As importações mantêm compatibilidade retroativa com o esquema legado de 13 cabeçalhos que omite `OperationalViews`; essas faixas não recebem atribuições de visão operacional. Novas exportações sempre usam o esquema de 14 cabeçalhos. Com o cabeçalho atual, toda linha deve incluir a célula `OperationalViews`, embora seu valor possa ficar vazio.

Em seguida, inclua pelo menos um grupo de câmera de seis colunas. Use um grupo `CameraType0` vazio quando a faixa não tiver câmera; números adicionais de câmera devem permanecer sequenciais:

```csv
CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0
CameraType1,CameraHost1,CameraPath1,Codec1,Username1,Password1
```

Cada grupo de câmera também aceita uma 7.ª coluna opcional, `LowBitrateStreamPath0` (ou apelido `SubstreamPath0`, incrementando sequencialmente por câmera), para ativar o HLS com taxa de bits adaptável (ABR) de fluxo duplo. As exportações CSV incluem essa coluna somente quando ao menos uma câmera de faixa configura um subfluxo.

O analisador CSV não impõe limite fixo para grupos sequenciais de câmera, mas o host deve ser dimensionado para o número total de fluxos do site. A galeria de mídia retida de cinco quadros limita cada evento a `8` câmeras, `120` megapixels e `64 MiB` nos cinco quadros por câmera (até `8` câmeras por faixa em `1080p`, `4` em `5 MP` `3072×1728` ou `2` em `4K` `3840×2160`). Cada linha de dados deve ter exatamente o mesmo número de células que o cabeçalho. O importador usa um delimitador simples de vírgula: não coloque vírgulas nem quebras de linha dentro dos valores, mesmo entre aspas. Use células vazias sem aspas.

### 6.3 Colunas de faixa e RPM

| Coluna | Obrigatória | Valor aceito e efeito |
| --- | --- | --- |
| `Name` | sim | Nome de exibição. A inicialização da faixa rejeita nomes com mais de 12 caracteres. |
| `UniqueID` | sim | Identificador estável da faixa. Não o reutilize. Um sufixo simples torna-se uma URN de faixa do OSCAR. |
| `AutoStart` | sim | `true` ou `false`. A análise booleana Java trata apenas `true` (sem distinção de maiúsculas/minúsculas) como verdadeiro. |
| `Latitude` / `Longitude` | em conjunto | Graus decimais WGS 84. Deixe ambas vazias para omitir a localização fixa. |
| `OperationalViews` | não | Chaves de visão de estação de trabalho separadas por ponto e vírgula, por exemplo `north-gate;secondary`. Cada chave deve ter de 1 a 63 letras ASCII minúsculas (`a`–`z`), números ou hifens e não pode começar nem terminar com hífen. Deixe vazio para não atribuir visão com escopo. |
| `RPMConfigType` | não | Vazio para nenhum RPM inicial, ou `Aspect`, `Rapiscan` ou `RS350` (sem distinção de maiúsculas/minúsculas). |
| `RPMHost` | com RPM | Endereço IP ou nome DNS do RPM. |
| `RPMPort` | com RPM | Porta TCP inteira. |
| `AspectAddressStart` / `AspectAddressEnd` | somente Aspect | Faixa inclusiva de varredura de endereços Modbus; ambos inteiros. Os padrões no formulário manual são de 1 a 32. |
| `EMLEnabled` | somente Rapiscan | `true` apenas para uma faixa VM250/EML; caso contrário `false`. |
| `EMLCollimated` | somente Rapiscan | `true` ou `false` para status de colimação. |
| `LaneWidth` | somente Rapiscan | Largura da faixa em metros. Forneça um número válido mesmo quando o EML estiver desativado; o padrão do formulário manual é 4.82. |

### 6.4 Colunas de câmera

| Coluna | Valor aceito e efeito |
| --- | --- |
| `CameraTypeN` | Vazio para nenhuma câmera neste índice, ou `Sony`, `Axis` ou `Custom` (sem distinção de maiúsculas/minúsculas). |
| `CameraHostN` | IP/nome DNS obrigatório e não vazio da câmera. Inclua `:port` quando uma porta RTSP não padrão for necessária. Não inclua `rtsp://`. |
| `CameraPathN` | Usado apenas por Custom. Comece com `/`, por exemplo `/stream1`. Sony e Axis geram seus caminhos automaticamente. |
| `CodecN` | Usado apenas por Axis. `H264`/`H.264` seleciona H.264; `MJPEG`/`JPEG` seleciona Motion JPEG. |
| `UsernameN` / `PasswordN` | Credenciais da câmera quando exigidas. Proteja o CSV e exclua cópias desprotegidas após a importação. |
| `LowBitrateStreamPathN` (opcional; apelido `SubstreamPathN`) | 7.ª coluna opcional para o caminho RTSP do subfluxo H.264 nativo de baixa taxa de bits da câmera (por exemplo, `/cam_01_low` ou `/Streaming/Channels/102`) ou uma URL `rtsp://` completa. Ativa o HLS ABR de fluxo duplo sob demanda com zero soquetes ociosos e zero transcodificação por software no servidor; deixe vazia ou omita em câmeras de fluxo único. |

O esquema CSV não expõe **Camera Video Buffer Length**; câmeras importadas via CSV usam seu valor padrão `0`. Ajuste esse valor posteriormente na configuração do módulo filho da câmera se o site precisar de buffer.

### 6.5 Exemplos mínimos

Uma faixa Rapiscan com uma câmera Axis:

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth,CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0
Lane01,lane01,true,35.8858,-84.2121,north-gate,Rapiscan,192.0.2.10,1601,,,false,false,4.82,Axis,192.0.2.20,,H264,operator,replace-me
```

Uma faixa Aspect com duas câmeras:

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth,CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0,CameraType1,CameraHost1,CameraPath1,Codec1,Username1,Password1
Lane02,lane02,true,35.8859,-84.2119,north-gate;secondary,Aspect,192.0.2.11,502,1,32,,,,Sony,192.0.2.21,,,operator,replace-me,Custom,192.0.2.22:8554,/stream1,,operator,replace-me
```

Substitua todos os endereços e credenciais de exemplo. Evite recursos de editores de planilhas que reformatam silenciosamente identificadores, booleanos ou coordenadas decimais.

### 6.6 Proxy de Borda RPM Rapiscan opcional para CAS lado a lado (`oscar-rpm-proxy`)

Portais que operam o OSCAR lado a lado com uma Estação Central de Alarmes (CAS) existente podem distribuir `1–50` fluxos TCP de RPMs Rapiscan em tempo real (latência `< 1 ms`) dentro de um contêiner `oscar-rpm-proxy` isolado (`sudo bash oscar.sh rpm-proxy` no Ubuntu Server 24.04 / 26.04 LTS ou `.\oscar.bat rpm-proxy` no Windows 11 + WSL 2). Reinicializações ou atualizações do OSCAR nunca interrompem a CAS. O proxy oferece suporte ao **modo Port-Mapped** (`11601..11650`) e ao **modo Ubuntu Transparent Virtual-IP `:1600`**, reprodução automática de configurações `SG1..SG3` / `SN1..SN2`, enquadramento alinhado por linha e detecção de desconexão em `<= 4 s`:

- **Ubuntu Server 24.04:** `sudo bash oscar.sh rpm-proxy configure --from-csv config.csv --emit-oscar-csv oscar-proxied-lanes.csv && sudo bash oscar.sh rpm-proxy start`
- **Windows 11 + WSL 2:** `.\oscar.bat rpm-proxy configure --from-csv config.csv --emit-oscar-csv oscar-proxied-lanes.csv` seguido de `.\oscar.bat rpm-proxy start`

Envie o arquivo `oscar-proxied-lanes.csv` gerado para o OSCAR (**`/admin/` → Lanes & CSV → Import CSV → Confirm & Import**) para que o OSCAR se conecte aos ouvintes locais do `oscar-rpm-proxy` enquanto a CAS existente permanece ininterrupta.

## 7. Criar um Lane System manualmente

A criação manual é útil para uma única faixa, hardware incomum ou solução de problemas. Sites com muitas faixas normalmente devem usar o fluxo de CSV e depois revisar cada faixa.

### 7.1 Adicionar, configurar ou desativar uma faixa em `/admin/`

No **Console de Administração** (`/admin/`), abra **Faixas e CSV** e clique em **Adicionar Faixa** (ou **Todos os Módulos** → **Adicionar Módulo**). Excluir/desativar uma faixa (`4.5.5+`) oculta-a imediatamente do **Mapa** (`/map`), **Painel** e **Estado de Saúde**, mantendo 100% dos eventos, alarmes, espectros N42 e relatórios históricos no **Log de Eventos** e **Relatórios**.

![Menu de contexto de Sensors](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/20-lane-context-menu.png)

Selecione **Lane System** no seletor de módulos.

![Seletor de tipo de módulo](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/21-module-picker.png)

O seletor exibe todos os tipos compatíveis instalados. A compilação ilustrada inclui:

| Tipo | Uso |
| --- | --- |
| Lane System | Módulo pai para um RPM e uma ou mais câmeras de faixa; use para faixas normais do OSCAR. |
| Mobile Detector System | Mochila rastreável RS-350 ou detector portátil Kromek D5 com trilhas GPS ao vivo no mapa, pop-ups de alarme e espectroscopia (oculta câmera de portal fixo, OCR, Ocupação Prolongada e opções WebRelay). |
| Aspect Sensor Driver | Driver direto de RPM Aspect, normalmente gerado dentro de uma faixa. |
| Rapiscan Sensor Driver | Driver direto de RPM Rapiscan, normalmente gerado dentro de uma faixa. |
| RS-350 Radiation Sensor Driver | Driver direto RS-350; uma faixa também cria o processo de ocupação de suporte. |
| FFmpeg Video Driver | Driver direto de câmera compatível com FFmpeg, normalmente gerado dentro de uma faixa. |
| RTSP/RTP Camera Driver | Integração genérica de câmera RTSP/RTP; não corresponde ao modelo de fabricante do Lane System. |
| Driver de Telefone OSCAR-MIKE | Driver HTTPS para unidades Android OSCAR-MIKE (normalmente criado dentro de um Sistema de Detector Móvel). |
| SWE Virtual Sensor | Sensor genérico construído a partir de dados SWE/OSH existentes. |
| Sensor System | Sistema pai genérico sem o comportamento do OSCAR Lane System. |

A lista disponível pode variar conforme os pacotes instalados. Para configuração comum de faixas, selecione **Lane System** e use sua configuração inicial para gerar os módulos filhos suportados.

### 7.2 Guia Geral (General)

![Campos gerais de um novo Lane System](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/22-lane-general.png)

| Campo | Orientação |
| --- | --- |
| Module Class | Implementação gerenciada pelo sistema do Lane System. |
| Module Name | Nome de exibição obrigatório, máximo de 12 caracteres. Use uma convenção estável do site, como `Lane01`. |
| Module ID | ID de registro local gerado. Não copie o valor de outro módulo. |
| Description | Descrição opcional do operador. |
| SensorML URL | URL opcional para uma descrição SensorML base. Deixe em branco, a menos que o site mantenha uma. |
| Unique ID | ID estável obrigatório. Um sufixo como `lane01` torna-se `urn:osh:system:lane:lane01`; uma URN completa é aceita. Evite espaços e nunca reutilize o ID de uma faixa desativada sem um plano de migração. |
| Last Updated | Carimbo de data/hora da última atualização da descrição SensorML; normalmente deixado gerenciado pelo sistema/vazio, a menos que seja usado SensorML externo. |
| Auto Start | Inicia a faixa automaticamente quando a configuração é carregada. Ative para faixas operacionais após verificar a configuração. |
| Operational View Keys | Lista opcional de chaves de visão de estação de trabalho autorizadas a exibir esta faixa. Adicione cada chave separadamente; use de 1 a 63 letras ASCII minúsculas (`a`–`z`), números ou hifens, sem hífen inicial nem final. Deixe vazio quando a faixa não deve ter atribuição de visão com escopo. |
| Extended Occupancy Threshold (min) | Duração em minutos (`1`–`1440`, padrão `1`) antes que uma ocupação ativa publique uma observação de status `Fault - Extended Occupancy` e incremente a contagem de falhas `Ext-Occ` da faixa. Quando uma ocupação prolongada termina com alarme somente gama (sem alarme de nêutrons), o OSCAR a suprime da fila ao vivo do Painel e a adjudica automaticamente como **Code 9998: Extended Occupancy Gamma Alarm**. |
| Vehicle OCR | Reconhecimento opcional por faixa de contêineres e placas de veículos (desativado por padrão, com zero sobrecarga em tempo de execução quando desligado). Consulte a seção 7.5 para opções de ajuste do OCR por faixa. |
| RPM Lights & Sound (`WebRelay-Quad`) | Configurações opcionais por faixa de ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) (desativado por padrão): `Operating Mode` (`AUTO`, `PASS_THROUGH`, `MUTED`), `Suppress Extended Occupancy Gamma (Code 9998)`, parâmetros de host e temporização do relé primário/auxiliar, controles manuais ao vivo **Lights & Sound** (**ícone de megafone**) no Admin Console (`/admin/`) e no Viewer e preservação de ida e volta em `config.csv`. |
| Delete Data on Lane Removal | Desativado por padrão para que a desativação de uma faixa preserve todos os registros históricos (Registro de Eventos, alarmes, espectros N42 e relatórios). Ative apenas se desejar excluir intencionalmente os registros históricos ao remover a faixa. |
| Data Source Info | Metadados herdados opcionais exibidos por algumas compilações; use apenas quando o modelo SensorML/fonte de dados do site exigir. |

![Controle físico de Luzes e Som do RPM por faixa (WebRelay-Quad)](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/53-lane-webrelay-lights-and-sound.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#29): Configurar e Controlar Luzes e Som Físicos do RPM por Faixa (WebRelay-Quad)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/29-lane-webrelay-lights-and-sound.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/29-lane-webrelay-lights-and-sound.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/29-lane-webrelay-lights-and-sound.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/29-lane-webrelay-lights-and-sound.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/29-lane-webrelay-lights-and-sound.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 7.3 Guia Fixed Location

Informe a latitude, a longitude e a altitude opcional da faixa (altura acima do elipsoide WGS 84, em metros).

Se um diagrama de site válido já tiver sido enviado, o formulário o exibirá. Clique na localização exata da faixa e o OSCAR calculará a latitude e a longitude a partir dos limites do diagrama. Revise os valores calculados antes de salvar. Se preferir, digite as coordenadas diretamente.

![Selecionar a localização da faixa no diagrama georreferenciado](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/23-lane-location.png)

### 7.4 Guia Fixed Orientation

A orientação utiliza o referencial local Norte-Leste-Baixo (North-East-Down):

- **Heading** (guinada/yaw): rotação em torno do eixo Z, em graus;
- **Pitch** (arfagem): rotação em torno do eixo Y, em graus; e
- **Roll** (rolagem): rotação em torno do eixo X, em graus.

Deixe a orientação opcional sem preenchimento, a menos que o site a utilize. A orientação não substitui a localização fixa e não georreferencia o diagrama.

### 7.5 Guia Lane Options

Selecione **Add** em **Initial RPM Configuration** e o controle de mais/**Add** em **Initial Camera Configuration**.

![Opções iniciais da faixa vazias](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/24-lane-options-empty.png)

As opções iniciais geram módulos filhos quando o Lane System é inicializado. Elas não são uma segunda cópia ao vivo de cada configuração filha. Após a criação, inspecione e mantenha os módulos de RPM e câmera gerados sob a faixa na árvore **Sensors**.

#### Tipos de RPM

Todo tipo de RPM exige:

- **Remote Host**: endereço IP ou nome DNS do dispositivo; e
- **Remote Port**: porta TCP inteira fornecida pela configuração do dispositivo/site.

Opções adicionais:

| Tipo de RPM | Campos adicionais |
| --- | --- |
| Aspect | **Find Device Within Address Range — From/To**. Faixa inclusiva obrigatória de varredura Modbus; os padrões são 1 e 32. |
| Rapiscan | **Enable EML Analysis** apenas para uma faixa VM250/EML; **Is Collimated** registra o status de colimação; **Lane Width (m)** tem padrão 4.82. Quando um RPM Rapiscan publica suas mensagens diárias de configuração (`SG1`–`SG3` e `SN1`–`SN2`) no fluxo de arquivo diário, o driver atualiza automaticamente seus parâmetros gama e nêutron em memória e agrupa quaisquer alterações em uma atualização assíncrona de `config.json` sem afetar o desempenho ou a latência do fluxo. |
| RS350 | Nenhum campo inicial adicional. A faixa cria o driver RS-350 e um processo de ocupação ao iniciar. |

Não adivinhe uma porta nem a faixa de endereços Aspect. Confirme com o administrador do dispositivo. Uma conexão de RPM com falha não deve impedir a operação de faixas independentes, mas essa faixa ficará sem dados normais de ocupação até que a configuração do dispositivo seja corrigida.

#### Tipos de câmera

Todo tipo de câmera expõe:

- **Remote Host**: IP/nome DNS e, quando necessário, `:port`;
- **Username** e **Password**: credenciais exigidas pela câmera; e
- **Camera Video Buffer Length**: configuração do buffer de entrada do FFmpeg; padrão `0`. Mantenha o padrão, a menos que testes comprovem necessidade de buffer no site, pois um buffer maior pode aumentar o uso de memória e a latência.
- **Caminho do subfluxo de baixa largura de banda (opcional)** (`lowBitrateStreamPath`): caminho RTSP relativo opcional (por exemplo, `/cam_01_low` ou `/Streaming/Channels/102`) ou URL `rtsp://` completa para o subfluxo H.264 nativo de baixa taxa de bits da câmera. Ativa o HLS ABR de fluxo duplo sob demanda em enlaces celulares ou WAN restritos com zero conexões ociosas, zero transcodificação por software no servidor e retorno automático ao fluxo principal se ficar inacessível; deixe em branco em câmeras de fluxo único.

Comportamento específico por fabricante:

| Tipo de câmera | Comportamento do fluxo |
| --- | --- |
| Sony | Gera `rtsp://[credentials@]<host>:554/media/video1`. Informe o host sem esquema nem porta duplicada. |
| Axis | Selecione **H264** (padrão, endpoint H.264 640×480 gerado com intervalo de quadro-chave 15) ou **MJPEG** (endpoint JPEG 640×480 gerado). |
| Custom | Informe **Stream Path**, começando com `/`. O OSCAR gera `rtsp://[credentials@]<host><path>`. Inclua uma porta personalizada no host. Um caminho vazio recua para o caminho H.264 padrão da Axis e não deve ser usado como referência para uma câmera personalizada. |

Os módulos filhos FFmpeg gerados utilizam TCP, solicitam 24 quadros por segundo, habilitam saída HLS, desabilitam saída individual de quadros de vídeo, utilizam tempo limite de conexão de 5 segundos e tentam reconexões. A capacidade da câmera e da rede continua determinando o resultado efetivo.

![Opções de RPM e câmera configuradas](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/25-lane-options-filled.png)

**Vehicle OCR opcional por faixa:** Abra a guia **Vehicle OCR** em uma faixa apenas quando o reconhecimento assíncrono de contêineres ou placas for necessário (**Enable Vehicle OCR** fica desativado por padrão, sem custo em tempo de execução nas faixas desabilitadas). Configure **Alarms Only** (recomendado `true`; quando desmarcado, clipes de ocupação sem alarme são analisados transitoriamente e excluídos logo após o OCR), **Frames Per Clip** (padrão `6`), **Container Min Confidence** (`0.5`) e **Plate Min Confidence** (`0.6`). Os resultados publicados de OCR são arquivados em `PARQUET_PRIMARY`, e miniaturas de recortes JPEG organizadas por data são mantidas junto a `frame-03.jpg` (padrão de `365` dias, preservando eventos sob retenção legal e adjudicados por operadores).

![Configuração opcional de Vehicle OCR por faixa](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/33-lane-vehicle-ocr.png)

### 7.6 Concluir e verificar

1. Revise todas as guias.
2. Adicione o módulo ou selecione **Save & Apply** se estiver editando uma faixa existente.
3. Aguarde a inicialização da faixa e dos módulos filhos gerados.
4. Expanda a faixa em **Sensors**. Confirme a presença do RPM previsto, de todas as câmeras previstas e — para RS350 — do processo de ocupação.
5. Corrija a configuração dos filhos se necessário e confirme que cada módulo obrigatório alcança **Started**.
6. Selecione o botão global **Save**.

Para detalhes específicos de cada driver, consulte a documentação dos módulos [Rapiscan](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-rapiscan), [Aspect](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-aspect), [RS-350](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-rs350) e [FFmpeg](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-ffmpeg).

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#17, 32.4s): Configurar Vehicle OCR, Comparar Passagens Múltiplas e Adjudicar</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 7.7 Criar um Mobile Detector System (Mochila `RS-350` e Detectores Portáteis `Kromek D5`)

Para monitorar uma mochila portátil **RS-350** ou um detector manual **Kromek D5** sem cancelas fixas de veículos, clique com o botão direito em **`/admin/` → Mobile Detectors → Add Mobile Detector** e selecione **Mobile Detector System**:

1. Informe **Module Name** (`12` caracteres ou menos, por exemplo `Walker01`), **Unique ID** (por exemplo `backpack-01`, mapeado para `urn:osh:system:lane:backpack-01`) e **Operational View Keys** opcionais.
2. Em **Detector Connection**, escolha **RS-350 Backpack** (fluxo XML ANSI N42.42, ex.: `198.51.100.40` porta `10110`) ou **Kromek D5** (protocolo SLIP consultado a 1 Hz, ex.: `198.51.100.41` porta `10111`), depois selecione **Save & Apply**, inicie o módulo e clique no **Save** global.
3. O **Mobile Detector System** ativa automaticamente o rastreamento por GPS enquanto mantém separados os portais fixos RS-350 e oculta as opções de câmera de portal fixo, Vehicle OCR, Ocupação Prolongada (`Code 9998`) e WebRelay. Todos os fluxos móveis de localização, alarme e radiometria são arquivados automaticamente em `PARQUET_PRIMARY`.
4. No OSCAR Viewer, **Map** (`/map`) traça trilhas GPS ao vivo a `1 Hz` e pop-ups de focos de alarme, **Status of Health** (`/health`) mantém atividade `Online` em ambientes internos sem GPS (`Indoor / GPS unavailable`) e **Lane View** (`/lane-view`) renderiza em tempo real espectros de energia de **1.024 canais** RS-350 (`WebID`) ou **4.096 canais** Kromek D5 junto com a adjudicação de alarmes.

![Trilha GPS ao vivo do Mobile Detector System no mapa, focos de alarme e visão de espectroscopia](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/57-mobile-detector-map-and-lane-view.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#33): Configurar e Rastrear Detectores Móveis de Radiação (Mochila RS-350 e Kromek D5)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/33-mobile-radiation-detectors.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/33-mobile-radiation-detectors.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/33-mobile-radiation-detectors.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/33-mobile-radiation-detectors.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/33-mobile-radiation-detectors.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>


#### Detectores Telefone Android OSCAR-MIKE (`4.5.5+`) e Função `mobile-ingest`

Em `/admin/` → **Detectores Móveis** → **Adicionar Detector Móvel**, selecione **Telefone OSCAR-MIKE** (sem host/porta; o telefone envia leituras por HTTPS para `/sensorhub/buckets/mobile/<laneKey>`). Crie uma conta **`mobile-ingest`** em `/users` (somente envio, sem acesso à interface web) e, em sites com **Federation Hub**, habilite opcionalmente a rota L7 com `sudo ./oscar-hub.sh mobile-ingest on <site-slug>`.

![OSCAR-MIKE Phone Detector in /admin and Live Telemetry on /map](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/72-oscar-mike-phone-admin-and-map.png)

![QR Code de pareamento OSCAR-MIKE e ciclo de vida do token Bearer oscar_mob_*](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/76-phone-qr-pairing-and-token-lifecycle.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#43): Detectores Telefone OSCAR-MIKE, Função mobile-ingest e Hub</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/43-oscar-mike-phone-detectors-and-mobile-ingest.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="el" label="Ελληνικά">

    <track kind="captions" src="/video-guides/captions/zh/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="zh" label="中文">
    <track kind="captions" src="/video-guides/captions/hi/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="hi" label="हिन्दी">
    <track kind="captions" src="/video-guides/captions/ar/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ar" label="العربية">
    <track kind="captions" src="/video-guides/captions/bn/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="bn" label="বাংলা">
    <track kind="captions" src="/video-guides/captions/pt/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="pt" label="Português" default>
    <track kind="captions" src="/video-guides/captions/ru/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ru" label="Русский">
    <track kind="captions" src="/video-guides/captions/ur/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ur" label="اردو">
  </video>

</details>

## 8. Operar o OSCAR Viewer

Abra `https://<oscar-host>/`. O **Dashboard** (`/`, indicado pelo **ícone de grade de quatro blocos**) exibe o status das faixas, a tabela de eventos e o **Map** (`/map` ou cartão incorporado, indicado pelo **ícone de marcador de mapa**). Quando um diagrama de site está configurado, ele aparece como a imagem superior do mapa e a extensão inicial corresponde aos limites enviados. Os marcadores de faixa gerados pelo OSCAR permanecem interativos acima do diagrama; um pino desenhado na captura de tela original faz apenas parte da imagem.

Cada página do console do OSCAR Viewer e cada controle da barra superior/faixa é pareado com um ícone visual distinto (e tanto o **Guided Walkthrough**, indicado pelo **ícone de capelo**, quanto a **Ajuda do Operador (`?`)**, indicada pelo **ícone de interrogação em círculo (`?`)**, incluem botões **Highlight Icon** em 1 clique para **Status of Health** e todas as demais páginas/ferramentas):

| Página ou controle | Rota / localização | Símbolo visual do ícone |
| --- | --- | --- |
| **Dashboard** | `/` | Ícone de grade de quatro blocos |
| **Custom Dashboards** | `/dashboards` | Ícone de mosaico personalizável (`+` grade de blocos) |
| **Events** | `/event-log` | Ícone de triângulo de aviso (`!`) |
| **Status of Health** | `/health` | Ícone de monitor de pulso cardíaco |
| **Map** | `/map` | Ícone de marcador de mapa |
| **National** | `/national-view` | Ícone de rede de nós conectados |
| **Report Generator** | `/report` | Ícone de gráfico de barras |
| **Alarm Transfer** | `/alarm-transfer` | Ícone de leitor de QR |
| **Users & Access** | `/users` | Ícone de pessoa com engrenagem |
| **USB Backups** | `/usb-backups` | Ícone de tridente USB |
| **Runtime Extensions** | `/extensions` | Ícone de peça de quebra-cabeça |
| **Servers** | `/servers` | Ícone de nuvem |
| **Guided Walkthrough / Training Coach** | Barra superior e Ajuda (`?`) | Ícone de capelo |
| **Operator Help (`?`)** | Barra superior | Ícone de interrogação em círculo (`?`) |
| **Settings** | Barra superior / navegação | Ícone de engrenagem |
| **Lights & Sound (`WebRelay-Quad`)** | `/health` e `/lane-view` | Ícone de megafone |

![Painel do OSCAR Viewer](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/18-viewer-dashboard.png)

### 8.1 Verificações do painel e fila de alarmes

1. Confirme se todas as faixas esperadas aparecem em **Lane Status**. Use **Customize Dashboard** no cabeçalho do Painel quando uma estação de trabalho ou Visão Operacional precisar mostrar, ocultar ou reordenar cartões do Painel (**Lane Status**, **Map**, **Event Table**); cartões ocultos liberam espaço de layout e as preferências persistem por estação/visão. Quando **Lane Status** é recolhido em sites com múltiplas faixas, a faixa compacta **Collapsed Dashboard Exception Strip** permanece visível — exibindo botões clicáveis de exceção (`RPMs offline`, `Cameras down`, `Tampers active` e `Maintenance`) ou `All subsystems nominal` quando tudo está normal — para que operadores inspecionem faixas afetadas em um popover e acessem diretamente **Lane View** (`/lane-view`) ou **Status of Health** (`/health`).
2. Confirme se o marcador de faixa está próximo ao ponto esperado no diagrama. O mapa aplica zoom automaticamente de forma ajustada à extensão dos marcadores de faixa ativos.
3. Use o controle de camadas para comparar o diagrama do site com OSM ou Esri quando for necessário verificar o alinhamento.
4. Confirme se novas ocupações chegam à tabela de eventos e se os horários de início/fim e os valores de gama, nêutron e status são plausíveis.
5. A tabela de alarmes do painel contém ocupações com alarme que ainda não foram adjudicadas. Duas categorias de disposições automáticas são suprimidas da fila ativa de alarmes do painel e das notificações do navegador no momento da publicação (`t = 0`):
   - **Alarme Gama de Ocupação Prolongada (`Code 9998`)**: Quando um veículo ocupa uma faixa por pelo menos seu `extendedOccupancyThresholdMinutes` configurado (`1`–`1440` min, padrão `1` min), o OSCAR publica `Fault - Extended Occupancy` em `occupancyStatus`. Se essa ocupação prolongada terminar com um **alarme somente gama** (`gammaAlarm = true` e `neutronAlarm = false`), o OSCAR a suprime da fila ao vivo do painel e a adjudica automaticamente como **Extended Occupancy Gamma Alarm** (código `9998`, `username = "AUTO"`). Qualquer ocupação prolongada que inclua um **alarme de nêutrons** (`Gamma-Neutron` ou `Neutron`) **nunca** é adjudicada automaticamente e permanece na fila ativa do painel.
   - **EML Não Ameaça (`Code 9999`)**: Em faixas Rapiscan VM250 com **EML Analysis** ativado e um plugin EML ativo, alarmes classificados pelo EML como não ameaça (`RELEASE`) são suprimidos da fila do painel e das notificações do navegador, sendo adjudicados automaticamente como **EML Non-Threat** (código `9999`) com metadados EML pesquisáveis. Alarmes classificados como `INVESTIGATE` (ou ocorridos sem plugin EML) aparecem na fila do painel normalmente.
   - **Pré-visualização e Rastreamento Lido/Não Lido**: Selecione uma linha uma vez para abrir sua pré-visualização e novamente para fechá-la; a célula de status usa código de cores para Gama, Nêutron ou Gama e Nêutron. Alarmes não lidos aparecem em negrito com um ponto indicador, e o estado de leitura é compartilhado por faixa entre estações de trabalho (sem afetar **Events**). Use **Unread only** ou as predefinições de janela de tempo (`15m`, `1h`, `24h`, padrão `15d`) para focar a fila.
   - **Reconhecimento e Áudio**: Abrir a pré-visualização ou detalhes de um alarme, adjudicar ou clicar em **Acknowledge Selected** / **Acknowledge All** (restrito à Visão Operacional ativa, janela de tempo e filtros) marca os alarmes como lidos. Em **Settings** (**ícone de engrenagem**), operadores também podem ativar **Unread alarm banner** (contagem total de não lidos em todas as páginas) e **Latching alarm audio** (toca em loop até que os alarmes não lidos no escopo sejam reconhecidos).
   - **Banner Global de Alarme Ativo**: Sempre que qualquer faixa no escopo conclui um alarme Gama ou de Nêutrons não rebaixado por EML (`Code 9999`) nem por ocupação prolongada (`Code 9998`), um banner temporário de alta visibilidade aparece em todas as páginas do OSCAR Viewer (e aciona o áudio de alarme de faixas fixas). Alarmes simultâneos são exibidos como pílulas clicáveis individuais `<Lane> · <Type>` ordenadas por Nêutrons primeiro: clicar abre `/event-details` diretamente e remove apenas aquela pílula, passar o cursor ou focar pausa o temporizador de 30 segundos, o excedente acima de cinco pílulas direciona para `/event-log` e os operadores podem dispensar pílulas individuais, dispensar todas ou desativar **Alarm banner** em **Settings** (**ícone de engrenagem**) ao lado das notificações e do volume do alarme.
6. Na pré-visualização, revise as guias de gráficos CPS/NSIGMA, a tira interativa de mídia retida de 5 quadros JPEG (`FIRST`, `QUARTER`, `MIDDLE`, `THREE_QUARTERS`, `LAST`) e cada item de câmera gravado disponível. Controles de seta alternam entre os itens de mídia.
7. Use a ação expandir para abrir a página completa de Detalhes do Evento (Event Details). Um clique duplo em uma linha da tabela também abre Event Details.

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#09, 12.9s): Monitorar Painel ao Vivo de 50 Faixas e Inspecionar Linhas de Alarme</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/09-dashboard-monitoring-and-quick-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.2 Adjudicação rápida no painel

![Pré-visualização de alarme e adjudicação no painel](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/26-dashboard-adjudication.png)

Use o formulário do painel quando o gráfico/vídeo for suficiente e não houver necessidade de envio de evidências ou análise WebID:

1. Informe **Vehicle ID** quando conhecido (em faixas com **Container / Plate OCR** ativado, o OSCAR preenche automaticamente códigos de contêiner com dígito verificador ISO 6346 válido ou placas com confiança `>= 85%`, a menos que você tenha editado o campo, e exibe botões de sugestão clicáveis com pré-visualizações de recorte).
2. Escolha um código **Adjudicate** na lista agrupada da seção 8.5.
3. Defina **Secondary Inspection** como **None**, **Requested** ou **Completed**.
4. Adicione **Notes** que embasem a decisão.
5. Selecione **Submit**. Uma notificação de sucesso identifica a ocupação, e o alarme adjudicado sai da fila de alarmes do painel. Selecione **Reset** para limpar o formulário local sem enviar.

Enviar cria um registro de adjudicação; isso não altera a observação original do detector. Não envie um código provisório/genérico. Se evidências, seleção de isótopos, captura de QR, processamento WebID ou revisão de decisões anteriores forem necessários, expanda para Event Details.

### 8.3 Página de Eventos

![Lista de eventos](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/27-event-list.png)

A página **Events** (`/event-log`, indicada pelo **ícone de triângulo de aviso (`!`)** na navegação do Viewer) é a lista histórica entre nós locais e federados configurados. Ela inclui todas as ocupações, não apenas alarmes ativos não adjudicados. Cada linha mostra a faixa e o nó pai, ID da ocupação, horário de início/fim, taxas máximas de contagem gama e nêutron, status de alarme e se existe adjudicação.

- Use a barra de busca **Vehicle ID** (`Equals`, `Contains` ou `Starts With`) para consultar códigos normalizados de contêineres ISO 6346 e placas de veículos tanto em adjudicações de operadores quanto em leituras OCR em nós locais e federados (ignorando maiúsculas/minúsculas, espaços e hifens), depois selecione **Compare Passes (`N`)** para abrir **Vehicle Pass Comparison** para análise lado a lado, adjudicação vinculada e exportação `VEHICLE_INCIDENT` em 1 clique.
- Expanda **Alarm Category Co-Occurrence (UpSet)** (`Show`) para inspecionar e filtrar ocupações por categoria ou coocorrência exata na janela de tempo ativa (`15m`, `1h`, `24h` ou `15d`). Categorias principais povoadas (`Unknown`, `SNM`, `NORM`, `Medical`, `Industrial`, `Gamma`, `Neutron`) aparecem **primeiro** (`count > 0`) antes das categorias com contagem zero; clique em qualquer chip de categoria povoada ou barra **Combinations** para filtrar. Interseções raras de `SNM` além das 18 colunas principais são agrupadas em uma coluna carmesim clicável **`Other SNM`**, de modo que as barras verticais de SNM sempre igualam o total exato de `SNM` à esquerda.
- Use **Find event by UUID** para colar o identificador durável de evento obtido em Event Details, um PDF ou uma transferência de alarme. O OSCAR realiza uma busca exata por observação sem exigir uma cadeia de filtros e abre o evento diretamente. O identificador é o ID público codificado de observação do OSCAR; ele é rotulado como Event UUID para operadores, mas não precisa ter pontuação UUID RFC-4122.
- **Columns** mostra/oculta colunas opcionais; **Filters** abre filtros do lado do servidor; **Saved Queries** salva filtros reutilizáveis ou consultas de Vehicle ID no navegador; **Reset Query** limpa a consulta ativa; **Density** altera o espaçamento das linhas. Filtros, contagens, páginas e seleção em lote aplicam-se a todo o conjunto de resultados correspondentes no servidor, não apenas à página visível.
- Monte grupos de filtros com **All conditions (AND)** ou **Any condition (OR)** e aninhe grupos quando um fluxo exigir ambos. São suportadas até 20 regras e três níveis de grupo. Condições de nó e faixa escolhem os fluxos a consultar; condições de ID de ocupação, tempo, máximos de gama/nêutron, status de alarme, estado de adjudicação e código de adjudicação são enviadas ao servidor para cada faixa aplicável. Aplicar um filtro retorna à página 1.
- Use os operadores oferecidos para cada campo: horários suportam antes, depois e entre; valores numéricos suportam limites inclusivos, entre e correspondência exata; status suporta None, Gamma, Neutron ou Gamma & Neutron; e adjudicação suporta Yes, No, **EML Non-Threat** e vazio/não vazio. **Adjudication Code** suporta igual a, diferente de, qualquer um de, vazio e não vazio abrangendo códigos integrados `1–11`, **Code 9998: Extended Occupancy Gamma Alarm** automático, **Code 9999: EML Non-Threat** automático e **Custom Disposition Codes** configurados.
- Marque alarmes individuais não adjudicados ou selecione **Select all filtered alarms** para congelar todo o conjunto elegível no momento do carregamento atual, incluindo outras páginas. Depois você pode desmarcar linhas individuais. A adjudicação em lote aplica um código, estado de inspeção secundária, ID de veículo opcional e notas à seleção; ela processa no máximo seis eventos simultaneamente. Ela não anexa evidências nem seleções de isótopos; use Event Details quando forem necessárias.
- Revise a contagem e o aviso antes de enviar. Eventos bem-sucedidos saem da fila de alarmes ou aparecem como adjudicados. Eventos com falha permanecem visíveis e selecionados, e **Retry failed** tenta novamente apenas essas falhas. Se o OSCAR não conseguir enumerar o resultado filtrado completo, nada será selecionado, evitando adjudicar silenciosamente um conjunto parcial.
- **Travas de adjudicação em lote e proveniência multiator:** Cada adjudicação registra o modo de envio (`EVENT_DETAILS`, `QUICK_VIEW` ou `BULK_UI`), identificador e tamanho do lote e tempo de permanência do operador sem modificar o esquema do registro do detector. O OSCAR rastreia a triagem inicial separadamente de readjudicações posteriores e revisões de supervisor, e sinaliza altas taxas em lote, rajadas rápidas de carimbos de data/hora ou liberações de nêutrons em lote dentro da Avaliação de Operadores (Operator Assessment).
- Os resultados são listados do mais recente para o mais antigo e paginados de 15 em 15. O rodapé navega entre as páginas. As contagens abrangem os fluxos de ocupação atualmente acessíveis em cada nó configurado.
- Selecione uma linha para pré-visualização. Dê um clique duplo ou escolha a ação **Details** da linha para abrir Event Details.
- Se um nó federado ou uma faixa estiver indisponível, suas linhas/contagem podem ficar incompletas; corrija a conectividade do nó e atualize em vez de presumir que zero significa ausência de eventos.

![Coocorrência de Categorias de Alarme UpSet com Filtros de Categorias Povoadas Primeiro e Agrupamento Other SNM](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/40-upset-category-filters-and-other-snm.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#12, 27.0s): Filtrar Registro de Eventos por Categorias UpSet, Vehicle ID, Código de Adjudicação e Event UUID</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/12-event-log-filtering-and-adjudication-codes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/12-event-log-filtering-and-adjudication-codes.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/12-event-log-filtering-and-adjudication-codes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/12-event-log-filtering-and-adjudication-codes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/12-event-log-filtering-and-adjudication-codes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.4 Detalhes do Evento (Event Details)

![Resumo de Detalhes do Evento, gráficos e vídeo](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/28-event-details-summary.png)

A página pode incluir:

- Event UUID além de faixa, ocupação, horário, status de alarme, velocidade e outros campos capturados;
- gráficos gama, de limiar, de nêutron e de RS-350 suportados, incluindo **Show Individual Detectors** (que combina detectores gama não somados `G1`–`G4+` em um gráfico multilinha e detectores de nêutron não somados `N1`–`N4+` em um segundo gráfico, com uma alternância persistente **Separate Plots (Accessibility)** que separa cada detector em seu próprio gráfico para acessibilidade de pessoas daltônicas);
- a tira de mídia retida de 5 quadros JPEG (`FIRST`, `QUARTER`, `MIDDLE`, `THREE_QUARTERS`, `LAST`) e o vídeo gravado para a janela do evento;
- mensagens **Daily File Output** para a janela de ocupação (servidas continuamente tanto a partir do diário ativo de hoje quanto dos CSVs publicados de dias concluídos, incluindo janelas que atravessam a meia-noite), metadados **EML Automated Analysis** (quando avaliado pelo EML), **WebID Analysis Results** e o histórico completo somente de acréscimo **Logged Adjudications**;
- evidências enviadas e evidências espectroscópicas por QR;
- análise WebID opcional e seleção manual de isótopos;
- ID do veículo, notas, status de inspeção secundária e código de adjudicação; e
- **Export as PDF** para o relatório renderizado do evento.

Use **Copy UUID** quando outro operador precisar buscar o mesmo evento. **Copy direct link** cria uma URL qualificada por nó que abre o evento sem reproduzir os filtros de Events; a chave de visão operacional ativa é mantida. Um link direto só funciona enquanto a observação de origem estiver retida, o nó configurado permanecer acessível e a visão operacional atual autorizar aquela faixa. O OSCAR falha de forma fechada (fail-closed) quando o identificador pertence a um fluxo que não é de ocupação ou a uma faixa fora da visão ativa.

Use **Back** (ou **Back to Filtered Events** / **All Events** quando aberto a partir de uma consulta filtrada de Events) para retornar à lista de origem sem reconstruir sua consulta. **CPS** e **NSIGMA** selecionam a apresentação do gráfico gama quando ambos são suportados. As setas de vídeo alternam entre as gravações das câmeras. **Export as PDF** invoca a caixa de diálogo de impressão do navegador para a página Event Details renderizada no momento; escolha o destino PDF do navegador para salvá-la. O Event UUID visível é incluído nesse PDF. Para um evento ao vivo recém-chegado, a exportação em PDF e QR permanece indisponível enquanto o OSCAR resolve o Event UUID armazenado; se a resolução automática falhar, selecione **Retry** ou reabra o evento em **Events**. Isso é separado dos relatórios gerados pelo servidor na seção 10.

Os dados disponíveis dependem do tipo de detector, integridade da câmera, retenção, idade do evento, permissões do usuário e conectividade WebID. Um painel ausente não comprova que o evento não teve dados; verifique a faixa, o fluxo, a câmera e o status de retenção.

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#13, 40.5s): Revisar Mídia Retida de 5 Quadros, Saída de Arquivo Diário e Adjudicar</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/13-event-details-adjudication-and-daily-file.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/13-event-details-adjudication-and-daily-file.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/13-event-details-adjudication-and-daily-file.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/13-event-details-adjudication-and-daily-file.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/13-event-details-adjudication-and-daily-file.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.5 Fluxo completo de adjudicação e evidências

![Evidências e adjudicação em Detalhes do Evento](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/29-event-details-adjudication.png)

A metade inferior de Event Details contém três áreas relacionadas:

- **WebID Analysis Results** lista carimbo de data/hora, nome/tipo do isótopo, confiança e texto de confiança, taxa de contagem, texto/contagem de isótopos, contagem/texto de avisos, qui-quadrado, função de resposta do detector (DRF), mensagem de erro e dose estimada. Textos longos possuem **Read more**.
- **Logged Adjudications** lista ocupação, carimbo de data/hora, usuário, código, comentários, isótopos, caminhos de evidências, estado de inspeção secundária e ID do veículo. Os caminhos de evidências abrem o objeto armazenado quando o nó está acessível.
- **Evidence Collection** e **Adjudication Form** criam uma nova decisão. Um envio posterior adiciona outro registro histórico; ele não sobrescreve silenciosamente o anterior.

#### Coleta de Evidências (Evidence Collection)

1. Selecione **Upload Files** para adicionar um ou mais arquivos. O OSCAR não impõe um filtro de tipo de arquivo no navegador aqui; siga a política do site e nunca envie material não relacionado ou não confiável.
2. Para um espectro que deva ser analisado, ative **WebID**, selecione uma DRF fornecida pelo serviço Sandia Full Spectrum, escolha **Foreground** ou **Background** e — apenas para foreground — ative opcionalmente **Synthesize Background**. Um par foreground/background é enviado em conjunto quando ambos são fornecidos.
3. Selecione **QR Scanner** para capturar texto espectroscópico com a câmera do dispositivo. Conceda permissão à câmera, leia um ou mais códigos, revise/exclua capturas, configure as mesmas opções de WebID/DRF/espectro e selecione **Done**. Capturas de QR tornam-se arquivos de evidência em texto ao serem enviadas.
4. Selecione **Upload to WebID** para processar evidências WebID configuradas ainda não enviadas (`.n42`, `.spe`, `.spc` ou `.xml`) antes da adjudicação final. O botão permanece desativado quando nada elegível está selecionado. É necessário acesso de rede ao endpoint de bucket configurado; se o serviço remoto Sandia Full Spectrum estiver inacessível ou offline, o OSCAR recua automaticamente para a identificação local de nuclídeos por fotopico.
5. Revise as linhas retornadas. No formulário, **WebID Evidence** pode selecionar um ou mais resultados; **Use Selected Result** aplica suas descobertas isotópicas. O operador continua responsável pela decisão final.

Excluir um item antes do envio remove-o apenas do formulário pendente. Após o envio, siga o caminho de evidência registrado e o procedimento de retenção de evidências do site; não presuma que a remoção no navegador exclua evidências no servidor.

#### Formulário de Adjudicação (Adjudication Form)

1. Informe **Vehicle ID**, se conhecido.
2. Selecione exatamente um código de adjudicação. Selecione zero ou mais **Isotopes**; **Unknown** é mutuamente exclusivo com isótopos nomeados. As opções nomeadas disponíveis são Netúnio (Neptunium), Plutônio (Plutonium), Urânio-233/235/238 (Uranium-233/235/238), Amerício (Americium), Bário (Barium), Bismuto (Bismuth), Califórnio (Californium), Césio-134/137 (Cesium-134/137), Cobalto-57/60 (Cobalt-57/60), Európio-152 (Europium-152), Irídio (Iridium), Manganês (Manganese), Selênio (Selenium), Sódio (Sodium), Estrôncio (Strontium), Flúor (Fluorine), Gálio (Gallium), Iodo-123/131 (Iodine-123/131), Índio (Indium), Paládio (Palladium), Tecnécio (Technetium), Xenônio (Xenon), Potássio (Potassium), Rádio (Radium) e Tório (Thorium).
3. Adicione **Notes** e selecione a inspeção secundária: **None**, **Requested** ou **Completed** (pré-selecionada automaticamente como **Completed** quando um arquivo espectroscópico `.n42`, `.spe`, `.spc` ou `.xml` ou uma captura QR é anexada, a menos que você substitua manualmente; envios espectroscópicos concluídos contam como inspeções secundárias espectroscópicas).
4. Selecione **Submit**. Revise a caixa de confirmação, incluindo código/grupo, veículo, isótopos, notas, estado de inspeção, arquivos enviados e registros QR. Selecione **Confirm and Submit** para enviar, ou retorne para corrigir o formulário.
5. Confirme a mensagem de sucesso e a nova linha em **Logged Adjudications**. Se o envio falhar, preserve o formulário, verifique se o fluxo de controle de adjudicação da faixa e o nó estão acessíveis e tente novamente somente após resolver a causa.

**Busca, comparação e adjudicação vinculada de Vehicle ID em múltiplas passagens:** Quando um veículo passa novamente por um RPM de contagem bruta ou segue de uma faixa primária Rapiscan/Aspect para uma faixa secundária espectroscópica RS-350 — no mesmo nó ou entre nós federados — utilize **Vehicle Pass Comparison**. Abra-o na barra de busca **Vehicle ID** em **Events** (combinando entradas de operadores e leituras OCR independentemente de maiúsculas/minúsculas, espaços ou hifens) ou no banner **Related Vehicle Passes** em **Event Details**:

- **Gráfico de Coocorrência Multi-Passagem (UpSet):** Resume interseções de alarme e categoria de fonte em todas as passagens com alarme; clique em qualquer subconjunto para filtrar a lista de passagens.
- **Alinhamento Cronológico de Passagens:** Compara deltas de tempo decorrido, picos de contagem gama/nêutron, achados isotópicos de EML e RS-350/WebID, quadros-chave retidos e recortes de OCR, além de traços de perfil de radiação sobrepostos sob demanda.
- **Adjudicação Vinculada e Exportação de Incidente:** Adjudique múltiplos alarmes abertos em conjunto (com aplicação em 1 clique de isótopos confirmados espectroscopicamente) e exporte um **Relatório de Incidente de Veículo (`VEHICLE_INCIDENT`)** consolidado.

![Comparação de passagens múltiplas de veículos, sobreposição de perfil de radiação e adjudicação vinculada](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/35-vehicle-pass-comparison.png)

#### Códigos de adjudicação

| Grupo | Códigos |
| --- | --- |
| Alarme Real (Real Alarm) | 1 Contrabando Encontrado (Contraband Found); 2 Outro (Other) |
| Alarme Inocente (Innocent Alarm) | 3 Isótopo Médico Encontrado (Medical Isotope Found); 4 NORM Encontrado (NORM Found); 5 Remessa Declarada de Material Radioativo (Declared Shipment of Radioactive Material) |
| Alarme Falso (False Alarm) | 6 Inspeção Física Negativa (Physical Inspection Negative); 7 RIID/ASP Indica Apenas Fundo (RIID/ASP Indicates Background Only); 8 Outro (Other) |
| Teste/Manutenção (Test/Maintenance) | 9 Atividade Autorizada de Teste, Manutenção ou Treinamento (Authorized Test, Maintenance, or Training Activity) |
| Violação/Falha (Tamper/Fault) | 10 Atividade Não Autorizada (Unauthorized Activity) |
| Outro (Other) | 11 Outro (Other) |
| Automático (Automated) | 9998 Extended Occupancy Gamma Alarm (gerado pelo sistema quando uma ocupação atinge ou excede o limite de ocupação prolongada da faixa e termina com alarme somente gama sem alarme de nêutrons); 9999 EML Non-Threat (gerado pelo sistema quando o EML classifica um alarme como não ameaça; inclui probabilidades de liberação/investigação, metadados de modelo/colimação e detalhamento da fonte em **Event Details**) |

Siga o procedimento do site — e não a conveniência — para escolher um código.

### 8.6 Transferir um alarme por código QR em ambiente isolado (air-gapped)

O OSCAR pode empacotar um resumo compacto de alarme em um único código QR sem contatar qualquer serviço da Internet. A exportação inclui nó e faixa de origem, o Event UUID e o ID legível da ocupação, horários do evento, status e máximos, metadados compactos de adjudicação quando presentes e dados subamostrados de gráficos gama, nêutron e limiar. Ela **não** inclui vídeo, arquivos de evidência, espectros nem todas as amostras originais do gráfico. Novas exportações exigem um Event UUID resolvido; pacotes legados versão 1 importados sem ele continuam legíveis e são rotulados adequadamente.

Para exportar:

1. Abra uma pré-visualização de alarme no painel ou abra **Event Details** e selecione **Export alarm QR**.
2. Aguarde enquanto o OSCAR lê as observações da janela do evento. A caixa de diálogo informa as contagens exportadas/originais de pontos gama e nêutron.
3. Permita que o dispositivo receptor leia o código exibido, selecione **Download QR image** para levar um PNG imprimível, selecione **Download alarm file** para salvar o mesmo pacote como `.oscar-alarm.json` ou selecione **Share alarm**. Se o navegador não puder compartilhar arquivos, o OSCAR fará o download do arquivo.

O amostrador preserva ambas as extremidades, mínimos/máximos globais, pontos gama em ambos os lados dos cruzamentos de limiar e mínimos/máximos locais de cada segmento antes de reduzir os pontos restantes. Os valores são arredondados para três casas decimais. O pacote registra um resumo SHA-256 da série de origem completa para que um sistema posterior com esses dados completos possa compará-los, mas as amostras omitidas não podem ser reconstruídas a partir do código QR.

Para receber:

1. Abra **Alarm Transfer** (`/alarm-transfer`, indicado pelo **ícone de leitor de QR**) na navegação do Viewer.
2. Use **Start camera scan**, **Scan QR image**, **Import alarm file** ou cole o texto de transporte `OSCAR-ALARM:1:`. A leitura por câmera exige permissão do navegador e um contexto HTTPS seguro; a importação por imagem/arquivo continua disponível quando o acesso à câmera for proibido.
3. O OSCAR descompacta o pacote, aplica limites de tamanho e dados de gráfico, verifica seu resumo SHA-256 de transferência e redesenha os gráficos subamostrados.
4. Confirme nó, faixa, Event UUID, ocupação, horários, status e gráficos, e então baixe ou compartilhe o arquivo de alarme recebido se autorizado. O UUID pode localizar o original apenas em um sistema OSCAR que ainda retenha e autorize essa observação de origem; importar o pacote não cria um novo evento no servidor.

> **Fronteira de segurança.** O pacote é compactado e verificado quanto à integridade, mas não é criptografado nem assinado digitalmente. O resumo detecta corrupção; ele não identifica o remetente, pois quem altera o conteúdo pode calcular um novo resumo. Trate os dados importados como uma pré-visualização portátil, confirme sua origem de forma independente antes do uso operacional e transfira-os apenas por mídias e dispositivos aprovados pela política do site.

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#14, 25.2s): Exportar QR de Alarme Verificado e Validar Offline em Transferência Isolada</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/14-airgapped-alarm-qr-transfer.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/14-airgapped-alarm-qr-transfer.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/14-airgapped-alarm-qr-transfer.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/14-airgapped-alarm-qr-transfer.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/14-airgapped-alarm-qr-transfer.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.7 Monitorar Estado de Saúde (Status of Health)

Abra **Status of Health** (`/health`) pelo **ícone de monitor de pulso cardíaco** na navegação do Viewer (ou use **Highlight Icon** dentro de **Guided Walkthrough** ou **Operator Help (`?`)** para destacá-lo na tela). A página exibe uma linha para cada faixa visível no escopo atual; `/health?view=<key>` restringe-a à visão operacional atribuída, e faixas com WebRelay ativado também expõem a ação **Lights & Sound** (**ícone de megafone**).

- **Connections** informa o RPM e cada câmera configurada como **Online**, **Offline** ou **Waiting**. Waiting significa que nenhum valor de conexão atual utilizável chegou e não é contado como saudável.
- **Fault status** informa gama alto, gama baixo, nêutron alto, violação (tamper) e ocupação prolongada como **Fault**, **Clear** ou **Unknown**. Telemetria ausente ou com falha permanece Unknown e nunca é contada como saudável nem exibida como limpa.
- **Current occupancy** usa o fluxo canônico `occupancyStatus` do Lane System para exibir um tempo decorrido estável entre RPMs Rapiscan, Aspect e RS350.
- **Last update** é o horário local do navegador da última atualização de conexão ou falha para aquela linha.
- **Banner de certificado TLS do gateway** aparece automaticamente no topo de `/health` (via `GET /sensorhub/oscar/diagnostics/tls-status`) somente quando o certificado HTTPS ativo do gateway está a `30 dias` de expirar (aviso), a `7 dias` (crítico) ou expirado, orientando os administradores a renová-lo com `sudo bash oscar.sh refresh-tls` (Ubuntu) ou `.\oscar.bat refresh-tls` (Windows 11).

Cada faixa configura no servidor um **Extended Occupancy Threshold (min)** (`extendedOccupancyThresholdMinutes`, de `1` a `1440` minutos, padrão `1` minuto) no Admin Console (`/admin/`) (**Lane Sensor System > General > Extended Occupancy Threshold (min)**). Quando um veículo ocupa uma faixa por pelo menos esse limite, a faixa publica `Fault - Extended Occupancy` em `occupancyStatus`, ativa o indicador **Extended occupancy** e incrementa a contagem de falhas `Ext-Occ` da faixa em Estatísticas Nacionais e Relatórios de Faixa até que a faixa seja liberada. Se essa ocupação prolongada terminar com um **alarme somente gama** (`gammaAlarm = true` e `neutronAlarm = false`), o OSCAR a suprime da fila ao vivo do Painel e a adjudica automaticamente como **Code 9998: Extended Occupancy Gamma Alarm** (`username = "AUTO"`), enquanto qualquer ocupação prolongada com alarme de nêutrons permanece um alarme ativo que exige adjudicação do operador. Em `/health`, os operadores também podem inserir um valor local do navegador de 1 a 1440 minutos em **Extended occupancy threshold** para reavaliar imediatamente a exibição do tempo decorrido de ocupação naquele navegador sem alterar observações do servidor, adjudicações ou relatórios.

Mensagens de violação (tamper) Rapiscan relatam transições em vez de um instantâneo repetido periodicamente. O [guia de manutenção DOE/PNNL Rapiscan](https://d5.pnnl.gov/sites/default/files/2023-02/RPM_Maint_Guide_Drawings.pdf) especifica que o RPM envia `TT` uma vez quando uma porta monitorada ou condição de energia entra em tamper e `TC` uma vez quando a condição é limpa. Por política do OSCAR, cada conexão Rapiscan recém-estabelecida publica uma linha de base de tamper **Clear** antes de processar mensagens do dispositivo. Um `TT` posterior altera-o imediatamente para **Fault**, e um `TC` posterior restaura **Clear**. Um datastream de tamper ausente ou ilegível permanece **Unknown**.

Após uma atualização, confirme se cada Lane System publica `occupancyStatus` e se cada RPM e câmera FFmpeg publica status de conexão. Pare e reinicie uma câmera de teste aprovada e verifique Offline e depois Online. Confirme se telemetria de falha indisponível permanece Unknown e execute testes de gama, nêutron, tamper e ocupação prolongada apenas segundo os procedimentos de hardware aprovados pelo site.

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#15, 10.2s): Monitorar Estado de Saúde de RPM/Câmera e Mapa Georreferenciado do Site</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/15-status-of-health-and-site-map.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/15-status-of-health-and-site-map.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/15-status-of-health-and-site-map.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/15-status-of-health-and-site-map.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/15-status-of-health-and-site-map.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

#### Saúde Preditiva de Subsistemas ("Estado de Saúde de Longo Prazo")

Ao lado das conexões em tempo real e falhas ativas, **Status of Health** (`/health`) incorpora o console **Subsystem Health** para detectar degradação ao longo de vários dias e meses em detectores de portal, câmeras, OCR, unidades móveis, rede, armazenamento/temperatura do host, energia UPS e controladores de portal. Todos os painéis da interface e relatórios `SUBSYSTEM_HEALTH` leem estritamente a partir de fragmentos mensais limitados em `<stateDir>/subsystem-health/` (`0` consultas DuckDB em requisições HTTP, `0` índices SQL crescentes).

- **Cartões de KPI de Subsistemas e guias de domínio:** Cartões resumidos de KPI e marcadores acompanham faixas saudáveis, com falha, desconectadas e aguardando telemetria na Visão Operacional ativa. Filtre o console **Subsystem Health** em **All**, **Detectors &amp; Lanes**, **Network &amp; Integrations** e **Host &amp; Storage** (você também pode posicionar o widget **Subsystem Maintenance** em um Painel Personalizado). Quando houver ocorrência de lavagem por chuva (rainout) benigna nas últimas `6` horas, aparece um aviso meteorológico informativo lembrando aos operadores que a inspeção secundária ainda se aplica durante falhas ativas.
- **Banner de Preenchimento Retroativo Histórico (Historical Rollup Backfill):** Em sites multianuais ou atualizados, o OSCAR indexa automaticamente até `120` meses (`10` anos) de arquivos Parquet selados do mais recente para o mais antigo em uma única thread em segundo plano com limite de memória (`256 MB`). Diagnósticos recentes de 90 dias aparecem primeiro enquanto anos anteriores continuam sendo preenchidos; os administradores podem **Pause**, **Resume**, **Retry** ou **Rebuild Historical Rollups** sem interromper o monitoramento ao vivo.
- **Matriz de Saúde da Frota de 50 Faixas:** Exibe a saúde diária ao longo de `30` ou `90` dias para cada faixa no escopo usando cor e símbolos acessíveis (`·` OK, `i` Aviso, `!` Manutenção, `×` Crítico, `–` Offline) para que faixas em degradação se destaquem imediatamente em escala de 50 faixas.
- **Diagnósticos em Linguagem Simples em 4 Idiomas:** Cada problema de manutenção integrado apresenta título traduzido em linguagem simples, leitura da telemetria observada, impacto para o operador, causas prováveis e verificações recomendadas no idioma selecionado (`en`, `es`, `fr`, `el`). O código técnico (`DIAG-*`) fica discretamente exibido em um selo compacto no rodapé para suporte especializado.
- **Indicadores de Manutenção Ativos e proveniência `Diagnosed by:`:** Cada cartão mostra severidade (`ADVISORY`, `MAINTENANCE` ou `CRITICAL`), faixa ou host de destino, família de equipamento, selo do consultor da Camada 2 e proveniência exata da regra (`Diagnosed by:` / `ruleId@version`, ex.: `oscar.builtin.gamma.baseline-drift@4.1.0`). Os cartões incluem um minigráfico (sparkline) de 72 horas em comparação com a mediana do site e botões de detalhamento (**Inspect Lane Trends** e **Open Event Log** para faixas fixas; cartões de host, rede e móveis permanecem em `/health`). Quedas simultâneas de rede em múltiplas faixas agrupam-se em um cartão dedicado **Correlated Multi-Lane Outages**.
- **Triagem de Manutenção em Lote com Multisseleção:** Marque linhas individuais de problemas ou a caixa **Select All** no cabeçalho de grupo (até `100` problemas por vez) para abrir a barra fixa de ações em lote. Aplique **Defer to Maintenance**, **Snooze** (`24h`, `7d`, `30d`), **Dismiss at Baseline**, **Resolve** ou **Reopen** em um único lote com uma nota compartilhada e anotações de serviço opcionais por alvo.
- **Triagem Individual e Rearme Inteligente (Smart Re-Arming):** Selecione **Acknowledge / Resolve** em qualquer cartão para aplicar os mesmos estados e opcionalmente registrar um marcador de serviço (`Calibration`, `Hardware Replace`, `Cleaning &amp; Alignment`, `Network Fix`, `Firmware Update`, `Other`). **Defer to Maintenance** oculta indefinidamente um problema em andamento da faixa de exceções do Painel principal mantendo-o aberto em `/health` até o reparo (`RESOLVED`). **Mark Resolved** aplica um ponto de corte pós-resolução na telemetria para que o histórico pré-reparo nunca reacione imediatamente o alerta, enquanto novas recorrências pós-reparo o rearmam para `ACTIVE`. Ative **Include snoozed / dismissed / resolved** para revisar o histórico (itens `RESOLVED` permanecem visíveis por `90` dias); problemas adiados, silenciados e descartados rearmam imediatamente para `ACTIVE` se a severidade escalar ou a taxa de falhas dobrar (`>= 2.0x` linha de base).
- **Gaveta de Tendências da Faixa (`Long-Term Baseline &amp; Diagnostics` em `/lane-view`):** Selecione **Inspect Lane Trends** para abrir a visão diagnóstica de `7d / 30d / 90d` de uma faixa contendo três gráficos sincronizados — linha de base gama vs. faixa entre pares do site (`p25–p75`) sobreposta com anotações Antes/Depois de manutenção, mapa de calor diurno de 24 horas e código de barras de rajadas de eventos — além de **Log Maintenance Action**. Abaixo das tendências de curto prazo, o painel **Seasonal &amp; Year-over-Year Analysis** traça até `120` meses (`10` anos) de linhas de base mensais limpas na madrugada tranquila (`02:00–05:00` local) vs. pico vespertino (`12:00–16:00` local), razões estacionárias de Fano de 1 Hz dentro da hora e comparações ano a ano do mesmo mês-calendário em suporte à Regra #20 (`DIAG-GAMMA-SEASONAL`).
- **Painéis de Detectores Móveis e Saúde do Host:** **Mobile Spectroscopic Units** acompanha queda de autonomia de bateria, estabilização/deriva de K-40, resolução FWHM, desvio de relógio RTC e integridade de fixação GPS para unidades `RS-350` e `Kromek D5` (omitindo detalhamentos exclusivos de faixas fixas). **Host Hardware &amp; Storage Health** lê `/run/oscar-host-health/status.json` — publicado pelo Agente de Saúde do Host somente leitura (`sudo bash oscar.sh host-health install|snapshot|status` no Linux; `.\oscar.bat host-health install|snapshot|status` no Windows 11) — para apresentar desgaste SMART de SSD NVMe/USB, previsão de consumo de disco até `85%`, estrangulamento térmico de CPU, velocidade/erros de link de NIC, desvio NTP, idade do backup verificado e expiração de TLS.
- **Regras de Avaliação, Consultores e Editor Visual de Limites de 20 Regras (Domínio de Extensão em Tempo de Execução #8):** Expanda **Assessment Rules &amp; Advisors** em `/health` para inspecionar todas as regras da Camada 1 registradas (`Built-In` vs. `Plugin`), prioridade, estado ativado e faixas limitadas de parâmetros junto aos consultores da Camada 2. Os administradores podem alternar regras e ajustar visualmente todos os 20 limites integrados no navegador com o **Visual 20-Rule Threshold Editor**, ou substituir a quente pacotes `.json` de regras protegidos contra atualizações (`org.oscar.diagnostics-pack` v1), plugins personalizados `.jar` SPI de regras/consultores ou pacotes híbridos `.zip` em **Runtime Extensions** (`/extensions?tab=diagnostics`, **ícone de peça de quebra-cabeça**) **-> Predictive Maintenance**. Cada envio aplica validação rigorosa antes da ativação com tempo de inatividade zero, persiste em `/var/lib/oscar/extensions/diagnostics/` e oferece **Reset to Shipped Default** em 1 clique.
- **Verificação Automática Pós-Manutenção Antes/Depois:** Cada anotação de serviço registrada compara automaticamente as consolidações dos `7` dias anteriores contra os `7` dias posteriores ao serviço nos escopos Faixa, Móvel, Host e Rede. O OSCAR exibe selos de resultado verificado (`VERIFIED_IMPROVED`, `UNCHANGED_ESCALATE`, `WORSENED_ESCALATE`, `PENDING_POST_WINDOW` ou `INSUFFICIENT_DATA`) e orientações acionáveis de escalonamento em `/health` e nos relatórios `SUBSYSTEM_HEALTH`.
- **Análise Operacional Multianual Instantânea:** Sustentada por resumos operacionais mensais fechados e imutáveis em cache (`0` crescimento de índice SQL, `0` aberturas de DuckDB), `GET /sensorhub/oscar/diagnostics/operational-analytics` fornece fluxo multianual, decomposição exclusiva de alarmes, SLAs de disponibilidade de RPM e câmera com 3 casas decimais (`99.x%`), mapa de calor de escala de turnos `24×7` e conformidade de velocidade `> 8 kph` (excluindo rigorosamente artefatos de barreira fotoelétrica `> 100 kph`). Exporte planilhas e PDFs completos usando o relatório em streaming `OPERATIONAL_ANALYTICS` (Seção 10).
- **Avaliação e Supervisão de Operadores (Operator Assessment &amp; Oversight):** Consolidações mensais compactas de operadores (`0` aberturas de DuckDB) alimentam os Painéis de Supervisão Local e da Visão Nacional mostrando latência inicial de triagem por operador, distribuições de disposições, travas de adjudicação em lote, triagem inicial multiator vs. readjudicação/revisão de supervisor e sinalizadores de atenção, além de relatórios em streaming `OPERATOR_ASSESSMENT` em 4 formatos.
- **Relatórios `SUBSYSTEM_HEALTH`, Exportação de Confiabilidade da Frota e Benchmarking Entre Sites:** Gere relatórios formais **Subsystem Health &amp; Maintenance History (`SUBSYSTEM_HEALTH`)** (`PDF`, `CSV`, `JSON`, `Excel (.xlsx)`) no **Report Generator (`/report`)** (Seção 10). Os administradores também podem abrir **Fleet Reliability Export** em `/health` ou `/report` para baixar um pacote JSON voluntário e anonimizado (`30`, `90` ou `365` dias) após revisar o Portal de Verificação de Privacidade ao vivo e a pré-visualização exata do JSON somente leitura — confirmando que zero IPs, nomes de host, coordenadas ou registros operacionais saem do site. Para comparar modelos de equipamentos e firmware móvel entre múltiplos sites offline, administradores agregam até `50` exportações voluntárias por meio de `POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate` (impondo o Portal obrigatório de Verificação de Privacidade com zero vazamento de dados pessoais, IP, GPS, mídia ou texto livre) e inspecionam tendências normalizadas de confiabilidade da frota em `/national-summary`.
- **Repasse de Manutenção (NMT / QR Isolado e Recibos de Serviço em Circuito Fechado):** Exporte pacotes de repasse de manutenção assinados com Ed25519 (`org.oscar.maintenance-handoff` v1) como JSON, CSV protegido contra fórmulas ou QR Alfanumérico multiquadro (`OSCAR-MH:1:`) via `/sensorhub/oscar/diagnostics/handoff/package`, junto com a chave pública verificável deste site (`/handoff/public-key`, JSON ou PEM), para repasse a sistemas externos de manutenção como o NMT. Quando os técnicos de campo concluírem o serviço, operadores ou administradores podem pré-visualizar (`dryRun`) e importar de forma idempotente Recibos de Serviço em Circuito Fechado assinados/estruturados (`org.oscar.service-receipt` v1 JSON ou QR `OSCAR-SR:1:`) via `/handoff/import-receipt` para registrar anotações de serviço e resolver ou adiar indicadores correspondentes sem duplicidades.

##### Indicadores de Manutenção Integrados (Todas as 20 Regras)

O OSCAR aplica normalização cruzada das faixas em relação à mediana horária do site sempre que pelo menos `4` faixas de portal reportarem telemetria gama (contingência `SELF_BASELINE` em sites menores) e suprime automaticamente horas de lavagem por chuva dos alertas de hardware gama e quedas de energia CA do site do ruído de violação por faixa:

| Código DTC e Severidade | O que detecta (Linguagem simples) | Limites e Janelas Padrão Principais |
| --- | --- | --- |
| `DIAG-WEATHER-RAINFALL` (`ADVISORY`) | Elevação gama coesa em todos os canais por rainout de `Rn-222 -> Pb-214` enquanto nêutrons ficam estáveis, decaindo em poucas horas; suprime falsos alertas gama durante chuva. | Gama `>= 1.15x` mediana das `6h` anteriores; nêutron dentro de `10%`; decaimento `<= 8h` (janela `24h`). |
| `DIAG-GAMMA-DIURNAL` (`MAINTENANCE`) | Oscilação gama diurna repetida de 24 horas (térmica/PMT) em dias limpos sem chuva excedendo o limite ou `>= 3x` a mediana de pares do site. | Oscilação pico-média `> 20%`; `>= 3` dias consecutivos ou `>= 5` dias totais em `7d`. |
| `DIAG-GAMMA-DRIFT` (`ADVISORY` / `MAINTENANCE`) | Deriva de linha de base gama em horas limpas de duplo horizonte: deslocamento sustentado em degrau de 14 dias (suprimido por pares para deslocamentos em todo o site, com verificação 6h pós-tamper) ou rampa monotônica de envelhecimento de 45–180d normalizada por pares. | Degrau `14d` `>= 15%` (`25%` Manutenção); rampa `45–180d` `>= 8%` (`15%` Manutenção), `>= 45` dias limpos. |
| `DIAG-GAMMA-ALIGNMENT` (`MAINTENANCE`) | Canal gama único (`g1..g4`) divergindo dos 3 canais irmãos, ou desequilíbrio entre coluna Master (`g1+g2`) vs. Slave (`g3+g4`) em horas limpas. | Divergência `> 20%` sustentada por `>= 12h` em `24h`. |
| `DIAG-GAMMA-HV-SHORT` (`MAINTENANCE` / `CRITICAL`) | Oscilações bidirecionais de alta tensão sensíveis a Poisson (`5.5σ`/`4.5σ`) com filtragem de ruído Fano, razão Fano excessiva, escalador travado/morto validado por pares (`Fano < 0.05` vs. pares Poisson) ou falhas repetidas de Gama Baixo (`GL`). | `highFano > 6.0` (ou `> 3.0` com oscilações), `>= 6` horas ruins em `24h`; `GL >= 3` (`24h`) ou `>= 5` (`7d`). |
| `DIAG-GAMMA-SUPPRESSION` (`ADVISORY`) | Quedas repetidas de fundo `>= 10%` combinadas com alarmes gama abaixo do limiar causados por veículos estacionados blindando detectores durante atualizações de fundo. | `>= 3` eventos de queda E `>= 3` alarmes gama abaixo do limiar em `7d`. |
| `DIAG-GAMMA-HIGH-REPEAT` (`ADVISORY`) | Falhas recorrentes de Gama Alto (`GH`) de rápida recuperação sem chuva agrupadas por turno UTC de 8 horas (ex.: interferência adjacente de raios X/NII). | `GH >= 3` (`24h`) ou `>= 5` (`7d`) retornando a `+-5%` em `<= 5 min`. |
| `DIAG-NEUTRON-CORONA` (`MAINTENANCE`) | Rajadas de picos de corona de alta tensão em canal único He-3 (piso `>= 8` contagens e `>= 5x` irmãos) ou elevação por umidade no início da manhã (`04:00–08:00 UTC`) vs. linha de base do meio-dia. | `>= 5` picos em `>= 2h` (ou `>= 8` em `1h`); manhã/meio-dia `>= 1.35x` em `>= 2d` de `7d`. |
| `DIAG-NEUTRON-DRIFT` (`ADVISORY` / `MAINTENANCE`) | Deslocamento sustentado de 14 dias na taxa de nêutrons (suprimido por pares para deslocamentos em todo o site em sites com `>= 4` faixas, com piso absoluto em `nps`) ou razão Fano de nêutrons anormal prolongada (`> 3.0` ou `< 0.15`). | Deslocamento `>= 25%` (`40%` Manutenção) E `>= 0.30 nps`; ou `>= 24` horas de Fano anormal em `14d`. |
| `DIAG-RF-GAMMA-NEUTRON` (`MAINTENANCE`) | Alarmes gama + nêutron simultâneos (`<= 5 s`) nos quais nêutrons da coluna Master dominam a Slave (`(n1+n2) >= 4 * (n3+n4)`), indicando interferência RF/diafonia de relé. | `>= 3` eventos simultâneos exclusivos da Master em `7d`. |
| `DIAG-TAMPER-FLAP` (`ADVISORY`) | Vibração/oscilação de alta frequência no interruptor de violação (tamper) do gabinete em faixa única com permanência ativa curta; suprimida automaticamente durante quedas CA do site. | `>= 5` transições com permanência mediana `< 30 s` em `24h`. |
| `DIAG-POWER-LOSS-TAMPER` (`CRITICAL`) | Queda de energia CA do site (`>= 2` faixas entrando em tamper em `30 s`), esgotamento da bateria de reserva em 5–9h antes da desconexão do RPM ou autonomia curta da bateria reserva. | `>= 2` faixas simultâneas; autonomia curta de bateria `< 120 min` (janela `7d`). |
| `DIAG-OCC-SPEED-ANOMALY` (`ADVISORY` / `MAINTENANCE`) | Sensor de ocupação inativo (`0` ocupações/48h vs. pares ativos), preso em alarme (`MAINTENANCE`), disparos fantasmas `< 1 s`, velocidade ausente, velocidade modal alta (`> 100 kph` excluída) ou taxa de alarme gama normalizada por pares. | Preso `>= 85%` (`24h`), fantasmas `>= 20` (`24h`), velocidade ausente `>= 40%` (`7d`), velocidade modal `> 16 kph`, taxa de alarme `>= 3%` (`7d`). |
| `DIAG-CAM-OPTICS-OCR` (`MAINTENANCE`) | Instabilidade/quedas RTSP da câmera (filtrando pisos de reinício simultâneo em múltiplas faixas), baixa luminância IR noturna (`>= 80%` em `>= 2` noites), queda de confiança P50 de OCR ou rajadas de erro WebRelay. | `>= 6` quedas ou `>= 900 s` offline (`24h`), razão OCR `<= 0.75` vs. `6d`, erros WebRelay `>= 5` (`24h`). |
| `DIAG-MOBILE-STAB-BATT` (`ADVISORY` / `MAINTENANCE`) | Queda de autonomia de bateria em `RS-350`/`Kromek D5` móvel, estabilização lenta ou perda de travamento K-40, deriva espectroscópica K-40/FWHM, desvio RTC ou perda de fixação GPS `>= 50%`. | Autonomia `< 480 min` ou queda `>= 30%` em 30d; `stabP95 > 300 s`; `|K-40| >= 2%`; `|RTC| > 30 s`. |
| `DIAG-NET-CORRELATED-DROP` (`MAINTENANCE` / `CRITICAL`) | Quedas correlacionadas de `>= 3` faixas em `<= 3 s` (`CRITICAL` com `>= 5` faixas ou problema de NIC), rebaixamento de velocidade ou erros RX/TX de hardware da NIC (separados de descartes RX benignos), deriva NTP, travamentos SMB Cargo UFF ou oscilações de túnel. | Erros de hardware NIC `>= 100` (`24h`), `|NTP| > 500 ms`, latência UFF `> 5000 ms`, quedas de túnel `>= 6` (`24h`). |
| `DIAG-HOST-STORAGE-THERMAL` (`MAINTENANCE` / `CRITICAL`) | Desgaste SMART ou erros de mídia em SSD NVMe/USB, estrangulamento térmico de CPU, uso de disco ou projeção de consumo até `85%`, backup desatualizado (`> 48h`) ou expiração TLS do gateway. | Desgaste SMART `>= 80%`, disco `>= 85%`, projeção `<= 30d`, estrangulamento `>= 3h` (`24h`), TLS `<= 30d`. |
| `DIAG-UPS-POWER-QUALITY` (`MAINTENANCE` / `CRITICAL`) | Falha `replaceBattery` da UPS do host (`CRITICAL`), subtensões da rede (`< 105 V`), transferências repetidas para bateria ou queda de autonomia de carga cheia em 30d (`CRITICAL` em `>= 50%`). | `>= 5` subtensões (`30d`), `>= 3` transferências (`7d`) ou `>= 5` (`30d`), queda de autonomia `>= 30%` (`30d`). |
| `DIAG-CONFIG-OR-REBOOT` (`ADVISORY` / `MAINTENANCE`) | Queda da máscara de detector `SG2` no controlador (`MAINTENANCE`), edições de configuração, reinícios de energia isolados no meio do dia ou desvio de relógio na meia-noite; filtra viradas do site com `>= 3` faixas. | Virada de site `>= 3` faixas, desvio de relógio `15–120 min`, `>= 3` reinícios isolados (`7d`) escalam para `MAINTENANCE`. |
| `DIAG-GAMMA-SEASONAL` (`ADVISORY` / `MAINTENANCE`) | Estabilidade sazonal e Ano a Ano (YoY) multianual do detector (até `120` meses): deriva da linha de base tranquila na madrugada (`02:00–05:00` local) do mesmo mês-calendário, amplitude sazonal anual excessiva/crescente ou degradação YoY do ruído Fano estacionário de 1 Hz na janela de pico (`12:00–16:00` local) com normalização por pares. | Deriva YoY `>= 10%` (`18%` Manutenção); amplitude anual `> 25%` (`35%` ou `>= 3x` pares Manutenção) ou alargamento YoY `>= 8 pp`; delta Fano de pico YoY `>= +0.40` e `>= 1.60` (`>= 9` meses limpos / `>= 2` meses YoY pareados). |

Para fórmulas completas das regras, proteções contra falsos positivos, limites ajustáveis `[min, max]` e modelos SPI `ServiceLoader` personalizados de Camada 1/Camada 2, consulte o [Guia do Desenvolvedor de Saúde Preditiva de Subsistemas](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md). O OSCAR valida continuamente essas regras integradas em CI com um **Verificador Monte Carlo Poisson de Verdade Fundamental** com múltiplas sementes em 24 faixas simuladas e 9 arquétipos de falha (`100%` de revocação de falhas injetadas e `0` falsos positivos em faixas limpas).

![Guia Problemas de Manutenção em Status of Health mostrando controles de triagem em lote, cartão expandido de Deriva Sustentada de Fundo Gama com o selo Verified Improved e a tabela Comparação de Telemetria Antes vs. Depois da Verificação Pós-Manutenção](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/62-predictive-subsystem-health-issues.png)

![Guia Matriz da Frota e Móveis exibindo a Matriz de Saúde da Frota de 50 faixas em 14 dias](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/63-predictive-subsystem-health-fleet-matrix.png)

![Aba Host, Energia e Regras exibindo telemetria somente leitura de hardware e armazenamento com detalhamento ao vivo de ext4 ativo e folga recuperável do VHDX WSL 2 no Windows 11, faixa de orientação de manutenção do Windows, status do certificado HTTPS e Console de Administração sem SSH](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/64-predictive-subsystem-health-infrastructure.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#37, 70s): Triagem de Saúde Preditiva de Subsistemas, Verificação Pós-Manutenção e Matriz da Frota</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/37-predictive-subsystem-health.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/37-predictive-subsystem-health.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/37-predictive-subsystem-health.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/37-predictive-subsystem-health.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/37-predictive-subsystem-health.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

#### Monitoramento Nativo de UPS e Alertas de Queda de Energia Ativos

Quando o monitoramento de UPS do host está configurado, **Status of Health** (`/health`) exibe um cartão ao vivo **UPS Power** lendo instantâneos de energia publicados pelo host através de uma montagem somente leitura segura (sem escalonamento de privilégios no contêiner). Implantações sem monitoramento de UPS configurado permanecem no estado `UNCONFIGURED` e **não exibem nada** em `/health` nem na barra superior de navegação.

- **`ONLINE` (`Online (AC Power)`):** Mostra um cartão resumido estável em `/health` com percentual de carga da bateria, autonomia estimada, percentual de carga elétrica e uma seção expansível **UPS telemetry &amp; shutdown policy details** (modelo, nome da UPS, driver, tensão de entrada, status de desligamento automático, limites de bateria/autonomia, configuração de desligamento do host e último sinal de atividade).
- **Estados de alerta ativo (`ON_BATTERY`, `LOW_BATTERY`, `SHUTTING_DOWN`, `COMMS_LOST`, `STALE`):** Exibem um banner global compacto de linha única **UPS Power Alert** no topo de todas as páginas do OSCAR Viewer e destacam o cartão **UPS Power** em `/health` (junto aos avisos **Overload** ou **Replace Battery** quando reportados pela UPS). Se a telemetria do host parar de atualizar por mais de `90 s`, o OSCAR eleva o status para `STALE` (`Telemetry Stale`) preservando sempre um aviso ativo `SHUTTING_DOWN`.
- **CLI do host e desligamento controlado seguro para o banco de dados:** Configure e verifique o monitoramento de UPS na pasta de implantação com `sudo bash oscar.sh ups configure|status|shutdown --dry-run|simulate` (Ubuntu/Linux) ou `.\oscar.bat ups configure|status|shutdown -DryRun|simulate` (Windows 11). Tanto `shutdown --dry-run` / `-DryRun` quanto `simulate` são comandos seguros de verificação que nunca param contêineres nem desligam o host. Durante um desligamento real por bateria baixa, o agente do host publica `SHUTTING_DOWN`, interrompe serviços auxiliares e o gateway, drena o OSCAR ordenadamente enquanto o PostgreSQL permanece online, executa `CHECKPOINT;` no PostgreSQL, encerra o PostgreSQL, sincroniza discos e opcionalmente desliga o host. O status censurado da UPS também é incluído automaticamente nos pacotes de suporte.

![Painel de status UPS Power e detalhes de telemetria expandidos em Status of Health](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/60-ups-health-status-panel.png)

![Banner global UPS Power Alert durante queda de energia em modo bateria](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/61-ups-power-loss-alert-banner.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#36): Configurar Monitoramento Nativo de UPS, Alertas de Queda de Energia e Desligamento Controlado</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/36-ups-monitoring-and-controlled-shutdown.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.8 Usar uma estação de trabalho de visão operacional

Abra `https://<oscar-host>/?view=<key>` ou `https://<oscar-host>/view/<key>`. O OSCAR preserva a chave durante a navegação e limita descoberta de faixas, eventos, mapas, notificações, relatórios, transferência de alarmes e Status of Health às faixas atribuídas. A URL raiz sem escopo carrega todas as faixas. Chaves inválidas e chaves válidas sem faixas atribuídas falham de forma fechada (fail-closed) e não carregam dados de faixas.

Visões operacionais separam a apresentação da estação de trabalho; elas não constituem fronteira de autorização. Utilize a autenticação do OSCAR e controles de rede quando o acesso em si precisar ser restrito.

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#10, 11.4s): Restringir Faixas de Estação de Trabalho com Visões Operacionais Fail-Closed</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/10-operational-views-scoping.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/10-operational-views-scoping.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/10-operational-views-scoping.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/10-operational-views-scoping.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/10-operational-views-scoping.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.9 Visualizar vídeo ao vivo da faixa

Abra **Lane Details** para uma faixa com câmera configurada. O painel inicialmente exibe **Preparing live video… waiting for a keyframe.** enquanto o OSCAR cria uma lista de reprodução HLS decodificável (alimentada imediatamente a partir de um cache GOP limitado e alinhado por quadro-chave quando um fluxo de entrada já está aquecido). Com uma câmera compatível, a reprodução normalmente começa dentro do intervalo de quadro-chave da câmera — de um a dois segundos — somado à latência normal de rede e navegador. Ao lado do vídeo ao vivo, você pode alternar **Show Individual Detectors** para visualizar todos os detectores gama não somados (`G1`–`G4+`) em um gráfico combinado e todos os detectores de nêutron não somados (`N1`–`N4+`) em um segundo gráfico, ou ativar **Separate Plots (Accessibility)** para separar cada detector em seu próprio gráfico para acessibilidade de daltônicos.

A câmera deve fornecer H.264 com GOP fechado e um quadro IDR/chave a cada um ou dois segundos. Um GOP mais longo ou aberto pode atrasar o início ou impedir que o primeiro segmento seja decodificado independentemente.

Quando uma câmera expõe um subfluxo de baixa largura de banda configurado, o player ao vivo exibe o seletor **Qualidade do vídeo** (**Auto** / **Alta** / **Baixa**). O modo **Auto** adapta-se perfeitamente entre o fluxo principal e o subfluxo em enlaces celulares ou WAN fracos sem transcodificação por software no servidor, e retorna automaticamente ao fluxo principal se o subfluxo estiver inacessível. Durante breves pausas em redes celulares ou WAN, o OSCAR mantém o último quadro de vídeo visível sob o selo não bloqueante **Carregando vídeo ao vivo em buffer…** em vez de deixar o player em branco.

A gravação de alarme usa o mesmo requisito de quadro-chave. Um comando `OPEN` permanece pendente por no máximo cinco segundos até que a geração de gravação atual tenha multiplexado com sucesso seu primeiro quadro-chave; pacotes do meio de um GOP são descartados. Um `CLOSE` para uma ocupação muito curta aguarda atrás desse `OPEN` e, quando necessário, pela decisão limitada de alarme/salvamento do OSCAR. O watchdog de comando por câmera só começa depois que ambas as esperas terminam e a operação de câmera é realmente submetida; nenhum período de espera é tratado como falha de câmera. Se o quadro-chave não chegar, ou o gravador parar ou falhar, o OSCAR cancela essa geração e remove seu arquivo parcial oculto em vez de anexar um MP4 vazio ou indecodificável ao evento. Verifique se o intervalo de quadro-chave H.264 é de cinco segundos ou menos quando um alarme não tiver vídeo.

Se a recuperação automática limitada se esgotar, o painel exibe **Live video could not be played.** Verifique se a câmera e a rede estão acessíveis e selecione **Retry**. Retry interrompe a tentativa anterior de fluxo e inicia uma nova; ele não exige redefinir ou reiniciar o OSCAR, reimportar faixas nem excluir estado do aplicativo ou volumes Docker.

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#11, 12.0s): Inspecionar Fluxo ao Vivo da Câmera da Faixa e Formas de Onda Gama/Nêutron</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/11-live-lane-video-and-charts.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/11-live-lane-video-and-charts.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/11-live-lane-video-and-charts.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/11-live-lane-video-and-charts.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/11-live-lane-video-and-charts.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.10 Painéis Personalizados com Widgets opcionais (`/dashboards`)

Selecione **Custom Dashboards** (`/dashboards`, indicado pelo **ícone de mosaico personalizável (`+` grade de blocos)** no menu lateral) para criar espaços de trabalho opcionais com vários widgets mantendo inalteradas todas as rotas canônicas do OSCAR (`/`, `/event-log`, `/event-details`, `/lane-view`, `/health`, `/map`, `/national-view`, `/report`):

1. **Modelos iniciais e edição de layout:** Inicie uma página personalizada a partir de **Multi-Lane Wallboard**, **Alarm &amp; Map Overview**, **Statistics Overview**, **Dashboard** ou **Blank dashboard** (ou clique em **Add Dashboard**), depois use **Edit Layout** para arrastar, redimensionar, configurar e travar widgets em grades responsivas de `12`/`8`/`4` colunas.
2. **Isolamento de escopo e portabilidade JSON:** Os layouts são salvos separadamente por operador conectado e **Visão Operacional** ativa. Use **Import / Export** para exportar definições JSON de uma ou várias páginas ou importar layouts JSON validados de `<= 512 KiB` (**Merge** ou **Replace all**).
3. **Proteções de desempenho e segurança para 50 faixas:** Cada página impõe `<= 4` widgets de vídeo ao vivo e `<= 6` widgets de gráfico de contagem ao vivo. Widgets **Alarm Statistics** usam atualização manual (`0 s`) ou automática `>= 60 s` (padrão `300 s`), widgets personalizados **Alarm/Event Table** isolam o estado de leitura/seleção do Painel principal e alertas sonoros globais de alarme permanecem ativos em `/dashboards` e em todas as rotas.

![Área de trabalho de Painéis Personalizados com Widgets opcionais e modelos iniciais](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/56-custom-dashboards-workspace.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#32): Criar, Escopar e Exportar Painéis Personalizados com Widgets Opcionais (/dashboards)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/32-custom-widget-dashboards.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/32-custom-widget-dashboards.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/32-custom-widget-dashboards.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/32-custom-widget-dashboards.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/32-custom-widget-dashboards.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 9. Estatísticas nacionais

![Estatísticas nacionais](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/30-national-statistics.png)

A página **National** (`/national-view`, indicada pelo **ícone de rede de nós conectados** na navegação do Viewer) resume cada nó configurado em uma linha por nó. As colunas são **Node ID**, **Gamma Alarms**, **Neutron Alarms**, **Gamma-Neutron Alarms**, **Occupancies**, **Tamper**, **Gamma Faults**, **Neutron Faults** e total de **Faults**. Use **Columns**, **Filters** e **Density** para ajustar a grade.

1. Selecione **All Time**, **Last 30 Days**, **Last 7 Days**, **Last 24 Hours** ou **Custom Range**.
2. Para um intervalo personalizado, escolha a data/hora de início e de término. O término não pode preceder o início.
3. Selecione **Refresh Statistics**. O OSCAR envia um comando de geração de estatísticas ao fluxo de controle do Serviço OSCAR de cada nó. Datas personalizadas são enviadas apenas para Custom Range; intervalos predefinidos usam a janela armazenada/estatística correspondente no servidor.
4. Aguarde a conclusão e revise todas as linhas. Um zero é um valor numérico retornado/ausente, não prova independente de que o nó estava acessível. Investigue qualquer erro de atualização ou fluxo de controle específico do nó.

O Viewer armazena em cache os intervalos predefinidos para alternância rápida e busca novamente após uma atualização bem-sucedida de predefinição. Os resultados dependem do agendamento de estatísticas configurado em cada nó, dos dados de origem retidos, da precisão de relógio/fuso horário e da disponibilidade de rede.

- **Guia Operational Analytics (`/national-view?tab=analytics`):** Inspecione até `120` meses (`10` anos) de volume de tráfego, taxas exclusivas de alarme, SLAs de disponibilidade de RPM e câmera com 3 casas decimais (`99.x%`), mapas de calor de escala de turnos `24×7` e conformidade de velocidade `> 8 kph` a partir de resumos mensais fechados em cache (exporte planilhas completas conforme a Seção 10).
- **Guia Operator Oversight (`/national-view?tab=oversight`):** Administradores e contas de serviço de federação autorizadas revisam resumos de supervisão porto a porto, seis cartões de KPI (incluindo **Neutron Bulk Clearances**), latência de triagem por operador, contas ativas e históricas, travas de adjudicação em lote e sinalizadores de atenção via `GET /sensorhub/oscar/diagnostics/operator-assessment`.
- **Guia Fleet Benchmark (`/national-view?tab=benchmark`):** O payload `/sensorhub/oscar/diagnostics/national-summary` de cada site inclui tendências normalizadas de confiabilidade de equipamentos e firmware móvel junto com benchmarking voluntário offline por JSON entre pares (`POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate`, protegido pelo Portal de Censura de Privacidade com zero PII).

![Guia Supervisão de Operadores na Visão Nacional mostrando Resumo de Supervisão Porto a Porto, seis cartões KPI incluindo Liberações de Nêutrons em Lote e o Painel por Operador com contas ativas e históricas e sinalizadores de atenção](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/65-operator-assessment-oversight.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#38, 44s): Auditar Avaliação de Operadores, Travas de Adjudicação em Lote e Relatórios de Supervisão</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/38-operator-assessment-and-bulk-oversight.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/38-operator-assessment-and-bulk-oversight.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/38-operator-assessment-and-bulk-oversight.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/38-operator-assessment-and-bulk-oversight.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/38-operator-assessment-and-bulk-oversight.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Guia Análise Operacional na Visão Nacional mostrando a visualização de 10 anos e 120 meses com Total de Ocupações e Taxa de Alarme, SLAs de Disponibilidade de RPM e Câmera e o gráfico de Tendência de Tráfego e Taxa de Alarme de 2017-01 a 2026-12](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/66-operational-analytics-multi-year.png)

![Guia Benchmark de Frota na Visão Nacional mostrando envio offline voluntário de JSON de pares passando pelo Portal de Censura de Privacidade com zero PII e comparando Modelos de Equipamento de Portal e Modelo e Firmware Móveis por confiabilidade a cada 1.000 horas](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/67-fleet-benchmark-cross-site.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#39, 51.5s): Analisar Estatísticas Operacionais Multianuais, SLAs de Disponibilidade e Benchmarks Entre Sites</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/39-multi-year-operational-analytics-and-fleet-benchmarking.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 10. Geração de relatórios

![Gerador de Relatórios com relatório RDS Site gerado](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/31-report-generator.png)

O **Report Generator** (`/report`, indicado pelo **ícone de gráfico de barras** na navegação do Viewer) gera novos relatórios no bucket `reports` do nó selecionado (`PDF`, `CSV`, `JSON` ou `Excel (.xlsx)`). O painel **Generated Report** exibe o PDF incorporado ou uma pré-visualização tabular interativa com download direto. Os administradores também podem abrir o atalho **Fleet Reliability Export** verificado quanto à privacidade a partir desta página.

1. Selecione um **Node**.
2. Selecione **Report Scope**:
   - **Entire Node**: Agrega todas as faixas no nó selecionado.
   - **Operational View**: Limita o relatório a todas as faixas atribuídas à chave de Visão Operacional escolhida.
   - **Specific Lanes**: Permite escolher uma ou mais faixas individuais (**Select All** alterna a lista completa de faixas).
3. Selecione **Report Type**:
   - **Relatório RDS Site (`RDS_SITE`)**: Resumo executivo de KPIs do site, taxas de ocupação e alarme, detalhamento de disposições automáticas (`EML Suppressed (9999)`, `Extended Occupancy Gamma Alarm (9998)` e `Operator Review Required`), detalhamento de falhas, capacidade de armazenamento e tabela resumida por faixa (sem tabelas duplicadas).
   - **Relatório de Faixa (`LANE`)**: KPIs operacionais por faixa, taxas de alarme e disposições automáticas (`9998`/`9999`), detalhamento de falhas e atividade em série temporal diária para o escopo selecionado.
   - **Relatório de Eventos (`EVENT`)**: Escolha **Alarms and Occupancies**, **Alarms** ou **State of Health** (`Gamma High`, `Gamma Low`, `Neutron High`, `Tamper`) para gerar gráficos de séries temporais, tabelas e matrizes de coocorrência **UpSet**. Categorias povoadas aparecem primeiro, e interseções raras de `SNM Present` além da coluna 18 são agrupadas em uma coluna carmesim **`Other SNM`** para que as barras verticais de SNM sempre igualem o total exato do conjunto `SNM`.
   - **Relatório de Adjudicação (`ADJUDICATION`)**: Começa com as tabelas consolidadas de **Disposition** e **Isotope Results** de **All Selected Lanes (`ALL_LANES`)** em todas as faixas do escopo, seguidas pelas seções individuais de **Disposition** e **Isotope Results** para cada faixa selecionada.
   - **Extrato Detalhado de Adjudicações (`ADJUDICATION_DETAILS`)**: Extrato completo de auditoria linha a linha dos envios individuais de adjudicação (`Submission Time`, `Lane`, `Username`, `Occupancy Count`, `Adjudication Code`, `Feedback`, `Secondary Inspection Status`, `Isotopes`, `Vehicle ID`, `File Paths` e `Occupancy ID`).
   - **Relatório de Incidente de Veículo (`VEHICLE_INCIDENT`)**: Dossiê consolidado multi-passagem para um Vehicle ID normalizado (contêiner ISO 6346 ou placa em adjudicações de operadores e leituras OCR, incluindo passagens opcionais em nós federados). Combina KPIs do incidente, comparação cronológica de passagens (trânsitos primários para secundários RS-350), perfis gama/nêutron sobrepostos, achados EML e WebID, quadros-chave retidos e recortes OCR, além do histórico completo de adjudicação.
   - **Saúde de Subsistemas e Histórico de Manutenção (`SUBSYSTEM_HEALTH`)**: Relatório de confiabilidade de longo prazo resumindo indicadores de manutenção ativos e históricos (`DIAG-...`), disponibilidade por faixa e KPIs de linha de base, saúde de unidades espectroscópicas móveis, resumos de host/UPS, anotações de serviço de manutenção registradas e deltas e resultados de escalonamento da **Verificação Automática Pós-Manutenção Antes/Depois**. Lê diretamente de fragmentos mensais limitados com zero consultas DuckDB em `PDF`, `CSV`, `JSON` e `Excel (.xlsx)`.
   - **Relatório de Avaliação de Operadores (`OPERATOR_ASSESSMENT`)**: Relatório de supervisão em streaming em 4 formatos (abas `Summary`, `Operators` e `Bulk Batches` no `.xlsx`) resumindo latência inicial de triagem por operador, distribuições de disposições, travas de adjudicação em lote, sinalizadores de atenção e triagem inicial multiator vs. readjudicação e revisão de supervisor. Lê de consolidações mensais compactas de operadores com zero aberturas de DuckDB.
   - **Relatório de Análise Operacional (`OPERATIONAL_ANALYTICS`)**: Relatório analítico multianual em streaming em 4 formatos (abas `Site Summary`, `Trend Series`, `Lane SLA &amp; Speed`, `24x7 Shift Heatmap` e `Speed Distribution` no `.xlsx`) cobrindo volume de fluxo, decomposição exclusiva de alarmes, SLAs de disponibilidade de RPM e câmera com 3 casas decimais (`99.x%`), mapa de calor de escala de turnos `24×7` e conformidade de velocidade `> 8 kph` (excluindo rigorosamente artefatos de barreira fotoelétrica `> 100 kph`). Lê de resumos operacionais mensais fechados em cache com zero crescimento de índice SQL e zero aberturas de DuckDB.
4. Selecione **Export Format**: **PDF**, **CSV**, **JSON** ou **Excel (`.xlsx`)**.
5. Selecione **Last 24 Hours**, **Last 7 Days**, **Last 30 Days**, **This Month** ou **Custom Range**. Custom exige data/hora de início e término, e o término não pode preceder o início.
6. Selecione **Generate Report**. Mantenha a página aberta até que a geração seja concluída.
7. Revise o relatório gerado no painel à direita:
   - Relatórios **PDF** renderizam diretamente no visualizador de PDF incorporado com controles do navegador para zoom, impressão e download.
   - Relatórios **CSV**, **JSON** e **Excel (`.xlsx`)** renderizam uma pré-visualização tabular integrada ao lado de um botão **Download** (exportações multianuais muito grandes exibem um aviso de tamanho na pré-visualização, enquanto **Download** sempre obtém o arquivo completo).

### Limites de exportação multianual e comportamento por formato

- **Exportações multianuais completas (`CSV`, `JSON` e `Excel (.xlsx)`):** Transmitem cada linha correspondente diretamente para disco ao longo de períodos multianuais (incluindo extratos de 10 anos de `ADJUDICATION` e `ADJUDICATION_DETAILS`) com **zero truncamento de linhas**.
- **Limite imprimível de linhas detalhadas em `PDF` (`10,000` linhas):** Para manter os arquivos PDF imprimíveis e ágeis, tabelas detalhadas em PDF limitam-se a **`10,000` linhas**. Quando as linhas correspondentes excedem `10,000`, o PDF exibe um aviso claro orientando os operadores a exportar em **`CSV`**, **`JSON`** ou **`Excel (.xlsx)`** para obter o conjunto completo de registros.
- **Consolidação mensal automática para PDFs multianuais de `Event` (`EVENT`):** Quando um PDF `EVENT` abrange vários anos, o OSCAR consolida automaticamente séries diárias em **resumos mensais** para que gráficos de tendência e tabelas permaneçam concisos e legíveis.

Toda solicitação de relatório gera um arquivo novo e sobrescreve qualquer arquivo anterior com o mesmo nó, tipo, formato e janela de tempo, garantindo que ocupações ou adjudicações recém-registradas sejam sempre incluídas imediatamente. Os relatórios refletem apenas dados retidos; dados de origem ausentes ou expirados não podem ser reconstruídos pelo gerador de relatórios.

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#16, 19.6s): Analisar Estatísticas da Visão Nacional e Gerar Relatórios Multiformato</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/16-national-statistics-and-reports.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/16-national-statistics-and-reports.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/16-national-statistics-and-reports.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/16-national-statistics-and-reports.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/16-national-statistics-and-reports.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 11. Federação de nós

![Federação de nós](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/32-node-federation.png)

A página **Servers / Nodes** (`/servers`, indicada pelo **ícone de nuvem** na navegação do Viewer) permite que um único Viewer consulte vários nós OSCAR/OpenSensorHub. O nó local derivado do navegador é o padrão e não pode ser excluído. Nós remotos podem ser adicionados, editados ou excluídos.

### 11.1 Adicionar ou editar um nó

1. Informe um **Name** único e o **Address** do nó (nome de host ou IP, sem `http://` nem `https://`).
2. Informe **Port** (`443` ao conectar pelo gateway HTTPS padrão ou no modo Token de Federação; `8282` ao conectar diretamente a um ouvinte HTTP SensorHub sem proxy).
3. Informe o **Connected Systems API Endpoint**; o padrão é `/api`. Ele é anexado à raiz fixa do SensorHub `/sensorhub`.
4. Ative **Use a secure connection** para HTTPS/WSS/MQTTS. Use-o sempre que o endpoint remoto suportar TLS; o nome do endereço/certificado deve coincidir.
5. Selecione **Authentication Method** (ou clique em **Use Federation Token (`oscar_fed_...`)** no topo do formulário, ou abra `/servers?auth=bearer` diretamente em **Users & Access -> Federation Tokens**):
   - **Interactive Browser Session (Cookie / Passkey / SSO)** (padrão): informe **Username** e **Password** uma vez para estabelecer um cookie de sessão `HttpOnly` opaco; o Viewer descarta imediatamente a senha inserida após a autenticação.
   - **Federation Service Token (`oscar_fed_...`)** (recomendado para federação autônoma de Visão Nacional e Busca de Veículos Multi-Passagem): emita um token revogável `Viewer` ou `Operator` no nó remoto em **Users & Access -> Federation Tokens** e cole-o em **Federation Service Token**. Colar um token `oscar_fed_...` alterna automaticamente o formulário para o modo Federation Token + HTTPS `443` e autentica tanto requisições da API HTTP quanto fluxos MQTT ao vivo sem compartilhar senhas humanas.
   - **Nó somente Basic (Basic-only node)**: utilize apenas ao conectar-se a um servidor OpenSensorHub legado sem endpoints de sessão ou token; as credenciais permanecem apenas em memória até recarregar.
6. Selecione **Add Node** ou **Save**. O OSCAR testa primeiro o endpoint completo do Connected Systems e exibe um selo de modo de autenticação (`Browser Session`, `Federation Token` ou `HTTP Basic`) em cada cartão de nó configurado. Um nó inacessível ou não autorizado não é salvo. **Cancel** abandona as edições.

A configuração salva do nó inclui nome, endpoints de rede, modo TLS/autenticação e metadados de mapa. Nomes de usuário e senhas são deliberadamente excluídos do armazenamento do navegador, inclusive ao recarregar entradas salvas anteriormente. Um cookie de sessão é gerenciado pelo servidor remoto; credenciais de nós somente Basic devem ser reinseridas após recarregar.

Nomes duplicados e pares endereço/porta duplicados são rejeitados. **Edit** altera um nó; **Delete** remove um nó remoto da lista de federação deste navegador, mas não exclui o servidor remoto nem seus dados. Um nó remoto deve permitir a origem do Viewer, credenciais, caminhos de API/bucket, tráfego WebSocket/MQTT e confiança de certificado, conforme aplicável.

### 11.2 Verificar a federação

1. Confirme se o nó aparece em **Nodes** sem erro.
2. Abra Dashboard/Events e verifique se suas faixas e ocupações exibem o nome do nó remoto.
3. Abra National e atualize as estatísticas; cada nó configurado acessível deve apresentar uma linha.
4. Gere um relatório específico do nó e abra um evento desse nó para validar acesso ao Connected Systems, controle, bucket e mídia — não apenas o login.
5. Após recarregar a página, confirme se nós compatíveis com sessão reconectam-se. Reinsira credenciais para qualquer nó somente Basic.

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#08, 16.9s): Iniciar Sessão no OSCAR Viewer, Alterar Idioma e Gerenciar Nós</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/08-viewer-signin-language-and-nodes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/08-viewer-signin-language-and-nodes.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/08-viewer-signin-language-and-nodes.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/08-viewer-signin-language-and-nodes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/08-viewer-signin-language-and-nodes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 11.3 Busca multi-nó de veículos, relatórios consolidados de incidentes e revogação centralizada de usuários

- **Busca e relatórios de veículos entre sites:** Depois que portais remotos são conectados via Tokens de Serviço de Federação `oscar_fed_...`, **Events -> Compare Passes** correlaciona IDs normalizados de contêineres ISO 6346 e placas de veículos simultaneamente em todos os nós acessíveis. No **Report Generator**, marcar **Include correlated passes from federated nodes** em um **Relatório de Incidente de Veículo (`VEHICLE_INCIDENT`)** produz um único dossiê em `PDF`, `CSV`, `JSON` ou `Excel (.xlsx)` identificando cada passagem com seu nó e faixa de origem.
- **Revogação centralizada imediata de usuários:** Em implantações que utilizam [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub), desative ou exclua um usuário desligado no Authentik (**Directory -> Users**). O acesso remoto cessa imediatamente no gateway sem atraso de sondagem, e os administradores podem remover qualquer linha de usuário em cache em **Users &amp; Access -> Users &amp; Roles** (Passkeys locais offline continuam independentes na LAN).

![Busca e Comparação Multi-Nó de Veículos](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/41-multi-node-vehicle-search.png)

![Relatório Consolidado Multi-Nó de Incidente de Veículo](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/42-multi-node-incident-report.png)

![Desligamento e Revogação Centralizada de Usuário SSO](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/43-sso-user-revocation.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#20, 28.4s): Federar Nós Multi-Site, Buscar Veículos Entre Portais e Gerar Relatórios</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/20-multi-node-federation-vehicle-search-and-report.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#21, 24.0s): Integrar Usuários Passkey SSO Authentik e Revogar Acesso em Todas as Camadas</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/21-federated-sso-passkey-onboarding-and-revocation.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 12. Retenção de dados e comportamento de armazenamento

O OSCAR 4.6.7 (Empanada) usa uma arquitetura de armazenamento em camadas com PostgreSQL 19.0 + PostGIS 3.7.0 e Apache Parquet V2 projetada para operação de 10 anos com 50 faixas:

- **Armazenamento em camadas PostgreSQL e Parquet (`PARQUET_PRIMARY`):** `PARQUET_PRIMARY` é o único modo de armazenamento do OSCAR 4.6.7 (o Sandbox Prático de Treinamento efêmero também roda em `PARQUET_PRIMARY` com o arquivamento frio desativado). Saídas operacionais, probatórias e de detectores móveis entram em janelas de preparação (staging) do PostgreSQL de 30 minutos e são arquivadas automaticamente em arquivos Apache Parquet V2 compactados cinco minutos após o fechamento de cada janela — separando telemetria de alta taxa gravada uma única vez de arquivos de eventos compactados e pesquisáveis (`RAW_EVENTS` -> `DAILY_EVENTS` -> `MONTHLY_EVENTS`). Após verificação exata de linhas e integridade, as partições de preparação concluídas são descartadas automaticamente para que o PostgreSQL permaneça compacto. Adjudicações e readjudicações de eventos arquivados aplicam-se de forma limpa sem reescrever arquivos Parquet históricos, e toda exclusão verifica propriedade de arquivo, integridade e retenções legais ativas em modo fail-closed.
- **Diário direto de arquivos diários:** Cada driver de RPM grava mensagens brutas do portal de forma síncrona em um diário binário recuperável contra falhas e publica cada dia-calendário concluído como um CSV imutável acompanhado de manifesto SHA-256. Os arquivos diários fluem ao vivo para o diário sem armazenamento triplicado no PostgreSQL ou Parquet, e **Event Details** e **Lane View** servem continuamente tanto o diário ativo de hoje quanto os CSVs de dias concluídos (incluindo janelas que atravessam a meia-noite). Segmentos selados do diário são retidos por 30 dias após publicação verificada, com uma trava opcional de confirmação de backup (`requireBackupBeforeSealedJournalDeletion`). A retenção do banco de dados nunca deve substituir este diário.
- **Vídeo de alarme retido e mídia de 5 quadros:** Cada gravação de ocupação está vinculada exatamente à sua faixa, câmera, carimbo de data/hora e geração de gravação; gravações com falha, sem alarme ou parciais são removidas de forma limpa em vez de serem anexadas a outro evento. Clipes de alarme elegíveis são convertidos assincronamente em cinco JPEGs verificados (consulte as Seções 4.3 e 4.4 para padrões de temporização e pressão), mantêm o MP4 de origem durante um período de carência de reversão de 24 horas e descartam quadros secundários após 30 dias preservando o quadro-chave central (`frame-03.jpg`). A limpeza por pressão de armazenamento remove apenas conjuntos completos de mídia elegíveis e nunca exclui arquivos diários, relatórios, adjudicações, retenções legais ou arquivos Parquet.
- **Saúde Preditiva de Subsistemas, Operadores e Consolidações Operacionais (`<stateDir>/subsystem-health/`):** Consolidações horárias limitadas `O(1)`, resumos em cache de análise operacional de meses fechados (`operational-analytics-cache.v1.json.gz`), consolidações mensais compactas de avaliação de operadores, anotações de serviço e estado de reconhecimento de indicadores persistem como arquivos JSON atômicos e fragmentos NDJSON mensais compactados (`YYYY-MM.ndjson.gz`), adicionando zero índices SQL crescentes, zero migrações de esquema de banco de dados e zero aberturas de DuckDB em requisições interativas de UI ou relatórios.
- **Backups, atualizações e desligamento controlado:** Backups gerenciados pelo OSCAR vêm desativados por padrão; sites que exijam um instantâneo de recuperação gerenciado pelo OSCAR podem optar pelo modo `single` em um caminho absoluto dedicado de backup (protegendo a chave de criptografia separadamente). Use apenas o inicializador da versão (`archive status`, `archive verify`, retenções legais, exportação portátil, purga tokenizada e `backup`/`backup-verify` no modo `single`) — nunca exclua manualmente arquivos catalogados. Sites piloto anteriores à versão 4.0 executam um novo `oscar init`, enquanto todas as versões `4.0.x -> 4.x -> 5.x` atualizam de forma limpa no local com segurança de reversão automática. Use sempre o inicializador da versão para `stop` e `restart` (nunca `docker compose stop`/`restart` sem escopo) para que o gateway pare primeiro, o OSCAR drene enquanto o PostgreSQL permanece online e o PostgreSQL pare por último; o desligamento controlado nativo de UPS segue a mesma drenagem ordenada acrescida de um `CHECKPOINT;` explícito do PostgreSQL.
- **Listagens de bucket seguras para escala:** O Bucket Storage impõe paginação limitada por cursor e expõe cabeçalhos de tamanho e truncamento (`X-OSCAR-Truncated`, `X-OSCAR-Object-Size`), rejeitando listagens completas sem escopo em buckets de alta cardinalidade (`videos`, `dailyfiles`, `ocr`) com HTTP `400` para que arquivos multianuais nunca esgotem a memória do servidor.

Antes de alterar retenção, seleção de banco de dados, caminhos de armazenamento, modo de backup ou **Delete Data on Lane Removal**, confirme os requisitos de evidência, privacidade, retenção legal, recuperação e destruição de registros do site. Os guias de armazenamento empacotados em `documentation/` constituem os manuais operacionais oficiais.

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#01, 11.2s): Inicializar Implantação OSCAR, Credenciais de Administrador e TLS</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/01-deployment-init-and-credentials.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/01-deployment-init-and-credentials.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/01-deployment-init-and-credentials.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/01-deployment-init-and-credentials.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/01-deployment-init-and-credentials.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#02, 12.8s): Atualizar o OSCAR em um Diretório de Versão Limpo</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/02-clean-directory-upgrade.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/02-clean-directory-upgrade.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/02-clean-directory-upgrade.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/02-clean-directory-upgrade.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/02-clean-directory-upgrade.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#03, 11.4s): Verificar Arquivos de Camada Fria Parquet e Backup de Instantâneo Único</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/03-archive-and-snapshot-backup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/03-archive-and-snapshot-backup.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/03-archive-and-snapshot-backup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/03-archive-and-snapshot-backup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/03-archive-and-snapshot-backup.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

Abra **USB Backups** (`/usb-backups`, indicado pelo **ícone de tridente USB**) para inspecionar unidades de backup USB NVMe em modo Contínuo e Ocasional e acionar a ejeção segura em campo. Abra **Runtime Extensions** (`/extensions`, indicado pelo **ícone de peça de quebra-cabeça**) para substituir a quente pacotes OCR, mapas-base regionais offline `.pmtiles` em **Map** (`/map`, **ícone de marcador de mapa**), compartilhamentos Cargo NII e pacotes `.json` ou plugins SPI `.jar`/`.zip` de **Predictive Maintenance** protegidos contra atualizações. Os administradores também podem ajustar todas as 20 regras integradas diretamente no navegador pelo **Visual 20-Rule Threshold Editor** (`/extensions?tab=diagnostics`, persistido em `/var/lib/oscar/extensions/diagnostics/` com **Reset to Shipped Default** em 1 clique).

**Administração de Host Sem SSH (`/health?tab=infrastructure` e `/sensorhub/oscar/host-admin/*`):** Quando o agente de host desacoplado (`oscar-host-admin.sh` no Ubuntu 24.04/26.04 LTS ou `oscar-host-admin.ps1` no Windows 11 + WSL 2) está ativado, os administradores executam **19 operações de host estritamente em lista de permissão** diretamente em **Status of Health -> Host, Power &amp; Rules** sem SSH e com **zero acesso a `docker.sock`**. As ações suportadas abrangem política e simulação de UPS (`ups-status`, `ups-configure`, `ups-disable`, `ups-dry-run`), download da CA Raiz TLS e atualização de SAN (`tls-refresh`), verificação de arquivo e Retenções Legais (`archive-status`, `archive-verify`, `archive-hold-list`, `archive-hold-create`, `archive-hold-release`). Incluem também prontidão do host (`host-check`), atualização de saúde do host (`host-health-refresh`), logs de contêiner censurados (`container-logs`), descoberta somente leitura de Sensor-LAN (`discover-devices`), inscrição no Hub Zero-Trust (`remote-access-status`, `remote-access-enroll` com isolamento efêmero de chave `0600`) e ciclo de vida do Proxy RPM de CAS (`rpm-proxy-status`, `rpm-proxy-restart`, `rpm-proxy-stop`). Em hosts Ubuntu Linux, `/health?tab=infrastructure` também exibe o espaço livre em `/boot`, atualizações de segurança pendentes do Ubuntu e Docker CE, estado de reinicialização necessária, idade do cache APT e data de EOL do Ubuntu LTS, além das ações exclusivas de Linux `os-patch-check`, `os-patch-apply` (espera cancelável em ociosidade, confirmação `PATCH` e proteção LUKS2/TPM2) e `os-patch-export-manifest` executadas via `sudo bash oscar.sh os-patch` (com pacotes off-line verificados por GPG para sites isolados). Operações destrutivas e de inicialização inicial permanecem estritamente restritas à CLI do host.

![Gerenciador de Backups USB NVMe Contínuos e Ocasionais](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/45-usb-backups-manager.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#24, 16.7s): Gerenciar Backups USB NVMe Contínuos e Ocasionais e Ejeção Segura em Campo</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/24-continual-and-occasional-usb-backups.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/24-continual-and-occasional-usb-backups.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/24-continual-and-occasional-usb-backups.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/24-continual-and-occasional-usb-backups.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/24-continual-and-occasional-usb-backups.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Central de Extensões em Tempo de Execução Plugáveis e Pacotes Regionais](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/46-runtime-extensions-hub.png)

![Mapa-Base Regional Offline PMTiles Isolado na Visão de Mapa](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/47-offline-pmtiles-basemap.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#25, 20.7s): Trocar Pacotes OCR Plugáveis e Mapas-Base Regionais Offline .pmtiles</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/25-pluggable-runtime-extensions-and-pmtiles.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Editor Visual de Regras e Limites de Manutenção Preditiva em Runtime Extensions mostrando todas as 20 regras integradas, chaves individuais de ativação e entradas de parâmetros limitadas por mínimo/máximo](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/68-diagnostics-visual-rule-editor.png)

![Console de Administração de Host Sem SSH em Status of Health mostrando o selo Connected da ponte, indicador de zero docker.sock dentro dos contêineres, todas as seis seções administrativas permitidas incluindo Compactar Disco Virtual WSL no Windows e Tarefas Recentes](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/69-host-admin-zero-ssh-console.png)

![Correções de segurança do Ubuntu e Docker no Console de Administração do Host sem SSH exibindo espaço livre em /boot, atualizações pendentes, pacotes Docker retidos, fim de suporte LTS, verificação, exportação de manifesto offline, aplicação e logs redigidos](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/75-ubuntu-os-docker-security-patching.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#40, 69s): Ajustar Regras de Manutenção Preditiva Visualmente e Executar Administração de Host Sem SSH</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/40-visual-diagnostic-rule-editor-and-host-admin-console.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Interface gráfica do Utilitário de Manutenção OSCAR no Windows 11 exibindo delegação Multi-Admin S4U Broker sem senha compartilhada, postura ao vivo do convidado OSCAR-Linux e folga do VHDX não esparso, faixa WAITING_FOR_BACKUP com Cancelar Espera, todos os oito botões guiados e saída do console ao vivo](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/70-windows-maintenance-utility-gui.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#23, 53s): Preparar hosts Windows 11 WSL 2, executar manutenção via GUI e dimensionar OCR 100%</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/23-windows-wsl2-host-readiness-and-ocr-scaling.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#26, 15.6s): Preparar Ubuntu 24.04 Fora do Site e Migrar para Sub-Redes Isoladas de Portal</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/26-ubuntu-hotel-staging-and-airgapped-cutover.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### Compartilhamento de Inspeção Não Intrusiva de Carga (WCO UFF 2.0 e 3.0) e inspeção de radiografias de 16 bits

A integração de compartilhamento Cargo UFF vem **desativada por padrão** (`enabled = false`), de modo que portais RPM independentes não exibem controles extras na interface, tarefas em segundo plano nem consultas de rede. Mesmo com a integração de compartilhamento desligada, os operadores podem inspecionar arquivos `.uff` locais (`até 200 MB`) sob demanda por meio de **Upload Files** em **Secondary Inspection** (extraindo automaticamente qualquer espectro `.n42` incorporado para o WebID e preenchendo campos **Vehicle ID** não editados).

Para portais que operam ao lado de scanners NII de raios X para carga (`UFF 2.0` ou `UFF 3.0.0`):

- **Configuração de compartilhamento SMB somente leitura:** Abra **Runtime Extensions** (`/extensions`, **ícone de peça de quebra-cabeça**) **-> Cargo NII (WCO UFF)**, informe um compartilhamento SMBv2/SMBv3 somente leitura (como `\\nas.port.local\oscar-uff`; as credenciais são criptografadas em repouso e censuradas nos pacotes de suporte), clique em **Test Connection** e clique em **Save &amp; Apply**.
- **Indexação fragmentada assíncrona do mais recente para o mais antigo:** A descoberta e atualização do compartilhamento executam de forma assíncrona em segundo plano sem bloquear a interface, percorrendo pastas **do mais recente para o mais antigo** em grandes compartilhamentos NAS portuários (limite padrão de `500,000` arquivos via `OSCAR_UFF_MAX_INDEXED_FILES`, configurável de `1` a `2,000,000`, mantendo até `50,000` resumos mais recentes quentes em memória). O OSCAR persiste arquivos de índice mensais fragmentados com filtragem por ID de contêiner para que buscas permaneçam rápidas em compartilhamentos multianuais.
- **Banner de aviso de truncamento para operadores:** Se o compartilhamento contiver mais arquivos `.uff` do que o limite configurado, o OSCAR exibirá um banner de aviso claro tanto em **Runtime Extensions -> Cargo NII (WCO UFF)** quanto no **Cargo UFF Share Browser** mostrando totais indexados vs. descobertos para que os operadores saibam que varreduras mais antigas além do limite estão excluídas.
- **Correlação, revisão de raios X de 16 bits e vinculação sem download:** Os operadores podem correlacionar varreduras automaticamente por contêiner ou placa (incluindo **correspondência aproximada de OCR com 1 caractere** `OCR ±1`), navegar por faixa de scanner e janela de alarme (**Browse Cargo UFF**) ou pesquisar varreduras **Tier-1** sem rótulo colando um UUID UFF ou caminho `.uff` em **Events** (`/event-log`). O visualizador integrado exibe radiografias TIFF de 16 bits com bandas de material **HEMD** (`Z_eff`) alinhadas ao perfil gama/nêutron do RPM e vincula varreduras a adjudicações sem baixar grandes arquivos do NAS.

![Configuração de Compartilhamento SMB Somente Leitura Cargo NII em Runtime Extensions](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/48-cargo-uff-smb-share-extension.png)

![Navegador de Compartilhamento Cargo UFF e Correlação Aproximada de OCR de 1 Caractere](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/50-cargo-uff-smb-picker-and-fuzzy-ocr.png)

![Radiografia de Raios X de Carga de 16 Bits, Sobreposição de Material HEMD e Alinhamento da Faixa RPM](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/49-cargo-uff-16bit-xray-inspector.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#27, 24.5s): Conectar Compartilhamentos SMB Cargo UFF, Buscar por UUID e Inspecionar Radiografias de 16 Bits</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/27-cargo-uff-smb-and-xray-inspection.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 13. Lista de verificação de validação

### Certificado e acesso

- [ ] O navegador abre o nome de host correto do OSCAR sem aviso de certificado.
- [ ] A impressão digital do certificado confiável coincide com a fornecida pelo administrador.
- [ ] O login de administrador funciona; não existe senha de produção padrão nem compartilhada.
- [ ] A seleção de idioma abre os controles e a ajuda traduzidos correspondentes.

### Módulo de Serviço do OSCAR

- [ ] O Node ID é único e estável.
- [ ] O Database ID, a raiz Web ID, o intervalo de estatísticas e o Auto Start estão em conformidade com a política do site.
- [ ] As configurações de retenção de vídeo e de pressão de armazenamento foram revisadas antes de ativar a limpeza.
- [ ] Foi utilizada uma configuração/banco de dados novo do OSCAR 4.6.7 ou uma atualização local aprovada 4.x; o status de arquivo e a verificação de integridade são aprovados.
- [ ] O modo de backup está registrado. O modo desativado não cria backup gerenciado pelo OSCAR; se `single` estiver habilitado, seu instantâneo atual passa na verificação, sua chave externa está custodiada separadamente e um teste isolado de restauração foi aprovado.
- [ ] Uma faixa de amostra publica um CSV/manifesto diário respaldado pelo diário; eventos retidos exibem cinco JPEGs enquanto eventos legados continuam sendo reproduzidos.
- [ ] Bucket Storage Service e OSCAR Service Module estão iniciados (Started).

### Diagrama do site

- [ ] A imagem está orientada ao norte, bem recortada e no formato PNG/JPG/JPEG.
- [ ] Os valores inferior esquerdo e superior direito são válidos, corretamente ordenados e diferentes de zero.
- [ ] O envio (Upload) reporta sucesso; Save & Apply foi utilizado; o Save global foi confirmado com Yes; a notificação de salvamento apareceu.
- [ ] O Viewer inicia na extensão do diagrama; o alinhamento da imagem e as posições dos marcadores de faixa estão corretos.

### Faixas e dispositivos

- [ ] Todo nome de faixa tem 12 caracteres ou menos e todo Unique ID é único.
- [ ] Tipo de RPM, host, porta e opções específicas do tipo correspondem ao dispositivo.
- [ ] Tipo de câmera, host/porta, credenciais, caminho/codec e valor de buffer estão corretos para cada câmera.
- [ ] Os módulos filhos esperados existem e alcançam Started; falha de hardware em uma faixa não bloqueia a validação de outras faixas.
- [ ] O Save global foi selecionado e confirmado com Yes após a importação/configuração manual; a notificação de salvamento apareceu.

### Viewer

- [ ] O status das faixas e os marcadores no mapa são atualizados.
- [ ] Uma ocupação de teste aparece com valores plausíveis.
- [ ] Vídeos ao vivo e gravados das câmeras carregam, inclusive após atualizar o navegador.
- [ ] Event Details abre sem exceção no cliente.
- [ ] Uma adjudicação de teste controlada pode ser revisada e enviada segundo o procedimento do site.
- [ ] Filtros AND/OR aninhados em Events, seleção de todos os resultados filtrados, uma adjudicação em lote controlada, atualização de National e cada tipo de relatório exigido foram testados.
- [ ] Um QR de alarme controlado é exportado, lido/importado no dispositivo receptor, passa na verificação de integridade e redesenha curvas gama/nêutron plausíveis.
- [ ] **Status of Health** lista todas as faixas esperadas; RPM e câmeras mostram Online/Offline/Waiting corretamente, falhas mostram Fault/Clear/Unknown corretamente e testes aprovados de gama, nêutron, tamper e ocupação prolongada de um minuto produzem o estado esperado.
- [ ] **Status of Health** renderiza o console **Subsystem Health**, a **Fleet Health Matrix**, os selos de Verificação Pós-Manutenção Antes/Depois e **Assessment Rules & Advisors**; se configurado, **Host Hardware & Storage Health** (`oscar host-health status`) relata telemetria atualizada, e exportações de `SUBSYSTEM_HEALTH`, `OPERATOR_ASSESSMENT` e `OPERATIONAL_ANALYTICS` concluem com sucesso.
- [ ] Em **Runtime Extensions -> Predictive Maintenance** (`/extensions?tab=diagnostics`), o Editor Visual de Limites de 20 Regras exibe todas as 20 regras e — quando ativada — a ponte de Administração de Host Sem SSH relata um sinal de atividade atualizado.
- [ ] A URL sem escopo mostra todas as faixas, e cada URL `?view=<key>` ou `/view/<key>` aprovada mostra apenas suas faixas atribuídas em Dashboard, Events, relatórios, transferência de alarmes e Status of Health.
- [ ] Cada nó federado foi verificado novamente após recarregar o navegador; nenhuma credencial foi encontrada no armazenamento do navegador.

### Atualização guiada (`:443`) e sandbox efêmero prático de treinamento (`:8444`)

- **Modo de Revisão Somente Leitura (`:443`):** Qualquer usuário autenticado pode clicar em **Guided Walkthrough** (**ícone de capelo** na barra superior ou dentro de **Help (`?`)**, **ícone de interrogação em círculo (`?`)**) no console ao vivo sem criar alarmes falsos nem modificar dados operacionais. Ele oferece todos os **23 laboratórios por função** em `en`, `es`, `fr` e `el` (com termos-chave em linguagem simples, armadilhas comuns, guias de função e barras de progresso), todos os **40 guias de vídeo offline integrados em `1080p` `30 fps`** com legendas que alternam automaticamente, capturas de tela anotadas e botões **Highlight Icon** em 1 clique para destacar **Status of Health** ou qualquer ferramenta do console na tela.
- **Iniciar o Sandbox Prático de Treinamento (`oscar-sandbox`, `:8444`):** Pratique injeção de alarmes, envio de arquivos de amostra ou edição de faixas com segurança antes de tocar em sensores reais. Inicie em 1 clique a partir de **Guided Walkthrough** / **Help (`?`)** (quando `sudo bash oscar.sh sandbox enable-ui-bridge` está ativado no Ubuntu) ou via CLI (qualquer usuário autenticado pode iniciar; `stop`/`reset` antecipado exige **Administrator**):
  - **Ubuntu Server 24.04 / 26.04 LTS:** `sudo bash oscar.sh sandbox start` (parar e apagar com `sudo bash oscar.sh sandbox stop`).
  - **Windows 11 + WSL 2:** `.\oscar.bat sandbox start` (parar e apagar com `.\oscar.bat sandbox stop`).
- **Isolamento e dispositivos simulados integrados:** O sandbox reutiliza as imagens instaladas do OSCAR em `https://<host>:8444` com volumes descartáveis, cópia unidirecional somente leitura de credenciais/Passkeys (edições nunca retornam para `:443`), verificação prévia de `>= 3.5 GiB` de RAM livre, modo `PARQUET_PRIMARY` com arquivamento frio desativado, desligamento automático em `120 min` (2 horas) com limpeza total ao expirar e marcas d'água `TRAINING SANDBOX — NON-OPERATIONAL` em todas as exportações.
- **23 laboratórios guiados e certificado de conclusão:** Dispositivos simulados integrados Rapiscan RPM, mochila RS-350, câmera RTSP de contêineres e `WebRelay-Quad` sustentam **23 laboratórios guiados** (`8` Operador/Visualizador, `6` Supervisor/Analista incluindo Saúde Preditiva de Subsistemas e Triagem de Manutenção em Lote e `9` Administrador — cobrindo alarmes, `Code 9999`/`9998`, Painéis Personalizados, EML/OCR/Proxy, WebRelay, Detectores Móveis, Backups USB, Canais de Atualização do Sistema e `/admin/` em Tela Dividida). Baixe o Registro de Conclusão em PDF de 1 página antes que o temporizador de desligamento automático expire.
- **Presença de sessão compartilhada em `:8444` e Multi-Tenant OSCAR Academy:** Quando vários usuários abrem simultaneamente o Sandbox de Treinamento compartilhado em `:8444`, um indicador em memória de presença de sessão (`POST /sensorhub/oscar/sandbox/presence`, zero gravações em banco/disco) avisa os participantes antes de injetar alarmes ou redefinir o estado compartilhado. Para salas de aula dedicadas ou instrução remota multiusuário, os administradores podem implantar opcionalmente a **Multi-Tenant OSCAR Academy** (`sudo bash oscar-academy.sh`) para provisionar sandboxes efêmeros isolados por usuário sob demanda.

![Instrutor do Sandbox Prático de Treinamento e Laboratório de Operador](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/51-training-sandbox-coach-and-operator-lab.png)

![Admin Console (`/admin/`) em Tela Dividida e Instrutor de Treinamento](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/52-training-sandbox-admin-split-pane.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#28): Praticar com Segurança no Sandbox Efêmero de Treinamento e Academia Guiada (:8444)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/28-hands-on-training-sandbox.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/28-hands-on-training-sandbox.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/28-hands-on-training-sandbox.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/28-hands-on-training-sandbox.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/28-hands-on-training-sandbox.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### Atualização do sistema sem login no GitHub e em ambiente isolado (air-gapped) e Criador de USB Autoinstall Bare-Metal

Os administradores podem atualizar o OSCAR diretamente em **OSCAR Viewer -> Users &amp; Access (`/users?tab=update`) -> System Update** (ou via `sudo bash oscar.sh update check|apply` no Ubuntu 24.04 / 26.04 LTS e `.\oscar.bat update check|apply` no Windows 11) **sem qualquer login ou token do GitHub**:

- **Canais de Versão (Release Channels):** O OSCAR acompanha **`Production (Stable — Latest)`** por padrão. Sites de avaliação ou homologação podem optar por **`Development (Pre-release — Opt-in)`** no mesmo painel (ou via `--channel dev` / `update channel dev`) e voltar de forma limpa para Production assim que uma versão estável for lançada.
- **Descompactação verificada e reversão automática:** O OSCAR verifica a assinatura de download e a soma de verificação SHA-256 antes de descompactar em um diretório irmão limpo, preserva `.env`, `secrets/`, `tls/` e volumes de dados e reverte automaticamente se as verificações de integridade na inicialização falharem.
- **Atualizações offline isoladas (air-gapped):** Portais sem acesso à internet podem enviar `oscar-<version>.zip` diretamente no mesmo painel **System Update**.

![Atualização do Sistema Sem Login no GitHub e Offline](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/54-zero-login-github-system-update.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#30): Atualizar o OSCAR pela Interface Gráfica Sem Login no GitHub (GitHub e .zip Offline)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/30-zero-login-github-system-update.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/30-zero-login-github-system-update.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/30-zero-login-github-system-update.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/30-zero-login-github-system-update.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/30-zero-login-github-system-update.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

Para novas implantações em produção, o aplicativo nativo **OSCAR Installer & Imager em 11 idiomas** e o **USB Autoinstall Ubuntu 26.04 / 24.04 LTS** são o **método preferido e recomendado** (com `oscar.sh`, Windows 11 + WSL 2 `oscar.bat` e macOS Lima VM como alternativas suportadas). Baixe o aplicativo desktop nativo **OSCAR Installer & Imager** (`.exe` para Windows 11, `.dmg` para macOS ou `.deb` / `.AppImage` para Ubuntu Linux) ou use a CLI Go estática integrada (`oscar-ctl image` / `oscar.sh create-autoinstall-usb`):

- **Configuração guiada nativa em 11 idiomas com privilégio mínimo (`server`, `desktop` ou `local`):** Executa sem privilégios em **Modo de Privilégio Mínimo** nos 11 idiomas do OSCAR (incluindo RTL para árabe e urdu) e permite escolher **USB de Servidor Dedicado** (`server`, padrão), **USB de Estação Desktop** (`desktop`, com usuário `oscarop` e TLS automático no Firefox) ou **Instalar OSCAR Neste Computador** (`local`). Em máquinas conectadas, acompanha versões do OSCAR e ISOs do Ubuntu LTS via **`imager-manifest.json` assinado com Ed25519** e verifica `SHA-256` antes de uma única elevação do sistema para o auxiliar assinado `oscar-ctl` (com suporte a arquivos locais offline ou `oscar-ctl image` / `oscar.sh create-autoinstall-usb`), mantendo discos internos e `OSCAR_BACKUP` ocultos e protegidos.
- **Primeiro boot sem intervenção, Console do Appliance e diagnóstico automático:** Pré-configure senhas Linux SHA-512, criptografia LUKS2 opcional, `--require-sudo-password`, `--ssh-keys-only`, senha inicial de `admin` com hash PBKDF2 (`14+` caracteres, sem texto simples no USB), `lanes.csv` e `-AutoInitOscar` / `--auto-init-oscar`. Servidores exibem no `tty1` o **Console do Appliance** ao vivo com progresso, `https://<IP>/`, código QR, troca de idioma/teclado `[L]` e ferramentas protegidas por PAM; falhas de BIOS/hardware (como Intel VMD) gravam automaticamente o diagnóstico redigido `oscar-install-failure-<timestamp>.zip` em `OSCAR_MEDIA`.
- **Guia Interativo de Entrega em 11 idiomas HTML e Ficha Técnica PDF de 2 páginas:** Uma cópia pública sem segredos de `OSCAR-Handover-Guide.html` é gravada no USB para uso offline em qualquer idioma, enquanto a cópia confidencial local e o PDF imprimível de 2 páginas (credenciais + checklist seguro de BIOS e solução de problemas) ficam restritos à estação local com permissões exclusivas do proprietário.

- **Wi-Fi opcional para preparação em bancada ou sem monitor (`oscar.sh configure-wifi`):** Expanda os campos opcionais de Wi-Fi na Etapa 3 do instalador guiado (o modo padrão `wpa2-psk` grava apenas uma chave `WIFI_PSK` com hash PBKDF2 em `OSCAR_MEDIA/seed/wifi.env`, nunca a senha em texto simples) ou pressione `[W]` no console do equipamento quando houver placa Wi-Fi. A rede Ethernet cabeada (métrica `100`) sempre tem prioridade sobre o Wi-Fi (métrica `600`), a inicialização offline nunca trava (`optional: true`) e `sudo bash oscar.sh configure-wifi --disable` remove o Wi-Fi antes da entrega em campo.

![OSCAR Installer & Imager nativo em 11 idiomas (instalação local com privilégio mínimo e USB Autoinstall Bare-Metal)](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/55-bare-metal-autoinstall-usb-creator.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#31): Implantar o OSCAR localmente ou criar um USB de autoinstalação (OSCAR Installer &amp; Imager nativo em 11 idiomas)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/31-bare-metal-autoinstall-usb-creator.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/31-bare-metal-autoinstall-usb-creator.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/31-bare-metal-autoinstall-usb-creator.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/31-bare-metal-autoinstall-usb-creator.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/31-bare-metal-autoinstall-usb-creator.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 14. Solução de problemas

| Sintoma | Verificações e ação corretiva |
| --- | --- |
| O navegador continua exibindo aviso após a importação | Confirme correspondência de hostname/SAN, datas de validade do certificado, repositório de confiança correto e escopo de usuário/máquina, e reinicie completamente o navegador. Nunca ignore divergência de impressão digital. |
| O envio do site informa limites inválidos | Adicione ambos os objetos de limite; informe todas as quatro coordenadas finitas; confirme os intervalos de latitude/longitude e que os valores inferiores esquerdos são menores que os superiores direitos. |
| O envio tem sucesso, mas o diagrama não aparece | Selecione Save & Apply e Save, certifique-se de que OSCAR Service e Bucket Storage estejam em Started, recarregue o Viewer e verifique se o objeto enviado ainda existe. |
| O diagrama aparece pequeno demais | Recapture um retângulo mais ajustado e informe os limites exatos dos cantos da imagem. A extensão padrão do mapa segue esses limites. |
| O marcador da faixa está ausente | Confirme se a faixa possui Fixed Location, se latitude/longitude foram salvas e se a localização está dentro dos limites do diagrama. Um marcador visível apenas dentro da imagem original não é um marcador do OSCAR. |
| Blocos OSM retornam 403/bloqueado | Não direcione tráfego de produção diretamente para servidores voluntários de tiles OSM em violação da política de uso. Utilize o provedor/proxy OSM aprovado pela implantação ou selecione Esri enquanto a configuração do serviço de tiles é corrigida. |
| CSV rejeitado | Compare o cabeçalho/ordem exatos, grupos de câmera de seis colunas com índices sequenciais, quantidade de células em cada linha, campos numéricos e células vazias simples sem aspas. Remova vírgulas de dentro dos valores. |
| CSV reporta sucesso, mas falta uma faixa | Verifique se já existe uma faixa carregada com o mesmo UniqueID, se há nome com mais de 12 caracteres, erros de inicialização de módulo filho de dispositivo e se o carregamento assíncrono já terminou. |
| **Sensors** fica vazio ao reiniciar após envio de CSV | O envio criou módulos em memória, mas a configuração completa não foi persistida. Envie novamente se necessário, aguarde o aparecimento de todas as faixas e filhos, selecione o **Save** global, reinicie o OSCAR e verifique **Sensors** novamente. Se um nó OSCAR 4.6.7 ainda perder as faixas, verifique os logs do OSCAR e confirme se `/var/lib/oscar/config.json` tem permissão de escrita pelo proprietário. |
| Visão operacional com escopo fica vazia ou rejeita sua chave | Confirme se **Operational View Keys** da faixa contém exatamente a chave em minúsculas, aplique e salve globalmente a configuração, reinicie a faixa se necessário e use `?view=<key>` ou `/view/<key>`. Uma atribuição em branco nunca corresponde a uma visão com escopo. |
| O RPM não inicia | Verifique acessibilidade do host, porta TCP exata, firewall, intervalo Aspect e disponibilidade do dispositivo. Revise o status/erro do driver filho, não apenas da faixa pai. |
| A câmera não inicia | Verifique acessibilidade RTSP e credenciais, omita `rtsp://` do host, inclua eventual porta apenas uma vez, confirme codec Axis ou caminho Custom e teste o endpoint gerado a partir do host OSCAR. |
| O vídeo aparece inicialmente, mas não após atualizar a página | Verifique se o módulo filho da câmera e a saída HLS permanecem em Started e inspecione logs do servidor/navegador. Atualizar a página não deve exigir recriar a faixa. |
| Event Details não exibe mídia | Confirme se o evento pertence a uma faixa disponível, se existem os datastreams necessários para o intervalo de tempo, se o vídeo retido não foi excluído/reduzido além do necessário e se o usuário possui permissão. |
| Falta uma faixa/dispositivo em Status of Health, ou a conexão está em Waiting ou Offline | Confirme se a faixa está na visão atual, se a faixa e o filho do dispositivo estão em execução e se o RPM ou câmera FFmpeg publica status de conexão. Waiting aplica-se à telemetria de conexão e indica que nenhum valor utilizável chegou; teste conectividade e inspecione logs do filho antes de considerá-lo saudável. |
| UPS Power Alert mostra Telemetry Stale ou Comms Lost | No host OSCAR, execute `sudo bash oscar.sh ups status` (Ubuntu/Linux) ou `.\oscar.bat ups status` (Windows 11) para verificar o cabo/driver da UPS (NUT, `apcupsd`, sysfs ou agente de bateria do Windows) e confirmar que a telemetria do host atualiza em até `90 s`. Use `ups shutdown --dry-run` / `-DryRun` ou `ups simulate` para testar alertas com segurança sem desligar o host. |
| O painel Host Hardware & Storage Health não exibe dados ou mostra telemetria desatualizada | No host OSCAR, execute `sudo bash oscar.sh host-health status` (Ubuntu/Linux) ou `.\oscar.bat host-health status` (Windows 11). Execute `host-health install` (ou `host-health snapshot`) e verifique se a montagem somente leitura expõe `/run/oscar-host-health/status.json` ao contêiner OSCAR. |
| Administração de Host Sem SSH relata indisponível ou heartbeat obsoleto | Confirme se o agente de host desacoplado (`oscar-host-admin.sh` no Ubuntu ou `oscar-host-admin.ps1` no Windows 11) está em execução e atualizando `/var/lib/oscar/.moduledata/host-admin-control/status.json` em até `90 s`. Comandos destrutivos ou de bootstrap permanecem exclusivos da CLI do host por projeto. |
| Benchmark offline de frota rejeita uma exportação com HTTP `422` | O Portal obrigatório de Verificação de Privacidade bloqueou uma exportação contendo endereço IP, nome de host, coordenada GPS, caminho de mídia ou texto livre não censurado. Gere o arquivo novamente usando o recurso integrado **Fleet Reliability Export** do OSCAR e tente de novo. |
| Um indicador de manutenção silenciado ou descartado reapareceu, ou o backfill ainda está indexando | O Rearme Inteligente (Smart Re-Arming) reativa indicadores intencionalmente quando a severidade escala ou a taxa de falhas dobra (`>= 2.0x` a linha de base reconhecida). Durante o preenchimento retroativo multianual, diagnósticos recentes de 90 dias carregam primeiro enquanto meses Parquet mais antigos indexam em segundo plano do mais recente para o mais antigo; administradores podem usar **Pause**, **Resume** ou **Rebuild Historical Rollups** em `/health`. |
| Um status de falha ou violação (tamper) aparece como Unknown | Confirme se o datastream existe e tem uma observação mais recente legível. Um driver Rapiscan atual publica uma linha de base Clear de tamper sempre que estabelece conexão com o RPM; confirme se o driver filho reconectou e se a observação de linha de base está legível. Um `TT` posterior de hardware ainda deve mudar o estado para Fault. |
| Ocupação prolongada não aparece | Confirme se o Lane System publica `occupancyStatus`, verifique se a entrada de arquivo diário/status do RPM relata entrada e saída, verifique **Extended Occupancy Threshold (min)** (`extendedOccupancyThresholdMinutes`, 1–1440 min) da faixa no Admin Console (`/admin/`) e o limite de 1–1440 minutos neste navegador e aguarde até que o tempo decorrido estável ultrapasse o limite. |
| Adjudicação em lote falha parcialmente | Mantenha selecionadas as linhas com falha, revise conectividade da faixa/nó e o fluxo de controle de adjudicação e use **Retry failed**. Linhas bem-sucedidas não são reenviadas. |
| Adjudicação falha | Confirme se um código foi selecionado, se a faixa/nó está acessível, se o fluxo de controle de adjudicação existe e se eventual envio de evidências concluiu. Não reenvie repetidamente até saber o resultado original. |
| Controles WebID não mostram DRF/resultados | Verifique acesso à internet ao serviço Sandia Full Spectrum configurado, selecione uma DRF e o tipo foreground/background e inspecione as colunas de aviso/erro retornadas. A adjudicação manual continua sendo responsabilidade do operador. |
| Linha em National aparece zerada/ausente | Atualize o intervalo desejado, verifique o fluxo de controle de estatísticas do OSCAR e os dados retidos daquele nó e corrija autenticação/conectividade do nó. |
| Relatório não é gerado ou PDF limita linhas detalhadas | Selecione nó, escopo, tipo de relatório, formato de exportação (`PDF`, `CSV`, `JSON` ou `XLSX`), intervalo de tempo e faixa/visão/tipo de evento exigidos, verifique se início precede término e confira o fluxo de controle de relatórios do nó e o bucket `reports`. Se uma tabela detalhada em `PDF` exibir o aviso de limite de `10,000` linhas, exporte novamente em `CSV`, `JSON` ou `Excel (.xlsx)` para obter todas as linhas sem truncamento. |
| Cargo UFF exibe banner de truncamento de índice | O compartilhamento conectado contém mais arquivos `.uff` do que o limite configurado (padrão `500,000`, do mais recente para o mais antigo). Restrinja a subpasta configurada, arquive varreduras antigas fora do compartilhamento ativo ou eleve `OSCAR_UFF_MAX_INDEXED_FILES` (`1`–`2,000,000`) e atualize. |
| Nó federado desaparece ou rejeita requisições após recarregar | Nós de sessão exigem um cookie remoto válido; segredos somente Basic existem intencionalmente apenas em memória e devem ser reinseridos. Verifique TLS, CORS, caminhos, porta e autorização remota. |
| Não é possível gerar QR de alarme | Confirme se a faixa do evento está disponível e se seu datastream gama ou nêutron possui observações retidas para o intervalo do evento. Metadados opcionais muito grandes podem exceder a capacidade de um único código; use o arquivo de alarme baixável quando a transferência por QR não for possível. |
| O QR de alarme não é lido/importado | Aumente o brilho da tela ou use o PNG baixado em tamanho original. Caso contrário, importe o arquivo `.oscar-alarm.json`. Uma falha de integridade significa que o pacote está incompleto ou alterado; obtenha uma nova exportação em vez de ignorar a validação. |
| Alterações desaparecem após reiniciar | Aplique o formulário do módulo, use o Save global no cabeçalho da administração, confirme Yes e aguarde a notificação de salvamento antes de reiniciar. |

Ao coletar dados para suporte, exporte um pacote censurado de diagnóstico de suporte (`.zip`):
- **A partir do OSCAR Viewer (quando a interface estiver acessível):** Selecione **Help (`?`)** (indicado pelo **ícone de interrogação em círculo (`?`)** na barra superior de navegação, que também fornece botões **Highlight Icon** em 1 clique para **Status of Health** e todas as páginas/ferramentas do console) e selecione **Export Support Bundle** (também disponível em **Troubleshooting & FAQ**). O OSCAR empacota avisos/erros recentes do navegador, requisições de API lentas ou com falha, estados de módulos/faixas, resumos de JVM e armazenamento, configuração censurada e logs rotativos do servidor (`oscar-support-<UTC>.zip`), ou baixa um pacote somente do cliente (`oscar-client-support-<UTC>.zip`) se o servidor não puder ser alcançado.
- **A partir da CLI do servidor host (quando o OSCAR estiver degradado ou não iniciar):** Execute `sudo bash oscar.sh support-bundle` no Ubuntu ou `.\oscar.bat support-bundle` no Windows (com `--tail`/`-Tail` e `--output`/`-Destination` opcionais) para coletar estado do host/Docker, logs de contêineres, metadados de certificado TLS e logs/configuração somente leitura de `oscar_oscar_state` em `oscar-host-support-<UTC>.zip`. Senhas, tokens, cookies de sessão, endereços de e-mail, `secrets/*` e chaves privadas TLS (`tls/server.key`) são automaticamente censurados ou excluídos; revise a política do site antes de compartilhar qualquer pacote externamente.

![Guia Rápido do Operador e exportação censurada do pacote de suporte](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/34-viewer-help-support-bundle.png)

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#18, 45.5s): Usar o Guia Rápido do Operador (?) e Exportar Pacote de Suporte Censurado</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/18-operator-help-and-support-bundle.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/18-operator-help-and-support-bundle.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/18-operator-help-and-support-bundle.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/18-operator-help-and-support-bundle.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/18-operator-help-and-support-bundle.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 15. Documentação relacionada

- [Guias em vídeo passo a passo do OSCAR](https://github.com/ORNL/oscar-video-guides)
- [Índice de guias em vídeo do OSCAR](https://github.com/ORNL/oscar/blob/main/docs/VIDEO_GUIDES.md)
- [Guia de Início Rápido da versão do OSCAR](https://github.com/ORNL/oscar/blob/main/dist/release/QUICKSTART.md)
- [Guia de Implantação do OSCAR](https://github.com/ORNL/oscar/blob/main/dist/release/DEPLOYMENT.md)
- [Guia de Preparação Fora do Site e Instalação Isolada no Ubuntu](https://github.com/ORNL/oscar/blob/main/docs/UBUNTU_FIELD_SETUP_GUIDE.md)
- [Guia de Backup USB NVMe Contínuo e Ocasional](https://github.com/ORNL/oscar/blob/main/docs/CONTINUAL_AND_USB_BACKUP_GUIDE.md)
- [Guia de Extensões Plugáveis em Tempo de Execução e Mapas Offline](https://github.com/ORNL/oscar/blob/main/docs/PLUGGABLE_EXTENSIONS_GUIDE.md)
- [Guia de Inspeção Não Intrusiva de Carga (WCO UFF 2.0 e 3.0)](https://github.com/ORNL/oscar/blob/main/docs/CARGO_UFF_INTEGRATION.md)
- [Guia do Sandbox Prático de Treinamento e Academia Guiada](https://github.com/ORNL/oscar/blob/main/docs/TRAINING_SANDBOX_GUIDE.md)
- [Guia da Multi-Tenant OSCAR Academy](https://github.com/ORNL/oscar/blob/main/docs/OSCAR_ACADEMY_GUIDE.md)
- [Visões Operacionais e Painéis Personalizados com Widgets Opcionais (`/dashboards`)](https://github.com/ORNL/oscar/blob/main/docs/OPERATIONAL_VIEWS.md)
- [Guia de Detectores de Radiação e Sistema de Detector Móvel](https://github.com/ORNL/oscar/blob/main/docs/RADIATION_DETECTOR_DRIVER_GUIDE.md)
- [Guia de Luzes e Som Físicos do RPM por Faixa (`WebRelay-Quad`)](https://github.com/ORNL/oscar/blob/main/docs/LANE_WEBRELAY_GUIDE.md)
- [Guia de Monitoramento Nativo de UPS e Desligamento Controlado](https://github.com/ORNL/oscar/blob/main/docs/UPS_MONITORING_GUIDE.md)
- [Guia de Estado de Saúde e Saúde Preditiva de Subsistemas](https://github.com/ORNL/oscar/blob/main/docs/STATUS_OF_HEALTH.md)
- [Guia do Desenvolvedor de Saúde Preditiva de Subsistemas](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md)
- [Especificação de Arquitetura de Saúde Preditiva de Subsistemas](https://github.com/ORNL/oscar/blob/main/docs/PREDICTIVE_SUBSYSTEM_HEALTH_SPEC.md)
- [Guia do Proxy de Borda RPM Rapiscan para CAS Lado a Lado (`oscar-rpm-proxy`)](https://github.com/ORNL/oscar/blob/main/docs/RPM_EDGE_PROXY_GUIDE.md)
- [Guia do sistema de tradução do OSCAR](https://github.com/ORNL/oscar/blob/main/docs/TRANSLATION_SYSTEM.md)
- [Módulo Lane System](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-system-lane)
- [Módulo OSCAR Service](https://github.com/ORNL/osh-oakridge-modules/tree/main/services/sensorhub-service-oscar)

---

Linha de base do documento: comportamento do código-fonte do OSCAR 4.6.7 (Empanada), revisado em 2026-12-22. Se uma versão posterior alterar campos ou fluxos de trabalho, atualize em conjunto o manual canônico em inglês e todas as traduções.
