# Serviço de Armazenamento de Buckets

O **Serviço de Armazenamento de Buckets** fornece armazenamento de objetos apoiado no sistema de arquivos local para arquivos do OSCAR, incluindo diagramas de local, relatórios gerados (`reports/`), anexos de adjudicação, plugins de análise EML e mídia retida de eventos (`videos/`).

## Termos em linguagem simples

| Termo | Significado |
| --- | --- |
| **Bucket** | Uma pasta lógica nomeada gerenciada pelo OSCAR (como `reports`, `videos`, `site-diagram` ou `eml`) que armazena arquivos enviados ou gerados em disco e os disponibiliza por pontos de extremidade HTTPS autenticados. |
| **CORS (Cross-Origin Resource Sharing)** | Cabeçalhos padrão de segurança do navegador que permitem à interface web OSCAR Viewer carregar imagens, relatórios e mídia retida do backend SensorHub. |

## Referência de configuração

- **Diretório raiz do repositório de arquivos**: Pasta local em disco onde todas as subpastas de buckets e arquivos armazenados são mantidos.
- **Buckets iniciais**: Lista de nomes de buckets criados automaticamente quando o serviço inicia.
- **Tamanho máximo do arquivo (MB)**: Tamanho máximo permitido (em megabytes) para o envio de um único arquivo.
- **Ativar CORS**: Adiciona cabeçalhos Cross-Origin Resource Sharing para que o OSCAR Viewer baseado em navegador possa buscar e enviar arquivos.
- **Segurança**: Regras de controle de acesso que definem quais usuários autenticados podem ler ou enviar objetos nos buckets.

## Listagem limitada e paginação

Os pontos de extremidade de listagem de objetos em bucket suportam paginação limitada por cursor (`?prefix=&limit=&cursor=`) e retornam os cabeçalhos `X-OSCAR-Truncated`, `X-OSCAR-Limit` e `X-OSCAR-Next-Cursor` (expostos via CORS). Os downloads de objetos também incluem `X-OSCAR-Object-Size` com o tamanho exato em bytes não compactados para que clientes exibam tamanhos precisos mesmo atrás de compactação gzip. Listagens completas sem escopo em buckets internos de alta cardinalidade (`videos`, `dailyfiles`, `ocr`) são rejeitadas com HTTP `400` para que arquivos multianuais não esgotem a memória.
