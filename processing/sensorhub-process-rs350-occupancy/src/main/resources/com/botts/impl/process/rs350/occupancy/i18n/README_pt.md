# Processo de Ocupação RS350

O **Processo de Ocupação RS350** monitora uma faixa equipada com um detector espectroscópico de radiação **RS-350**, empacota cada janela de ocupação ou alarme espectroscópico em um registro de evento **Occupancy** do OSCAR (incluindo espectros de primeiro plano/fundo e análise isotópica) e coordena a captura retida de vídeo e quadros na faixa pai.

## Termos em linguagem simples

| Termo | Significado |
| --- | --- |
| **Detector RS-350 mochila / portal** | Um detector espectroscópico gama/nêutrons que gera espectros completos de energia (formato `N42`) além das taxas de contagem brutas, permitindo identificação automatizada de isótopos (`WebID`). |
| **Ocupação (`Occupancy`)** | Uma única passagem ou janela de medição delimitada pelos acionamentos de início e término de ocupação na faixa. |

## Referência de configuração

- **Número de série**: Sufixo identificador único para esta instância do processo de ocupação RS-350.
- **Sistema pai (contendo o RPM)**: UID do sistema da faixa pai que contém o driver RS-350 e as câmeras. Deixe em branco para vincular automaticamente ao sistema de faixa envolvente.
