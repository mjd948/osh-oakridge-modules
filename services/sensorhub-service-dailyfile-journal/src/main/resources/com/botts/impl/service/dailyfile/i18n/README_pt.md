# Serviço de Diário Durável de Arquivos Diários OSCAR

O **Serviço de Diário Durável de Arquivos Diários OSCAR** grava mensagens brutas do Monitor de Portal de Radiação (RPM) em um diário binário recuperável contra falhas e publica arquivos CSV diários verificados (`dailyfiles/`) acompanhados de manifestos criptográficos de integridade (`SHA-256`).

## Termos em linguagem simples

| Termo | Significado |
| --- | --- |
| **Arquivo diário** | Um log CSV padrão contendo um dia civil de linhas brutas do RPM de status, radiação de fundo (`GB`, `NB`), início/término de ocupação (`GS`, `GX`), contagens gama/nêutrons (`GC`, `NC`) e alarmes (`GA`, `NA`, `NS`) para uma faixa. |
| **Segmento do diário** | Um arquivo binário somente de acréscimo que captura cada linha recebida do RPM com uma soma de verificação `CRC32C` antes da publicação do CSV diário. Se houver perda de energia no meio do dia, o OSCAR reproduz o diário na inicialização para que nenhuma mensagem da faixa seja perdida. |
| **Manifesto e livro-razão** | Arquivos de verificação gravados ao encerrar um dia civil. Eles registram a contagem exata de linhas, o tamanho em bytes e a soma de verificação `SHA-256` do CSV publicado para que operadores e auditores confirmem que o arquivo está completo e inalterado. |
| **Fsync** | Descarregamento das gravações em buffer do sistema operacional para o disco físico para que mensagens aceitas do RPM sobrevivam a uma reinicialização inesperada do host. |

## Referência de configuração

- **Raiz de armazenamento**: Pasta base que contém tanto o diário binário privado quanto os arquivos CSV diários publicados.
- **Diretório do diário**: Subpasta dentro da **Raiz de armazenamento** que armazena segmentos binários ativos e selados do diário e os livros-razão diários.
- **Diretório de publicação**: Subpasta dentro da **Raiz de armazenamento** onde arquivos CSV diários concluídos e seus arquivos de integridade `.manifest.json` são publicados.
- **Fuso horário do arquivo diário**: Fuso horário IANA local (por exemplo, `UTC` ou `America/New_York`) usado para determinar a virada da meia-noite dos arquivos diários.
- **Modo de observação de arquivo diário**:
  - `LATEST` *(padrão recomendado do OSCAR 4.0 com `PARQUET_PRIMARY` e `liveOnlyOutputNames: ["dailyFile"]`)*: Transmite mensagens `dailyFile` ao vivo sobre ConSys MQTT enquanto grava diretamente no diário durável com CRC32C e no CSV/manifesto da meia-noite sem duplicar linhas no PostgreSQL, WAL ou Parquet; `/buckets/dailyfiles/dailyfile-slice` atende tanto aos registros ativos não selados do diário de hoje quanto aos CSVs de dias concluídos.
  - `FULL`: Publica observações de compatibilidade `dailyFile` para implantações legadas e limpa linhas concluídas do banco de dados assim que o CSV e o manifesto do dia forem verificados.
  - `NONE`: Grava apenas o diário binário durável e os arquivos CSV diários sem publicar observações ConSys `dailyFile` ao vivo.
- **Intervalo de fsync (milissegundos)**, **Máximo de registros sem sincronização** e **Máximo de bytes sem sincronização**: Controlam a frequência com que linhas aceitas do RPM são descarregadas no disco físico (`1000 ms`, `256 registros` ou `262144 bytes` por padrão).
- **Tamanho máximo do segmento (bytes)** e **Idade máxima do segmento (segundos)**: Controlam quando um arquivo de diário ativo rotaciona para um novo arquivo de segmento.
- **Tamanho máximo do registro (bytes)**: Tamanho máximo permitido de uma única mensagem bruta do RPM em bytes UTF-8.
- **Retenção do diário selado (dias)**: Número de dias para manter segmentos binários selados do diário após o fechamento do dia e a verificação do CSV publicado (`0` retém os segmentos selados indefinidamente).
- **Exigir backup antes de excluir o diário selado**: Quando ativado, o OSCAR não exclui um dia selado expirado do diário até que um marcador externo de verificação de backup confirme que o dia foi arquivado fora do host.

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

<details class="oscar-video-guide">
  <summary>Guia em vídeo (#03, 11.4s): Verificar arquivos Parquet da camada fria e backup por instantâneo único</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/03-archive-and-snapshot-backup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/03-archive-and-snapshot-backup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/03-archive-and-snapshot-backup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/03-archive-and-snapshot-backup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/03-archive-and-snapshot-backup.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/pt/03-archive-and-snapshot-backup.vtt" srclang="pt" label="Português" default>
  </video>
</details>
