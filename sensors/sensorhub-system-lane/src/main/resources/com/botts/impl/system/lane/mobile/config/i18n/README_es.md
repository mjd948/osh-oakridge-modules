# Sistema de detector móvil

Despliega un detector de radiación móvil — una **mochila RS-350**, un detector portátil **Kromek D5** o un **teléfono OSCAR-MIKE** — como sistema rastreable en OSCAR. Utilice este tipo de módulo en lugar de los controladores individuales RS-350/D5/teléfono o de un **Sistema de carril** fijo (que expone opciones de cámaras, WebRelay y OCR de vehículos que no se aplican a una unidad móvil).

El detector aparece en OSCAR Viewer con seguimiento GPS en tiempo real sobre el mapa, marcadores de alarma, identificación espectroscópica de isótopos (`WebID` para RS-350) y adjudicación de episodios de alarma en la tabla de eventos.

## Términos en lenguaje claro

| Término | Significado |
| --- | --- |
| **Mochila RS-350** | Detector espectroscópico portátil de rayos gamma y neutrones que transmite espectros `N42`, alarmas y posiciones GPS por TCP. |
| **Kromek D5 portátil** | Detector espectroscópico de mano consultado a 1 Hz por TCP para obtener estado radiométrico, espectros de 4.096 canales y posiciones GPS. |
| **Teléfono OSCAR-MIKE** | Teléfono Android que lee su propio detector (Kromek D3S, buscapersonas STE o Polimaster, RS-350) y envía a este nodo por HTTPS las lecturas en vivo, las posiciones GPS y las alarmas terminadas (con sus espectros `N42`). OSCAR nunca se conecta a él. |
| **Conexión del detector (`Detector Connection`)** | Dirección TCP y puerto únicos del detector móvil, sincronizados automáticamente con el controlador secundario. Un teléfono no tiene. |

## Referencia de configuración

- **Nombre del módulo (`Module Name`)**: Nombre visible del detector móvil (máximo 12 caracteres).
- **Identificador único (`Unique ID`)**: Sufijo identificador único (por ejemplo `backpack-01`), asignado a `urn:osh:system:lane:<uniqueID>`. La pestaña **Detectores móviles** de la consola de administración lo genera a partir del nombre al añadir un detector («Phone 1» pasa a `phone-1`) y, para un teléfono, lo muestra como la **clave del carril** que se introduce en OSCAR-MIKE.
- **Claves de vista operativa (`Operational View Keys`)**: Etiquetas opcionales en minúsculas para delimitar qué operadores ven esta unidad móvil.
- **Conexión del detector (`Detector Connection`)**: Seleccione **Mochila RS-350** o **Kromek D5** e indique **Host remoto** y **Puerto remoto**; o seleccione **Teléfono OSCAR-MIKE** (sin host ni puerto) y configure **Usuarios permitidos**, **Tiempo de silencio** y, opcionalmente, **Web-ID automático**.

## Teléfono OSCAR-MIKE

El teléfono envía a `/sensorhub/buckets/mobile/<uniqueID>` con una cuenta que solo tiene el rol `mobile-ingest` (en la página de usuarios del visor, elija el rol **Carga de teléfono OSCAR-MIKE**; la cuenta no recibe vistas operativas y nunca se le pide cambiar la contraseña, algo que el teléfono no podría hacer). Incluya esa cuenta en **Usuarios permitidos**. Cada alarma del teléfono se convierte en un evento en el lugar donde comenzó, con su espectro en los detalles del evento cuando el detector lo tiene, y el carril aparece desconectado tras el **Tiempo de silencio** sin envíos en vivo. El controlador del teléfono es `urn:osh:sensor:phone:<uniqueID>` y no necesita proceso de ocupación. Consulte `docs/PHONE_DETECTORS.md` en el repositorio de OSCAR.
