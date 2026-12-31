# Manual de administración y operación de OSCAR 4.6.7 (Empanada)

Este manual cubre el primer uso y la operación completa: certificado, acceso, plano georreferenciado, importación/creación de carriles, adjudicación y evidencias, eventos, estadísticas nacionales, informes y federación de nodos.

La interfaz de administración selecciona automáticamente la versión del manual que corresponde al idioma activo:

- [English](README.md)
- [Français](README_fr.md)
- [Ελληνικά](README_el.md)
- [中文](README_zh.md)
- [हिन्दी](README_hi.md)
- [العربية](README_ar.md)
- [বাংলা](README_bn.md)
- [Português](README_pt.md)
- [Русский](README_ru.md)
- [اردو](README_ur.md)

> **Alcance y seguridad.** Los valores de las capturas son ejemplos. Utilice el nombre de host, las coordenadas, direcciones, puertos, usuarios, contraseñas, política de retención y base de datos del sitio real. Los cambios requieren una cuenta administradora de OSCAR. Verifique la huella del certificado con el administrador del despliegue antes de confiar en él. No importe certificados sin verificar ni reutilice las credenciales de ejemplo.

## Contenido

1. [Antes de comenzar](#1-antes-de-comenzar)
2. [Confiar en el certificado de OSCAR](#2-confiar-en-el-certificado-de-oscar)
3. [Iniciar sesión y comprender el guardado](#3-iniciar-sesión-y-comprender-el-guardado)
4. [Configurar el módulo de servicio OSCAR](#4-configurar-el-módulo-de-servicio-oscar)
5. [Crear y cargar un plano georreferenciado](#5-crear-y-cargar-un-plano-georreferenciado)
6. [Importar o exportar carriles con `config.csv`](#6-importar-o-exportar-carriles-con-configcsv)
7. [Crear manualmente un Sistema de carril](#7-crear-manualmente-un-sistema-de-carril)
8. [Operar OSCAR Viewer](#8-operar-oscar-viewer)
9. [Estadísticas nacionales](#9-estadísticas-nacionales)
10. [Generación de informes](#10-generación-de-informes)
11. [Federación de nodos](#11-federación-de-nodos)
12. [Retención de datos y almacenamiento](#12-retención-de-datos-y-almacenamiento)
13. [Lista de validación](#13-lista-de-validación)
14. [Solución de problemas](#14-solución-de-problemas)
15. [Documentación relacionada](#15-documentación-relacionada)

## 1. Antes de comenzar

Necesita:

- un despliegue OSCAR 4.6.7 instalado y en ejecución;
- la URL de OSCAR, normalmente `https://oscar.local/` salvo que se haya elegido otro host;
- una cuenta administradora para `/admin/`;
- la imagen aprobada del sitio y la latitud/longitud de sus esquinas inferior izquierda y superior derecha;
- la dirección IP o nombre DNS y el puerto de cada RPM;
- la dirección IP o DNS, credenciales, fabricante y datos de transmisión de cada cámara; y
- un navegador compatible en un equipo que pueda resolver y alcanzar el host OSCAR.

Consulte la [Guía de inicio rápido](https://github.com/ORNL/oscar/blob/main/dist/release/QUICKSTART.md) para la instalación. La [Guía de despliegue](https://github.com/ORNL/oscar/blob/main/dist/release/DEPLOYMENT.md) describe la inicialización, DNS, certificados, comandos de ciclo de vida, controles de seguridad y actualizaciones. OSCAR no incluye una contraseña administradora predeterminada; se define durante `oscar init`.

Para nuevos sitios en producción, la **instalación automática en servidor físico Ubuntu Server por USB (Bare-Metal Autoinstall USB)** (Ubuntu Server 24.04 o 26.04 LTS) es el **método de despliegue preferido y recomendado**. La instalación manual con Docker en Ubuntu Server (`oscar.sh`) y Windows 11 + WSL 2 (`oscar.bat`) siguen disponibles como alternativas compatibles.

### Convenciones de coordenadas y red

- La latitud y longitud son grados decimales WGS 84. La latitud es positiva al norte y negativa al sur; la longitud es positiva al este y negativa al oeste.
- Un rectángulo válido exige `latitud inferior izquierda < latitud superior derecha` y `longitud inferior izquierda < longitud superior derecha`. La latitud debe estar entre -90 y 90, y la longitud entre -180 y 180.
- Para un RPM, el host y el puerto se introducen por separado. La cámara no tiene un campo de puerto separado; agregue un puerto no estándar al host, por ejemplo `192.0.2.25:8554`.
- No añada `rtsp://` al host de una cámara de carril. El Sistema de carril genera la URL RTSP.

### Términos clave explicados

| Término | Significado en lenguaje claro |
| --- | --- |
| **Ocupación (`Occupancy`)** | Un paso completo de un vehículo, contenedor o peatón por un carril de detección entre el activador de entrada (`GS`) y el de salida (`GX`). |
| **CPS (Conteos por segundo)** | Tasa bruta de conteo del detector de radiación medida en cada intervalo de muestreo durante el fondo o la ocupación. |
| **NSIGMA (`N-Sigma`)** | Cuántas desviaciones estándar (`σ`) se eleva el conteo gamma actual sobre el promedio reciente de fondo; permite activar alarmas de forma consistente aunque fluctúe el fondo. |
| **NORM (Material radiactivo de origen natural)** | Carga benigna que contiene radioisótopos naturales (como potasio-40 en fertilizantes, arena para gatos, cerámica o plátanos, o series de torio/uranio en granito y baldosas). |
| **EML (Aprendizaje automático mejorado / Enhanced Machine Learning) y Código `9999`** | Algoritmo para pórticos Rapiscan que compara ventanas gamma de baja, media y alta energía para distinguir carga **NORM** benigna de fuentes de amenaza. Cuando EML clasifica una alarma como no amenazante, OSCAR registra una adjudicación automática (`Code 9999: EML Non-Threat`). |
| **Ocupación prolongada (`Fault - Extended Occupancy`) y Código `9998`** | Cuando un vehículo ocupa un carril durante al menos su **Umbral de ocupación prolongada (min)** (`extendedOccupancyThresholdMinutes`, `1`–`1440` min, predeterminado `1` min), OSCAR publica `Fault - Extended Occupancy` y contabiliza la falla en informes y estadísticas hasta que el carril quede libre. Si esa ocupación prolongada finaliza con una **alarma solo gamma** (`gammaAlarm = true`, `neutronAlarm = false`), OSCAR la suprime de la cola activa del panel y registra una adjudicación automática (`Code 9998: Extended Occupancy Gamma Alarm`). Cualquier ocupación prolongada con alarma de neutrones nunca se adjudica automáticamente. |
| **WebID y DRF (Función de respuesta del detector)** | **WebID** es el servicio Full Spectrum de Sandia para identificar isótopos en espectros cargados (`.n42`, `.spe` ASCII de Ortec, `.spc` binario de Ortec/Canberra y `.xml`), con identificación local automática por fotopicos cuando Full Spectrum está sin conexión; los espectrogramas gamma usan escala logarítmica `Cuentas (Log)` por defecto con cambio en un clic a `Lineal`. Una **DRF** indica a WebID el modelo físico y la geometría del detector usado. |
| **Archivo diario y códigos (`GB`, `GS`, `GA`, `NS`, `GX`, `SG1`–`SG3`, `SN1`–`SN2`)** | Registro CSV diario por carril con los mensajes brutos del RPM capturados de forma síncrona en el diario recuperable ante fallos (sin duplicar filas en PostgreSQL ni en Parquet) y consultados sin cortes entre la actividad en curso y los días cerrados. Códigos clave: `GB`/`NB` = fondo gamma/neutrones, `GS` = inicio de ocupación, `GC`/`NC` = perfil de conteo, `GA`/`NA`/`NS` = alarma gamma/neutrones, `GX` = fin de ocupación, `TT`/`TC` = fallo/restablecimiento de manipulación, y `SG1`–`SG3`/`SN1`–`SN2` = parámetros diarios de configuración del equipo (aplicados automáticamente al controlador Rapiscan). |
| **UUID de evento (`Event UUID`)** | Identificador único global asignado a cada evento de ocupación para buscarlo, exportar resúmenes QR y rastrearlo en informes y nodos federados. |
| **Vista operativa (`Operational View`)** | Filtro con nombre seleccionable desde el menú desplegable **Vista operativa** de la barra superior (o mediante URLs `?view=<clave>` / `/view/<clave>`) que limita el Panel, Eventos, Estado de salud, Mapa y Generador de informes a un grupo específico de carriles respetando los permisos de vista asignados a cada usuario. |
| **Nivel frío Parquet (`PARQUET_PRIMARY`)** | Único modo de almacenamiento de OSCAR 4.6.7 sobre PostgreSQL y PostGIS. PostgreSQL mantiene una ventana activa de 30 minutos antes de archivar automáticamente las particiones cerradas en archivos Apache Parquet comprimidos —separando la telemetría de escritura única de los eventos compactados y buscables—, mientras el archivo diario fluye directo al diario sin triple almacenamiento. |
| **Medios retenidos de 5 fotogramas** | En cada ocupación con alarma, OSCAR extrae 5 instantáneas JPEG (`frame-01.jpg` a `frame-05.jpg`). Tras 30 días, se depuran los fotogramas secundarios (`01`, `02`, `04`, `05`) y se conserva el fotograma central (`frame-03.jpg`). |
| **OCR de contenedores y matrículas (`OCR de vehículos`)** | Reconocimiento óptico opcional por carril (desactivado por defecto) que lee de forma asíncrona códigos de contenedor ISO 6346 (con dígito de control) y matrículas según los recursos disponibles del servidor. Conserva recortes JPEG organizados por fecha junto a `frame-03.jpg` (365 días por defecto) y autocompleta **ID del vehículo** para contenedores verificados o matrículas con confianza `>= 85%`; si se desmarca **Solo alarmas**, los clips sin alarma se analizan y descartan de inmediato. |
| **Carga NII (`WCO UFF 2.0` y `3.0.0`)** | Integración opcional (desactivada por defecto) para archivos de inspección radiográfica de carga (`.uff`). Los operadores pueden cargar archivos `.uff` locales en **Inspección secundaria** en cualquier momento, o los administradores pueden conectar un recurso de red de solo lectura con indexación fragmentada asíncrona de lo más reciente a lo más antiguo, visualización de radiografías de 16 bits y correlación exacta o difusa de 1 carácter. |
| **SAN (Nombre alternativo del sujeto)** | Lista de nombres de host y direcciones IP (como `oscar.local` y `192.0.2.10`) incluidos dentro de un certificado HTTPS que el navegador comprueba antes de confiar en la conexión. |
| **Llaves de acceso (WebAuthn / FIDO2) y sesiones persistentes** | Inicio de sesión resistente al phishing mediante Windows Hello, Touch ID, Face ID o llaves físicas USB/NFC (como YubiKey), verificado localmente en el servidor OSCAR sin depender de internet. Las estaciones dedicadas permanecen conectadas tras reinicios del navegador, del servidor y actualizaciones hasta pulsar **Cerrar sesión** o revocación administrativa; los sitios sin teléfonos pueden usar contraseñas locales seguras individuales (independientes de cualquier centro Zero-Trust o SSO corporativo). |
| **Tokens de servicio de federación (`oscar_fed_...`)** | Credenciales revocables con alcance limitado (`Visor` de solo lectura u `Operador`) emitidas en el nodo supervisado desde **Usuarios y acceso (`/users`) -> Tokens de federación** y pegadas en **Servidores (`/servers?auth=bearer`)** del nodo central para federar datos y alertas sin compartir contraseñas personales. |
| **Copias USB (`/usb-backups`)** | Copia incremental opcional sin interrupción en una unidad SSD NVMe USB 3.x externa (`NTFS` predeterminado) gestionada desde **OSCAR Viewer -> Copias USB** o `oscar usb-backup`, con modo `continual` u `occasional`, expulsión segura (`SAFE_TO_UNPLUG`) y restauración `usb-backup restore`. |
| **Extensiones conectables (`/extensions`)** | Panel de administración (**OSCAR Viewer -> Extensiones de ejecución**) para cargar paquetes regionales de OCR, mapas sin conexión Leaflet `.pmtiles`, bibliotecas de espectroscopia, certificados CA corporativos (`.pem`/`.crt`), políticas de adjudicación, complementos de Aprendizaje automático mejorado (`EML`), recursos SMB de Carga NII y paquetes/complementos de **Mantenimiento predictivo** —además del **Editor visual de umbrales de las 20 reglas** en el navegador (`/extensions?tab=diagnostics`, guardado en `/var/lib/oscar/extensions/diagnostics/`)— con restablecimiento en un clic a los valores incluidos. |
| **Entorno práctico de formación (`oscar-sandbox`, `:8444`)** | Entorno temporal y aislado (`sudo bash oscar.sh sandbox start` / `.\oscar.bat sandbox start`) en el puerto HTTPS `:8444` (modo `PARQUET_PRIMARY` con archivado frío desactivado) dotado de simuladores integrados de RPM Rapiscan, mochila RS-350, cámara RTSP y `WebRelay-Quad`. Incluye 23 laboratorios guiados en 4 idiomas para Operador, Supervisor y Administrador (incluido Estado predictivo de subsistemas y clasificación por lotes), añade la marca de agua `TRAINING SANDBOX — NON-OPERATIONAL` en cada exportación y borra todos los datos de práctica al detenerse sin afectar los registros reales. |
| **Luces y sonido del RPM (`WebRelay-Quad`)** | Integración opcional de relés en red por carril (desactivada por defecto) para unidades ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`) primaria y auxiliar de contactos secos. Admite control **Automático (`AUTO`)** (suprimiendo luces y sirena en `Code 9999: EML Non-Threat` y opcionalmente en `Code 9998`, activando indicadores gamma/neutrones en alarmas reales y volviendo a modo seguro al detenerse), **Paso directo (`PASS_THROUGH`)**, **Silenciado (`MUTED`)** y controles manuales en vivo para administradores. |
| **Proxy de borde RPM para operación paralela con CAS (`oscar-rpm-proxy`)** | Servicio de contenedor aislado opcional (`sudo bash oscar.sh rpm-proxy` / `.\oscar.bat rpm-proxy`) para operar OSCAR junto a una estación central de alarmas (CAS) existente. Distribuye `1–50` flujos TCP Rapiscan RPM en tiempo real (`< 1 ms`) mediante puertos mapeados (`11601..11650`) o IP virtual transparente `:1600`, reproduce tramas de configuración en caché, mantiene la CAS conectada durante reinicios/actualizaciones y propaga desconexiones físicas en `<= 4,0 s`. |
| **Paneles personalizados (`/dashboards`)** | Espacio de trabajo opcional con múltiples widgets en la barra lateral izquierda que mantiene intactas todas las pantallas estándar de OSCAR. Ofrece plantillas iniciales (**Muro multicarril**, **Resumen de alarmas y mapa**, **Resumen estadístico**, **Panel** y **Panel en blanco**), aislamiento por operador y vista operativa, importación/exportación JSON validada (`<= 512 KiB`), audio global de alarma y salvaguardas para 50 carriles (`<= 4` widgets de vídeo en vivo, `<= 6` gráficos en vivo y actualización estadística automática `>= 60 s`). |
| **Sistema de detector móvil** | Módulo dedicado en la Consola de Administración (`/admin/`) para detectores portátiles **mochila RS-350** (espectros de 1.024 canales + `WebID`) y teléfonos **OSCAR-MIKE**, separado de los pórticos fijos de vehículos. Muestra trazas GPS y puntos de alarma en **Mapa (`/map`)**, mantiene el estado en línea en interiores sin GPS en **Estado de salud (`/health`)** y presenta espectros en tiempo real en **Vista de carril (`/lane-view`)**. |
| **SAI / UPS y apagado controlado ordenado** | Supervisión eléctrica nativa opcional del servidor anfitrión (`oscar.sh ups` en Linux; `oscar.bat ups` en Windows 11), oculta cuando no está configurada. Al habilitarla, **Estado de salud (`/health`)** muestra batería, autonomía y carga en vivo, aparece una franja superior **Alerta de energía UPS** ante cortes o fallos, y al alcanzarse los umbrales de batería baja se ejecuta un apagado ordenado seguro para la base de datos (vaciando OSCAR y confirmando PostgreSQL antes de apagar el equipo). |
| **Estado de salud a largo plazo (Salud predictiva de subsistemas)** | Motor acotado `O(1)` de resúmenes horarios y tendencias multimensuales que supervisa detectores de pórtico, cámaras, OCR, unidades móviles, red, almacenamiento/temperatura del servidor, SAI/UPS y controladores en fragmentos mensuales comprimidos (`<stateDir>/subsystem-health/`), sin índices SQL crecientes ni consultas DuckDB en solicitudes de la interfaz. |
| **Indicador de mantenimiento (`DTC`)** | Código de diagnóstico estructurado (`DIAG-...`) emitido con gravedad `ADVISORY`, `MAINTENANCE` o `CRITICAL` cuando la telemetría sostenida supera reglas calibradas. Cada tarjeta muestra evidencia observada, impacto operativo, causas probables, verificaciones de campo y trazabilidad de regla (`Diagnosed by:` / `ruleId@version`), con reactivación inteligente (**Posponer**, **Descartar**, **Marcar como resuelto**). |
| **Relleno histórico de resúmenes** | Indexación automática, reanudable y en segundo plano (del mes más reciente al más antiguo) que reconstruye hasta `120` meses (`10` años) de resúmenes horarios desde archivos Parquet sellados en un único hilo limitado a `256 MB`, cediendo prioridad a la operación en vivo y a las consultas interactivas. |
| **Reglas de evaluación y asesores** | Arquitectura modular de diagnóstico en dos capas inspeccionable en `/health`. La Capa 1 (**Reglas de evaluación**, `SubsystemAssessmentRule`: 20 reglas integradas calibradas más complementos opcionales) detecta anomalías con umbrales acotados; la Capa 2 (**Asesores registrados**, `EquipmentDiagnosticAdvisor`) aporta procedimientos específicos del equipo y notas de soporte técnico. |
| **Exportación de fiabilidad de flota** | Exportación JSON voluntaria y apta para entornos aislados con métricas anonimizadas de fiabilidad (`30`, `90` o `365` días), seudónimos efímeros o estables del sitio, etiquetas climáticas/de tráfico generales y procedencia anónima de reglas. Una puerta integrada de verificación de privacidad valida y previsualiza el JSON exacto en solo lectura antes de descargarlo, asegurando que nunca salgan direcciones IP, nombres de host, coordenadas ni registros operativos. |
| **Agente de salud del servidor (`oscar host-health`)** | Recolector de telemetría de solo lectura del anfitrión (`sudo bash oscar.sh host-health` en Linux; `.\oscar.bat host-health` en Windows 11) que publica una instantánea JSON atómica (`/run/oscar-host-health/status.json`) con desgaste SMART de SSD NVMe/USB, uso de disco, temperatura de CPU, enlace/errores NIC y desfase NTP sin otorgar privilegios de host a los contenedores. |
| **Evaluación y supervisión de operadores (`OPERATOR_ASSESSMENT`)** | Resúmenes mensuales compactos por operador que miden la latencia de clasificación inicial, la mezcla de disposiciones, las salvaguardas de adjudicación masiva y las readjudicaciones o revisiones de supervisores (`0` sesiones DuckDB). Alimenta el Panel de supervisión local y de Vista nacional junto con informes en flujo `OPERATOR_ASSESSMENT` en 4 formatos. |
| **Analítica operativa multianual instantánea (`OPERATIONAL_ANALYTICS`)** | Analítica multianual del sitio (`GET /sensorhub/oscar/diagnostics/operational-analytics`) respaldada por resúmenes mensuales cerrados en caché (`0` crecimiento de índices SQL, `0` sesiones DuckDB). Entrega mapas de calor de turnos `24×7`, SLA de disponibilidad de RPM/cámaras con 3 decimales (`99.x%`), cumplimiento de velocidad `> 8 kph` (excluyendo artefactos `> 100 kph`) e informes en flujo `OPERATIONAL_ANALYTICS`. |
| **Verificación automática antes/después de mantenimiento** | Comparación automática de los 7 días previos frente a los 7 días posteriores de cada anotación de servicio registrada en carriles, unidades móviles, servidor y red. Muestra etiquetas de resultado verificado (`VERIFIED_IMPROVED`, `UNCHANGED_ESCALATE`, `WORSENED_ESCALATE`, `PENDING_POST_WINDOW`, `INSUFFICIENT_DATA`) y guía de escalado en `/health` y en informes `SUBSYSTEM_HEALTH`. |
| **Comparativa multi-sitio de equipos y firmware** | Agregador sin conexión con puerta de privacidad obligatoria (`POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate`, cero PII, IP, coordenadas GPS, medios ni texto libre) acompañado de tendencias normalizadas de fiabilidad de flota en `/national-summary`. |
| **Administración del anfitrión sin SSH (`/sensorhub/oscar/host-admin/*`)** | Puente administrativo desacoplado sin `docker.sock` (`HostAdminServlet`) que permite ejecutar 19 operaciones de anfitrión autorizadas desde el navegador (política y simulacro UPS, descarga de CA raíz TLS y renovación SAN, verificación de archivo y retenciones legales, diagnóstico y salud del anfitrión, registros redactados, descubrimiento de sensores de solo lectura, registro en Hub Zero-Trust y proxy RPM para CAS). |

## 2. Confiar en el certificado de OSCAR

OSCAR usa HTTPS. Un despliegue con certificado autofirmado muestra una advertencia de privacidad hasta que el equipo confíe en él. Un certificado emitido por una autoridad pública o corporativa ya confiable no necesita este procedimiento.

![Advertencia de certificado en Chrome](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/01-certificate-warning.png)

### 2.1 Verificar antes de confiar

1. Confirme que la barra de direcciones contiene exactamente el host OSCAR facilitado por el administrador.
2. Solicite al administrador la huella SHA-256 del certificado de OSCAR o de su autoridad emisora.
3. Abra los detalles del certificado en el navegador y compare la huella. Deténgase si no coincide.

Las capturas usan Chrome en Windows; los textos pueden variar según la versión.

### 2.2 Exportar desde Chrome en Windows

1. Abra `https://<host-oscar>/admin/`.
2. En la advertencia, use **Avanzado** solo después de confirmar que es el servidor esperado.
3. Abra el control de información del sitio junto a la dirección y seleccione **Detalles del certificado**.

![Abrir los detalles del certificado](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/02-certificate-details.png)

4. En el visor, seleccione el certificado que corresponda, abra **Detalles** y elija **Exportar**.

![Exportar el certificado](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/03-certificate-export.png)

5. Guárdelo como certificado X.509 codificado en Base-64, preferiblemente con extensión `.cer` o `.crt`. La extensión `.download` del ejemplo puede importarse si Windows la reconoce, pero `.cer` es más clara.

![Guardar el certificado](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/04-certificate-save.png)

Si el despliegue usa una autoridad privada, importe el **certificado de CA** proporcionado por el administrador, no un certificado de servidor obtenido de una página sin verificar.

### 2.3 Importar al almacén de confianza de Windows

1. Abra el certificado y seleccione **Instalar certificado**, o ejecute `certmgr.msc`, abra **Entidades de certificación raíz de confianza > Certificados** y seleccione **Importar**.
2. Elija **Usuario actual** para confiar solo con la sesión actual. Use **Equipo local** únicamente si la política exige confianza para todo el equipo y tiene autorización administrativa.
3. Seleccione **Colocar todos los certificados en el siguiente almacén** y **Entidades de certificación raíz de confianza**.
4. Seleccione el archivo exportado y finalice el asistente.

![Seleccionar el certificado para importar](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/05-certificate-import.png)

5. Cierre todas las ventanas del navegador, ábralo de nuevo y cargue OSCAR. La advertencia debe desaparecer y el certificado debe ser válido para el host seleccionado.

En equipos gestionados, distribuya la confianza mediante el procedimiento corporativo. En macOS, importe el certificado o la CA verificada en Acceso a Llaveros. En Linux, use el almacén del navegador o del sistema indicado por la distribución. La Guía de despliegue es la referencia para crear o sustituir el certificado del servidor.

### 2.4 Confiar en el certificado en Android (11–17 / Pixel y Samsung) y dispositivos móviles

Los navegadores en Android e iOS requieren una cadena de CA Raíz confiable (`CA:TRUE`) o un túnel Zero-Trust público con Let's Encrypt antes de permitir Passkeys. En redes LAN privadas, inicie sesión con contraseña, abra **Usuarios y acceso** (`/users`) o **Ayuda (`?`) → Manual y videoguías** y pulse **Descargar Certificado CA Raíz HTTPS (`.crt`)**:

1. Abra **Ajustes → Seguridad y privacidad → Otros ajustes** (en Android 17 / Pixel) **→ Más ajustes de seguridad y privacidad → Seguridad → Cifrado y credenciales**.
2. Pulse **Instalar un certificado → Certificado de CA → Instalar de todos modos**, desbloquee el dispositivo y seleccione `oscar-ca-certificate.crt` en **Descargas** (en Samsung: **Ajustes → Seguridad y privacidad → Más ajustes de seguridad → Instalar desde el almacenamiento → Certificado de CA**).
3. **Actualización obligatoria de caché de Chrome:** Abra **Ajustes → Aplicaciones → Chrome → Forzar detención**, vuelva a abrir OSCAR en una pestaña nueva y verifique que haya desaparecido el icono de advertencia (`⚠️`) antes de añadir una Passkey.

![Pasos de instalación del certificado CA Raíz en Android 11–17 (Pixel) y Forzar detención de Chrome](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/59-android-17-ca-certificate-import-steps.png)

## 3. Iniciar sesión y comprender el guardado

Abra `https://<host-oscar>/admin/` e introduzca las credenciales creadas durante el despliegue.

![Inicio de sesión de administración](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/06-login.png)

### 3.1 Idioma

Use el selector de idioma (o **Configuración**, identificada por el **icono de engranaje**) de la parte superior de la administración o de OSCAR Viewer. En pantallas estrechas de teléfono (`< 900 px`), la barra superior de OSCAR Viewer muestra un botón compacto con globo y código de idioma (por ejemplo, `ES`) que abre el menú completo, manteniéndolo también disponible en el menú lateral y en **Configuración**. Se admiten inglés, español, francés y griego. La preferencia se comparte entre ambas interfaces y se aplica al cargar o recargar la otra interfaz. Esta pestaña README abre automáticamente el manual localizado, y las 44 videoguías sin conexión `1080p` a `30 fps` incluyen pistas nativas de subtítulos en inglés (`en`), español (`es`), francés (`fr`) y griego (`el`) que cambian automáticamente según el idioma seleccionado por el operador. Tras cada actualización de OSCAR, abra **Ayuda (`?`) → Novedades** para revisar cambios en controles y enlaces directos a la ayuda y videoguías actualizadas.

### 3.2 Consola de Administración Unificada (`/admin/`), Avisos de Precaución, Zona de Peligro y Registro de Auditoría

OSCAR `4.5.0+` reemplaza la antigua interfaz Vaadin `/sensorhub/admin` (que redirige `302 -> /admin/`) por la **Consola de Administración** nativa en Next.js en 11 idiomas (`/admin/`). Cada cambio se guarda de forma atómica en `config.json` con un solo paso (**Guardar y aplicar**):

- **Administración por pestañas:** Gestione **Carriles y CSV**, **Servicio OSCAR**, **Detectores Móviles** (`RS-350` y `Teléfono OSCAR-MIKE`), **Diagrama del Sitio**, **Todos los Módulos**, **Referencia del Sitio** y **Registro de Auditoría** mediante los endpoints protegidos `/sensorhub/oscar/admin/...`.
- **Ocultación de secretos (`hasSecret`):** Las contraseñas de cámaras, WebRelay y servicios remotos nunca se devuelven al navegador; dejar el campo vacío conserva el secreto guardado.
- **Avisos de Precaución, Zona de Peligro y Campos Bloqueados (`4.5.5+`):** Las secciones sensibles y acciones destructivas muestran avisos claros y una **Zona de Peligro** en rojo. Las rutas del sistema de archivos y puertos en módulos críticos de infraestructura están bloqueados en el servidor.
- **Registro de Auditoría de Configuración (`/admin?tab=auditLog`):** Cada cambio administrativo en `/admin`, `/users`, WebRelay, Extensiones, Sandbox, Actualización del Sistema y Administración del Host se guarda de forma acotada y redactada (`<= 10 MiB`, sin contraseñas ni secretos), con filtros, diferencias antes/después, exportación CSV/JSON e inclusión en el **Paquete de Soporte**.

![Zona de Peligro, Avisos de Precaución y Campos Bloqueados en /admin](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/73-admin-danger-zone-and-locked-fields.png)

![Registro de Auditoría de Configuración en /admin?tab=auditLog](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/74-admin-settings-audit-log.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#44): Avisos de Precaución, Zona de Peligro, Campos Bloqueados y Registro de Auditoría</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/44-admin-danger-zone-locked-fields-and-audit-log.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="el" label="Ελληνικά">

    <track kind="captions" src="/video-guides/captions/zh/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="zh" label="中文">
    <track kind="captions" src="/video-guides/captions/hi/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="hi" label="हिन्दी">
    <track kind="captions" src="/video-guides/captions/ar/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ar" label="العربية">
    <track kind="captions" src="/video-guides/captions/bn/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="bn" label="বাংলা">
    <track kind="captions" src="/video-guides/captions/pt/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="pt" label="Português">
    <track kind="captions" src="/video-guides/captions/ru/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ru" label="Русский">
    <track kind="captions" src="/video-guides/captions/ur/44-admin-danger-zone-locked-fields-and-audit-log.vtt" srclang="ur" label="اردو">
  </video>

</details>

### 3.3 Usuarios y acceso (`/users`), Passkeys sin conexión, sesiones persistentes y alta masiva por QR

Abra **Usuarios y acceso** (`/users`, identificado por el **icono de persona y engranaje**) desde el menú lateral de OSCAR Viewer (o pulse su nombre de usuario en la barra superior) para gestionar cuentas sin consola de comandos:

![Usuarios, llaves de acceso y control de acceso en OSCAR](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/36-users-and-passkeys.png)

- **Mantener la sesión iniciada hasta cerrar sesión:** De forma predeterminada, marcar **Mantener la sesión iniciada hasta cerrar sesión** en `/login` conserva la sesión de las estaciones dedicadas tras reinicios del navegador, del servidor y actualizaciones hasta pulsar **Cerrar sesión** o revocación administrativa. Los equipos compartidos pueden seleccionar el ajuste de `30 min` de inactividad / `8 h` máximo en **Directiva de inicio y SSO**.
- **Passkeys sin conexión y contraseñas locales (`Mi cuenta y Passkeys`):** Cada usuario puede registrar Windows Hello, Touch ID, Face ID o una llave YubiKey USB/NFC para iniciar sesión sin internet, o cambiar su contraseña local (`>= 14` caracteres) en instalaciones sin teléfonos.
  - **Independencia del SSO remoto:** Cambiar su contraseña local de OSCAR no modifica las credenciales de Authentik ni del centro Zero-Trust ni interrumpe el túnel de acceso remoto; las Passkeys locales siguen funcionando en la LAN aunque se pierda la conexión WAN.
  - **Requisitos únicos de Passkeys en red LAN:** La contraseña funciona tanto por dominio como por IP local, pero los navegadores exigen para Passkeys **(1)** abrir OSCAR mediante un nombre de host (como `https://oscar.local` o nombres por nodo en el DNS local / archivo `hosts`) y **(2)** confiar en el certificado del servidor o de la CA raíz del sitio en el equipo cliente (véase la sección 2 y `DEPLOYMENT.md`). Como las Passkeys están asociadas al nombre de dominio, registre una adicional una vez si también accede mediante una URL remota Zero-Trust.
- **Alta individual o masiva (`Usuarios y roles`):** Los administradores asignan roles (`Administrador`, `Operador` o `Visor`) y limitan opcionalmente las cuentas a **Vistas operativas** concretas. **Alta masiva (CSV / Pegar)** importa una lista CSV/Excel (`username, role, display_name, views`) y genera el paquete de **Mensajes de inicio y códigos QR de configuración** con texto listo para enviar, fichas imprimibles, códigos QR de un solo uso (`/login/enroll?token=oscar_inv_...`) y códigos alternativos legibles para equipos sin teléfono.
- **Tokens de servicio de federación (`Tokens de federación` -> `Servidores`):** En **Usuarios y acceso -> Tokens de federación**, emita un token revocable `Viewer` u `Operator` (`oscar_fed_...`) en el sitio supervisado. En el visor central/HQ, abra **Servidores** (`/servers?auth=bearer`, **icono de nube**) o pulse **Abrir página de servidores (Modo token de federación)**, indique el nombre de host sobre HTTPS (`443`) y pegue el token en **Token de servicio de federación**.
- **Centro autohospedado de federación y SSO centralizado (`Directiva de inicio y SSO`):** Las organizaciones con varias sedes que requieran acceso remoto HTTPS saliente y una lista central de usuarios pueden desplegar [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub) (`./oscar-hub.sh init --domain hub.example.org` y `./oscar-hub.sh add-site <slug>`). Vincule cada nodo de campo con `oscar.sh remote-access enable` (o `oscar.bat remote-access enable`) e introduzca los ajustes OIDC o de túnel confiable (más la **URL de consola externa SSO** opcional para el acceso directo en `/users`), manteniendo totalmente independientes las Passkeys y contraseñas locales en la LAN.

![Alta masiva de usuarios e invitaciones QR](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/37-bulk-enroll-qr-invites.png)

![Activación en un toque con Passkey o contraseña](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/38-login-enroll-passkey.png)

![Tokens de servicio de federación y acceso directo a Servidores](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/39-federation-tokens-and-servers.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#19, 24.4s): Gestionar usuarios, invitaciones QR masivas, Passkeys sin conexión y tokens de federación</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/19-viewer-users-passkeys-and-access.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/19-viewer-users-passkeys-and-access.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/19-viewer-users-passkeys-and-access.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/19-viewer-users-passkeys-and-access.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/19-viewer-users-passkeys-and-access.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 3.4 Referencia Integrada de Arquitectura y Red del Sitio sin Secretos en 4 Niveles (`/admin?tab=siteReference`)

OSCAR `4.5.0+` genera en vivo una **Referencia de Arquitectura y Red del Sitio** (`HTML` imprimible/PDF o `JSON` estructurado en los 11 idiomas) desde `/admin/?tab=siteReference`, `/health`, **Ayuda (`?`)** y la CLI (`sudo bash oscar.sh site-reference` / `.\oscar.bat site-reference`), eliminando automáticamente toda contraseña, token y credencial `user:pass@` en URLs RTSP:

- **Nivel 1 — Resumen del Sitio:** Identidad, versión, modo de despliegue, diagrama de topología SVG automático, conteo de activos y salud general.
- **Nivel 2 — Vistas Operativas / Puertas y Carriles:** Agrupación de cada vista/puerta con sus RPM, cámaras, WebRelay, OCR y estado vivo.
- **Nivel 3 — Inventario Completo de Red y Sensores:** Todos los RPM, cámaras (URL sanitizada), WebRelay, detectores móviles (`RS-350` / `Teléfono OSCAR-MIKE`), recursos Cargo UFF y detección automática de módulos en `ModuleRegistry`.
- **Nivel 4 — Infraestructura, Almacenamiento, Matriz de Puertos y Guía Rápida:** Hardware del host, almacenamiento `PARQUET_PRIMARY` + PostgreSQL, respaldo USB/UPS, matriz de puertos, cuentas por rol (solo usuarios y roles) y hoja rápida del operador.

![Referencia de Arquitectura y Red del Sitio sin Secretos en 4 Niveles en /admin](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/71-unified-admin-site-reference.png)

## 4. Configurar el módulo de servicio OSCAR

Abra **`/admin/`** y seleccione la pestaña **Servicio OSCAR**.

![Configuración general del servicio OSCAR](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/14-service-general.png)

### 4.1 Pestaña General

| Campo | Significado y orientación |
| --- | --- |
| Clase del módulo | Implementación Java seleccionada. Trátela como gestionada por el sistema. |
| Nombre del módulo | Nombre legible en el árbol de administración. |
| ID del módulo | ID local único. Conserve el generado salvo migración controlada. |
| Descripción | Descripción administrativa opcional. |
| Ruta de configuración de hoja de cálculo | Carga inmediatamente un CSV de carriles. **Descargar** exporta los carriles cargados como `config.csv`; no está disponible si no hay carriles. |
| Ruta del complemento EML | Carga un archivo externo del complemento LLNL EML o un complemento de algoritmo de evaluación de alarmas personalizado (`.jar`, `.tar.gz`, `.tgz` o `.zip`) en el estado privado de OSCAR (`/var/lib/oscar/eml-plugin/`) y lo activa en caliente en los carriles Rapiscan con **Análisis EML** (`EMLEnabled=true`) activado. OSCAR no distribuye EML; empaquete el archivo `EML-VM250-*.tar.gz` autorizado con `tools/package-eml-jar.sh` (o `tools/package-eml-jar.ps1`), cárguelo directamente o suba un JAR de algoritmo personalizado (consulte `docs/EML_INTEGRATION.md`). |
| ID de nodo | Identificador obligatorio y único de este nodo OSCAR. No lo reutilice en otro nodo. |
| ID de base de datos | Base de observaciones usada por OSCAR. En blanco, las estadísticas usan la base federada; los trabajos de purga/exportación específicos solo arrancan con una base elegida explícitamente. |
| Raíz de API WebID | URL base de Sandia Full Spectrum Web ID. Predeterminado: `https://full-spectrum.sandia.gov/api/v1`. Use un servicio local aprobado para despliegues aislados o déjelo vacío para no crear el cliente Web ID. |
| Frecuencia de estadísticas (min) | Intervalo de publicación; predeterminado 60 minutos. |
| Delegar el ciclo de vida de las observaciones a la base de datos | Active esta opción cuando la base de datos por niveles gestione la retención activa y archivada. OSCAR mantiene el estado de conexión y la limpieza de archivos diarios validada por manifiesto. |
| Límite de trabajo de purga de archivos diarios | Máximo de ventanas de compatibilidad de carril/día por ejecución programada de recuperación, incluida la repetición horaria. Predeterminado: 50. |
| Inicio automático | Inicia el servicio cuando se carga el nodo. Normalmente debe estar activo en producción. |

El servicio necesita un Servicio de almacenamiento en buckets iniciado. Si no lo encuentra, inicie y verifique **Servicios > Servicio de almacenamiento en buckets**, y reinicialice o reinicie el servicio OSCAR.

### 4.2 Pestaña Configuración del plano del sitio

Selecciona una imagen PNG/JPG/JPEG y asigna los límites inferior izquierdo y superior derecho. La sección 5 contiene el procedimiento completo.

### 4.3 Pestaña Retención de vídeo

| Campo | Predeterminado | Comportamiento |
| --- | ---: | --- |
| Antigüedad antes de conservar cinco fotogramas (días) | 0 | Edad mínima para que el vídeo fuente de una ocupación pueda convertirse en exactamente cinco JPEG conservados. Cero hace que los clips terminados sean elegibles inmediatamente para la conversión asíncrona. |
| Periodo de consulta de vídeo (minutos) | 5 | Intervalo entre búsquedas de vídeos recién elegibles; también es la anchura máxima de tiempo de evento de cada consulta a la base de datos. |
| Recuperación máxima de retención (horas) | 6 | Intervalo máximo de tiempo histórico de eventos procesado por ciclo. El trabajo restante continúa desde un cursor duradero. |
| Tolerancia de llegadas tardías (horas) | 24 | Retraso antes de que el cursor contiguo de llegadas tardías dé por definitivo un instante del evento. Las confirmaciones dentro de esta tolerancia no pueden omitirse. |
| Periodo de barrido de llegadas tardías (minutos) | 360 | Demora mínima entre comprobaciones de un nuevo límite seguro retrasado. Un barrido congelado interrumpido continúa en el siguiente ciclo de cinco minutos. |
| Recuperación de llegadas tardías por ciclo (horas) | 2 | Porción máxima de un barrido retrasado activo que se procesa en un ciclo; el trabajo se divide en ventanas de base de datos de cinco minutos. |
| Reconciliación histórica por ciclo (horas) | 24 | Porción máxima de un barrido histórico completo y congelado que se procesa en un ciclo. El progreso activo y el límite final congelado sobreviven al reinicio. |
| Periodo de reconciliación histórica (horas) | 24 | Demora tras completar un barrido histórico antes de reiniciarlo desde la ocupación elegible más antigua. Recupera confirmaciones posteriores a la tolerancia. |
| Periodo de actualización de flujos de ocupación (minutos) | 15 | Frecuencia con la que los nombres de salida de ocupación se resuelven a ID de flujos de datos almacenados en caché y usados directamente por las consultas. |
| Límite de trabajo de mantenimiento multimedia | 200 | Máximo de entradas de reconciliación del catálogo, reintento y ciclo de vida del origen inspeccionadas por ciclo. |
| Límite de reclamación de metadatos multimedia | 200 | Máximo de intervalos horarios UTC de observaciones procesadas que se reclaman por ciclo, incluidas horas ausentes. La reclamación nunca rebasa el cursor retrasado duradero ni el límite horario actual. Cada hora usa doce accesos fijos de cinco minutos; no es un recuento de ocupaciones. |
| Activar retención de fotogramas | activado | Activado: convierte clips antiguos en el conjunto exacto de cinco JPEG. Desactivado: usa el comportamiento de eliminación heredado. |
| Número de fotogramas retenidos | 5 | El esquema v1 exige exactamente cinco cuando la retención está activada. |
| Calidad JPEG retenida | 85 | Calidad de codificación JPEG sRGB de línea base de 1 a 100. |
| Gracia de reversión del origen (horas) | 24 | Tiempo mínimo que se conserva el clip original después de confirmar los cinco JPEG y su manifiesto. |

Estas opciones afectan al vídeo histórico de ocupación, no al flujo en directo. El escáner usa un
cursor de avance duradero y no vuelve a recorrer todo el historial en cada intervalo. Los trabajos
fallidos y la limpieza del origen tras la gracia usan índices duraderos y acotados independientes.
El cursor retrasado y la reconciliación histórica completa, congelada y repetida hacen visibles las
ocupaciones tardías o que habían quedado sin catálogo, sin un recorrido ilimitado al reiniciar ni un
límite móvil que pueda adelantarse a la reparación. Tras corregir el reloj hacia atrás, los barridos
congelados activos se detienen en el límite de elegibilidad actual sin perder su final duradero. Un
flujo sin un intervalo de tiempo de resultados utilizable se consulta directamente; el descubrimiento
inicial vuelve de forma segura al inicio de época solo si ese flujo contiene una ocupación elegible,
en vez de confiar en el intervalo más reciente de otro flujo. Un flujo vacío sin intervalo no fuerza
esa vuelta. Con los valores predeterminados, un clip terminado es elegible inmediatamente y el
trabajador de retención programado lo convierte de forma asíncrona. El MP4 fuente se conserva al
menos 24 horas después de publicarse correctamente, por lo que la eliminación normal del origen no
puede ocurrir antes de ese plazo relativo a la publicación. Los cinco JPEG siguen siendo la
representación probatoria conservada. Defina valores compatibles con la política de conservación de
evidencias del sitio antes de activar la limpieza.

Los entornos desechables de regresión pueden reducir deliberadamente el periodo de consulta a 1
minuto para acelerar pruebas deterministas. Es un valor exclusivo de prueba; el periodo de consulta
predeterminado en producción sigue siendo de 5 minutos.

### 4.4 Pestaña Retención por presión de almacenamiento

| Campo | Predeterminado | Comportamiento |
| --- | ---: | --- |
| Uso para poda temprana de fotogramas secundarios (%) | 75 | Al alcanzar este umbral (antes de iniciar la eliminación completa de medios al 85%), OSCAR poda los fotogramas secundarios (`frame-01`, `frame-02`, `frame-04`, `frame-05`) conservando el fotograma central principal (`frame-03.jpg`) y los recortes OCR (`0` desactiva la poda temprana). |
| Uso de activación (%) | 85 | La limpieza comienza al alcanzar este uso. Debe ser mayor que el objetivo y no superar 100. |
| Uso objetivo (%) | 80 | La limpieza continúa hasta alcanzarlo o agotar archivos elegibles. |
| Periodo de comprobación (minutos) | 1 | Frecuencia de comprobación; debe ser mayor que cero. |
| Edad mínima del objeto (minutos) | 10 | Protege archivos más nuevos; no puede ser negativa. |
| Máximo de conjuntos multimedia por ciclo | 200 | Limita las entradas del índice directo inspeccionadas en un ciclo. La cola duradera reanuda el trabajo restante tras un reinicio o en el ciclo siguiente. |
| Ruta de almacenamiento | `files` | Sistema de archivos cuyo uso controla la limpieza. Debe apuntar al volumen real de archivos OSCAR. |

La limpieza por presión elimina únicamente objetos elegibles del bucket `videos` en orden de publicación sin recorrer todo el árbol de carpetas. De forma complementaria, el archivo frío Parquet protege el espacio en disco automáticamente cuando el uso alcanza `85%` (objetivo `80%`). Recupera con seguridad la telemetría bruta de más de `365 días` (o `30 días` con uso crítico `>= 92%`), protegiendo siempre el **100% de eventos, adjudicaciones, retenciones legales, CSV diarios y registros de estado reciente**. Las copias automáticas `config.json.bak.*` rotan hasta un límite de `25` archivos conservando las copias nombradas manualmente. Mantenga además supervisión del sistema operativo: este control de emergencia no sustituye una política de copias de seguridad.

OSCAR registra las observaciones procesadas y los medios eliminados por presión mediante índices internos compactos y verificados con suma de comprobación en `videos/retained-media/v1`, evitando que la reconciliación histórica vuelva a crear medios eliminados. Respalde y restaure siempre todo el directorio `videos/retained-media/v1` junto con la base de datos como una sola unidad y nunca ejecute una versión anterior de OSCAR sobre un almacenamiento 4.4.5.

### 4.5 Pestaña Configuración de diagnóstico de subsistemas

En **Servicios > Módulo de servicio OSCAR > Diagnóstico de subsistemas** (`subsystemDiagnosticsConfig`), los administradores configuran la salud predictiva (`enabled = true`), la memoria activa (`hotRingDays = 90`, acotada a `7..365`), el intervalo de evaluación (`evaluationIntervalMinutes = 15`), el volcado a disco (`flushIntervalMinutes = 5`) y los carriles de referencia (`peerNormalizationMinLanes = 4`). El relleno histórico Parquet se controla con `backfillEnabled = true`, `backfillMaxMonths = 120`, `backfillInitialDelaySeconds = 45` y `backfillInterBatchPauseMs = 750`.

Para ajustar umbrales visualmente sin editar JSON, utilice el **Editor visual de umbrales de las 20 reglas** en **OSCAR Viewer -> Extensiones de ejecución -> Mantenimiento predictivo** (`/extensions?tab=diagnostics`). Los administradores también pueden introducir identificadores separados por comas en **IDs de reglas de evaluación desactivadas** (`disabledRuleIds`) o un JSON en **Anulación de parámetros de reglas (JSON)** (`ruleParameterOverridesJson`), donde todo valor fuera de rango se limita automáticamente. Consulte la sección 8.7 para las 20 reglas integradas y la [Guía para desarrolladores de salud predictiva de subsistemas](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md) para los rangos exactos y las interfaces `ServiceLoader`.

### Códigos de disposición personalizados

En la configuración del módulo de servicio OSCAR, añada entradas a **Custom Disposition Codes** (`customAdjudicationCodes`). Cada entrada requiere un entero `code` único mayor que 11 (excepto `9998`, reservado para adjudicaciones automáticas **Alarma gamma de ocupación prolongada**, y `9999`, reservado para adjudicaciones automáticas **Sin amenaza EML**) y una descripción `label` no vacía. Los códigos 0–11 están integrados y no se pueden reemplazar. Ejemplo:

```json
"customAdjudicationCodes": [{"code": 12, "label": "Revisión local completada"}]
```

Aplique la configuración del servicio antes de enviar `adjudicationCode: 12`. Los carriles consultan la configuración actual en cada envío y rechazan códigos no configurados. Eliminar un código impide nuevos envíos con ese código y conserva las adjudicaciones existentes. El servicio publica estas opciones después de completar el registro del sistema y de la base de datos, también tras cambios de configuración. El Viewer lee el flujo `adjudicationCodes` y ofrece las opciones junto a los códigos integrados en detalle, vista previa del panel y adjudicación masiva. El Viewer se suscribe a la salida de disposición mediante el cliente MQTT compartido y lee la última observación una vez para el estado inicial. Las adiciones, ediciones y eliminaciones publicadas actualizan las listas abiertas inmediatamente, sin consultas periódicas ni recargar la página. Las suscripciones se desconectan al retirar el componente o cambiar los nodos de destino. Al abrir la lista se reintentan las suscripciones fallidas o los flujos ausentes. Las selecciones masivas entre nodos solo ofrecen códigos personalizados cuyo número y descripción coinciden en todos los nodos de destino.

<details class="oscar-video-guide">
  <summary>Videoguía (#04, 12.3s): Configurar retención del Servicio OSCAR y códigos personalizados</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/04-admin-oscar-service-and-custom-codes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/04-admin-oscar-service-and-custom-codes.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/04-admin-oscar-service-and-custom-codes.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/04-admin-oscar-service-and-custom-codes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/04-admin-oscar-service-and-custom-codes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Videoguía (#07, 11.8s): Cargar complemento externo EML VM-250 y activar EML por carril</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 5. Crear y cargar un plano georreferenciado

El plano es una imagen rectangular orientada al norte que se interpola linealmente entre dos esquinas geográficas. OSCAR muestra OSM de forma predeterminada cuando está disponible y no hay plano. Con un plano válido, Viewer ajusta la extensión a sus límites, lo dibuja como capa ráster superior y conserva los marcadores de carril por encima.

### 5.1 Abrir el formulario

1. Abra **Servicios > Módulo de servicio OSCAR > Configuración del plano del sitio**.
2. Si la configuración opcional no existe, seleccione **Añadir**.

![Configuración vacía del plano](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/07-site-diagram-empty.png)

El formulario contiene la carga y dos pares de coordenadas.

![Campos del plano](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/08-site-diagram-fields.png)

### 5.2 Preparar la imagen

1. Abra una fuente cartográfica o un plano aprobado. Si usa Google Maps, respete sus condiciones y la política de la organización.
2. Use una vista orientada al norte, sin inclinación ni rotación; OSCAR usa un rectángulo alineado con los ejes.
3. Encuadre el rectángulo más pequeño que incluya el área operativa y los carriles. Un recorte ajustado mejora el zoom inicial.
4. Capture solo el rectángulo y guárdelo como `.png`, `.jpg` o `.jpeg`.

![Mapa fuente encuadrado](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/09-source-map.png)

![Plano recortado](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/10-cropped-site-diagram.png)

Evite menús, cursor, controles del navegador y márgenes grandes. Las etiquetas o chinchetas que ya estén en la captura son píxeles de la imagen, no marcadores OSCAR.

### 5.3 Obtener los límites

Registre las coordenadas de las esquinas exactas de la imagen:

- **Límite inferior izquierdo**: esquina suroeste (`latitud`, `longitud`).
- **Límite superior derecho**: esquina noreste (`latitud`, `longitud`).

En Google Maps, haga clic derecho para mostrar y copiar la coordenada decimal. Repita en las dos esquinas opuestas del recorte.

![Copiar una coordenada de esquina](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/11-corner-coordinate.png)

Compruebe que:

- la latitud superior derecha sea mayor que la inferior izquierda;
- la longitud superior derecha sea mayor (más oriental); en el ejemplo de EE. UU. es la cifra menos negativa;
- ninguna pareja sea `0, 0`; y
- el rectángulo no sea tan grande que la instalación ocupe una parte mínima.

### 5.4 Cargar y persistir

1. Elija la imagen con **Elegir archivo**.
2. Introduzca los cuatro límites antes de pulsar **Cargar**.

![Límites introducidos](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/12-site-bounds-entered.png)

3. Pulse **Cargar** y espere el mensaje verde.

![Carga correcta del plano](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/13-site-upload-success.png)

4. Pulse **Guardar y aplicar**.
5. Abra o recargue Viewer y compruebe que el plano se alinee y ocupe la extensión inicial.

Otra carga válida sustituye la referencia activa, pero no cambia las coordenadas de los carriles. Si los límites son inválidos, corrija el orden y rango antes de reintentar.

<details class="oscar-video-guide">
  <summary>Videoguía (#06, 14.9s): Configurar un sistema de carril y plano georreferenciado del sitio</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 6. Importar o exportar carriles con `config.csv`

La importación masiva es preferible para muchos carriles. En un sitio existente, use primero **Descargar** para obtener una plantilla exacta. Trate el archivo como sensible: los usuarios y contraseñas de cámara se exportan en texto claro.

### 6.1 Cargar el CSV

1. Abra **Servicios > Módulo de servicio OSCAR > General**.
2. En **Ruta de configuración de hoja de cálculo**, seleccione un `.csv`.

![Seleccionar CSV](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/15-csv-selected.png)

3. Pulse **Cargar** y espere la confirmación.

![CSV cargado](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/16-csv-upload-success.png)

4. Abra **Sensores** e inspeccione cada carril y sus submódulos RPM/cámara. La carga es asíncrona; espere a que aparezcan todas las filas.
5. Corrija valores por carril, aplique cambios, use **Guardar** globalmente, confirme **Sí** y espere **Configuración de SensorHub guardada**. Abrir el diálogo sin seleccionar **Sí** no guarda. Hasta que el guardado global termine correctamente, los carriles importados existen solo en memoria y pueden desaparecer al reiniciar.
6. Durante la ventana de verificación planificada, reinicie OSCAR con el comando admitido de despliegue, inicie sesión de nuevo y confirme que todos los carriles previstos y sus hijos RPM/cámara reaparecen en **Sensores**. No dé por terminada la importación hasta superar esta comprobación tras el reinicio.

![Carriles importados](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/17-sensors-overview.png)

Se omite una fila cuyo `UniqueID` ya pertenezca a un Sistema de carril cargado; no se sobrescriben carriles existentes. `UniqueID` también debe ser único dentro del propio archivo. El CSV se analiza antes de cargar módulos, pero la inicialización de hijos es asíncrona: un dispositivo que falle puede afectar a ese carril sin revertir otros ya aceptados.

<details class="oscar-video-guide">
  <summary>Videoguía (#05, 10.6s): Sincronizar hoja de cálculo multicarril (config.csv)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/05-admin-lane-spreadsheet-sync.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/05-admin-lane-spreadsheet-sync.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/05-admin-lane-spreadsheet-sync.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/05-admin-lane-spreadsheet-sync.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/05-admin-lane-spreadsheet-sync.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 6.2 Esquema exacto

El esquema actual tiene 14 encabezados principales obligatorios, sensibles a mayúsculas y en este orden exacto. `OperationalViews` es la sexta columna:

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth
```

La importación sigue aceptando el esquema heredado de 13 encabezados sin `OperationalViews`; esos carriles no se asignan a ninguna vista operativa. Las exportaciones nuevas siempre usan 14 encabezados. Con el encabezado actual, cada fila debe incluir la celda `OperationalViews`, aunque puede estar vacía.

Después, incluya al menos un grupo de seis columnas de cámara. Use un grupo `CameraType0` vacío cuando el carril no tenga cámara; los índices adicionales deben ser consecutivos:

```csv
CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0
CameraType1,CameraHost1,CameraPath1,Codec1,Username1,Password1
```

Cada grupo de cámara admite además una 7.ª columna opcional, `LowBitrateStreamPath0` (o su alias `SubstreamPath0`, incrementando el índice por cámara), para habilitar HLS con tasa de bits adaptable (ABR) de doble flujo. Las exportaciones CSV solo incluyen esta columna cuando al menos una cámara define un subflujo.

El analizador CSV no fija un máximo de grupos secuenciales, pero el servidor debe dimensionarse para el total de flujos del sitio. La galería de medios retenidos de cinco fotogramas limita cada evento a `8` cámaras, `120` megapíxeles y `64 MiB` en los cinco fotogramas por cámara (hasta `8` cámaras por carril en `1080p`, `4` en `5 MP` `3072×1728` o `2` en `4K` `3840×2160`). Cada fila debe tener el mismo número de celdas que el encabezado. El analizador usa una separación simple por comas: no incluya comas ni saltos de línea dentro de valores, aunque estén entre comillas. Use celdas vacías sin comillas.

### 6.3 Columnas de carril y RPM

| Columna | Obligatoria | Valor y efecto |
| --- | --- | --- |
| `Name` | sí | Nombre visible; no puede superar 12 caracteres. |
| `UniqueID` | sí | Identificador estable y no reutilizable. Un sufijo simple se convierte en URN de carril. |
| `AutoStart` | sí | `true` o `false`; solo `true` sin distinguir mayúsculas se interpreta como verdadero. |
| `Latitude` / `Longitude` | juntas | Grados WGS 84. Deje ambas vacías para omitir ubicación fija. |
| `OperationalViews` | no | Claves de vistas de estación separadas por punto y coma, por ejemplo `north-gate;secondary`. Cada clave debe tener entre 1 y 63 letras ASCII minúsculas (`a`–`z`), números o guiones, sin guion inicial ni final. Déjela vacía para no asignar el carril a vistas delimitadas. |
| `RPMConfigType` | no | Vacío, `Aspect`, `Rapiscan` o `RS350` (sin distinguir mayúsculas). |
| `RPMHost` | con RPM | IP o DNS del RPM. |
| `RPMPort` | con RPM | Puerto TCP entero. |
| `AspectAddressStart` / `AspectAddressEnd` | solo Aspect | Rango Modbus inclusivo; ambos enteros. Valores predeterminados del formulario: 1 a 32. |
| `EMLEnabled` | solo Rapiscan | `true` solo para carril VM250/EML; de lo contrario `false`. |
| `EMLCollimated` | solo Rapiscan | Estado de colimación `true` o `false`. |
| `LaneWidth` | solo Rapiscan | Ancho en metros. Proporcione un número aun con EML desactivado; predeterminado 4.82. |

### 6.4 Columnas de cámara

| Columna | Valor y efecto |
| --- | --- |
| `CameraTypeN` | Vacío, `Sony`, `Axis` o `Custom` (sin distinguir mayúsculas). |
| `CameraHostN` | IP/DNS no vacío. Añada `:puerto` si no es el RTSP estándar. No incluya `rtsp://`. |
| `CameraPathN` | Solo Custom. Debe comenzar por `/`, por ejemplo `/stream1`. Sony y Axis generan la ruta. |
| `CodecN` | Solo Axis. `H264`/`H.264` selecciona H.264; `MJPEG`/`JPEG`, Motion JPEG. |
| `UsernameN` / `PasswordN` | Credenciales cuando sean necesarias. Proteja el archivo y elimine copias inseguras. |
| `LowBitrateStreamPathN` (opcional; alias `SubstreamPathN`) | 7.ª columna opcional para la ruta RTSP del subflujo H.264 nativo de bajo ancho de banda (por ejemplo, `/cam_01_low` o `/Streaming/Channels/102`) o una URL `rtsp://` completa. Habilita HLS ABR bajo demanda sin conexiones inactivas ni transcodificación por software en el servidor; déjela vacía u omítala en cámaras de un solo flujo. |

El esquema no incluye **Longitud del búfer de vídeo**; la importación usa `0`. Ajuste el valor después en el hijo de cámara si se necesita.

### 6.5 Ejemplos mínimos

Un carril Rapiscan con una cámara Axis:

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth,CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0
Lane01,lane01,true,35.8858,-84.2121,north-gate,Rapiscan,192.0.2.10,1601,,,false,false,4.82,Axis,192.0.2.20,,H264,operator,replace-me
```

Un carril Aspect con dos cámaras:

```csv
Name,UniqueID,AutoStart,Latitude,Longitude,OperationalViews,RPMConfigType,RPMHost,RPMPort,AspectAddressStart,AspectAddressEnd,EMLEnabled,EMLCollimated,LaneWidth,CameraType0,CameraHost0,CameraPath0,Codec0,Username0,Password0,CameraType1,CameraHost1,CameraPath1,Codec1,Username1,Password1
Lane02,lane02,true,35.8859,-84.2119,north-gate;secondary,Aspect,192.0.2.11,502,1,32,,,,Sony,192.0.2.21,,,operator,replace-me,Custom,192.0.2.22:8554,/stream1,,operator,replace-me
```

Sustituya todas las direcciones y credenciales. Evite que la hoja de cálculo reformatee IDs, booleanos o coordenadas.

### 6.6 Proxy de borde Rapiscan RPM opcional en paralelo con CAS (`oscar-rpm-proxy`)

Los portales que operan OSCAR junto a una Estación Central de Alarmas (CAS) existente pueden distribuir en tiempo real de `1` a `50` flujos TCP de RPM Rapiscan (`< 1 ms` de latencia) mediante el contenedor aislado `oscar-rpm-proxy` (`sudo bash oscar.sh rpm-proxy` en Ubuntu Server 24.04 / 26.04 LTS o `.\oscar.bat rpm-proxy` en Windows 11 + WSL 2). Los reinicios o actualizaciones de OSCAR nunca interrumpen la CAS. El proxy admite **modo de puertos asignados** (`11601..11650`) y **modo transparente de IP virtual `:1600` en Ubuntu**, repetición automática `SG1..SG3` / `SN1..SN2`, entramado por línea y detección de desconexión en `<= 4 s`:

- **Ubuntu Server 24.04:** `sudo bash oscar.sh rpm-proxy configure --from-csv config.csv --emit-oscar-csv oscar-proxied-lanes.csv && sudo bash oscar.sh rpm-proxy start`
- **Windows 11 + WSL 2:** `.\oscar.bat rpm-proxy configure --from-csv config.csv --emit-oscar-csv oscar-proxied-lanes.csv` seguido de `.\oscar.bat rpm-proxy start`

Importe el archivo generado `oscar-proxied-lanes.csv` en OSCAR (**`/admin/` → Carriles y CSV → Importar CSV → Confirmar e importar**) para que OSCAR se conecte a los puertos locales de `oscar-rpm-proxy` sin afectar a la CAS existente.

## 7. Crear manualmente un Sistema de carril

La creación manual es útil para un solo carril, hardware inusual o diagnóstico. Para sitios grandes, importe CSV y revise después cada carril.

### 7.1 Añadir, configurar o retirar un carril en `/admin/`

En la **Consola de Administración** (`/admin/`), abra **Carriles y CSV** y pulse **Añadir carril** (o **Todos los Módulos** → **Añadir Módulo**):

- **Añadir carril / Añadir Módulo** crea el módulo y guarda `config.json` atómicamente en un solo paso.
- **Iniciar / Detener / Reiniciar** controla el estado de ejecución en vivo desde los botones de la fila.
- **Editar** abre el formulario localizado con ocultación de secretos, avisos de precaución, **Zona de Peligro** y documentación integrada.
- **Retirar / Eliminar carril (`4.5.5+`):** Eliminar un carril detiene la ingesta y lo oculta inmediatamente del **Mapa** (`/map`), **Panel** (`/`) y **Estado de Salud** (`/health`), manteniendo intacto el 100 % de sus eventos, alarmas, espectros N42 e informes históricos en **Registro de Eventos** e **Informes** (salvo que **Eliminar datos al eliminar el carril** esté activado explícitamente).

![Menú contextual del sensor](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/20-lane-context-menu.png)

Seleccione **Sistema de carril**.

![Selector de tipo de módulo](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/21-module-picker.png)

El selector muestra todos los tipos compatibles instalados. La compilación ilustrada contiene:

| Tipo | Uso |
| --- | --- |
| Sistema de carril | Padre de un RPM y una o más cámaras; opción normal para carriles OSCAR. |
| Sistema de detector móvil | Detector portátil mochila RS-350 o teléfono OSCAR-MIKE con trazas GPS en mapa, marcadores de alarma y espectroscopia (oculta opciones de cámaras, OCR, ocupación prolongada y WebRelay de pórticos fijos). |
| Controlador Aspect | Controlador RPM directo, normalmente generado dentro de un carril. |
| Controlador Rapiscan | Controlador RPM directo, normalmente generado dentro de un carril. |
| Controlador RS-350 | Controlador directo; el carril crea además el proceso de ocupación. |
| Controlador de vídeo FFmpeg | Cámara compatible con FFmpeg, normalmente generada dentro de un carril. |
| Cámara RTSP/RTP | Integración genérica, distinta de las plantillas de fabricante del carril. |
| Controlador de teléfono OSCAR-MIKE | Controlador HTTPS para unidades Android OSCAR-MIKE (creado normalmente dentro de un Sistema de detector móvil). |
| Sensor virtual SWE | Sensor genérico a partir de datos SWE/OSH existentes. |
| Sistema de sensores | Padre genérico sin el comportamiento de carril OSCAR. |

La lista varía con los paquetes instalados. Para un carril normal, seleccione **Sistema de carril** y configure sus hijos iniciales.

### 7.2 Pestaña General

![Campos generales del carril](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/22-lane-general.png)

| Campo | Orientación |
| --- | --- |
| Clase del módulo | Implementación gestionada por el sistema. |
| Nombre del módulo | Obligatorio, máximo 12 caracteres; use una convención estable como `Lane01`. |
| ID del módulo | ID local generado; no copie el de otro módulo. |
| Descripción | Descripción opcional. |
| URL de SensorML | URL opcional de una descripción SensorML base. Déjela vacía si el sitio no mantiene una. |
| ID único | ID estable obligatorio. `lane01` se convierte en `urn:osh:system:lane:lane01`; también se admite una URN completa. Evite espacios y reutilización. |
| Última actualización | Hora de actualización de SensorML; normalmente vacía/gestionada por el sistema. |
| Inicio automático | Inicia el carril al cargar la configuración. Actívelo tras verificar. |
| Claves de vista operativa | Lista opcional de claves de estación autorizadas para mostrar este carril. Añada cada clave por separado; use entre 1 y 63 letras ASCII minúsculas (`a`–`z`), números o guiones, sin guion inicial ni final. Déjela vacía si el carril no debe pertenecer a una vista delimitada. |
| Umbral de ocupación prolongada (min) | Duración en minutos (`1`–`1440`, predeterminado `1`) antes de que una ocupación activa publique `Fault - Extended Occupancy` e incremente el contador de fallas `Ext-Occ`. Cuando una ocupación prolongada termina con una alarma solo gamma (sin alarma de neutrones), OSCAR la suprime del panel activo y la adjudica automáticamente como **Código 9998: Alarma gamma de ocupación prolongada**. |
| OCR de vehículos | Reconocimiento opcional por carril de contenedores y matrículas (desactivado por defecto, sin consumo de recursos cuando está apagado). Consulte la sección 7.5 para ajustar sus parámetros. |
| Luces y sonido del RPM (`WebRelay-Quad`) | Ajuste opcional por carril para ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`, desactivado por defecto): modos `AUTO`, `PASS_THROUGH` y `MUTED`, supresión configurable de `Code 9998`, conexión y tiempos de relé primario/auxiliar, botones manuales **Luces y sonido** (**icono de megáfono**) en Admin Console (`/admin/`) y Viewer, y conservación en `config.csv`. |
| Eliminar datos al eliminar el carril | Desactivado de forma predeterminada para que al retirar un carril se conserven todos los registros históricos (Registro de Eventos, alarmas, espectros N42 e informes). Actívelo solo si desea eliminar deliberadamente el historial al borrar el carril. |
| Información de fuente de datos | Metadatos heredados opcionales; úselos solo si el modelo SensorML del sitio los exige. |

![Control de luces y sonido físico del RPM por carril (WebRelay-Quad)](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/53-lane-webrelay-lights-and-sound.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#29): Configurar y controlar luces y sonido físico del RPM por carril (WebRelay-Quad)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/29-lane-webrelay-lights-and-sound.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/29-lane-webrelay-lights-and-sound.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/29-lane-webrelay-lights-and-sound.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/29-lane-webrelay-lights-and-sound.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/29-lane-webrelay-lights-and-sound.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 7.3 Pestaña Ubicación fija

Introduzca latitud, longitud y altitud opcional (altura sobre el elipsoide WGS 84, en metros).

Si existe un plano válido, se muestra en el formulario. Haga clic en la ubicación precisa y OSCAR calcula latitud y longitud a partir de los límites. Revise los valores antes de guardar. También puede escribir las coordenadas.

![Seleccionar ubicación en el plano](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/23-lane-location.png)

### 7.4 Pestaña Orientación fija

Usa el marco local Norte-Este-Abajo:

- **Rumbo** (guiñada): rotación sobre Z, en grados;
- **Cabeceo**: rotación sobre Y; y
- **Alabeo**: rotación sobre X.

Déjela sin definir salvo que el sitio la utilice. No sustituye la ubicación ni georreferencia el plano.

### 7.5 Pestaña Opciones del carril

Pulse **Añadir** en **Configuración RPM inicial** y el botón más/**Añadir** en **Configuración inicial de cámara**.

![Opciones iniciales vacías](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/24-lane-options-empty.png)

Las opciones iniciales generan módulos hijos al inicializar el carril. No son una segunda copia en vivo de todos los ajustes. Después, inspeccione y mantenga los hijos RPM/cámara en el árbol Sensores.

#### Tipos de RPM

Todos requieren **Host remoto** y **Puerto remoto**. Opciones adicionales:

| Tipo | Campos adicionales |
| --- | --- |
| Aspect | **Buscar dispositivo en rango — Desde/Hasta**. Rango Modbus inclusivo obligatorio; predeterminado 1–32. |
| Rapiscan | **Activar análisis EML** solo para VM250/EML; **Está colimado**; **Ancho del carril (m)**, predeterminado 4.82. Cuando el RPM publica sus mensajes diarios de configuración (`SG1`–`SG3` y `SN1`–`SN2`) en el flujo de archivo diario, el controlador actualiza automáticamente sus parámetros gamma y neutrón en memoria y agrupa los cambios en una actualización asíncrona de `config.json` sin afectar la latencia ni el rendimiento. |
| RS350 | Sin campos iniciales adicionales. Al arrancar se crean el controlador y el proceso de ocupación. |

No adivine puertos ni rango Aspect. Un fallo de RPM no debe detener carriles independientes, pero este carril no tendrá ocupaciones normales hasta corregirlo.

#### Tipos de cámara

Todos muestran **Host remoto**, **Usuario**, **Contraseña**, **Longitud del búfer de vídeo** (predeterminado `0`) y **Ruta de subflujo de bajo ancho de banda (opcional)**. Deje el búfer en cero salvo pruebas justificadas: aumentarlo puede consumir memoria y añadir latencia. Rellene **Ruta de subflujo de bajo ancho de banda (opcional)** con una ruta RTSP relativa (por ejemplo, `/cam_01_low` o `/Streaming/Channels/102`) o una URL `rtsp://` completa para habilitar HLS ABR de doble flujo bajo demanda en enlaces celulares o WAN, sin conexiones inactivas, sin transcodificación por software y con retorno automático al flujo principal si no está disponible.

| Tipo | Comportamiento de flujo |
| --- | --- |
| Sony | Genera `rtsp://[credenciales@]<host>:554/media/video1`. Introduzca el host sin esquema ni puerto duplicado. |
| Axis | **H264** (predeterminado, 640×480 con intervalo de fotograma clave 15) o **MJPEG** (640×480 JPEG). |
| Personalizada | Introduzca una **Ruta de flujo** que empiece por `/`. Genera `rtsp://[credenciales@]<host><ruta>`; incluya el puerto personalizado en el host. Una ruta vacía cae en la ruta Axis H.264 y no debe usarse como configuración intencional. |

Los hijos FFmpeg generados usan TCP, solicitan 24 fps, activan HLS, desactivan fotogramas individuales, usan tiempo de conexión de 5 segundos y reintentos. La capacidad real depende de la cámara y la red.

![RPM y cámaras configurados](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/25-lane-options-filled.png)

**OCR vehicular opcional por carril:** Abra la pestaña **OCR vehicular** solo en los carriles que requieran reconocimiento asíncrono de contenedores o matrículas (**Activar OCR de vehículos** viene desactivado por defecto, sin consumo de recursos en carriles inactivos). Configure **Solo alarmas** (recomendado `true`; si se desmarca, los clips sin alarma se analizan de forma transitoria y se eliminan de inmediato), **Fotogramas por clip** (`6`), **Confianza mínima de contenedor** (`0.5`) y **Confianza mínima de matrícula** (`0.6`). Los resultados OCR se archivan en `PARQUET_PRIMARY` y los recortes JPEG organizados por fecha se conservan junto a `frame-03.jpg` (`365` días por defecto, protegiendo eventos retenidos y adjudicados).

![Configuración opcional de OCR vehicular por carril](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/33-lane-vehicle-ocr.png)

### 7.6 Finalizar y verificar

1. Revise todas las pestañas.
2. Añada el módulo o aplique cambios si ya existe.
3. Espere la inicialización del carril y sus hijos.
4. Expanda el carril: confirme un RPM, todas las cámaras y, para RS350, el proceso de ocupación.
5. Corrija hijos si es necesario y confirme estado **Iniciado**.
6. Pulse **Guardar** global.

Consulte la documentación de [Rapiscan](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-rapiscan), [Aspect](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-aspect), [RS-350](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-rs350) y [FFmpeg](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-driver-ffmpeg).

<details class="oscar-video-guide">
  <summary>Videoguía (#17, 32.4s): Configurar OCR de vehículos, comparar múltiples pasadas y adjudicar</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 7.7 Crear un Sistema de detector móvil (mochila `RS-350` y teléfono `OSCAR-MIKE`)

Para supervisar una **mochila RS-350** o un teléfono Android **OSCAR-MIKE** sin pórticos fijos de vehículos, haga clic derecho en **Sensores -> Añadir nuevo módulo** y seleccione **Sistema de detector móvil**:

1. Introduzca **Nombre del módulo** (`12` caracteres o menos, p. ej., `Walker01`), **ID único** (p. ej., `backpack-01`, asociado a `urn:osh:system:lane:backpack-01`) y **Claves de vista operativa** opcionales.
2. En **Conexión del detector**, elija **RS-350 Backpack** (flujo XML ANSI N42.42, p. ej., `198.51.100.40` puerto `10110`) o **Teléfono OSCAR-MIKE** (emparejado por QR `oscar_mob_*`; los RIID portátiles autónomos como Kromek D5 cargan archivos `.n42`/`.xml` en Inspección Secundaria), pulse **Guardar y aplicar**, inicie el módulo y seleccione **Guardar** global.
3. El **Sistema de detector móvil** activa automáticamente el seguimiento GPS manteniendo separados los pórticos fijos RS-350 y ocultando cámaras, OCR de vehículos, Ocupación prolongada (`Code 9998`) y WebRelay. Todos los flujos de ubicación, alarmas y radiometría se archivan automáticamente en `PARQUET_PRIMARY`.
4. En OSCAR Viewer, **Mapa** (`/map`) dibuja trazas GPS de `1 Hz` y ventanas emergentes de alarmas, **Estado de salud** (`/health`) mantiene el estado `En línea` en interiores sin GPS (`Interior / GPS no disponible`), y **Vista de carril** (`/lane-view`) muestra espectros en tiempo real de **1.024 canales** para RS-350 (`WebID`) y espectros N42 enviados desde teléfono junto con la adjudicación de alarmas.

![Seguimiento GPS en mapa, puntos de alarma y espectroscopia del Sistema de detector móvil](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/57-mobile-detector-map-and-lane-view.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#33): Configurar y rastrear detectores de radiación móviles (mochila RS-350 y teléfono OSCAR-MIKE)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/33-mobile-radiation-detectors.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/33-mobile-radiation-detectors.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/33-mobile-radiation-detectors.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/33-mobile-radiation-detectors.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/33-mobile-radiation-detectors.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>


#### Detectores Telefónicos Android OSCAR-MIKE (`4.5.5+`) y Rol `mobile-ingest`

En `/admin/` → **Detectores Móviles** → **Añadir detector móvil**, seleccione **Teléfono OSCAR-MIKE** (sin host ni puerto; el teléfono envía lecturas por HTTPS a `/sensorhub/buckets/mobile/<laneKey>`). Cree una cuenta dedicada con rol **`mobile-ingest`** en `/users` (solo carga, sin acceso a la interfaz web) y añádala a **Usuarios permitidos** del carril. En nodos conectados a un **Federation Hub**, habilite la ruta opcional L7 con `sudo ./oscar-hub.sh mobile-ingest on <site-slug>`.

![Teléfono OSCAR-MIKE en /admin y telemetría en vivo en /map](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/72-oscar-mike-phone-admin-and-map.png)

![Código QR de emparejamiento OSCAR-MIKE y ciclo de vida del token Bearer oscar_mob_*](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/76-phone-qr-pairing-and-token-lifecycle.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#43): Detectores Telefónicos OSCAR-MIKE, Rol mobile-ingest y Ruta Hub</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/43-oscar-mike-phone-detectors-and-mobile-ingest.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="el" label="Ελληνικά">

    <track kind="captions" src="/video-guides/captions/zh/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="zh" label="中文">
    <track kind="captions" src="/video-guides/captions/hi/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="hi" label="हिन्दी">
    <track kind="captions" src="/video-guides/captions/ar/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ar" label="العربية">
    <track kind="captions" src="/video-guides/captions/bn/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="bn" label="বাংলা">
    <track kind="captions" src="/video-guides/captions/pt/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="pt" label="Português">
    <track kind="captions" src="/video-guides/captions/ru/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ru" label="Русский">
    <track kind="captions" src="/video-guides/captions/ur/43-oscar-mike-phone-detectors-and-mobile-ingest.vtt" srclang="ur" label="اردو">
  </video>

</details>

## 8. Operar OSCAR Viewer

Abra `https://<host-oscar>/`. El **Panel** (`/`, identificado por el **icono de cuadrícula de cuatro mosaicos**) muestra el estado de carriles, la tabla de eventos y el **Mapa** (`/map` o tarjeta integrada, identificado por el **icono de marcador de mapa**). Con un plano configurado, este es la imagen superior y la extensión inicial coincide con sus límites. Los marcadores OSCAR siguen siendo interactivos por encima; una chincheta dibujada en la captura solo es parte de la imagen.

Cada página y herramienta de OSCAR Viewer se identifica mediante un símbolo visual en la barra de navegación o superior. Tanto **Recorrido guiado** (**icono de birrete**) como **Ayuda (`?`)** (**icono de signo de interrogación en círculo (`?`)**) incluyen botones de 1 clic **Resaltar icono** para **Estado de salud** y cada control:

| Página o control | Ruta / ubicación | Símbolo de icono visual |
| --- | --- | --- |
| **Panel** | `/` | Icono de cuadrícula de cuatro mosaicos |
| **Paneles personalizados** | `/dashboards` | Icono de mosaico personalizable (`+` en cuadrícula) |
| **Eventos** | `/event-log` | Icono de triángulo de advertencia (`!`) |
| **Estado de salud** | `/health` | Icono de monitor de pulso cardíaco |
| **Mapa** | `/map` | Icono de marcador de mapa |
| **Nacional** | `/national-view` | Icono de red de nodos conectados |
| **Generador de informes** | `/report` | Icono de gráfico de barras |
| **Transferencia de alarmas** | `/alarm-transfer` | Icono de escáner QR |
| **Usuarios y acceso** | `/users` | Icono de persona y engranaje |
| **Copias USB** | `/usb-backups` | Icono de tridente USB |
| **Extensiones de ejecución** | `/extensions` | Icono de pieza de rompecabezas |
| **Servidores** | `/servers` | Icono de nube |
| **Recorrido guiado / Asistente** | Barra superior y Ayuda (`?`) | Icono de birrete |
| **Ayuda del operador (`?`)** | Barra superior | Icono de signo de interrogación en círculo (`?`) |
| **Configuración** | Barra superior / navegación | Icono de engranaje |
| **Luces y sonido (`WebRelay-Quad`)** | `/health` y `/lane-view` | Icono de megáfono |

![Panel OSCAR Viewer](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/18-viewer-dashboard.png)

### 8.1 Panel y cola de alarmas

1. Confirme todos los carriles en **Estado del carril**. Use **Personalizar panel** en el encabezado cuando una estación o Vista operativa necesite mostrar, ocultar o reordenar tarjetas (**Estado del carril**, **Mapa**, **Tabla de eventos**). Al contraer **Estado del carril** en sitios multicarril, permanece visible la **franja compacta de excepciones del panel** con indicadores clicables (`RPM sin conexión`, `cámaras caídas`, `manipulaciones activas` y `mantenimiento`) o `Todos los subsistemas normales` cuando no hay incidencias; al pulsar una etiqueta se despliegan los carriles afectados con acceso directo a **Vista de carril** (`/lane-view`) o **Estado de salud** (`/health`).
2. Compruebe que el marcador esté en el punto esperado. El mapa se ajusta automáticamente a los límites de los marcadores de carril activos.
3. Use el control de capas para comparar el plano con OSM o Esri.
4. Verifique que nuevas ocupaciones lleguen a la tabla y que tiempos, gamma, neutrones y estado sean plausibles.
5. La tabla de alarmas contiene ocupaciones con alarma aún no adjudicadas. Se omiten de la cola activa del panel y de las notificaciones del navegador dos categorías de adjudicación automática:
   - **Alarma gamma de ocupación prolongada (`Código 9998`)**: Cuando un vehículo ocupa un carril durante al menos su `extendedOccupancyThresholdMinutes` (`1`–`1440` min, predeterminado `1` min), OSCAR publica `Fault - Extended Occupancy` en `occupancyStatus`. Si esa ocupación prolongada finaliza con una **alarma solo gamma** (`gammaAlarm = true`, `neutronAlarm = false`), OSCAR la suprime de la cola activa del panel y la adjudica automáticamente como **Alarma gamma de ocupación prolongada** (código `9998`, `username = "AUTO"`). Cualquier ocupación prolongada con alarma de neutrones nunca se adjudica automáticamente y permanece en la cola activa.
   - **Sin amenaza EML (`Código 9999`)**: En carriles Rapiscan VM250 con **Análisis EML** activo y un complemento EML cargado, las alarmas clasificadas como sin amenaza (`RELEASE`) se omiten del panel y de las notificaciones del navegador y se adjudican automáticamente como **Sin amenaza EML** (código `9999`) con metadatos EML consultables. Las alarmas `INVESTIGATE` aparecen normalmente en la cola del panel.
   - **Vista previa y estado de lectura**: Seleccione una fila una vez para abrir su vista previa y de nuevo para cerrarla; el estado distingue Gamma, Neutrón o Gamma y Neutrón por color. Las alarmas no leídas se muestran en negrita con un punto indicador y el estado leído se comparte por carril entre estaciones (sin alterar **Eventos**). Use **Solo no leídas** o los ajustes rápidos (`15m`, `1h`, `24h`, `15d` predeterminado) para acotar la cola.
   - **Reconocimiento y audio**: Abrir la vista previa o detalles, adjudicar o usar **Reconocer seleccionadas** / **Reconocer todas** (dentro de la Vista operativa, ventana y filtros activos) marca las alarmas como leídas. En **Configuración** (**icono de engranaje**), los operadores pueden activar **Aviso de alarmas no leídas** (recuento completo entre páginas) y **Audio continuo de alarma** (se detiene al instante tras el reconocimiento).
   - **Banda global de alarma activa**: Cuando cualquier carril en alcance completa una alarma Gamma o de Neutrones no degradada por EML (`Code 9999`) ni por ocupación prolongada (`Code 9998`), aparece una banda temporal de alta visibilidad en todas las páginas de OSCAR Viewer (y suena el audio de alarma de carril fijo). Las alarmas simultáneas se muestran como píldoras clicables `<Carril> · <Tipo>` ordenadas por Neutrones primero: al hacer clic se abre `/event-details` directamente y se retira esa píldora, al pasar el cursor o enfocar se pausa el temporizador de 30 segundos, el excedente sobre cinco píldoras enlaza a `/event-log` y los operadores pueden descartar píldoras individuales, descartar todas o desactivar **Banner de alarma** en **Configuración** (**icono de engranaje**) junto a las notificaciones y el volumen de alarma.
6. Revise las pestañas CPS/NSIGMA, la tira interactiva de 5 instantáneas JPEG (`FIRST`, `QUARTER`, `MIDDLE`, `THREE_QUARTERS`, `LAST`) y cada vídeo disponible. Las flechas cambian de elemento multimedia.
7. Use expandir o haga doble clic en la fila para abrir **Detalles del evento**.

<details class="oscar-video-guide">
  <summary>Videoguía (#09, 12.9s): Supervisar el panel en vivo de 50 carriles e inspeccionar alarmas</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/09-dashboard-monitoring-and-quick-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/09-dashboard-monitoring-and-quick-adjudication.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.2 Adjudicación rápida en el panel

![Adjudicación desde el panel](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/26-dashboard-adjudication.png)

Úsela cuando los gráficos y el vídeo basten y no se necesiten evidencias ni WebID:

1. Introduzca **ID del vehículo** si se conoce (en carriles con **OCR de contenedores / matrículas** habilitado, OSCAR autocompleta códigos ISO 6346 válidos o matrículas con confianza `>= 85%` salvo edición previa del operador, y ofrece chips de sugerencia con recortes).
2. Elija un código de **Adjudicar** de la lista agrupada de 8.5.
3. Defina **Inspección secundaria** como **Ninguna**, **Solicitada** o **Completada**.
4. Añada **Notas** que justifiquen la decisión.
5. Pulse **Enviar**. El éxito identifica la ocupación y la alarma sale de la cola. **Restablecer** limpia el formulario local sin enviar.

El envío añade un registro de adjudicación; no modifica la observación del detector. Para evidencias, isótopos, QR, WebID o historial, abra Detalles del evento.

### 8.3 Página Eventos

![Lista de eventos](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/27-event-list.png)

**Eventos** (`/event-log`, identificado por el **icono de triángulo de advertencia (`!`)** en la navegación) es el historial de todos los nodos locales y federados configurados, no solo alarmas pendientes. Muestra carril/nodo, ID de ocupación, inicio/fin, máximos gamma/neutrón, estado y si existe adjudicación. Los filtros, recuentos, páginas y la selección masiva se aplican al conjunto completo de resultados coincidentes en el servidor, no solo a la página visible.

- Use la barra de búsqueda **ID de vehículo** (`Es igual a`, `Contiene` o `Empieza por`) para consultar códigos de contenedor ISO 6346 y matrículas normalizados tanto en adjudicaciones como en lecturas OCR de nodos locales y federados (ignorando mayúsculas/minúsculas, espacios y guiones), y pulse **Comparar pasadas (`N`)** para abrir la **Comparación de pasadas del vehículo** con adjudicación vinculada y exportación `VEHICLE_INCIDENT`.
- Despliegue **Co-ocurrencia de categorías de alarma (UpSet)** para inspeccionar y filtrar ocupaciones por categoría o combinación exacta dentro del intervalo activo. Las categorías principales con ocupaciones (`Unknown`, `SNM`, `NORM`, `Medical`, `Industrial`, `Gamma`, `Neutron`) aparecen primero; pulse cualquier categoría o barra para filtrar. Las intersecciones `SNM` poco frecuentes se agrupan en una columna carmesí **`Otro SNM`** seleccionable para igualar siempre el total exacto de `SNM` a la izquierda.
- Use **Buscar evento por UUID** para pegar el identificador permanente mostrado en Detalles del evento, un PDF o una transferencia de alarma. OSCAR consulta exactamente esa observación y abre el evento sin reconstruir una cadena de filtros. Es el ID público codificado de la observación OSCAR; se presenta como UUID del evento para los operadores, pero no tiene que usar la puntuación RFC-4122.
- **Columnas** muestra u oculta campos; **Filtros** abre filtros del servidor; **Consultas guardadas** guarda consultas reutilizables; **Restablecer consulta** limpia la consulta activa; **Densidad** cambia el espaciado.
- Cree grupos con **Todas las condiciones (Y)** o **Cualquier condición (O)** y anide grupos cuando necesite ambas lógicas. Se admiten hasta 20 reglas y tres niveles de grupos. Las condiciones de nodo y carril eligen los flujos; las de ID de ocupación, tiempo, máximos gamma/neutrón, estado, adjudicación y código de adjudicación se envían al servidor para cada carril aplicable. Al aplicar, se vuelve a la primera página.
- Use los operadores ofrecidos para cada campo. Las horas admiten antes, después y entre; los números, límites inclusivos, entre e igualdad; el estado, Ninguno, Gamma, Neutrón o Gamma y Neutrón; la adjudicación, Sí, No, **Sin amenaza EML** (para consultar alarmas adjudicadas automáticamente por EML) y vacío/no vacío; y **Código de adjudicación** admite es igual a, no es igual a, es cualquiera de, está vacío y no está vacío para los códigos integrados `1–11`, **Código 9998: Alarma gamma de ocupación prolongada**, **Código 9999: EML sin amenaza** y los **Códigos de disposición personalizados** configurados.
- Marque alarmas no adjudicadas por separado o pulse **Seleccionar todas las alarmas filtradas** para fijar el conjunto elegible completo en el momento de la carga, incluidas otras páginas. Después puede desmarcar filas concretas. La adjudicación masiva aplica a la selección un código, estado de inspección secundaria, ID de vehículo opcional y notas, con un máximo de seis eventos simultáneos. No adjunta evidencias ni selecciones de isótopos; use Detalles del evento cuando sean necesarias.
- Revise el recuento y la advertencia antes de enviar. Los eventos correctos salen de la cola o aparecen como adjudicados. Los fallidos permanecen visibles y seleccionados; **Reintentar fallidos** procesa solo esos fallos. Si OSCAR no puede enumerar todo el resultado filtrado, no selecciona nada en vez de adjudicar silenciosamente un subconjunto.
- **Salvaguardas de adjudicación masiva y procedencia multi-actor:** Cada adjudicación guarda el modo de envío (`EVENT_DETAILS`, `QUICK_VIEW` o `BULK_UI`), el identificador y tamaño del lote y el tiempo de revisión sin alterar el esquema de detección. OSCAR distingue la clasificación inicial de readjudicaciones posteriores o revisiones de supervisores, y señala tasas masivas elevadas, ráfagas rápidas o cierres masivos de neutrones en Evaluación de operadores.
- Los resultados se ordenan del más reciente y se paginan de 15 en 15.
- Seleccione una fila para vista previa; doble clic o la acción **Detalles** abre la página completa.
- Si un nodo federado no responde, sus filas o conteos pueden estar incompletos; no interprete cero como ausencia sin comprobar conectividad.

![Gráfico UpSet con filtros por categoría principal y columna Otro SNM](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/40-upset-category-filters-and-other-snm.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#12, 27.0s): Filtrar el registro de eventos por categorías UpSet, vehículo, código de adjudicación y UUID</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/12-event-log-filtering-and-adjudication-codes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/12-event-log-filtering-and-adjudication-codes.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/12-event-log-filtering-and-adjudication-codes.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/12-event-log-filtering-and-adjudication-codes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/12-event-log-filtering-and-adjudication-codes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.4 Detalles del evento

![Resumen, gráficos y vídeo del evento](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/28-event-details-summary.png)

La página puede incluir:

- UUID del evento, carril, ocupación, horas, alarma, velocidad y otros campos;
- gráficos gamma, umbral, neutrones y RS-350 compatibles, incluido **Mostrar detectores individuales** (que combina los detectores gamma `G1`–`G4+` en un gráfico y los de neutrones `N1`–`N4+` en otro, con un conmutador **Gráficos separados (Accesibilidad)** para daltonismo);
- la tira de 5 instantáneas JPEG retenidas (`FIRST`, `QUARTER`, `MIDDLE`, `THREE_QUARTERS`, `LAST`) y vídeo grabado durante el evento;
- mensajes de **Salida de archivo diario** (servidos sin cortes desde el diario activo de hoy y los CSV publicados de días cerrados, incluidos los cruces de medianoche), metadatos de **Análisis automatizado EML**, resultados WebID y el historial completo de **Adjudicaciones registradas** (de solo adición);
- evidencias cargadas o escaneadas por QR;
- análisis Web ID e isótopos opcionales;
- ID de vehículo, notas, inspección secundaria y código; y
- **Exportar como PDF**.

Use **Copiar UUID** para que otro operador pueda buscar el mismo evento. **Copiar enlace directo** crea una URL con el nodo que abre el evento sin repetir los filtros y conserva la vista operativa activa. El enlace funciona solo mientras se conserve la observación, el nodo siga accesible y la vista actual autorice el carril. OSCAR rechaza identificadores de otros flujos o de carriles fuera del ámbito.

**Atrás** (o **Volver a eventos filtrados** / **Todos los eventos** cuando procede de una búsqueda filtrada) vuelve a la lista sin reconstruir la consulta. **CPS/NSIGMA** cambia la presentación gamma compatible; las flechas recorren vídeos. **Exportar como PDF** abre la impresión del navegador para la página renderizada e incluye el UUID visible. Para un evento en directo recién recibido, la exportación PDF y QR permanece deshabilitada mientras OSCAR resuelve el UUID almacenado; si falla la resolución automática, seleccione **Reintentar** o vuelva a abrir el evento desde **Eventos**. Es distinto de los informes del servidor de la sección 10.

La disponibilidad depende del detector, cámara, retención, antigüedad, permisos y conectividad WebID. Un panel vacío no demuestra ausencia de datos: compruebe carril, flujo, cámara y retención.

<details class="oscar-video-guide">
  <summary>Videoguía (#13, 40.5s): Revisar los 5 fotogramas retenidos, el archivo diario y adjudicar</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/13-event-details-adjudication-and-daily-file.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/13-event-details-adjudication-and-daily-file.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/13-event-details-adjudication-and-daily-file.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/13-event-details-adjudication-and-daily-file.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/13-event-details-adjudication-and-daily-file.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.5 Adjudicación completa y evidencias

![Evidencias y adjudicación completa](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/29-event-details-adjudication.png)

- **Resultados de análisis WebID** muestra fecha, nombre/tipo de isótopo, confianza, tasa, texto y número de isótopos, avisos, chi cuadrado, DRF, error y dosis estimada; **Leer más** abre texto largo.
- **Adjudicaciones registradas** muestra ocupación, fecha, usuario, código, comentarios, isótopos, rutas de archivos, inspección secundaria e ID del vehículo. Una nueva adjudicación añade una fila; no reescribe las anteriores.
- **Recopilación de evidencias** y el formulario crean la decisión nueva.

#### Evidencias

1. **Subir archivos** añade uno o varios. No hay filtro de tipo en el navegador: respete la política del sitio.
2. Para analizar un espectro, active **WebID**, elija una DRF recibida del servicio Sandia Full Spectrum, **Primer plano** o **Fondo** y, solo para primer plano, **Sintetizar fondo**. Un par primer plano/fondo se envía junto.
3. **Escáner QR** usa la cámara del dispositivo para texto espectroscópico. Conceda permiso, escanee/revise/elimine códigos, configure WebID/DRF/tipo y pulse **Terminar**. Los códigos se convierten en evidencia de texto.
4. **Subir a WebID** procesa evidencias WebID aún no enviadas (`.n42`, `.spe`, `.spc` o `.xml`); permanece desactivado si no hay ninguna. Requiere acceso al bucket; si Sandia Full Spectrum no está disponible o el entorno está aislado, OSCAR utiliza automáticamente identificación local de núclidos por fotopicos.
5. Seleccione resultados en **Evidencia WebID** y pulse **Usar resultado seleccionado** para aplicar sus isótopos. La decisión final sigue siendo responsabilidad del operador.

Eliminar antes del envío solo quita el elemento pendiente. Tras subirlo, use la ruta registrada y el procedimiento de retención; no suponga que quitarlo del formulario borra el objeto del servidor.

#### Formulario

1. Introduzca **ID de vehículo** si se conoce y exactamente un código.
2. Elija cero o más isótopos. **Desconocido** excluye los nombrados: Neptunio, Plutonio, Uranio-233/235/238, Americio, Bario, Bismuto, Californio, Cesio-134/137, Cobalto-57/60, Europio-152, Iridio, Manganeso, Selenio, Sodio, Estroncio, Flúor, Galio, Yodo-123/131, Indio, Paladio, Tecnecio, Xenón, Potasio, Radio y Torio.
3. Añada notas y seleccione inspección **Ninguna**, **Solicitada** o **Completada** (preseleccionada automáticamente en **Completada** al adjuntar un archivo espectroscópico `.n42`/`.spe`/`.spc`/`.xml` o captura QR, salvo cambio manual, contabilizándose como secundaria espectroscópica).
4. Pulse **Enviar**, revise la confirmación completa y use **Confirmar y enviar**. Compruebe el mensaje de éxito y la fila nueva. Ante fallo, conserve el formulario y corrija nodo/flujo de control/carga antes de reintentar.

**Búsqueda por ID de vehículo, comparación de múltiples pasadas y adjudicación vinculada:** Cuando un vehículo vuelve a pasar por un RPM primario o avanza hacia un carril espectroscópico secundario RS-350 —en el mismo nodo o entre nodos federados—, utilice **Comparación de pasadas del vehículo**. Ábrala desde la barra **ID de vehículo** en **Eventos** (ignorando mayúsculas/minúsculas, espacios y guiones en adjudicaciones y lecturas OCR) o desde el aviso **Pasadas relacionadas del vehículo** en **Detalles del evento**:

- **Gráfico UpSet multipasada:** Resume las intersecciones de alarmas y categorías de fuente en todas las pasadas con alarma; pulse cualquier subconjunto para filtrar la lista.
- **Comparación cronológica:** Alinea intervalos entre pasadas, picos gamma/neutrón, hallazgos EML y RS-350/WebID, fotogramas retenidos y recortes OCR, y perfiles de radiación superpuestos bajo demanda.
- **Adjudicación vinculada e informe de incidente:** Adjudique varias alarmas abiertas a la vez (aplicando en 1 clic los isótopos confirmados espectroscópicamente) y exporte el **Informe de incidente del vehículo (`VEHICLE_INCIDENT`)**.

![Comparación multipasada del vehículo, perfiles de radiación superpuestos y adjudicación vinculada](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/35-vehicle-pass-comparison.png)

#### Códigos de adjudicación

| Grupo | Códigos |
| --- | --- |
| Alarma real | 1 Contrabando encontrado; 2 Otro |
| Alarma inocente | 3 Isótopo médico; 4 NORM; 5 Envío declarado de material radiactivo |
| Falsa alarma | 6 Inspección física negativa; 7 RIID/ASP indica solo fondo; 8 Otro |
| Prueba/Mantenimiento | 9 Actividad autorizada de prueba, mantenimiento o formación |
| Manipulación/Fallo | 10 Actividad no autorizada |
| Otro | 11 Otro |
| Automatizado | 9998 Alarma gamma de ocupación prolongada (generado por el sistema cuando una ocupación alcanza o supera el umbral de ocupación prolongada del carril y finaliza con una alarma solo gamma sin alarma de neutrones); 9999 Sin amenaza EML (generado por el sistema cuando EML clasifica una alarma como sin amenaza; incluye probabilidades, modelo/colimación y desglose de fuentes en **Detalles del evento**) |

Elija según el procedimiento del sitio, no por conveniencia.

### 8.6 Transferir una alarma mediante código QR en un entorno aislado

OSCAR puede incluir un resumen compacto de la alarma en un solo código QR sin usar un servicio de Internet. La exportación contiene nodo y carril de origen, UUID del evento e ID de ocupación legible, horas, estado y máximos, metadatos compactos de adjudicación si existen, y datos reducidos de los gráficos gamma, neutrón y umbral. **No** contiene vídeo, archivos de evidencia, espectros ni todas las muestras originales. Las exportaciones nuevas requieren un UUID resuelto; los paquetes heredados de versión 1 que no lo contienen siguen siendo legibles y se identifican como tales.

Para exportar:

1. Abra la vista previa en el panel o **Detalles del evento** y pulse **Exportar alarma como QR**.
2. Espere mientras OSCAR consulta las observaciones del intervalo. El diálogo indica los puntos gamma y neutrón exportados y originales.
3. Permita que el receptor escanee el código, use **Descargar imagen QR** para obtener un PNG, **Descargar archivo de alarma** para guardar `.oscar-alarm.json`, o **Compartir alarma**. Si el navegador no puede compartir archivos, OSCAR descarga el archivo.

El muestreo conserva extremos inicial/final, mínimos/máximos globales, los puntos gamma a ambos lados de cada cruce del umbral y mínimos/máximos locales. Los valores se redondean a tres decimales. El paquete guarda un resumen SHA-256 de las series completas para compararlas posteriormente con el origen, pero las muestras omitidas no pueden reconstruirse desde el QR.

Para recibir:

1. Abra **Transferencia de alarmas** (`/alarm-transfer`, identificada por el **icono de escáner QR**) en la navegación del Viewer.
2. Use **Iniciar escaneo con cámara**, **Escanear imagen QR**, **Importar archivo de alarma** o pegue el texto `OSCAR-ALARM:1:`. La cámara exige permiso y HTTPS seguro; la importación por imagen/archivo funciona cuando la cámara está prohibida.
3. OSCAR descomprime, aplica límites de tamaño y datos, verifica el resumen SHA-256 de transferencia y vuelve a dibujar los gráficos reducidos.
4. Confirme nodo, carril, UUID del evento, ocupación, horas, estado y gráficos; después descargue o comparta el archivo solo si está autorizado. El UUID solo localiza el original en un sistema OSCAR que todavía conserve y autorice esa observación; importar el paquete no crea un evento nuevo en el servidor.

> **Límite de seguridad.** El paquete está comprimido y comprueba integridad, pero no está cifrado ni firmado digitalmente. El resumen detecta daños; no identifica al remitente, pues quien cambie el contenido puede calcular otro. Trátelo como vista previa portátil, confirme independientemente su origen antes del uso operativo y transfiéralo solo mediante soportes y dispositivos autorizados.

<details class="oscar-video-guide">
  <summary>Videoguía (#14, 25.2s): Exportar código QR firmado y verificar alarmas sin conexión</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/14-airgapped-alarm-qr-transfer.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/14-airgapped-alarm-qr-transfer.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/14-airgapped-alarm-qr-transfer.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/14-airgapped-alarm-qr-transfer.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/14-airgapped-alarm-qr-transfer.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.7 Supervisar el Estado de salud

Abra **Estado de salud** (`/health`) mediante el **icono de monitor de pulso cardíaco** de la navegación (o use el botón **Resaltar icono** dentro de **Recorrido guiado** o **Ayuda (`?`)** para señalarlo en pantalla). La página muestra una fila por cada carril visible en el ámbito actual; `/health?view=<clave>` la limita a la vista operativa asignada, y los carriles con WebRelay activo incluyen la acción **Luces y sonido** (**icono de megáfono**).

- **Conexiones** indica el RPM y cada cámara configurada como **En línea**, **Sin conexión** o **Esperando**. Esperando significa que todavía no llegó un valor de conexión utilizable y no se considera saludable.
- **Estado de fallas** muestra gamma alta, gamma baja, neutrón alto, manipulación y ocupación prolongada como **Fallo**, **Normal** o **Desconocido**. La telemetría ausente o fallida permanece en **Desconocido**; nunca se considera saludable ni se muestra como normal.
- **Ocupación actual** usa el flujo canónico `occupancyStatus` del Sistema de carril para mostrar un tiempo estable con RPM Rapiscan, Aspect y RS350.
- **Última actualización** usa la hora local del navegador para la actualización más reciente de conexión o falla.
- **Aviso de vencimiento del certificado TLS de la pasarela** aparece automáticamente en la parte superior de `/health` (vía `GET /sensorhub/oscar/diagnostics/tls-status`) únicamente cuando al certificado HTTPS le quedan `30 días` o menos (advertencia), `7 días` o menos (crítico) o está vencido, indicando a los administradores renovarlo con `sudo bash oscar.sh refresh-tls` (Ubuntu) o `.\oscar.bat refresh-tls` (Windows 11).

Cada carril configura un **Umbral de ocupación prolongada (min)** en el servidor (`extendedOccupancyThresholdMinutes`, de `1` a `1440` minutos, predeterminado `1` minuto) en Admin Console (`/admin/`) (**Lane Sensor System > General > Extended Occupancy Threshold (min)**). Cuando un vehículo ocupa un carril durante al menos ese umbral, el carril publica `Fault - Extended Occupancy` en `occupancyStatus`, activa el indicador de **Ocupación prolongada** e incrementa el contador de fallas `Ext-Occ` en Estadísticas nacionales e Informes de carril hasta que se despeja el carril. Si esa ocupación prolongada termina con una **alarma solo gamma** (`gammaAlarm = true`, `neutronAlarm = false`), OSCAR la suprime de la cola activa del panel y la adjudica automáticamente como **Código 9998: Alarma gamma de ocupación prolongada** (`username = "AUTO"`), mientras que cualquier ocupación prolongada con alarma de neutrones permanece activa para adjudicación del operador. En `/health`, también puede introducir de 1 a 1440 minutos en **Umbral de ocupación prolongada** para reevaluar la visualización en ese navegador sin modificar observaciones, adjudicaciones ni informes del servidor.

Los mensajes de manipulación de Rapiscan informan transiciones, no una instantánea que se repite periódicamente. La [guía de mantenimiento Rapiscan del DOE/PNNL](https://d5.pnnl.gov/sites/default/files/2023-02/RPM_Maint_Guide_Drawings.pdf) especifica que el RPM envía `TT` una sola vez al entrar en manipulación y `TC` una sola vez al restablecerse. Por política de OSCAR, cada conexión Rapiscan recién establecida publica una línea base de manipulación **Normal** antes de procesar los mensajes del dispositivo. Un `TT` posterior la cambia inmediatamente a **Falla** y un `TC` posterior restablece **Normal**. Un flujo de manipulación ausente o ilegible permanece **Desconocido**.

Después de actualizar, confirme que cada Sistema de carril publica `occupancyStatus` y que cada RPM y cámara FFmpeg publica su conexión. Detenga y reinicie una cámara de prueba autorizada y compruebe Sin conexión y luego En línea. Confirme que la telemetría de fallas no disponible permanece en Desconocido; pruebe gamma, neutrón, manipulación y ocupación larga solo conforme al procedimiento aprobado del sitio.

<details class="oscar-video-guide">
  <summary>Videoguía (#15, 10.2s): Supervisar el Estado de salud de RPM/cámaras y el Mapa del sitio</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/15-status-of-health-and-site-map.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/15-status-of-health-and-site-map.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/15-status-of-health-and-site-map.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/15-status-of-health-and-site-map.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/15-status-of-health-and-site-map.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

#### Salud predictiva de subsistemas («Estado de salud a largo plazo»)

Además de las conexiones en vivo y fallas activas, **Estado de salud** (`/health`) integra la consola **Estado de subsistemas** para detectar degradación a lo largo de días o meses en detectores de pórtico, cámaras, OCR, unidades móviles, red, almacenamiento/temperatura del servidor, SAI/UPS y controladores. Todos los paneles y los informes `SUBSYSTEM_HEALTH` leen exclusivamente de fragmentos mensuales acotados en `<stateDir>/subsystem-health/` (`0` consultas DuckDB en peticiones HTTP y `0` índices SQL crecientes).

- **Tarjetas KPI de subsistemas y pestañas de dominio:** Los indicadores resumen carriles saludables, con fallas, desconectados y en espera de telemetría dentro de la Vista operativa activa. Filtre la consola **Estado de subsistemas** en **Todos**, **Detectores y carriles**, **Red e integraciones** y **Servidor y almacenamiento** (también puede añadir el widget **Mantenimiento de subsistemas** en `/dashboards`). Cuando se detectó lluvia benigna en las últimas `6` horas, aparece un aviso meteorológico informativo recordando que la inspección secundaria sigue aplicándose durante fallos activos.
- **Franja de relleno histórico de resúmenes:** En despliegues multianuales o actualizados, OSCAR indexa automáticamente hasta `120` meses (`10` años) de archivos Parquet sellados (del más reciente al más antiguo) en un único hilo acotado (`256 MB`). Los diagnósticos de los últimos 90 días aparecen primero mientras los años anteriores se completan en segundo plano; los administradores pueden **Pausar**, **Reanudar**, **Reintentar** o **Reconstruir resúmenes históricos** sin interrumpir la vigilancia.
- **Matriz de salud de la flota (50 carriles):** Mapa de calor diario de `30` o `90` días por cada carril visible con código de color y símbolos accesibles (`·` Correcto, `i` Aviso, `!` Mantenimiento, `×` Crítico, `–` Sin conexión) para identificar de un vistazo carriles con problemas en sitios de 50 carriles.
- **Diagnósticos en lenguaje claro en 4 idiomas:** Cada incidencia integrada presenta título traducido, telemetría observada, impacto para el operador, posibles causas y comprobaciones recomendadas en el idioma activo (`en`, `es`, `fr`, `el`). El código técnico (`DIAG-*`) queda en una etiqueta compacta al pie para soporte de ingeniería.
- **Indicadores activos de mantenimiento y procedencia (`Diagnosed by:`):** Cada tarjeta muestra gravedad (`ADVISORY`, `MAINTENANCE` o `CRITICAL`), carril o servidor afectado, familia de equipo, asesor de Capa 2 y trazabilidad de regla (`Diagnosed by:` / `ruleId@version`, p. ej., `oscar.builtin.gamma.baseline-drift@4.1.0`). Incluye gráfico de 72 horas frente a la mediana del sitio y accesos directos (**Ver tendencias del carril** y **Abrir registro de eventos** en carriles fijos; servidor, red y móviles permanecen en `/health`). Las caídas simultáneas de red se agrupan en **Caídas de red correlacionadas**.
- **Clasificación masiva con selección múltiple:** Marque filas individuales o la casilla **Seleccionar todo** de un grupo (hasta `100` avisos a la vez) para abrir la barra fija de acciones masivas. Aplique **Diferir a mantenimiento**, **Posponer** (`24h`, `7d`, `30d`), **Descartar en línea base**, **Resolver** o **Reabrir** en un lote con una nota compartida y anotaciones de servicio opcionales por objetivo.
- **Acciones individuales y reactivación inteligente:** Pulse **Reconocer / Resolver** en cualquier tarjeta para aplicar los mismos estados y registrar un marcador de servicio (`Calibración`, `Reemplazo de hardware`, `Limpieza y alineación`, `Reparación de red`, `Actualización de firmware`, `Otro`). **Diferir a mantenimiento** oculta indefinidamente el aviso del Panel principal mientras sigue visible en `/health` hasta su reparación (`RESOLVED`). **Marcar como resuelto** fija un corte de telemetría posterior para que el historial previo no reactive la alerta, mientras cualquier recurrencia posterior la devuelve a `ACTIVE`. Active **Incluir pospuestos / descartados / resueltos** para consultar el historial (`RESOLVED` permanece `90` días); los diferidos, pospuestos y descartados se reactivan de inmediato si sube la gravedad o se duplica la tasa (`>= 2.0x`).
- **Panel de tendencias del carril (`Línea base y diagnósticos a largo plazo` en `/lane-view`):** Pulse **Ver tendencias del carril** para abrir la vista de `7d / 30d / 90d` con tres gráficos sincronizados —línea base gamma frente a la banda intercuartílica del sitio (`p25–p75`) con marcadores Antes/Después de servicio, mapa horario diurno de 24 horas y código de barras de ráfagas de eventos— junto con **Registrar mantenimiento**. Debajo de las tendencias a corto plazo, el panel **Análisis estacional e interanual** muestra hasta `120` meses (`10` años) de líneas base limpias de madrugada tranquila (`02:00–05:00` local) frente a la tarde pico (`12:00–16:00` local), razones de Fano estacionarias a 1 Hz dentro de la hora y comparaciones interanuales del mismo mes calendario que respaldan la regla #20 (`DIAG-GAMMA-SEASONAL`).
- **Paneles de unidades móviles y hardware del servidor:** **Unidades espectroscópicas móviles** supervisa autonomía de batería, estabilización/deriva `K-40`, resolución FWHM, desfase RTC y pérdida de GPS en unidades `RS-350` y `Kromek D5` (sin enlaces a vistas de carriles fijos). **Salud del hardware y almacenamiento del servidor** lee `/run/oscar-host-health/status.json` —publicado por el agente de solo lectura (`sudo bash oscar.sh host-health install|snapshot|status` en Linux; `.\oscar.bat host-health install|snapshot|status` en Windows 11)— mostrando desgaste SMART NVMe/USB, previsión de llenado al `85%`, recorte térmico CPU, enlace/errores NIC, desfase NTP, antigüedad de copia verificada y días restantes del certificado TLS.
- **Reglas de evaluación, asesores y Editor visual de las 20 reglas (Dominio de extensión n.º 8):** Despliegue **Reglas de evaluación y asesores** al pie de `/health` para auditar todas las reglas de Capa 1 (`Integrada` o `Complemento`), prioridad, estado activo y límites de parámetros junto con los asesores de Capa 2. Los administradores pueden activar/desactivar reglas y ajustar visualmente los 20 umbrales integrados en el **Editor visual de umbrales de las 20 reglas**, o intercambiar en caliente paquetes `.json` (`org.oscar.diagnostics-pack` v1), complementos SPI `.jar` o paquetes híbridos `.zip` en **Extensiones de ejecución** (`/extensions?tab=diagnostics`, **icono de pieza de rompecabezas**) **-> Mantenimiento predictivo**. Cada carga aplica validación estricta sin tiempo de inactividad, persiste en `/var/lib/oscar/extensions/diagnostics/` e incluye **Restablecer a valores de fábrica** en un clic.
- **Verificación automática antes/después de mantenimiento:** Cada anotación de servicio compara automáticamente los `7` días previos con los `7` días posteriores en carriles, unidades móviles, servidor y red. OSCAR muestra etiquetas de resultado verificado (`VERIFIED_IMPROVED`, `UNCHANGED_ESCALATE`, `WORSENED_ESCALATE`, `PENDING_POST_WINDOW` o `INSUFFICIENT_DATA`) y guía de escalado en `/health` y en informes `SUBSYSTEM_HEALTH`.
- **Analítica operativa multianual instantánea:** Respaldado por resúmenes mensuales cerrados en caché (`0` crecimiento de índices SQL, `0` sesiones DuckDB), `GET /sensorhub/oscar/diagnostics/operational-analytics` ofrece tráfico multianual, desglose exclusivo de alarmas, SLA de disponibilidad de RPM y cámaras con 3 decimales (`99.x%`), mapa de calor de turnos `24×7` y cumplimiento de velocidad `> 8 kph` (excluyendo artefactos `> 100 kph`). Exporte libros completos y PDF mediante el informe en flujo `OPERATIONAL_ANALYTICS` (sección 10).
- **Evaluación y supervisión de operadores:** Resúmenes mensuales compactos por operador (`0` sesiones DuckDB) alimentan los Paneles de supervisión local y de Vista nacional con latencia de clasificación inicial, mezcla de disposiciones, salvaguardas de adjudicación masiva, distinción entre clasificación inicial y readjudicación/revisión de supervisores y avisos de atención, junto con informes `OPERATOR_ASSESSMENT` en 4 formatos.
- **Informes `SUBSYSTEM_HEALTH`, Exportación de fiabilidad de flota y Comparativa multi-sitio:** Genere informes formales de **Estado de subsistemas e historial de mantenimiento (`SUBSYSTEM_HEALTH`)** (`PDF`, `CSV`, `JSON`, `Excel (.xlsx)`) en el **Generador de informes (`/report`)** (sección 10). Los administradores también pueden abrir **Exportar fiabilidad de flota** desde `/health` o `/report` para descargar un JSON voluntario y anonimizado (`30`, `90` o `365` días) tras revisar la puerta de verificación de privacidad y la vista previa JSON en solo lectura. Para comparar modelos de equipos y firmware móvil entre múltiples sitios sin conexión, agregue hasta `50` exportaciones voluntarias mediante `POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate` (aplicando la puerta obligatoria de privacidad sin fugas de PII, IP, GPS, medios ni texto libre) y revise las tendencias normalizadas en `/national-summary`.
- **Traspaso de mantenimiento (NMT / QR aislado y Recibos de servicio en circuito cerrado):** Exporte paquetes de traspaso de mantenimiento firmados con Ed25519 (`org.oscar.maintenance-handoff` v1) en JSON, CSV protegido contra inyección de fórmulas o QR alfanumérico multitrama (`OSCAR-MH:1:`) mediante `/sensorhub/oscar/diagnostics/handoff/package`, junto con la clave pública verificable del sitio (`/handoff/public-key`, JSON o PEM), para su entrega a sistemas externos de mantenimiento como NMT. Al finalizar el servicio en campo, los operadores o administradores pueden previsualizar (`dryRun`) e importar de forma idempotente Recibos de servicio (`org.oscar.service-receipt` v1 en JSON o QR `OSCAR-SR:1:`) mediante `/handoff/import-receipt` para registrar anotaciones de mantenimiento y resolver o diferir los indicadores coincidentes sin duplicados.

##### Indicadores de mantenimiento integrados (las 20 reglas)

OSCAR normaliza cada carril frente a la mediana horaria del sitio cuando al menos `4` carriles reportan telemetría gamma (`SELF_BASELINE` en sitios pequeños) y suprime automáticamente horas de lluvia en alertas gamma y cortes eléctricos de sitio en alertas individuales de manipulación:

| Código DTC y gravedad | Qué detecta (lenguaje claro) | Umbrales y ventanas predeterminados clave |
| --- | --- | --- |
| `DIAG-WEATHER-RAINFALL` (`ADVISORY`) | Aumento uniforme en todos los canales gamma por lavado de radón (`Rn-222 -> Pb-214`) con neutrones estables y retorno en pocas horas; suprime falsas alertas gamma durante lluvia. | Gamma `>= 1,15x` mediana previa `6h`; neutrón dentro de `10%`; retorno `<= 8h` (ventana `24h`). |
| `DIAG-GAMMA-DIURNAL` (`MAINTENANCE`) | Oscilación térmica/PMT diurna de 24 h repetida en días sin lluvia por encima del umbral o `>= 3x` la mediana de pares. | Oscilación pico-media `> 20%`; `>= 3` días seguidos o `>= 5` días en `7d`. |
| `DIAG-GAMMA-DRIFT` (`ADVISORY` / `MAINTENANCE`) | Deriva de línea base gamma sin lluvia en dos horizontes: salto sostenido de 14 días (con supresión por pares ante cambios globales y correlación de manipulación previa `6h`) o rampa lenta de envejecimiento PMT/HV de 45–180 días por cuartiles. | Salto `14d` `>= 15%` (`25%` Mantenimiento); rampa `45–180d` `>= 8%` (`15%` Mantenimiento), `>= 45` días limpios. |
| `DIAG-GAMMA-ALIGNMENT` (`MAINTENANCE`) | Desalineación sostenida de un detector gamma (`g1..g4`) frente a sus 3 hermanos o desequilibrio entre pilar Maestro (`g1+g2`) y Esclavo (`g3+g4`). | Divergencia `> 20%` sostenida `>= 12h` en `24h`. |
| `DIAG-GAMMA-HV-SHORT` (`MAINTENANCE` / `CRITICAL`) | Oscilaciones bidireccionales HV calibradas por Poisson (`5,5σ`/`4,5σ`) con filtro Fano, exceso de relación de Fano, contador bloqueado/muerto validado frente a pares (`Fano < 0,05`) o fallos repetidos Gamma Baja (`GL`). | `highFano > 6,0` (o `> 3,0` con oscilaciones), `>= 6` horas anómalas en `24h`; `GL >= 3` (`24h`) o `>= 5` (`7d`). |
| `DIAG-GAMMA-SUPPRESSION` (`ADVISORY`) | Caídas repetidas `>= 10%` del fondo combinadas con alarmas gamma por debajo del umbral nominal por vehículos estacionados apantallando los detectores. | `>= 3` caídas de fondo Y `>= 3` alarmas subumbral en `7d`. |
| `DIAG-GAMMA-HIGH-REPEAT` (`ADVISORY`) | Fallos repetidos Gamma Alta (`GH`) sin lluvia con recuperación rápida, agrupados por turno UTC de 8 horas (p. ej., interferencia de rayos X/NII cercana). | `GH >= 3` (`24h`) o `>= 5` (`7d`) volviendo a `+-5%` en `<= 5 min`. |
| `DIAG-NEUTRON-CORONA` (`MAINTENANCE`) | Ráfagas de picos de corona HV en un solo canal He-3 (piso `>= 8` cuentas y `>= 5x` hermanos) o elevación matutina por condensación (`04:00–08:00 UTC`) frente al mediodía. | `>= 5` picos en `>= 2h` (o `>= 8` en `1h`); razón mañana/mediodía `>= 1,35x` en `>= 2d` (`7d`). |
| `DIAG-NEUTRON-DRIFT` (`ADVISORY` / `MAINTENANCE`) | Cambio sostenido de tasa de neutrones en 14 días (con supresión por pares en sitios de `>= 4` carriles y mínimo absoluto en `nps`) o relación de Fano anómala prolongada (`> 3,0` o `< 0,15`). | Cambio `>= 25%` (`40%` Mantenimiento) Y `>= 0,30 nps`; o `>= 24` horas con Fano anómalo en `14d`. |
| `DIAG-RF-GAMMA-NEUTRON` (`MAINTENANCE`) | Alarmas simultáneas (`<= 5 s`) gamma + neutrón con conteo de neutrones concentrado en el pilar Maestro (`(n1+n2) >= 4 * (n3+n4)`), señal de diafonía RF/relé. | `>= 3` eventos simultáneos exclusivos del Maestro en `7d`. |
| `DIAG-TAMPER-FLAP` (`ADVISORY`) | Rebote rápido del interruptor de manipulación en un solo carril con permanencia breve; suprimido automáticamente durante cortes eléctricos del sitio. | `>= 5` transiciones con permanencia mediana `< 30 s` en `24h`. |
| `DIAG-POWER-LOSS-TAMPER` (`CRITICAL`) | Corte de energía CA del sitio (`>= 2` carriles en manipulación en `<= 30 s`), agotamiento de batería de respaldo en 5–9 h o autonomía degradada. | `>= 2` carriles simultáneos; supervivencia de batería `< 120 min` (ventana `7d`). |
| `DIAG-OCC-SPEED-ANOMALY` (`ADVISORY` / `MAINTENANCE`) | Sensor de ocupación inactivo (`0` en 48 h con pares activos), alarma permanente (`MAINTENANCE`), disparos fantasma `< 1 s`, velocidad ausente, velocidad modal alta (`> 100 km/h` excluidos) o tasa gamma elevada normalizada por NORM. | Alarma fija `>= 85%` (`24h`), fantasmas `>= 20` (`24h`), sin velocidad `>= 40%` (`7d`), velocidad modal `> 16 km/h`, tasa gamma `>= 3%` (`7d`). |
| `DIAG-CAM-OPTICS-OCR` (`MAINTENANCE`) | Cortes frecuentes o caída RTSP de cámara (filtrando reinicios simultáneos de varios carriles), baja luminancia nocturna IR (`>= 80%` en `>= 2` noches), caída de confianza OCR P50 o ráfagas de errores WebRelay. | `>= 6` cortes o `>= 900 s` sin conexión (`24h`), razón OCR `<= 0,75` vs. `6d`, errores WebRelay `>= 5` (`24h`). |
| `DIAG-MOBILE-STAB-BATT` (`ADVISORY` / `MAINTENANCE`) | Caída de autonomía en unidades móviles `RS-350`/`Kromek D5`, estabilización `K-40` lenta o pérdidas de enganche, deriva `K-40`/FWHM, desfase RTC o pérdida GPS `>= 50%`. | Autonomía `< 480 min` o caída `>= 30%` en `30d`; `stabP95 > 300 s`; `|K-40| >= 2%`; `|RTC| > 30 s`. |
| `DIAG-NET-CORRELATED-DROP` (`MAINTENANCE` / `CRITICAL`) | Caídas correlacionadas de `>= 3` carriles en `<= 3 s` (`CRITICAL` con `>= 5` carriles o fallo NIC), reducción de velocidad o errores de hardware RX/TX en NIC (separados de descartes RX benignos), desfase NTP, atascos SMB Cargo UFF o cortes de túnel. | Errores hardware NIC `>= 100` (`24h`), `|NTP| > 500 ms`, latencia UFF `> 5000 ms`, caídas de túnel `>= 6` (`24h`). |
| `DIAG-HOST-STORAGE-THERMAL` (`MAINTENANCE` / `CRITICAL`) | Desgaste SMART o errores de medios en SSD NVMe/USB, recorte térmico CPU, uso de disco o proyección de llenado al `85%`, copia vencida (`> 48h`) o caducidad TLS. | Desgaste SMART `>= 80%`, disco `>= 85%`, proyección `<= 30d`, recorte `>= 3h` (`24h`), TLS `<= 30d`. |
| `DIAG-UPS-POWER-QUALITY` (`MAINTENANCE` / `CRITICAL`) | Fallo `replaceBattery` del UPS (`CRITICAL`), subtensiones (`< 105 V`), pasos repetidos a batería o pérdida de autonomía en `30d` (`CRITICAL` al `>= 50%`). | `>= 5` subtensiones (`30d`), `>= 3` cortes (`7d`) o `>= 5` (`30d`), caída de autonomía `>= 30%` (`30d`). |
| `DIAG-CONFIG-OR-REBOOT` (`ADVISORY` / `MAINTENANCE`) | Reducción de máscara de canales `SG2` (`MAINTENANCE`), cambios de parámetros, reinicios aislados de mediodía o desfase del reloj de medianoche; filtra reinicios coordinados de `>= 3` carriles. | Reinicio de sitio `>= 3` carriles, desfase reloj `15–120 min`, `>= 3` reinicios aislados (`7d`) eleva a `MAINTENANCE`. |
| `DIAG-GAMMA-SEASONAL` (`ADVISORY` / `MAINTENANCE`) | Estabilidad estacional e interanual (hasta `120` meses): deriva interanual en ventana tranquila previa al amanecer (`02:00–05:00` local), amplitud estacional anual excesiva o creciente, o degradación interanual del Fano estacionario a 1 Hz en horas pico (`12:00–16:00` local) con normalización por pares. | Deriva YoY `>= 10%` (`18%` Mantenimiento); amplitud anual `> 25%` (`35%` o `>= 3x` pares Mantenimiento) o ensanchamiento YoY `>= 8 pp`; delta Fano pico YoY `>= +0,40` y `>= 1,60` (`>= 9` meses limpios / `>= 2` meses YoY emparejados). |

Para consultar fórmulas completas, salvaguardas contra falsos positivos, límites ajustables `[min, max]` y plantillas `ServiceLoader` de Capa 1 y Capa 2, consulte la [Guía para desarrolladores de salud predictiva de subsistemas](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md). OSCAR valida de forma continua estas reglas integradas en CI mediante un **Verificador Monte Carlo de Poisson de referencia** en 24 carriles simulados y 9 arquetipos de fallo (`100%` de detección de fallos inyectados y `0` falsos positivos en carriles sanos).

![Pestaña Incidencias de mantenimiento en Estado de salud mostrando los controles de clasificación masiva, una tarjeta desplegada de deriva de fondo gamma con la etiqueta Verificado mejorado y la tabla de verificación antes y después del mantenimiento](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/62-predictive-subsystem-health-issues.png)

![Pestaña Matriz de flota y móviles mostrando la matriz de salud de 50 carriles en los últimos 14 días](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/63-predictive-subsystem-health-fleet-matrix.png)

![Pestaña Host, energía y reglas mostrando telemetría de solo lectura de hardware y almacenamiento con desglose en vivo de ext4 activo y espacio recuperable del VHDX de WSL 2 en Windows 11, el aviso de guía de mantenimiento en Windows, el estado del certificado HTTPS y la Consola de administración sin SSH](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/64-predictive-subsystem-health-infrastructure.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#37, 70s): Diagnosticar salud predictiva de subsistemas, verificación post-mantenimiento y matriz de flota</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/37-predictive-subsystem-health.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/37-predictive-subsystem-health.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/37-predictive-subsystem-health.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/37-predictive-subsystem-health.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/37-predictive-subsystem-health.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

#### Supervisión nativa de SAI/UPS y alertas activas de corte eléctrico

Cuando la supervisión de UPS del host está configurada, **Estado de salud** (`/health`) muestra una tarjeta en vivo **Alimentación SAI (UPS)** que lee instantáneas de energía publicadas por el servidor mediante un montaje seguro de solo lectura (sin escalada de privilegios en contenedores). Las instalaciones sin UPS configurado permanecen en estado `UNCONFIGURED` y **no muestran nada** en `/health` ni en la barra superior.

- **`ONLINE` (`En línea (corriente CA)`):** Muestra una tarjeta discreta en `/health` con el porcentaje de batería, autonomía estimada, porcentaje de carga y la sección desplegable **Detalles de telemetría y política de apagado del UPS** (modelo, nombre del UPS, controlador, voltaje de entrada, apagado automático, umbrales de batería/autonomía, apagado del servidor y último latido).
- **Estados de alerta activa (`ON_BATTERY`, `LOW_BATTERY`, `SHUTTING_DOWN`, `COMMS_LOST`, `STALE`):** Activan una franja global compacta **Alerta de energía UPS** en la parte superior de todas las páginas de OSCAR Viewer y resaltan la tarjeta **Alimentación SAI (UPS)** en `/health` (junto con avisos de **Sobrecarga** o **Reemplazar batería** cuando el UPS los informa). Si la telemetría del host deja de actualizarse durante más de `90 s`, OSCAR eleva automáticamente el estado a `STALE` (`Telemetría desactualizada`), conservando siempre un aviso activo de `SHUTTING_DOWN`.
- **CLI del host y apagado controlado seguro para la base de datos:** Configure y verifique la supervisión desde el directorio de despliegue con `sudo bash oscar.sh ups configure|status|shutdown --dry-run|simulate` (Ubuntu/Linux) o `.\oscar.bat ups configure|status|shutdown -DryRun|simulate` (Windows 11). Tanto `shutdown --dry-run` / `-DryRun` como `simulate` son comandos de verificación seguros que nunca detienen contenedores ni apagan el servidor. Ante una batería baja real, el agente publica `SHUTTING_DOWN`, detiene los servicios auxiliares y la pasarela, vacía OSCAR ordenadamente mientras PostgreSQL permanece activo, ejecuta `CHECKPOINT;` en PostgreSQL, detiene PostgreSQL, sincroniza discos y apaga opcionalmente el servidor. El estado redactado del UPS también se incluye automáticamente en los paquetes de soporte.

![Panel de estado Alimentación SAI (UPS) y detalles de telemetría en Estado de salud](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/60-ups-health-status-panel.png)

![Franja global Alerta de energía UPS durante funcionamiento con batería](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/61-ups-power-loss-alert-banner.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#36): Configurar supervisión nativa de UPS, alertas de corte eléctrico y apagado controlado</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/36-ups-monitoring-and-controlled-shutdown.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/36-ups-monitoring-and-controlled-shutdown.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.8 Usar una estación con vista operativa

Abra `https://<host-oscar>/?view=<clave>` o `https://<host-oscar>/view/<clave>`. OSCAR conserva la clave al navegar y limita carriles, eventos, mapas, notificaciones, informes, transferencia de alarmas y Estado de salud a los carriles asignados. La URL raíz sin ámbito carga todos los carriles. Las claves no válidas y las vistas sin carriles fallan de forma cerrada y no cargan datos.

Las vistas operativas separan la presentación de estaciones; no son un límite de autorización. Use autenticación OSCAR y controles de red cuando deba restringirse el acceso.

<details class="oscar-video-guide">
  <summary>Videoguía (#10, 11.4s): Delimitar carriles por estación mediante Vistas Operativas seguras</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/10-operational-views-scoping.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/10-operational-views-scoping.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/10-operational-views-scoping.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/10-operational-views-scoping.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/10-operational-views-scoping.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.9 Ver el vídeo en directo de un carril

Abra **Detalles del carril** para un carril que tenga una cámara configurada. Al principio, el panel muestra **Preparando el vídeo en directo… esperando un fotograma clave.** mientras OSCAR crea una lista de reproducción HLS decodificable (iniciada inmediatamente desde una caché GOP alineada por fotograma clave cuando el flujo ya está activo). Con una cámara compatible, la reproducción suele comenzar dentro del intervalo entre fotogramas clave de la cámara —de uno a dos segundos— más la latencia normal de la red y del navegador. Junto al vídeo en directo, puede activar **Mostrar detectores individuales** para ver los detectores gamma (`G1`–`G4+`) combinados en un gráfico y los de neutrones (`N1`–`N4+`) en otro, o activar **Gráficos separados (Accesibilidad)** para dividir cada detector en su propio gráfico.

La cámara debe proporcionar vídeo H.264 con un GOP cerrado y un fotograma IDR/clave cada uno o dos segundos. Un GOP abierto o más largo puede retrasar el inicio o impedir que el primer segmento se decodifique de forma independiente.

Cuando una cámara dispone de un subflujo de bajo ancho de banda configurado, el reproductor en directo muestra el selector **Calidad del vídeo** (**Auto** / **Alta** / **Baja**). **Auto** se adapta sin interrupciones entre el flujo principal y el subflujo en enlaces celulares o WAN débiles sin transcodificación por software en el servidor, y vuelve automáticamente al flujo principal si el subflujo es inaccesible. Durante breves pausas en redes celulares o WAN, OSCAR mantiene visible el último fotograma bajo la insignia no bloqueante **Almacenando en búfer el vídeo en directo…** en lugar de vaciar el reproductor.

La grabación de alarmas aplica el mismo requisito de fotograma clave. Un comando `OPEN` queda pendiente durante cinco segundos como máximo, hasta que la generación de grabación actual haya multiplexado correctamente su primer fotograma clave; los paquetes que comienzan en medio de un GOP se descartan. Un `CLOSE` de una ocupación muy breve espera detrás de ese `OPEN` y, cuando corresponde, la decisión acotada de alarma/guardado de OSCAR. El temporizador de vigilancia de comandos de cada cámara comienza solo después de que finalicen ambas esperas y se envíe realmente la operación a la cámara; ninguno de esos periodos de espera se considera una falla de la cámara. Si el fotograma clave no llega, o la grabadora se detiene o falla, OSCAR cancela esa generación y elimina su archivo parcial oculto en vez de adjuntar al evento un MP4 vacío o no decodificable. Si una alarma no tiene vídeo, compruebe que el intervalo entre fotogramas clave H.264 sea de cinco segundos o menos.

Si se agota la recuperación automática limitada, el panel muestra **No se pudo reproducir el vídeo en directo.** Compruebe que la cámara y la red estén disponibles y seleccione **Reintentar**. Este botón detiene el intento anterior e inicia uno nuevo; no requiere restablecer ni reiniciar OSCAR, volver a importar carriles ni eliminar el estado de la aplicación o los volúmenes de Docker.

<details class="oscar-video-guide">
  <summary>Videoguía (#11, 12.0s): Inspeccionar vídeo en vivo del carril y curvas gamma/neutrones</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/11-live-lane-video-and-charts.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/11-live-lane-video-and-charts.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/11-live-lane-video-and-charts.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/11-live-lane-video-and-charts.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/11-live-lane-video-and-charts.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 8.10 Paneles personalizados opcionales de widgets (`/dashboards`)

Abra **Paneles personalizados** (`/dashboards`, identificado por el **icono de mosaico personalizable (`+` en cuadrícula)** en el menú lateral izquierdo) para crear espacios de trabajo opcionales con múltiples widgets mientras las rutas principales de OSCAR (`/`, `/event-log`, `/event-details`, `/lane-view`, `/health`, `/map`, `/national-view`, `/report`) permanecen intactas:

1. **Plantillas iniciales y edición de diseño:** Inicie un panel desde **Muro multicarril**, **Resumen de alarmas y mapa**, **Resumen estadístico**, **Panel** o **Panel en blanco** (o pulse **Añadir panel**), y use **Editar diseño** para arrastrar, redimensionar, configurar y bloquear widgets en cuadrículas adaptables de `12`/`8`/`4` columnas.
2. **Aislamiento por ámbito e importación/exportación JSON:** Los diseños se guardan por separado para cada operador autenticado y **Vista operativa** activa. Use **Importar / Exportar** para descargar definiciones JSON o importar archivos JSON validados de `<= 512 KiB` (**Combinar** o **Reemplazar todos**).
3. **Salvaguardas de escala para 50 carriles:** Cada panel limita los flujos en vivo a `<= 4` widgets de vídeo y `<= 6` gráficos de conteo. **Estadísticas de alarmas** admite actualización manual (`0 s`) o automática `>= 60 s` (`300 s` predeterminado), las tablas de alarmas/eventos personalizadas aíslan su estado respecto al Panel principal y el audio global de alarma permanece activo en `/dashboards` y en todas las rutas.

![Espacio de trabajo y plantillas iniciales de Paneles personalizados de widgets](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/56-custom-dashboards-workspace.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#32): Crear, delimitar y exportar Paneles personalizados de widgets (/dashboards)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/32-custom-widget-dashboards.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/32-custom-widget-dashboards.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/32-custom-widget-dashboards.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/32-custom-widget-dashboards.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/32-custom-widget-dashboards.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 9. Estadísticas nacionales

![Estadísticas nacionales](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/30-national-statistics.png)

En la página **Nacional** (`/national-view`, identificada por el **icono de red de nodos conectados**), una fila por nodo muestra **ID de nodo**, alarmas Gamma, Neutrón y combinadas, ocupaciones, manipulación, fallos Gamma, fallos Neutrón y fallos totales. Columnas/Filtros/Densidad ajustan la tabla.

1. Elija **Todo el tiempo**, **Últimos 30 días**, **Últimos 7 días**, **Últimas 24 horas** o **Rango personalizado**.
2. Para personalizado, introduzca inicio y fin; el fin no puede preceder al inicio.
3. Pulse **Actualizar estadísticas**. OSCAR ordena a cada flujo de control del Servicio OSCAR generar el rango. Las fechas explícitas solo se envían para Personalizado.
4. Espere y revise cada nodo. Un cero no demuestra por sí solo que el nodo respondió; investigue errores de control/conexión.

Los rangos predefinidos se almacenan en caché para cambio rápido y se recargan tras actualizar. El resultado depende del calendario estadístico, datos retenidos, relojes y red de cada nodo.

- **Pestaña Analítica operativa (`/national-view?tab=analytics`):** Consulte hasta `120` meses (`10` años) de tráfico, tasas exclusivas de alarmas, SLA de disponibilidad de RPM y cámaras con 3 decimales (`99.x%`), mapas de calor de turnos `24×7` y cumplimiento de velocidad `> 8 kph` desde resúmenes mensuales cerrados en caché (exporte libros completos en la Sección 10).
- **Pestaña Supervisión de operadores (`/national-view?tab=oversight`):** Los administradores y las cuentas de servicio de federación autorizadas revisan el resumen por puerto, seis tarjetas KPI (incluidas las **Liberaciones masivas de neutrones**), la latencia de clasificación inicial por operador, cuentas activas e históricas, salvaguardas de adjudicación masiva e indicadores de atención mediante `GET /sensorhub/oscar/diagnostics/operator-assessment`.
- **Pestaña Comparativa de flota (`/national-view?tab=benchmark`):** El resumen `/sensorhub/oscar/diagnostics/national-summary` de cada sitio incluye tendencias normalizadas de fiabilidad de equipos y firmware móvil junto con la comparativa multi-sitio voluntaria sin conexión (`POST /sensorhub/oscar/diagnostics/fleet-benchmark/aggregate`, validada por la puerta de redacción de privacidad sin PII).

![Pestaña Supervisión de operadores en Vista nacional mostrando el resumen de supervisión por puerto, seis tarjetas KPI incluyendo liberaciones masivas de neutrones y el cuadro de mando por operador con cuentas activas e históricas e indicadores de atención](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/65-operator-assessment-oversight.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#38, 44s): Auditar evaluación de operadores, salvaguardas de adjudicación masiva e informes de supervisión</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/38-operator-assessment-and-bulk-oversight.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/38-operator-assessment-and-bulk-oversight.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/38-operator-assessment-and-bulk-oversight.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/38-operator-assessment-and-bulk-oversight.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/38-operator-assessment-and-bulk-oversight.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Pestaña Analítica operativa en Vista nacional mostrando la vista de 10 años (120 meses) con total de ocupaciones y tasa de alarmas, SLA de disponibilidad de RPM y cámaras, y el gráfico de tendencia de tráfico y tasa de alarmas (2017-01 a 2026-12)](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/66-operational-analytics-multi-year.png)

![Pestaña Comparativa de flota en Vista nacional mostrando la carga voluntaria sin conexión de archivos JSON de otros sitios validada por la puerta de redacción de privacidad sin PII y las tablas comparativas por modelo de portal y firmware móvil por cada 1.000 horas](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/67-fleet-benchmark-cross-site.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#39, 51.5s): Analizar analítica operativa multianual, SLA de disponibilidad y comparativas de flota entre sitios</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/39-multi-year-operational-analytics-and-fleet-benchmarking.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/39-multi-year-operational-analytics-and-fleet-benchmarking.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 10. Generación de informes

![Generador de informes](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/31-report-generator.png)

El **Generador de informes** (`/report`, identificado por el **icono de gráfico de barras**) genera informes actualizados en el bucket `reports` del nodo seleccionado (`PDF`, `CSV`, `JSON` o `Excel (.xlsx)`). El panel derecho muestra el PDF integrado o una vista previa tabular interactiva con descarga directa, y los administradores disponen además del acceso rápido a **Exportar fiabilidad de flota**.

1. Seleccione **Nodo** y **Ámbito del informe** (**Nodo completo**, **Vista operativa** o **Carriles específicos**).
2. Seleccione el **Tipo de informe**:
   - **RDS Site (`RDS_SITE`)**: resumen ejecutivo del sitio, tasas de ocupación y alarmas, desglose de disposiciones automáticas (`EML Suppressed (9999)`, `Extended Occupancy Gamma Alarm (9998)` y `Operator Review Required`), desglose de fallos, capacidad de almacenamiento y tabla resumen por carril (sin tablas duplicadas).
   - **Lane (`LANE`)**: indicadores operativos por carril, tasas de alarmas y disposiciones automáticas (`9998`/`9999`), desglose de fallos y serie temporal diaria para el ámbito seleccionado.
   - **Event (`EVENT`)**: seleccione **Alarmas y ocupaciones**, **Alarmas** o **Estado de salud** (`Gamma High`, `Gamma Low`, `Neutron High`, `Tamper`) para generar gráficos, tablas temporales y matrices **UpSet** de co-ocurrencia. Las categorías con ocupaciones aparecen primero y las intersecciones `SNM Present` poco frecuentes se agrupan en una columna carmesí **`Other SNM`** para igualar exactamente el total `SNM`.
   - **Adjudication (`ADJUDICATION`)**: comienza con las tablas sumadas de **Todos los carriles seleccionados (`ALL_LANES`)** (**Disposición** y **Resultados de isótopos**) para todo el ámbito seleccionado, seguidas del desglose individual de **Disposición** y **Resultados de isótopos** de cada carril.
   - **Adjudication Details Extract (`ADJUDICATION_DETAILS`)**: extracto detallado línea por línea de las adjudicaciones enviadas (`Hora de envío`, `Carril`, `Usuario`, `Conteo de ocupación`, `Código de adjudicación`, `Comentarios`, `Inspección secundaria`, `Isótopos`, `ID de vehículo`, `Rutas de archivo` e `ID de ocupación`).
   - **Vehicle Incident Report (`VEHICLE_INCIDENT`)**: expediente consolidado de múltiples pasadas para un ID de vehículo normalizado (contenedor ISO 6346 o matrícula en adjudicaciones y lecturas OCR, incluidas pasadas opcionales en nodos remotos federados). Combina indicadores clave, comparación cronológica entre conteo global y secundario espectroscópico RS-350, gráficos superpuestos gamma/neutrón, hallazgos EML y WebID, fotogramas/recortes OCR e historial completo de adjudicaciones.
   - **Estado de subsistemas e historial de mantenimiento (`SUBSYSTEM_HEALTH`)**: informe de fiabilidad a largo plazo que resume indicadores de mantenimiento activos e históricos (`DIAG-...`), disponibilidad e indicadores de línea base por carril, unidades espectroscópicas móviles, estado del servidor/UPS, anotaciones de mantenimiento y **Verificación automática antes/después de mantenimiento** con deltas y escalado. Lee directamente de fragmentos mensuales acotados sin ejecutar consultas DuckDB en `PDF`, `CSV`, `JSON` y `Excel (.xlsx)`.
   - **Evaluación de operadores (`OPERATOR_ASSESSMENT`)**: informe de supervisión en flujo en 4 formatos (hojas `Summary`, `Operators` y `Bulk Batches` en `.xlsx`) que resume la latencia de clasificación inicial por operador, las distribuciones de disposiciones, las salvaguardas de adjudicación masiva, los avisos de atención y la clasificación inicial frente a readjudicaciones y revisiones de supervisores. Lee resúmenes mensuales compactos sin abrir sesiones DuckDB.
   - **Analítica operativa multianual (`OPERATIONAL_ANALYTICS`)**: informe analítico multianual en flujo en 4 formatos (hojas `Site Summary`, `Trend Series`, `Lane SLA &amp; Speed`, `24x7 Shift Heatmap` y `Speed Distribution` en `.xlsx`) con tráfico, desglose exclusivo de alarmas, SLA de disponibilidad de RPM/cámaras con 3 decimales (`99.x%`), mapa de calor de turnos `24×7` y cumplimiento de velocidad `> 8 kph` (excluyendo artefactos `> 100 kph`). Lee resúmenes mensuales cerrados en caché sin crecimiento de índices SQL ni sesiones DuckDB.
3. Seleccione el **Formato de exportación**: **PDF**, **CSV**, **JSON** o **Excel (`.xlsx`)**.
4. Elija **Últimas 24 horas**, **7 días**, **30 días**, **Este mes** o **Rango personalizado** con ambas fechas válidas.
5. Pulse **Generar informe** y mantenga la página abierta hasta que finalice. Revise el PDF integrado o la vista previa tabular interactiva (`CSV`, `JSON`, `Excel (.xlsx)`) y utilice **Descargar** (en archivos multianuales muy grandes la vista previa muestra un aviso de tamaño mientras **Descargar** entrega siempre el archivo completo).

### Límites multianuales y comportamiento por formato

- **Exportaciones completas multianuales (`CSV`, `JSON` y `Excel (.xlsx)`):** Transmiten en flujo continuo todas las filas coincidentes a lo largo de varios años (incluidos extractos de 10 años de `ADJUDICATION` y `ADJUDICATION_DETAILS`) con **cero truncamiento**.
- **Límite imprimible de `PDF` (`10.000` filas de detalle):** Para mantener los archivos PDF imprimibles y ágiles, las tablas detalladas en PDF tienen un tope de **`10.000` filas**. Cuando se supera ese límite, el PDF incluye un aviso claro que indica al operador exportar en **`CSV`**, **`JSON`** o **`Excel (.xlsx)`** para obtener el conjunto completo.
- **Agrupación mensual automática en PDF multianuales de `Event` (`EVENT`):** Cuando un informe `EVENT` en PDF abarca varios años, OSCAR agrupa automáticamente las series diarias en **resúmenes mensuales** para mantener los gráficos y tablas claros y legibles.

Cada solicitud genera un archivo nuevo y sobrescribe cualquier informe previo con los mismos parámetros para incluir de inmediato las ocupaciones o adjudicaciones recientes. Solo se informan datos conservados.

<details class="oscar-video-guide">
  <summary>Videoguía (#16, 19.6s): Analizar estadísticas nacionales y generar informes multiformato</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/16-national-statistics-and-reports.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/16-national-statistics-and-reports.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/16-national-statistics-and-reports.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/16-national-statistics-and-reports.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/16-national-statistics-and-reports.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 11. Federación de nodos

![Federación de nodos](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/32-node-federation.png)

**Servidores / Nodos** (`/servers`, identificado por el **icono de nube**) permite consultar varios servidores. El nodo local derivado del navegador es predeterminado y no se puede eliminar; los remotos se añaden, editan o eliminan.

### 11.1 Añadir o editar un nodo

1. Introduzca un **Nombre** único y la **Dirección** del nodo (nombre de host o IP, sin `http://` ni `https://`).
2. Indique el **Puerto** (`443` mediante la pasarela HTTPS estándar o en modo Token de federación; `8282` si conecta directamente a un puerto HTTP sin proxy).
3. Indique el **Endpoint de Connected Systems API** (predeterminado `/api`, añadido a `/sensorhub`).
4. Active **Conexión segura** para HTTPS/WSS/MQTTS siempre que el destino admita TLS; el certificado debe coincidir con la dirección.
5. Seleccione el **Método de autenticación** (o pulse **Usar token de federación (`oscar_fed_...`)**, o abra `/servers?auth=bearer` desde **Usuarios y acceso -> Tokens de federación**):
   - **Sesión interactiva del navegador (Cookie / Passkey / SSO)** (predeterminado): introduzca usuario y contraseña una vez para crear una cookie `HttpOnly` opaca; la contraseña se descarta tras autenticar.
   - **Token de servicio de federación (`oscar_fed_...`)** (recomendado para Vista Nacional y Búsqueda multipasada desatendidas): emita un token `Viewer` u `Operator` en el nodo remoto y péguelo aquí. Pegar un token `oscar_fed_...` activa automáticamente el modo Token + HTTPS `443` y autentica tanto las solicitudes HTTP como los flujos MQTT sin compartir contraseñas personales.
   - **Nodo solo Basic**: úselo únicamente con servidores OpenSensorHub heredados sin sesiones ni tokens; las credenciales permanecen solo en memoria hasta recargar.
6. Pulse **Añadir nodo** o **Guardar**. Primero se prueba el endpoint completo; un nodo inaccesible o no autorizado no se guarda. **Cancelar** abandona los cambios.

Se guardan nombre, red, TLS/modo y mapa, nunca usuario ni contraseña; las entradas antiguas también se limpian al cargarse. Nombres duplicados y pares dirección/puerto duplicados se rechazan. **Eliminar** solo quita el remoto de este navegador, no borra el servidor ni sus datos.

### 11.2 Verificar la federación

1. Confirme que el nodo aparece en **Nodos** sin errores.
2. Abra Panel/Eventos y verifique que los carriles y ocupaciones muestran el nombre del nodo remoto.
3. Abra Nacional y actualice las estadísticas; cada nodo accesible debe mostrar su fila.
4. Genere un informe del nodo y abra un evento con multimedia para comprobar API, control, bucket y medios.
5. Tras recargar el navegador, confirme que los nodos con sesión reconectan; vuelva a introducir credenciales solo para nodos Basic. El remoto debe permitir origen, CORS, rutas, WebSocket/MQTT, permisos y confianza TLS.

<details class="oscar-video-guide">
  <summary>Videoguía (#08, 16.9s): Iniciar sesión en OSCAR Viewer, cambiar idioma y gestionar nodos</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/08-viewer-signin-language-and-nodes.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/08-viewer-signin-language-and-nodes.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/08-viewer-signin-language-and-nodes.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/08-viewer-signin-language-and-nodes.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/08-viewer-signin-language-and-nodes.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### 11.3 Búsqueda multinodo de vehículos, informes consolidados y revocación de usuarios SSO

- **Búsqueda y reportes entre sedes:** Con nodos remotos conectados mediante tokens `oscar_fed_...`, **Eventos -> Comparar pasadas** correlaciona contenedores ISO 6346 y matrículas en todos los portales simultáneamente. En **Generador de informes**, marcar **Incluir pasadas correlacionadas de nodos federados** en **Informe de incidente de vehículo (`VEHICLE_INCIDENT`)** produce un expediente único (`PDF`, `CSV`, `JSON` o `Excel (.xlsx)`) identificando el nodo y carril de cada cruce.
- **Revocación centralizada inmediata:** En despliegues con [`ORNL/oscar-federation-hub`](https://github.com/ORNL/oscar-federation-hub), deshabilite o elimine la cuenta en Authentik (**Directory -> Users**). El acceso remoto se bloquea de inmediato en la pasarela sin retraso de sondeo, y puede eliminar cualquier fila en caché en **Usuarios y acceso -> Usuarios y roles** (las Passkeys locales siguen funcionando de forma independiente en la LAN).

![Búsqueda y comparación multinodo de vehículos](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/41-multi-node-vehicle-search.png)

![Informe consolidado multinodo de incidente de vehículo](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/42-multi-node-incident-report.png)

![Revocación completa de usuarios SSO](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/43-sso-user-revocation.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#20, 28.4s): Federar nodos multisede, buscar vehículos entre portales y generar informes</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/20-multi-node-federation-vehicle-search-and-report.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/20-multi-node-federation-vehicle-search-and-report.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Videoguía (#21, 24.0s): Incorporar usuarios SSO Passkey en Authentik y revocar acceso completo</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/21-federated-sso-passkey-onboarding-and-revocation.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/21-federated-sso-passkey-onboarding-and-revocation.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 12. Retención de datos y almacenamiento

OSCAR 4.6.7 (Empanada) emplea una arquitectura de almacenamiento por niveles sobre PostgreSQL 19.0 + PostGIS 3.7.0 y Apache Parquet V2 diseñada para 10 años de operación continua con 50 carriles:

- **Almacenamiento por niveles PostgreSQL y Parquet (`PARQUET_PRIMARY`):** `PARQUET_PRIMARY` es el único modo de almacenamiento de OSCAR 4.6.7 (el entorno práctico efímero también funciona en `PARQUET_PRIMARY` con el archivado frío desactivado). Las salidas operativas, probatorias y de detectores móviles llegan a ventanas activas de 30 minutos en PostgreSQL y se archivan automáticamente en archivos Apache Parquet V2 comprimidos cinco minutos después del cierre de cada ventana, separando la telemetría de escritura única de los archivos de eventos compactados y buscables (`RAW_EVENTS` -> `DAILY_EVENTS` -> `MONTHLY_EVENTS`). Tras verificar exactamente el conteo de filas y la integridad, las particiones temporales se eliminan automáticamente para mantener ligera la base de datos. Las adjudicaciones y readjudicaciones de eventos archivados se registran sin reescribir los archivos Parquet históricos, y toda eliminación valida previamente la propiedad, la integridad y las retenciones legales vigentes con fallo seguro.
- **Diario directo de archivos diarios:** Cada controlador RPM registra los mensajes brutos de forma síncrona en un diario binario recuperable ante fallos y publica cada día cerrado como CSV inmutable con manifiesto SHA-256. El archivo diario fluye directamente al diario sin triple almacenamiento en PostgreSQL ni en Parquet, y tanto **Detalles del evento** como **Vista de carril** muestran sin cortes la jornada en curso y los días cerrados (incluidos los cruces de medianoche). Los segmentos sellados se conservan durante 30 días tras su publicación verificada, con puerta opcional de confirmación de copia de seguridad (`requireBackupBeforeSealedJournalDeletion`). La retención de la base de datos nunca sustituye a este diario.
- **Vídeo retenido de alarmas y medios de 5 fotogramas:** Cada grabación queda vinculada a su carril, cámara, marca temporal y generación exactas; las grabaciones fallidas, sin alarma o parciales se descartan limpiamente en lugar de reutilizarse. Los clips de alarma elegibles se convierten de forma asíncrona en cinco JPEG verificados (véanse las secciones 4.3 y 4.4 para tiempos y umbrales de presión), conservan el MP4 original durante 24 horas de gracia y podan los fotogramas secundarios tras 30 días preservando el fotograma central (`frame-03.jpg`). La limpieza por presión solo elimina conjuntos multimedia elegibles completos y nunca borra archivos diarios, informes, adjudicaciones, retenciones legales ni archivos Parquet.
- **Resúmenes de salud predictiva, operadores y analítica (`<stateDir>/subsystem-health/`):** Los resúmenes horarios acotados `O(1)`, la caché de analítica operativa mensual cerrada (`operational-analytics-cache.v1.json.gz`), los resúmenes mensuales compactos de operadores, las anotaciones de servicio y el estado de indicadores se guardan en JSON atómicos y fragmentos NDJSON comprimidos (`YYYY-MM.ndjson.gz`), con cero índices SQL crecientes y cero sesiones DuckDB en consultas interactivas o informes.
- **Copias de seguridad, actualizaciones y apagado controlado:** Las copias gestionadas por OSCAR están desactivadas por defecto; los sitios que requieran una instantánea gestionada pueden optar por el modo `single` en una ruta absoluta dedicada (custodiando aparte la clave de cifrado). Use exclusivamente el lanzador de la versión (`archive status`, `archive verify`, retenciones, exportación portátil, purga con token y `backup`/`backup-verify` en modo `single`); nunca borre manualmente archivos catalogados. Los sitios piloto anteriores a 4.0 realizan una instalación nueva con `oscar init`, mientras que todas las versiones `4.0.x -> 4.x -> 5.x` se actualizan limpiamente en el sitio con reversión automática. Utilice siempre el lanzador para `stop` y `restart` (nunca `docker compose stop`/`restart` sin ámbito) para detener primero la pasarela, vaciar OSCAR mientras PostgreSQL sigue disponible y detener PostgreSQL al final; el apagado controlado por UPS sigue la misma secuencia ordenada más un `CHECKPOINT;` explícito de PostgreSQL.
- **Listados de buckets seguros a escala:** El Servicio de buckets aplica paginación acotada por cursor y expone cabeceras de tamaño y truncamiento (`X-OSCAR-Truncated`, `X-OSCAR-Object-Size`), rechazando con HTTP `400` listados completos sin prefijo en buckets de alta cardinalidad (`videos`, `dailyfiles`, `ocr`) para que archivos multianuales nunca agoten la memoria del servidor.

Antes de modificar retención, base de datos, rutas, modo de copia o **Eliminar datos al eliminar el carril**, confirme las políticas de evidencia, privacidad, retención legal, recuperación y destrucción de registros. Las guías de almacenamiento empaquetadas en `documentation/` son los procedimientos de referencia.

<details class="oscar-video-guide">
  <summary>Videoguía (#01, 11.2s): Inicializar despliegue de OSCAR, credenciales de administrador y TLS</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/01-deployment-init-and-credentials.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/01-deployment-init-and-credentials.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/01-deployment-init-and-credentials.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/01-deployment-init-and-credentials.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/01-deployment-init-and-credentials.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Videoguía (#02, 12.8s): Actualizar OSCAR en un directorio de versión limpio</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/02-clean-directory-upgrade.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/02-clean-directory-upgrade.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/02-clean-directory-upgrade.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/02-clean-directory-upgrade.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/02-clean-directory-upgrade.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Videoguía (#03, 11.4s): Verificar archivos Parquet de nivel frío y copia de seguridad instantánea</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/03-archive-and-snapshot-backup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/03-archive-and-snapshot-backup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/03-archive-and-snapshot-backup.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/03-archive-and-snapshot-backup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/03-archive-and-snapshot-backup.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

Abra **Copias USB** (`/usb-backups`, identificada por el **icono de tridente USB**) para supervisar unidades USB NVMe continuas y ocasionales y ejecutar su expulsión segura. Abra **Extensiones de ejecución** (`/extensions`, **icono de pieza de rompecabezas**) para gestionar paquetes OCR, mapas base `.pmtiles` en **Mapa** (`/map`, **icono de marcador de mapa**), recursos Carga NII y paquetes `.json` o complementos SPI `.jar`/`.zip` de **Mantenimiento predictivo**. También puede ajustar las 20 reglas directamente en el **Editor visual de umbrales de las 20 reglas** (`/extensions?tab=diagnostics`, persistente en `/var/lib/oscar/extensions/diagnostics/` con restablecimiento en un clic).

**Administración del anfitrión sin SSH (`/health?tab=infrastructure` y `/sensorhub/oscar/host-admin/*`):** Cuando está activo el agente anfitrión desacoplado (`oscar-host-admin.sh` en Ubuntu 24.04/26.04 LTS o `oscar-host-admin.ps1` en Windows 11 + WSL 2), los administradores ejecutan **19 operaciones autorizadas** directamente desde **Estado de salud -> Servidor, energía y reglas** sin SSH y con **cero acceso a `docker.sock`**. Cubren política y simulacro UPS (`ups-status`, `ups-configure`, `ups-disable`, `ups-dry-run`), descarga de CA raíz TLS y renovación SAN (`tls-refresh`), y verificación de archivo más retenciones legales (`archive-status`, `archive-verify`, `archive-hold-list`, `archive-hold-create`, `archive-hold-release`). Incluyen además comprobación y salud del anfitrión (`host-check`, `host-health-refresh`), registros redactados (`container-logs`), descubrimiento de sensores de solo lectura (`discover-devices`), registro en Hub Zero-Trust (`remote-access-status`, `remote-access-enroll` con aislamiento efímero `0600`) y control del proxy RPM para CAS (`rpm-proxy-status`, `rpm-proxy-restart`, `rpm-proxy-stop`). En equipos Ubuntu Linux, `/health?tab=infrastructure` también muestra el espacio libre en `/boot`, las actualizaciones de seguridad pendientes de Ubuntu y Docker CE, el estado de reinicio requerido, la antigüedad de la caché APT y la fecha EOL de Ubuntu LTS, y añade acciones exclusivas de Linux (`os-patch-check`, `os-patch-apply` con espera inactiva, confirmación `PATCH` y protección LUKS2/TPM2, y `os-patch-export-manifest`) respaldadas por `sudo bash oscar.sh os-patch` (con paquetes sin conexión verificados por GPG para sitios aislados). Las operaciones destructivas o de inicialización permanecen exclusivamente en la CLI del anfitrión.

![Gestor de copias de seguridad USB NVMe continuas y ocasionales](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/45-usb-backups-manager.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#24, 16.7s): Gestionar copias USB NVMe continuas y ocasionales y expulsión segura</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/24-continual-and-occasional-usb-backups.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/24-continual-and-occasional-usb-backups.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/24-continual-and-occasional-usb-backups.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/24-continual-and-occasional-usb-backups.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/24-continual-and-occasional-usb-backups.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Centro de extensiones de ejecución y paquetes regionales](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/46-runtime-extensions-hub.png)

![Mapa base regional .pmtiles sin conexión en la vista Mapa](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/47-offline-pmtiles-basemap.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#25, 20.7s): Intercambiar paquetes OCR y mapas regionales .pmtiles sin conexión</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/25-pluggable-runtime-extensions-and-pmtiles.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/25-pluggable-runtime-extensions-and-pmtiles.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Editor visual de reglas y umbrales de mantenimiento predictivo en Extensiones de ejecución mostrando las 20 reglas integradas, interruptores de activación por regla y campos de parámetros acotados](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/68-diagnostics-visual-rule-editor.png)

![Consola de administración del servidor sin SSH en Estado de salud mostrando la insignia Conectado del puente, el indicador de cero docker.sock en contenedores, las seis secciones autorizadas incluyendo Compactar disco virtual WSL en Windows y las tareas recientes](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/69-host-admin-zero-ssh-console.png)

![Parches de seguridad del SO Ubuntu y Docker en la Consola de Administración del Host sin SSH mostrando espacio libre en /boot, actualizaciones pendientes, paquetes Docker bloqueados, fin de soporte LTS, comprobación, exportación de manifiesto sin conexión, aplicación y registros redactados](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/75-ubuntu-os-docker-security-patching.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#40, 69s): Ajustar visualmente las reglas de mantenimiento predictivo y ejecutar la administración del servidor sin SSH</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/40-visual-diagnostic-rule-editor-and-host-admin-console.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/40-visual-diagnostic-rule-editor-and-host-admin-console.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

![Interfaz gráfica de la Utilidad de Mantenimiento de OSCAR en Windows 11 mostrando delegación Multi-Admin S4U Broker sin contraseña compartida, postura en vivo del invitado OSCAR-Linux y espacio recuperable del VHDX no disperso, el aviso WAITING_FOR_BACKUP con Cancelar espera, los ocho botones guiados y la salida en vivo](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/70-windows-maintenance-utility-gui.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#23, 53s): Preparar servidores Windows 11 WSL 2, usar la utilidad GUI de mantenimiento y dimensionar OCR al 100%</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/23-windows-wsl2-host-readiness-and-ocr-scaling.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="en" label="English" default>
    <track kind="captions" src="/video-guides/captions/es/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/23-windows-wsl2-host-readiness-and-ocr-scaling.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

<details class="oscar-video-guide">
  <summary>Videoguía (#26, 15.6s): Preparar Ubuntu 24.04 fuera de sitio y migrar a subredes de portal aisladas</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/26-ubuntu-hotel-staging-and-airgapped-cutover.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/26-ubuntu-hotel-staging-and-airgapped-cutover.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### Inspección no intrusiva de carga (WCO UFF 2.0 y 3.0) e inspector de rayos X de 16 bits

La integración de recursos compartidos UFF de carga se entrega **desactivada de forma predeterminada** (`enabled = false`) para mantener cero controles adicionales, tareas en segundo plano o sondeos de red en portales RPM estándar. Incluso con la integración desactivada, los operadores pueden inspeccionar archivos `.uff` locales (`hasta 200 MB`) mediante **Subir archivos** en **Inspección secundaria** (extrayendo automáticamente cualquier espectro `.n42` para WebID y completando campos de vehículo vacíos).

En instalaciones que operan junto a escáneres NII de rayos X (`UFF 2.0` o `UFF 3.0.0`):

- **Configuración de recurso SMB de solo lectura:** Abra **Extensiones de ejecución** (`/extensions`, **icono de pieza de rompecabezas**) **-> Carga NII (WCO UFF)**, conecte un recurso SMBv2/SMBv3 de solo lectura (las credenciales se cifran en reposo y se redactan en los paquetes de soporte), pulse **Probar conexión** y luego **Guardar y aplicar**.
- **Indexación fragmentada asíncrona de lo más reciente a lo más antiguo:** El descubrimiento y la actualización del recurso se ejecutan en segundo plano sin bloquear la interfaz, recorriendo las carpetas **de lo más reciente a lo más antiguo** en grandes recursos NAS portuarios (límite predeterminado de `500.000` archivos mediante `OSCAR_UFF_MAX_INDEXED_FILES`, configurable de `1` a `2.000.000`, manteniendo hasta `50.000` resúmenes recientes en memoria). OSCAR almacena índices fragmentados mensuales con filtrado por ID de contenedor para mantener búsquedas rápidas en NAS multianuales.
- **Aviso de truncamiento para el operador:** Si el recurso contiene más archivos `.uff` que el límite configurado, OSCAR muestra una franja de advertencia clara tanto en **Extensiones de ejecución -> Carga NII (WCO UFF)** como en el **Explorador UFF de carga**, indicando los archivos indexados frente al total descubierto para que el operador sepa que los escaneos más antiguos quedan excluidos.
- **Correlación, radiografías de 16 bits y enlace sin descarga:** Los operadores pueden correlacionar contenedores o matrículas automáticamente (incluida **tolerancia OCR difusa de 1 carácter** `OCR ±1`), explorar por escáner y ventana temporal (**Explorar UFF de carga**) o buscar escaneos sin etiqueta pegando el UUID o la ruta `.uff` en **Eventos** (`/event-log`). El visor integrado muestra radiografías TIFF de 16 bits con bandas de material **HEMD** (`Z_eff`) alineadas al perfil gamma/neutrones del RPM y vincula escaneos a adjudicaciones sin descargar archivos pesados del NAS.

![Configuración SMB de solo lectura para Carga NII en Extensiones de ejecución](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/48-cargo-uff-smb-share-extension.png)

![Explorador UFF de carga y correlación OCR difusa de 1 carácter](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/50-cargo-uff-smb-picker-and-fuzzy-ocr.png)

![Radiografía de carga de 16 bits, bandas de material HEMD y alineación RPM](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/49-cargo-uff-16bit-xray-inspector.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#27, 24.5s): Conectar recursos SMB UFF de carga, buscar por UUID e inspeccionar rayos X 16 bits</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/27-cargo-uff-smb-and-xray-inspection.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/27-cargo-uff-smb-and-xray-inspection.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 13. Lista de validación

### Certificado y acceso

- [ ] El host correcto abre sin advertencia y la huella coincide.
- [ ] Funciona la cuenta administradora sin contraseña compartida/predeterminada.
- [ ] El idioma abre controles y ayuda correspondientes.

### Servicio OSCAR

- [ ] ID de nodo único; base de datos, Web ID, estadísticas y Auto Start revisados.
- [ ] Retención de vídeo y presión revisadas antes de activar limpieza.
- [ ] Se usó una base/configuración OSCAR 4.6.7 nueva o una actualización en sitio 4.x aprobada; el estado y la integridad del archivo son correctos.
- [ ] Se ha registrado el modo de copia. El modo desactivado no crea copias gestionadas por OSCAR; si se activa `single`, su instantánea actual se verifica, la clave externa se custodia aparte y se ha superado una restauración aislada.
- [ ] Un carril de muestra publica CSV/manifiesto desde el diario; eventos retenidos muestran cinco JPEG y los heredados siguen reproduciéndose.
- [ ] Servicios de buckets y OSCAR están iniciados.

### Plano

- [ ] Imagen orientada al norte, recortada y PNG/JPG/JPEG.
- [ ] Límites válidos, ordenados y no cero.
- [ ] La carga fue correcta, se aplicaron los cambios, se confirmó Guardar con Sí y apareció el mensaje de configuración guardada.
- [ ] Viewer usa la extensión del plano y los marcadores están alineados.

### Carriles y dispositivos

- [ ] Nombres de hasta 12 caracteres e IDs únicos.
- [ ] Tipo/host/puerto/opciones del RPM correctos.
- [ ] Tipo, host/puerto, credenciales, ruta/códec y búfer de cámaras correctos.
- [ ] Hijos esperados en estado Iniciado; un fallo de hardware no bloquea la validación de otros carriles.
- [ ] Guardado global confirmado con Sí tras importación o alta manual; apareció el mensaje de configuración guardada.

### Viewer

- [ ] Estados y marcadores se actualizan.
- [ ] Ocupación de prueba con valores plausibles.
- [ ] Vídeo directo y grabado funcionan incluso tras recargar el navegador.
- [ ] Detalles abre sin excepción de cliente.
- [ ] Una adjudicación controlada puede revisarse y enviarse.
- [ ] Se probaron filtros anidados Y/O de Eventos, selección de todo el resultado filtrado, una adjudicación masiva controlada, actualización Nacional e informes requeridos.
- [ ] Un QR de alarma controlada se exporta, escanea/importa, supera la integridad y vuelve a dibujar curvas gamma/neutrón plausibles.
- [ ] **Estado de salud** enumera todos los carriles previstos; RPM y cámaras muestran correctamente En línea/Sin conexión/Esperando, las fallas muestran correctamente Fallo/Normal/Desconocido y las pruebas aprobadas de gamma, neutrón, manipulación y ocupación prolongada de un minuto producen el estado previsto.
- [ ] **Estado de salud** muestra la consola **Estado de subsistemas**, la **Matriz de salud de la flota**, las etiquetas de verificación antes/después de mantenimiento y **Reglas de evaluación y asesores**; si está configurado, **Salud del hardware y almacenamiento del servidor** (`oscar host-health status`) muestra telemetría reciente y las exportaciones `SUBSYSTEM_HEALTH`, `OPERATOR_ASSESSMENT` y `OPERATIONAL_ANALYTICS` finalizan correctamente.
- [ ] En **Extensiones de ejecución -> Mantenimiento predictivo** (`/extensions?tab=diagnostics`), el Editor visual muestra las 20 reglas y, cuando está habilitado, el puente de administración del anfitrión sin SSH informa un latido reciente.
- [ ] La URL sin ámbito muestra todos los carriles, y cada URL aprobada `?view=<clave>` o `/view/<clave>` muestra solo sus carriles asignados en Panel, Eventos, informes, Transferencia de alarmas y Estado de salud.
- [ ] Se revisaron nodos federados tras recargar y no hay credenciales en almacenamiento del navegador.

### Recorrido guiado de repaso (`:443`) y entorno práctico efímero de formación (`:8444`)

- **Modo de repaso de solo lectura (`:443`):** Cualquier usuario autenticado puede pulsar **Recorrido guiado** (**icono de birrete** en la barra superior, o dentro de **Ayuda (`?`)**, **icono de signo de interrogación en círculo (`?`)**) en la consola operativa sin generar alarmas falsas ni alterar datos reales. Incluye los **23 laboratorios por rol** en `en`, `es`, `fr` y `el` (con términos clave, errores frecuentes, guía de permisos y barras de progreso), las **42 videoguías sin conexión `1080p` a `30 fps`** con subtítulos automáticos, capturas comentadas y botones **Resaltar icono** de 1 clic para señalar **Estado de salud** o cualquier control en pantalla.
- **Iniciar el Entorno práctico de formación (`oscar-sandbox`, `:8444`):** Practique la inyección de alarmas, subida de muestras o edición de carriles con total seguridad antes de modificar sensores reales. Inícielo en 1 clic desde **Recorrido guiado** / **Ayuda (`?`)** (cuando `sudo bash oscar.sh sandbox enable-ui-bridge` está activo en Ubuntu) o por CLI (cualquier usuario autenticado puede iniciarlo; `stop`/`reset` anticipado requiere **Administrador**):
  - **Ubuntu Server 24.04 / 26.04 LTS:** `sudo bash oscar.sh sandbox start` (detener y borrar con `sudo bash oscar.sh sandbox stop`).
  - **Windows 11 + WSL 2:** `.\oscar.bat sandbox start` (detener y borrar con `.\oscar.bat sandbox stop`).
- **Aislamiento y dispositivos simulados integrados:** El entorno reutiliza las imágenes OSCAR instaladas en `https://<host>:8444` con volúmenes desechables, copia unidireccional de credenciales y Passkeys (los cambios nunca se escriben en `:443`), verificación previa de `>= 3,5 GiB` de RAM libre, modo `PARQUET_PRIMARY` con archivado frío desactivado, apagado automático a los `120 min` (2 horas) con borrado completo al expirar y marca de agua `TRAINING SANDBOX — NON-OPERATIONAL` en cada exportación.
- **23 laboratorios guiados y certificado PDF:** Simuladores integrados de RPM Rapiscan, mochila RS-350, cámara RTSP y `WebRelay-Quad` respaldan los **23 laboratorios** (`8` Operador/Visor, `6` Supervisor —incluido Estado predictivo de subsistemas y clasificación por lotes— y `9` Administrador: alarmas, `Code 9999`/`9998`, Paneles personalizados, EML/OCR/Proxy, WebRelay, Detector móvil, Copias USB, canales de actualización y vista dividida `/admin/`). Descargue el certificado PDF de una página antes de que finalice el temporizador.
- **Presencia compartida en `:8444` y Academia OSCAR multiusuario:** Cuando varios usuarios abren simultáneamente el Entorno práctico compartido en `:8444`, un indicador de presencia en memoria (`POST /sensorhub/oscar/sandbox/presence`, sin escrituras en base de datos ni en disco) advierte a los alumnos antes de inyectar alarmas o reiniciar el estado compartido. Para aulas dedicadas o formación remota simultánea, los administradores pueden desplegar opcionalmente **OSCAR Academy multiusuario** (`sudo bash oscar-academy.sh`) para crear entornos efímeros aislados por usuario bajo demanda.

![Asistente de formación y laboratorio de operador en el entorno aislado](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/51-training-sandbox-coach-and-operator-lab.png)

![Vista dividida de Admin Console (`/admin/`) y asistente de formación](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/52-training-sandbox-admin-split-pane.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#28): Practicar de forma segura en el entorno efímero de formación y academia guiada (:8444)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/28-hands-on-training-sandbox.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/28-hands-on-training-sandbox.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/28-hands-on-training-sandbox.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/28-hands-on-training-sandbox.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/28-hands-on-training-sandbox.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

### Actualización del sistema sin cuenta de GitHub y creador USB de autoinstalación

Los administradores pueden actualizar OSCAR directamente desde **OSCAR Viewer -> Usuarios y acceso (`/users?tab=update`) -> Actualización del sistema** (o mediante `sudo bash oscar.sh update check|apply` en Ubuntu 24.04 / 26.04 LTS y `.\oscar.bat update check|apply` en Windows 11) **sin cuenta ni token de GitHub**:

- **Canales de versión:** OSCAR sigue **`Producción (Estable — Última oficial)`** de forma predeterminada. Los portales de evaluación pueden activar opcionalmente **`Desarrollo (Pre-lanzamiento — Opcional)`** en el mismo panel (o con `--channel dev` / `update channel dev`) y volver a Producción limpiamente cuando se publique una versión estable.
- **Verificación y reversión automática:** OSCAR verifica la firma y la suma SHA-256 antes de extraer en un directorio paralelo limpio, conserva `.env`, `secrets/`, `tls/` y los volúmenes de datos, y revierte automáticamente si fallan las comprobaciones de arranque.
- **Actualizaciones sin conexión:** Los portales sin internet pueden subir `oscar-<version>.zip` directamente en el mismo panel **Actualización del sistema**.

![Actualización del sistema desde GitHub sin login y sin conexión](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/54-zero-login-github-system-update.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#30): Actualizar OSCAR desde la GUI sin cuenta de GitHub (GitHub y .zip sin conexión)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/30-zero-login-github-system-update.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/30-zero-login-github-system-update.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/30-zero-login-github-system-update.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/30-zero-login-github-system-update.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/30-zero-login-github-system-update.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

Para nuevos despliegues en producción, la aplicación nativa **OSCAR Installer & Imager en 11 idiomas** y el **USB de Autoinstalación Ubuntu 26.04 / 24.04 LTS** constituyen el **método preferido y recomendado** (con `oscar.sh`, Windows 11 + WSL 2 `oscar.bat` y macOS Lima VM como alternativas compatibles). Descargue la aplicación nativa **OSCAR Installer & Imager** (`.exe` para Windows 11, `.dmg` para macOS o `.deb` / `.AppImage` para Ubuntu Linux) o ejecute la CLI Go estática integrada (`oscar-ctl image` / `oscar.sh create-autoinstall-usb`):

- **Configuración guiada nativa en 11 idiomas con privilegios mínimos (`server`, `desktop` o `local`):** Se ejecuta sin privilegios en **Modo de privilegios mínimos** en los 11 idiomas de OSCAR (incluido RTL para árabe y urdu) y permite elegir **USB de Servidor Dedicado** (`server`, predeterminado), **USB de Estación de Escritorio** (`desktop`, con usuario `oscarop` y Firefox con TLS confiable) o **Instalar OSCAR en Este Equipo** (`local`). En equipos conectados, rastrea versiones en vivo de OSCAR e ISOs de Ubuntu LTS mediante **`imager-manifest.json` firmado con Ed25519** y verifica sumas `SHA-256` antes de una única elevación del sistema para el asistente firmado `oscar-ctl` (o expanda los archivos locales para medios sin conexión, o use `oscar-ctl image` / `oscar.sh create-autoinstall-usb`). Los discos internos y `OSCAR_BACKUP` permanecen ocultos y protegidos.
- **Primer arranque desatendido, Consola de Dispositivo y diagnóstico automático:** Preconfigure contraseñas Linux SHA-512, cifrado LUKS2 opcional, `--require-sudo-password`, `--ssh-keys-only`, contraseña inicial de `admin` cifrada con PBKDF2 (`14+` caracteres, sin texto plano en el USB), `lanes.csv` y `-AutoInitOscar` / `--auto-init-oscar`. Los servidores muestran en `tty1` la **Consola de Dispositivo** con progreso, URL `https://<IP>/`, código QR, cambio de idioma/teclado `[L]` en vivo y herramientas protegidas por PAM; ante errores de BIOS/hardware (como Intel VMD), guarda automáticamente un archivo redactado `oscar-install-failure-<timestamp>.zip` en `OSCAR_MEDIA`.
- **Guía Interactiva en 11 idiomas HTML y Hoja Técnica PDF de 2 páginas:** Se incluye una copia pública sin secretos de `OSCAR-Handover-Guide.html` en el USB para consultar instrucciones en cualquier idioma sin conexión, mientras que la copia local confidencial y el PDF imprimible de 2 páginas (credenciales y lista segura de BIOS/solución de problemas) se guardan únicamente en la estación local con permisos exclusivos del propietario.

- **Wi-Fi opcional para puesta en marcha sin pantalla (`oscar.sh configure-wifi`):** Expanda los campos opcionales de Wi-Fi en el Paso 3 del instalador guiado (el modo `wpa2-psk` guarda solo un `WIFI_PSK` con hash PBKDF2 en `OSCAR_MEDIA/seed/wifi.env`, nunca la contraseña en texto plano) o pulse `[W]` en la consola del dispositivo cuando haya hardware Wi-Fi. Ethernet cableado (métrica `100`) siempre tiene prioridad sobre Wi-Fi (métrica `600`), la instalación sin conexión nunca se bloquea (`optional: true`) y `sudo bash oscar.sh configure-wifi --disable` elimina Wi-Fi antes de la entrega en sitio.

![OSCAR Installer & Imager nativo en 11 idiomas (instalación local y USB de autoinstalación bare-metal)](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/55-bare-metal-autoinstall-usb-creator.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#31): Instalar OSCAR localmente o crear un USB de autoinstalación (OSCAR Installer &amp; Imager nativo en 11 idiomas)</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/31-bare-metal-autoinstall-usb-creator.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/31-bare-metal-autoinstall-usb-creator.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/31-bare-metal-autoinstall-usb-creator.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/31-bare-metal-autoinstall-usb-creator.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/31-bare-metal-autoinstall-usb-creator.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 14. Solución de problemas

| Síntoma | Comprobaciones y acción |
| --- | --- |
| Sigue la advertencia TLS | Compruebe host/SAN, fechas, almacén y ámbito usuario/equipo; reinicie completamente. Nunca ignore una huella distinta. |
| Límites inválidos | Añada ambos objetos, cuatro números finitos y compruebe rangos y orden inferior/superior. |
| Carga correcta pero sin plano | Aplique y guarde, confirme servicios iniciados, recargue Viewer y compruebe el objeto en el bucket. |
| Plano demasiado pequeño | Recorte más ajustado e introduzca las coordenadas exactas de las esquinas. |
| Sin marcador | Confirme Ubicación fija guardada y dentro de límites. Una chincheta de la captura no es un marcador OSCAR. |
| OSM 403/bloqueado | No use directamente servidores voluntarios incumpliendo su política. Configure proveedor/proxy OSM aprobado o use Esri mientras se corrige. |
| CSV rechazado | Revise encabezado/orden, grupos de seis, índices secuenciales, número de celdas, numéricos, vacíos sin comillas y ausencia de comas internas. |
| Falta un carril tras CSV | Busque UniqueID ya cargado, nombre mayor de 12, errores de hijos y espere la carga asíncrona. |
| **Sensores** está vacío tras reiniciar después de cargar el CSV | La carga creó módulos en memoria, pero no se conservó la configuración completa. Vuelva a cargar si hace falta, espere a que aparezcan todos los carriles e hijos, pulse **Guardar** globalmente, reinicie OSCAR y compruebe otra vez **Sensores**. Si un nodo OSCAR 4.6.7 sigue perdiendo los carriles, revise los logs de OSCAR y verifique que el propietario pueda escribir en `/var/lib/oscar/config.json`. |
| Una vista operativa está vacía o rechaza su clave | Confirme que **Claves de vista operativa** del carril contiene exactamente la clave en minúsculas, aplique y guarde globalmente, reinicie el carril si procede y use `?view=<clave>` o `/view/<clave>`. Una asignación vacía nunca coincide con una vista delimitada. |
| RPM no inicia | Pruebe alcance del host, puerto, cortafuegos, rango Aspect y disponibilidad; revise el error del hijo. |
| Cámara no inicia | Pruebe RTSP/credenciales, quite `rtsp://` del host, no duplique puerto, confirme códec Axis o ruta Custom y pruebe desde el host OSCAR. |
| Vídeo falla al recargar | Confirme cámara e HLS iniciados y revise logs. Recargar no debe exigir recrear el carril. |
| Evento sin medios | Confirme carril disponible, flujos en el intervalo, retención y permisos. |
| Falta un carril/dispositivo en Estado de salud, o su conexión aparece Esperando/Sin conexión | Confirme que el carril pertenece a la vista actual, que el carril y el dispositivo hijo están iniciados y que el RPM o la cámara FFmpeg publica el estado de conexión. Esperando se aplica a la telemetría de conexión e indica que aún no llegó un valor de conexión utilizable; pruebe conectividad y revise los logs del hijo. |
| Alerta de energía UPS muestra Telemetría desactualizada o Sin comunicación | En el host OSCAR, ejecute `sudo bash oscar.sh ups status` (Ubuntu/Linux) o `.\oscar.bat ups status` (Windows 11) para comprobar el cable/controlador del UPS (NUT, `apcupsd`, sysfs o agente de batería de Windows) y confirmar que la telemetría del host se actualiza en menos de `90 s`. Use `ups shutdown --dry-run` / `-DryRun` o `ups simulate` para validar alertas sin apagar el servidor. |
| Salud del hardware y almacenamiento del servidor no muestra datos o está desactualizado | En el host OSCAR, ejecute `sudo bash oscar.sh host-health status` (Ubuntu/Linux) o `.\oscar.bat host-health status` (Windows 11). Ejecute `host-health install` (o `host-health snapshot`) y compruebe que el montaje de solo lectura expone `/run/oscar-host-health/status.json` al contenedor OSCAR. |
| La administración del anfitrión sin SSH informa no disponible o latido obsoleto | Confirme que el agente anfitrión desacoplado (`oscar-host-admin.sh` en Ubuntu o `oscar-host-admin.ps1` en Windows 11) esté en ejecución y actualice `/var/lib/oscar/.moduledata/host-admin-control/status.json` cada `90 s`. Las acciones destructivas o de inicialización son solo por CLI. |
| La comparativa de flota sin conexión rechaza una exportación con HTTP `422` | La puerta obligatoria de privacidad bloqueó una exportación con una dirección IP, nombre de host, coordenada GPS, ruta multimedia o texto libre sin redactar. Vuelva a generar el archivo desde **Exportar fiabilidad de flota** y reintente. |
| Un indicador de mantenimiento pospuesto o descartado volvió a aparecer, o el relleno sigue activo | La reactivación inteligente vuelve a activar el indicador si aumenta la gravedad o si la tasa de fallos se duplica (`>= 2.0x` la línea base reconocida). Durante el relleno histórico multianual, los diagnósticos de 90 días aparecen primero mientras los meses Parquet antiguos se indexan en segundo plano; los administradores pueden **Pausar**, **Reanudar** o **Reconstruir resúmenes históricos** en `/health`. |
| Una falla o el estado de manipulación aparece como Desconocido | Confirme que existe su flujo de datos y que la última observación se puede leer. Un controlador Rapiscan actual publica una línea base Normal cada vez que establece la conexión; confirme que el controlador secundario se reconectó y que la observación es legible. Un `TT` posterior del equipo todavía debe cambiar el estado a Falla. |
| No aparece la ocupación prolongada | Confirme que el Sistema de carril publica `occupancyStatus`, verifique que la entrada de archivo diario/estado del RPM informa inicio y fin, revise el **Umbral de ocupación prolongada (min)** (`extendedOccupancyThresholdMinutes`, 1–1440 min) del carril en Admin Console (`/admin/`) y el umbral de 1 a 1440 minutos en este navegador, y espere a que el tiempo estable supere el umbral. |
| La adjudicación masiva falla parcialmente | Mantenga seleccionadas las filas fallidas, revise la conectividad del carril/nodo y el flujo de control de adjudicación, y pulse **Reintentar fallidos**. Las filas correctas no se vuelven a enviar. |
| Falla la adjudicación | Seleccione código; compruebe nodo/carril, flujo de control y carga de evidencias. No repita hasta conocer el resultado original. |
| WebID sin DRF/resultados | Compruebe Full Spectrum, DRF, primer plano/fondo y columnas de aviso/error. La decisión sigue siendo humana. |
| Nacional vacío/cero | Actualice el rango y compruebe control estadístico, datos retenidos y autenticación del nodo. |
| Informe no generado o PDF limitado en filas de detalle | Complete nodo, ámbito, tipo de informe, formato (`PDF`, `CSV`, `JSON` o `XLSX`), rango y carril/tipo de evento; compruebe fechas, control y bucket `reports`. Si un `PDF` muestra el aviso de tope de `10.000` filas, vuelva a exportar en `CSV`, `JSON` o `Excel (.xlsx)` para obtener todas las filas sin truncamiento. |
| Carga UFF muestra un aviso de truncamiento de índice | El recurso compartido supera el límite configurado de archivos `.uff` (predeterminado `500.000`, del más reciente al más antiguo). Restrinja la subcarpeta configurada, archive escaneos antiguos fuera del recurso activo o aumente `OSCAR_UFF_MAX_INDEXED_FILES` (`1`–`2.000.000`) y actualice. |
| Nodo remoto falla tras recargar | La sesión necesita cookie válida; Basic requiere reintroducir secretos. Compruebe TLS, CORS, rutas, puerto y permisos. |
| No se genera el QR de alarma | Confirme carril disponible y observaciones gamma/neutrón retenidas en el intervalo. Si no cabe en un solo QR, use el archivo de alarma descargable. |
| El QR no se escanea/importa | Aumente brillo o use el PNG a tamaño original; como alternativa importe `.oscar-alarm.json`. Un fallo de integridad exige una nueva exportación, no omitir la validación. |
| Cambios desaparecen al reiniciar | Aplique el formulario, pulse Guardar global, confirme Sí y espere el mensaje de configuración guardada antes de reiniciar. |

Para soporte técnico, exporte un paquete de diagnóstico saneado (`.zip`):
- **Desde el Visor OSCAR (cuando la interfaz responde):** Abra **Ayuda (`?`)** (**icono de signo de interrogación en círculo (`?`)** en la barra superior, que también ofrece botones de 1 clic **Resaltar icono** para **Estado de salud** y para todas las páginas y herramientas) y pulse **Exportar paquete de soporte** (también disponible en **Solución de problemas y preguntas frecuentes**). OSCAR reúne advertencias/errores recientes del navegador, solicitudes API fallidas o lentas, estado de módulos y carriles, resumen de JVM y almacenamiento, configuración saneada y registros rotativos del servidor (`oscar-support-<UTC>.zip`), o descarga un paquete solo del cliente (`oscar-client-support-<UTC>.zip`) si el servidor no responde.
- **Desde la CLI del servidor anfitrión (si OSCAR está degradado o no arranca):** Ejecute `sudo bash oscar.sh support-bundle` en Ubuntu o `.\oscar.bat support-bundle` en Windows (opciones `--tail`/`-Tail` y `--output`/`-Destination`) para recopilar estado del host y Docker, registros de contenedores, metadatos del certificado TLS y registros/configuración en solo lectura de `oscar_oscar_state` en `oscar-host-support-<UTC>.zip`. Las contraseñas, tokens, cookies de sesión, correos electrónicos, `secrets/*` y claves privadas TLS (`tls/server.key`) se redactan o excluyen automáticamente; verifique la política del sitio antes de compartir el archivo.

![Guía rápida del operador y exportación de paquete de soporte saneado](https://raw.githubusercontent.com/ORNL/osh-oakridge-modules/main/docs/oscar-operator-manual/images/34-viewer-help-support-bundle.png)

<details class="oscar-video-guide">
  <summary>Videoguía (#18, 45.5s): Usar la Guía rápida (?) y exportar paquete de soporte redactado</summary>

  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/18-operator-help-and-support-bundle.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/18-operator-help-and-support-bundle.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/18-operator-help-and-support-bundle.vtt" srclang="es" label="Español" default>
    <track kind="captions" src="/video-guides/captions/fr/18-operator-help-and-support-bundle.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/18-operator-help-and-support-bundle.vtt" srclang="el" label="Ελληνικά">
  </video>

</details>

## 15. Documentación relacionada

- [Videoguías prácticas de OSCAR](https://github.com/ORNL/oscar-video-guides)
- [Índice de videoguías de OSCAR](https://github.com/ORNL/oscar/blob/main/docs/VIDEO_GUIDES.md)
- [Inicio rápido de OSCAR](https://github.com/ORNL/oscar/blob/main/dist/release/QUICKSTART.md)
- [Guía de despliegue](https://github.com/ORNL/oscar/blob/main/dist/release/DEPLOYMENT.md)
- [Guía de preparación fuera de sitio e instalación sin conexión en Ubuntu](https://github.com/ORNL/oscar/blob/main/docs/UBUNTU_FIELD_SETUP_GUIDE.md)
- [Guía de copias de seguridad USB NVMe continuas y ocasionales](https://github.com/ORNL/oscar/blob/main/docs/CONTINUAL_AND_USB_BACKUP_GUIDE.md)
- [Guía de extensiones de ejecución y mapas sin conexión](https://github.com/ORNL/oscar/blob/main/docs/PLUGGABLE_EXTENSIONS_GUIDE.md)
- [Guía de inspección no intrusiva de carga (WCO UFF 2.0 y 3.0)](https://github.com/ORNL/oscar/blob/main/docs/CARGO_UFF_INTEGRATION.md)
- [Guía del entorno práctico de formación y academia guiada](https://github.com/ORNL/oscar/blob/main/docs/TRAINING_SANDBOX_GUIDE.md)
- [Guía de OSCAR Academy multiusuario](https://github.com/ORNL/oscar/blob/main/docs/OSCAR_ACADEMY_GUIDE.md)
- [Guía de vistas operativas y paneles personalizados de widgets (`/dashboards`)](https://github.com/ORNL/oscar/blob/main/docs/OPERATIONAL_VIEWS.md)
- [Guía de controladores de detectores de radiación y Sistema de detector móvil](https://github.com/ORNL/oscar/blob/main/docs/RADIATION_DETECTOR_DRIVER_GUIDE.md)
- [Guía de luces y sonido físicos del RPM por carril (`WebRelay-Quad`)](https://github.com/ORNL/oscar/blob/main/docs/LANE_WEBRELAY_GUIDE.md)
- [Guía de supervisión nativa de SAI/UPS y apagado controlado](https://github.com/ORNL/oscar/blob/main/docs/UPS_MONITORING_GUIDE.md)
- [Guía de Estado de salud y salud predictiva de subsistemas](https://github.com/ORNL/oscar/blob/main/docs/STATUS_OF_HEALTH.md)
- [Guía para desarrolladores de salud predictiva de subsistemas](https://github.com/ORNL/osh-oakridge-modules/blob/main/docs/SUBSYSTEM_HEALTH_DEVELOPER_GUIDE.md)
- [Especificación de arquitectura de salud predictiva de subsistemas](https://github.com/ORNL/oscar/blob/main/docs/PREDICTIVE_SUBSYSTEM_HEALTH_SPEC.md)
- [Guía del proxy de borde RPM Rapiscan para operación paralela con CAS (`oscar-rpm-proxy`)](https://github.com/ORNL/oscar/blob/main/docs/RPM_EDGE_PROXY_GUIDE.md)
- [Sistema de traducción](https://github.com/ORNL/oscar/blob/main/docs/TRANSLATION_SYSTEM.md)
- [Módulo Sistema de carril](https://github.com/ORNL/osh-oakridge-modules/tree/main/sensors/sensorhub-system-lane)
- [Módulo de servicio OSCAR](https://github.com/ORNL/osh-oakridge-modules/tree/main/services/sensorhub-service-oscar)

---

Base del documento: comportamiento del código OSCAR 4.6.7 (Empanada), revisado el 2026-12-22. Si una versión posterior cambia campos o flujos, actualice conjuntamente el manual canónico en inglés y las tres traducciones.
