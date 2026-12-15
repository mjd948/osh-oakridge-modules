# Detector de telefone OSCAR-MIKE

Este driver recebe o que um telefone OSCAR-MIKE envia a este nó: leituras ao vivo do detector que o telefone lê (D3S, pager STE ou Polimaster, RS-350), a sua posição GPS e cada alarme com o seu espectro. O telefone se conecta por HTTPS, então não há host nem porta a configurar.

Não adicione este driver sozinho. Adicione um **Sistema de Detector Móvel** e escolha **Telefone OSCAR-MIKE** como tipo de detector; a faixa cria e configura este driver.

## Configuração

- **Chave da faixa**: definida pelo Sistema de Detector Móvel como o ID único da faixa. O telefone envia para `/sensorhub/buckets/mobile/<chave da faixa>`.
- **Usuários permitidos**: IDs de usuário que podem enviar para esta faixa. Deixe vazio para permitir qualquer usuário que possa criar objetos no bucket `mobile`.
- **Tempo limite de silêncio**: segundos sem envio ao vivo antes de o telefone aparecer offline (30).
- **Web-ID automático** e **DRF do Web-ID**: enviam o espectro de cada alarme ao Web-ID. Desativado por padrão.

## Saídas

`gammaCounts`, `neutronCounts`, `location`, `connectionStatus`, `status`, `dailyFile` e `occupancy`, com os mesmos nomes usados pelos drivers de portal e RS-350.
