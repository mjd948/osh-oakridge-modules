# Sistema de Detector Móvel

Implanta um detector de radiação móvel — uma **mochila RS-350** ou um detector portátil **Kromek D5** — como um sistema rastreável no OSCAR. Use este tipo de módulo em vez de drivers RS-350/D5 avulsos ou de um **Sistema de Faixa** de portal fixo (que expõe opções de câmeras, WebRelay e OCR de veículos não aplicáveis a uma unidade móvel).

O detector aparece no OSCAR Viewer com rastreamento ao vivo em mapa GPS, marcadores de alarme em tempo real, identificação espectroscópica de isótopos (`WebID` para RS-350) e adjudicação de episódios de alarme na tabela de eventos.

## Termos em linguagem simples

| Termo | Significado |
| --- | --- |
| **Mochila RS-350** | Detector espectroscópico gama/nêutrons vestível que transmite espectros `N42` de primeiro plano/fundo, alarmes e posições GPS via TCP. |
| **Kromek D5 a pé** | Detector espectroscópico gama/nêutrons portátil consultado a 1 Hz via TCP para status radiométrico, espectros de 4.096 canais e posições GPS. |
| **Conexão do detector** | Host e porta TCP únicos e autoritativos para o detector móvel; sincronizados automaticamente com o driver filho subjacente. |

## Referência de configuração

- **Nome do módulo**: Nome de exibição do detector móvel (12 caracteres ou menos).
- **ID único**: Sufixo identificador único (por exemplo `backpack-01`), mapeado para `urn:osh:system:lane:<uniqueID>`.
- **Chaves de visualização operacional**: Etiquetas opcionais em letras minúsculas que definem quais operadores veem esta unidade móvel.
- **Conexão do detector**: Selecione **Mochila RS-350** ou **Kromek D5** e informe **Host remoto** e **Porta remota**.
