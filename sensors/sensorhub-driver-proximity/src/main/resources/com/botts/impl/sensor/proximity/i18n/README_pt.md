# Chave de Proximidade Indutiva

Este driver para Raspberry Pi monitora uma chave de proximidade indutiva por meio de entradas GPIO.

## Fiação e configuração

- Informe um número de série único para a chave.
- Defina **Pino normalmente fechado (NC)** para o GPIO conectado ao contato branco NC quando estiver cabeado.
- Defina **Pino normalmente aberto (NO)** para o GPIO conectado ao contato preto NO quando estiver cabeado.
- Selecione **Não definido** para um contato que não esteja conectado. Qualquer um dos contatos, ou ambos, pode ser usado.
- Verifique a numeração GPIO e a compatibilidade elétrica antes de iniciar o driver.
- Ative **Início Automático** para monitorar a chave quando o nó iniciar.
