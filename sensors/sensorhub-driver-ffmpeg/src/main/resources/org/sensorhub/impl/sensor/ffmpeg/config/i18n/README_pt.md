# Driver de Vídeo FFmpeg

O **Driver de Vídeo FFmpeg** conecta-se a um fluxo de câmera IP (RTSP/HTTP) ou arquivo de vídeo, fornece vídeo ao vivo de baixa latência ao OSCAR Viewer e extrai quadros JPEG de evidência retidos (`frame-01.jpg` a `frame-05.jpg`) quando ocorre um alarme de ocupação.

## Termos em linguagem simples

| Termo | Significado |
| --- | --- |
| **Quadro-chave / Intervalo GOP (`1–2 s`)** | Um quadro de vídeo de referência completo (`I-frame`). As câmeras devem ser configuradas para enviar um quadro-chave a cada `1–2 segundos` (`GOP 30–60` a `30 fps`) para que transmissões ao vivo iniciem imediatamente e capturas de alarme se alinhem perfeitamente à passagem do veículo. |
| **Mídia retida de 5 quadros** | Para cada ocupação com alarme, o OSCAR extrai 5 quadros JPEG distribuídos uniformemente ao longo da janela de ocupação. Após 30 dias (`retainedSecondaryFramesDays = 30`), os quadros secundários (`01`, `02`, `04`, `05`) são podados enquanto o quadro-chave central (`frame-03.jpg`) é mantido por toda a janela de retenção de mídia. |
| **Proxy RTSP de loopback (`mediamtx`)** | Quando o **Modo de transmissão ao vivo** no Serviço OSCAR está definido como `RTSP_PROXY` ou `HYBRID`, o OSCAR publica quadros H.264 no servidor local de loopback `mediamtx` (`127.0.0.1:8554`) para que vários navegadores de operadores visualizem vídeo ao vivo sem abrir conexões duplicadas para a câmera física da faixa. |

## Conexão

- **String de conexão** / **Caminho do arquivo**: Defina **String de conexão** para um fluxo de câmera RTSP/HTTP ao vivo ou **Caminho do arquivo** para reprodução de vídeo gravado.
- **URL de subfluxo de baixa largura de banda (opcional)** (`lowBitrateConnectionString`): Subfluxo RTSP H.264 secundário opcional (tipicamente `480×360` ou `640×360`, `10–15 fps`, `300–450 kbps`, GOP fechado de 1 segundo) usado sob demanda para HLS com taxa de bits adaptável (ABR) (`master.m3u8` → `live.m3u8` + `low.m3u8`) em enlaces móveis ou celulares fracos. Mantém zero soquetes ociosos de subfluxo, dispensa transcodificação por software no servidor e recorre automaticamente ao fluxo principal se ficar inacessível.
- **Usar TCP**: Ative o transporte TCP para câmeras RTSP em redes com perda de pacotes ou protegidas por firewall; caso contrário, UDP é utilizado.
- **Ignorar carimbos de data/hora dos dados**: Ative quando o relógio interno da câmera não estiver ajustado ou não for confiável, para que o OSCAR marque os quadros usando o relógio do servidor.

## Saídas

- **Quadros de vídeo**: Publica quadros de vídeo H.264 codificados usados para visualização ao vivo MJPEG/WebRTC/HLS e extração retida de 5 quadros em alarmes.
- **HLS**: Publica uma lista de reprodução HTTP Live Streaming quando a saída HLS baseada em arquivo for necessária.
- Configure o ID do fluxo, o tempo limite de conexão e os intervalos de reconexão automática conforme necessário.

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#11, 12.0s): Inspecionar transmissão ao vivo da câmera da faixa e formas de onda gama/nêutrons</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/11-live-lane-video-and-charts.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/11-live-lane-video-and-charts.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/11-live-lane-video-and-charts.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/11-live-lane-video-and-charts.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/11-live-lane-video-and-charts.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/pt/11-live-lane-video-and-charts.vtt" srclang="pt" label="Português" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#13, 19.4s): Revisar mídia retida de 5 quadros, saída de arquivo diário e adjudicar</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/13-event-details-adjudication-and-daily-file.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/13-event-details-adjudication-and-daily-file.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/13-event-details-adjudication-and-daily-file.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/13-event-details-adjudication-and-daily-file.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/13-event-details-adjudication-and-daily-file.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/pt/13-event-details-adjudication-and-daily-file.vtt" srclang="pt" label="Português" default>
  </video>
</details>
