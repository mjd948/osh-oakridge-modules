# Serviço de Comunicação Z-Wave

Este serviço gerencia a conexão serial com um controlador Z-Wave e compartilha os nós descobertos com os drivers de sensores.

## Configuração

- Selecione a porta serial USB conectada ao controlador.
- Defina a taxa de transmissão (baud rate) do controlador; o padrão é 115200.
- Ative **Controlador principal** quando este dispositivo for o controlador Z-Wave primário.
- Informe o ID do controlador e sua posição física.
- **Drivers de sensores inscritos** lista os nós Z-Wave atualmente associados ao serviço.
- Inicie este serviço antes de iniciar os drivers de sensores que dependem dele.
