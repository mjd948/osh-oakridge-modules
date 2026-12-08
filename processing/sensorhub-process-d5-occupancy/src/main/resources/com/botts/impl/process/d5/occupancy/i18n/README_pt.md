# Processo de Dados de Ocupação D5

O **Processo de Dados de Ocupação D5** monitora uma faixa de detector móvel ou sistema pai equipado com um detector de radiação portátil/a pé **Kromek D5**, detecta bordas de sinalizadores de alarme de dose, gama e nêutrons a 1 Hz em episódios discretos de alarme e publica cada episódio como um registro de evento **Occupancy** do OSCAR (incluindo taxas de contagem de pico, categoria de alarme e coordenadas GPS).

## Termos em linguagem simples

| Termo | Significado |
| --- | --- |
| **Kromek D5 portátil / a pé** | Um detector espectroscópico portátil de gama/nêutrons consultado via TCP ou USB/serial que informa sinalizadores de alarme em tempo real, espectros de 4.096 canais e coordenadas GPS. |
| **Episódio de alarme (`Occupancy`)** | Uma janela limitada de alarme de radiação que se inicia na borda de subida de um alarme de dose/gama/nêutrons do D5 e se encerra quando os sinalizadores de alarme permanecem limpos por 3 segundos. |

## Referência de configuração

- **Número de série**: Sufixo identificador único para esta instância do processo de ocupação Kromek D5.
- **Sistema pai (contendo o RPM)**: UID do sistema pai de detector móvel ou faixa que contém o driver Kromek D5. Deixe em branco para vincular automaticamente ao sistema envolvente.
