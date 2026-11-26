# Detector telefónico OSCAR-MIKE

Este controlador recibe lo que un teléfono OSCAR-MIKE envía a este nodo: las lecturas en vivo
del detector que lee el teléfono (D3S, buscapersonas STE o Polimaster, RS-350), su posición GPS
y cada alarma con su espectro. El teléfono se conecta por HTTPS, por lo que no hay host ni
puerto que configurar.

No agregue este controlador por sí solo. Agregue un **Sistema de detector móvil** y elija
**Teléfono OSCAR-MIKE** como tipo de detector; el carril crea y configura este controlador.

## Configuración

- **Clave del carril**: la establece el sistema de detector móvil con el identificador único
  del carril. El teléfono envía a `/sensorhub/buckets/mobile/<clave del carril>`.
- **Usuarios permitidos**: identificadores de usuario que pueden enviar a este carril. Déjelo
  vacío para permitir a cualquier usuario que pueda crear objetos en el bucket `mobile`.
- **Tiempo de silencio**: segundos sin envíos en vivo antes de mostrar el teléfono como
  desconectado (30).
- **Web-ID automático** y **DRF de Web-ID**: envían cada espectro de alarma a Web-ID.
  Desactivado de forma predeterminada.

## Salidas

`gammaCounts`, `neutronCounts`, `location`, `connectionStatus`, `status`, `dailyFile` y
`occupancy`, con los mismos nombres que usan los controladores de portal y del RS-350.
