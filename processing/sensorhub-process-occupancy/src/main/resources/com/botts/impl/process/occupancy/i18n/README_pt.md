# Processo de Dados de Ocupação

O **Processo de Dados de Ocupação** monitora o fluxo do Monitor de Portal de Radiação (RPM) de uma faixa, empacota cada passagem de veículo ou pedestre em um registro estruturado **Occupancy** (com horário de início, horário de término, sinalizadores de alarme gama/nêutrons, contagens de pico e clipes/quadros de câmera associados) e aciona a captura de mídia retida quando ocorre um alarme.

## Termos em linguagem simples

| Termo | Significado |
| --- | --- |
| **Ocupação (`Occupancy`)** | Uma única passagem de um veículo, contêiner ou pessoa por uma faixa de detecção entre o início da ocupação (`GS`) e o término da ocupação (`GX`). |
| **UUID do evento** | Um identificador globalmente único (`UUID`) atribuído a cada evento de ocupação para que os operadores possam pesquisar, adjudicar e cruzar exatamente o mesmo evento em relatórios e nós federados. |
| **UID do sistema pai** | O identificador único do SensorHub (`urn:osh:system:lane:...`) do sistema de faixa proprietário do RPM e das câmeras deste processo. |

## Referência de configuração

- **Número de série**: Sufixo identificador único para esta instância do processo de ocupação (geralmente corresponde ao nome ou ID da faixa).
- **Sistema pai (contendo o RPM)**: UID do sistema da faixa pai que contém o driver do RPM e os fluxos de câmera. Quando deixado em branco, o processo utiliza automaticamente o sistema de faixa pai envolvente.
