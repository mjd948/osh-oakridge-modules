# Monitor de Portal de Radiação Rapiscan

O driver Rapiscan conecta-se a um RPM via TCP e publica dados de gama, nêutrons, ocupação e informações relacionadas.

## Configuração

- Informe um número de série único e o ID da faixa.
- Em **Configurações de comunicação**, adicione um provedor TCP e informe o host e a porta do RPM.
- Configure tempos limite de conexão, comportamento de novas tentativas e verificações de alcançabilidade.
- Informe a posição do sensor quando ela não for herdada de um sistema de faixa.
- Use **Configuração de hardware gama do RPM** e **Configuração de hardware de nêutrons do RPM** para os parâmetros de hardware gama e de nêutrons; quando o RPM publica suas mensagens diárias de configuração (`SG1`–`SG3` e `SN1`–`SN2`) no fluxo de arquivo diário, o driver atualiza automaticamente esses parâmetros em memória e agrupa quaisquer alterações em uma atualização assíncrona de `config.json` sem bloquear o fluxo em tempo real.
- Ative **Análise EML** somente para uma faixa VM250 EML após enviar o arquivo externo do plugin EML em **Serviços > Módulo de Serviço OSCAR > Caminho do plugin EML** e informe o estado de colimação e a largura da faixa. Alarmes EML sem ameaça (`RELEASE`) são suprimidos do Painel e adjudicados automaticamente como **EML Sem Ameaça** (código `9999`) com metadados EML consultáveis.
- Ative **Início Automático** para iniciar o driver junto com o nó.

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
