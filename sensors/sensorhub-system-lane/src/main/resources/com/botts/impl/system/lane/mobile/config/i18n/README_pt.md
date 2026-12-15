# Sistema de Detector Móvel

Implanta um detector de radiação móvel — uma **mochila RS-350**, um detector portátil **Kromek D5** ou um **telefone OSCAR-MIKE** — como um sistema rastreável no OSCAR. Use este tipo de módulo em vez de drivers RS-350/D5/telefone avulsos ou de um **Sistema de Faixa** de portal fixo (que expõe opções de câmeras, WebRelay e OCR de veículos não aplicáveis a uma unidade móvel).

O detector aparece no OSCAR Viewer com rastreamento ao vivo em mapa GPS, marcadores de alarme em tempo real, identificação espectroscópica de isótopos (`WebID` para RS-350) e adjudicação de episódios de alarme na tabela de eventos.

## Termos em linguagem simples

| Termo | Significado |
| --- | --- |
| **Mochila RS-350** | Detector espectroscópico gama/nêutrons vestível que transmite espectros `N42` de primeiro plano/fundo, alarmes e posições GPS via TCP. |
| **Kromek D5 a pé** | Detector espectroscópico gama/nêutrons portátil consultado a 1 Hz via TCP para status radiométrico, espectros de 4.096 canais e posições GPS. |
| **Telefone OSCAR-MIKE** | Telefone Android que lê o seu próprio detector (Kromek D3S, pager STE ou Polimaster, RS-350) e envia a este nó, por HTTPS, as leituras ao vivo, as posições GPS e os alarmes concluídos (com seus espectros `N42`). O OSCAR nunca se conecta a ele. |
| **Conexão do detector** | Host e porta TCP únicos e autoritativos para o detector móvel; sincronizados automaticamente com o driver filho subjacente. Um telefone não tem. |

## Referência de configuração

- **Nome do módulo**: Nome de exibição do detector móvel (12 caracteres ou menos).
- **ID único**: Sufixo identificador único (por exemplo `backpack-01`), mapeado para `urn:osh:system:lane:<uniqueID>`. A aba **Detectores móveis** do console de administração o gera a partir do nome ao adicionar um detector ("Phone 1" vira `phone-1`) e, para um telefone, o mostra como a **chave da faixa** a informar no OSCAR-MIKE.
- **Chaves de visualização operacional**: Etiquetas opcionais em letras minúsculas que definem quais operadores veem esta unidade móvel.
- **Conexão do detector**: Selecione **Mochila RS-350** ou **Kromek D5** e informe **Host remoto** e **Porta remota**; ou selecione **Telefone OSCAR-MIKE** (sem host nem porta) e defina **Usuários permitidos**, **Tempo limite de silêncio** e, opcionalmente, **Web-ID automático**.

## Telefone OSCAR-MIKE

O telefone envia para `/sensorhub/buckets/mobile/<uniqueID>` e entra com uma conta que tem apenas o papel `mobile-ingest` (na página Usuários do visualizador, escolha o papel **Envio do telefone OSCAR-MIKE**; a conta não recebe visualizações operacionais e nunca é solicitada a trocar a senha, o que o telefone não conseguiria fazer). Inclua essa conta em **Usuários permitidos**. Cada alarme do telefone vira um evento no local onde começou, com o seu espectro nos detalhes do evento quando o detector o fornece, e a faixa aparece offline após o **Tempo limite de silêncio** sem envio ao vivo. O driver do telefone é `urn:osh:sensor:phone:<uniqueID>` e não precisa de processo de ocupação. Consulte `docs/PHONE_DETECTORS.md` no repositório do OSCAR.
