# Monitor de Portal de Radiação Aspect

O driver Aspect conecta um monitor de portal de radiação (RPM) Aspect ao OpenSensorHub.

## Configuração

- Dê um nome claro ao módulo e informe o número de série do sensor.
- Em **Configurações de comunicação**, adicione o **Driver de Comunicação Modbus TCP**.
- Informe o host do RPM, a porta e a faixa de endereços Modbus. A faixa usual vai de 1 a 32.
- Configure tempos limite de conexão, comportamento de novas tentativas e verificações de alcançabilidade conforme necessário.
- Informe o ID da faixa e, quando conhecidas, a posição e a orientação do sensor.
- Ative **Início Automático** para iniciar o driver junto com o nó OpenSensorHub.
