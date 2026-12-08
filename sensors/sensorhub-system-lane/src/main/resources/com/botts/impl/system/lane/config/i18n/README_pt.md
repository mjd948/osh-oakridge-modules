# Sistema de Sensores de Faixa

O **Sistema de Sensores de Faixa** cria um contêiner de faixa pai para um Monitor de Portal de Radiação (RPM), seu processo de dados de ocupação e até quatro câmeras de faixa.

## Termos em linguagem simples

| Termo | Significado |
| --- | --- |
| **Chave de visualização operacional** | Uma etiqueta opcional (por exemplo, `north-gate` ou `cargo-inbound`) que agrupa esta faixa em um espaço de trabalho nomeado para operadores no OSCAR Viewer. |
| **Limiar de ocupação prolongada (min)** | Duração em minutos (`1`–`1440`, padrão `1`) antes que uma ocupação ativa seja registrada como evento `Fault - Extended Occupancy`. Qualquer alarme somente gama (sem alarme de nêutrons) durante uma ocupação prolongada é adjudicado automaticamente como `Code 9998: Extended Occupancy Gamma Alarm`. |
| **Aprendizado de Máquina Aprimorado (`EML`, Enhanced Machine Learning)** | Algoritmo opcional da Rapiscan que compara contagens gama de baixa, média e alta energia para distinguir radiação natural de carga (**NORM**, adjudicada automaticamente como `Code 9999: EML Non-Threat`) de fontes concentradas de ameaça. |
| **OCR de veículos (`ocrConfig`)** | OCR opcional por faixa em segundo plano (`Ativar OCR de veículos = false` por padrão) que lê de forma assíncrona códigos ISO 6346 de contêineres marítimos (com verificação de dígito verificador) e placas de veículos a partir de clipes das câmeras de ocupação conforme os recursos de CPU e heap permitirem, publicando sugestões `vehicleOcr` (`PARQUET_PRIMARY`), miniaturas de recortes particionadas por data (`files/ocr/crops/<YYYY-MM-DD>/`, alinhadas com a mídia retida `frame-03.jpg` e `ocrCropRetentionDays = 365`) e preenchimento automático de **ID do veículo** durante a adjudicação. Quando `Somente alarmes` está desmarcado, clipes sem alarme são analisados de forma transitória e excluídos imediatamente após o OCR, mantendo `occupancy.videoPaths` vazio (`[]`). |
| **Luzes e som do RPM (`webRelayConfig`)** | Controle opcional por faixa de relés de rede (`Ativar luzes e som WebRelay = false` por padrão) para unidades HTTP/XML ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) (`stateFull.xml` / `state.xml`). Suporta **Automático (`AUTO`)** para mediação de ocupação/EML (armando `R1=1, R2=1` durante ocupações, suprimindo luzes físicas e som em `Code 9999: EML Non-Threat` e opcionalmente em `Code 9998: Extended Occupancy Gamma Alarm`, e pulsando `R3` Luz Vermelha Gama + Sirene e/ou `R4` Luz Azul de Nêutrons em alarmes acionáveis), **Passagem direta (`PASS_THROUGH`)**, **Silenciado (`MUTED`)** e substituições manuais de administrador entre uma unidade primária de pilar e uma unidade auxiliar opcional de contato seco. |
| **Faixa de endereços Modbus** | Faixa de registradores (`De` e `Até`) usada por controladores RPM Aspect sobre TCP/IP. |

## Configuração geral

- **Nome do módulo** e **UID da faixa**: Dê à faixa um nome de exibição único e um ID único (sufixo `id` anexado a `urn:osh:system:lane:`).
- **Chave de visualização operacional**: Chave opcional usada para atribuir esta faixa a uma Visualização Operacional no Serviço OSCAR.
- **Limiar de ocupação prolongada (min)**: Duração em minutos (padrão `1` minuto) antes que uma ocupação ativa registre uma falha de ocupação prolongada e habilite a adjudicação automática somente gama de ocupação prolongada.
- **OCR de veículos**: Configurações opcionais de OCR por faixa (`Ativar OCR de veículos`, `Somente alarmes`, `Diretório de modelos`, `Ler números de contêiner`, `Ler placas de veículos`, `UIDs de câmeras`, `Quadros por clipe`, `Confiança mínima de contêiner`, `Confiança mínima de placa`, `Fração da faixa superior a ignorar`, `Fração da faixa inferior a ignorar`). Desativado por padrão com sobrecarga zero em tempo de execução quando desligado.
- **Luzes e som do RPM (WebRelay-Quad)**: Configurações opcionais de WebRelay-Quad por faixa (`Ativar luzes e som WebRelay`, `Modo de operação`, `Suprimir no Código 9998 (Alarme gama de ocupação prolongada)`, `Host WebRelay primário`, `Porta WebRelay primária`, `Usuário de controle HTTP` / `Senha de controle HTTP` opcionais, `Duração do pulso gama (s)`, `Duração do pulso de nêutrons (s)`, `Intervalo de consulta (s)`, `Tempo limite HTTP (ms)` e `Unidade auxiliar de contato seco` opcional). Inclui botões ao vivo de controle para administradores no SensorHub Admin e no OSCAR Viewer (`Status de Saúde` e `Visualização da Faixa`).
- **Localização**: Informe a latitude e a longitude fixas da faixa (ou posicione o marcador da faixa no Diagrama do Local no Serviço OSCAR).
- **Excluir dados ao remover a faixa**: Ative **somente** quando a exclusão desta faixa também deva purgar permanentemente seus registros históricos armazenados.

## Opções da faixa

- **Configuração inicial do RPM**:
  - Selecione **Rapiscan**, **Aspect** ou **RS-350** e informe o IP/host do dispositivo e a porta TCP (`10001` típica para Rapiscan, `502` típica para Aspect Modbus, `1627` típica para RS-350).
  - Para **Aspect**, informe a faixa de endereços Modbus (`De` e `Até`).
  - Para **Rapiscan**, configure a **Configuração EML** (`EML ativado`, `Modo de um painel`, `Parâmetros personalizados` e `Usar tempo de acumulação automática`) se o nó possuir um plugin `.jar` EML carregado.
- **Configuração inicial de câmeras**:
  - Adicione até **4** câmeras **Sony**, **Axis** ou **Personalizada** por faixa.
  - Para câmeras **Axis**, selecione o codec de transmissão (`H.264`). Para câmeras **Personalizada**, informe o caminho de fluxo RTSP/HTTP após o host e a porta.
  - **Caminho do subfluxo de baixa largura de banda (opcional)** (`lowBitrateStreamPath`): Informe um caminho RTSP relativo (por exemplo, `/cam_01_low` ou `/Streaming/Channels/102`), uma URL `rtsp://` completa ou a 7.ª coluna CSV opcional `LowBitrateStreamPath0` / `SubstreamPath0`. Ativa o HLS ao vivo adaptável para redes móveis/celulares (**Qualidade do vídeo**: `Auto / Alta / Baixa` no Viewer) usando o subfluxo H.264 nativo de baixa taxa de bits da câmera, sem soquetes ociosos e sem transcodificação por software no servidor.
- Clique em **Aplicar** e **Salvar** na barra de ferramentas superior para que o SensorHub crie e inicie os módulos filhos de RPM, processo de ocupação e câmeras.

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#06, 14.9s): Configurar um Sistema de Faixa e diagrama georreferenciado do local</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/pt/06-admin-manual-lane-and-site-diagram.vtt" srclang="pt" label="Português" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#07, 11.8s): Enviar plugin externo EML VM-250 e ativar EML por faixa</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/pt/07-admin-eml-plugin-setup.vtt" srclang="pt" label="Português" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#17, 32.4s): Configurar OCR de veículos, comparar passagens múltiplas e adjudicar</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/pt/17-vehicle-ocr-and-adjudication.vtt" srclang="pt" label="Português" default>
  </video>
</details>

## Nova tentativa com rotação no OCR de veículos

No OCR de veículos, `uprightContainerConfidence` (Confiança vertical antes da nova tentativa com rotação) tem valor padrão `0.85` e aceita valores de `0.0` a `1.0`. Um valor maior tenta novamente a 180 graus mais leituras incertas de contêineres na posição vertical. Esta configuração aplica-se ao caminho DBNet integrado em ambas as resoluções, de forma independente para cada faixa; ela não altera os limiares de aceitação de candidatos, modelo rápido ou parada antecipada em múltiplos quadros. Plugins de mecanismo personalizado podem ignorá-la. Configurações salvas existentes mantêm o padrão quando o campo estiver ausente. Salve e aplique a configuração da faixa usando o fluxo habitual do Admin.
