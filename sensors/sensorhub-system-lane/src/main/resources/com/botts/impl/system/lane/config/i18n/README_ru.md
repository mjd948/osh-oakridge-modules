# Система датчиков полосы

**Система датчиков полосы** создаёт родительский контейнер полосы для одного радиационного портального монитора (RPM), его процесса обработки данных о занятии полосы и до четырёх камер полосы.

## Пояснение основных терминов

| Термин | Значение |
| --- | --- |
| **Ключ оперативного представления** | Необязательный тег (например, `north-gate` или `cargo-inbound`), объединяющий эту полосу в именованную рабочую область оператора в OSCAR Viewer. |
| **Порог длительного занятия (мин)** | Длительность в минутах (`1`–`1440`, по умолчанию `1`), после которой активное занятие полосы регистрируется как событие `Fault - Extended Occupancy`. Любая чисто гамма-тревога (без нейтронной тревоги) во время длительного занятия автоматически адъюдицируется как `Code 9998: Extended Occupancy Gamma Alarm`. |
| **Enhanced Machine Learning (EML)** | Необязательный алгоритм Rapiscan, сравнивающий низко-, средне- и высокоэнергетические гамма-импульсы для отличия природного излучения груза (**NORM**, автоматически адъюдицируемого как `Code 9999: EML Non-Threat`) от концентрированных источников угрозы. |
| **OCR транспортных средств (`ocrConfig`)** | Необязательное фоновое распознавание по полосе (`Enable Vehicle OCR = false` по умолчанию), которое асинхронно считывает коды морских контейнеров ISO 6346 (с проверкой контрольной цифры) и номерные знаки из видеоклипов камер по мере доступности ЦП и памяти, публикуя подсказки `vehicleOcr` (`PARQUET_PRIMARY`), распределённые по датам вырезки-миниатюры (`files/ocr/crops/<YYYY-MM-DD>/`, согласованные с удерживаемыми кадрами `frame-03.jpg` и параметром `ocrCropRetentionDays = 365`) и автозаполнение поля **Vehicle ID** при адъюдикации. Когда параметр `Alarms Only` снят, клипы без тревоги сканируются временно и немедленно удаляются после OCR, при этом `occupancy.videoPaths` остаётся пустым (`[]`). |
| **Свет и звук RPM (`webRelayConfig`)** | Необязательное сетевое управление реле для полосы (`Enable WebRelay Control = false` по умолчанию) для HTTP/XML-модулей ControlByWeb WebRelay-Quad (`X-WR-4R3-E` / `X-410`, `stateFull.xml` / `state.xml`). Поддерживает **Автоматический режим (`AUTO`)** фильтрации по занятиям и EML (взвод `R1=1, R2=1` во время занятий, подавление физических ламп и звука при `Code 9999: EML Non-Threat` и опционально при `Code 9998: Extended Occupancy Gamma Alarm`, а также импульсную подачу на `R3` — красную гамма-лампу + сирену и/или `R4` — синюю нейтронную лампу при подтверждённых тревогах), **Сквозной режим (`PASS_THROUGH`)**, **Без звука (`MUTED`)** и ручное управление администратора на основном модуле стойки и необязательном вспомогательном модуле с сухими контактами. |
| **Диапазон адресов Modbus** | Диапазон регистров (`От` и `До`), используемый контроллерами RPM Aspect по TCP/IP. |

## Общая настройка

- **Имя модуля** и **UID полосы**: Задайте полосе уникальное отображаемое имя и уникальный идентификатор (суффикс `id`, добавляемый к `urn:osh:system:lane:`).
- **Ключ оперативного представления**: Необязательный ключ представления для привязки этой полосы к оперативному представлению в службе OSCAR.
- **Порог длительного занятия (мин)**: Длительность в минутах (по умолчанию `1` минута), после которой активное занятие фиксирует неисправность длительного занятия и включает автоматическую адъюдикацию чисто гамма-тревог длительного занятия.
- **OCR транспортных средств**: Необязательные настройки OCR для полосы (`Enable Vehicle OCR`, `Alarms Only`, `Model Directory`, `Read Container Numbers`, `Read License Plates`, `Camera UIDs`, `Frames Per Clip`, `Container Min Confidence`, `Plate Min Confidence`, `Ignore Top Band Fraction`, `Ignore Bottom Band Fraction`). Отключено по умолчанию с нулевыми накладными расходами при выключенном состоянии.
- **Свет и звук RPM (WebRelay-Quad)**: Необязательные настройки WebRelay-Quad для полосы (`Enable WebRelay Control`, `Operating Mode`, `Suppress Extended Occupancy Gamma (Code 9998)`, `Primary Host / IP`, `HTTP Port`, необязательные `Username` / `Password`, `Gamma Pulse Duration (s)`, `Neutron Pulse Duration (s)`, `Poll Interval (s)`, `HTTP Timeout (ms)` и необязательный `Ancillary Dry-Contact Unit`). Включает кнопки оперативного управления администратора в SensorHub Admin и OSCAR Viewer (`Status of Health` и `Lane View`).
- **Расположение**: Введите фиксированные широту и долготу полосы (или разместите маркер полосы на схеме объекта в службе OSCAR).
- **Удалять данные при удалении полосы**: Включайте **только** в том случае, если удаление этой полосы должно также безвозвратно уничтожать все её сохранённые исторические записи.

## Параметры полосы

- **Начальная конфигурация RPM**:
  - Выберите **Rapiscan**, **Aspect** или **RS-350** и введите IP-адрес/хост и TCP-порт устройства (обычно `10001` для Rapiscan, `502` для Aspect Modbus, `1627` для RS-350).
  - Для **Aspect** укажите диапазон адресов Modbus (`От` и `До`).
  - Для **Rapiscan** настройте **Конфигурацию EML** (`EML Enabled`, `One Panel Mode`, `Custom Parameters` и `Use Auto Accumulate Time`), если на узел загружен `.jar`-плагин EML.
- **Начальная конфигурация камер**:
  - Добавьте до **4** камер **Sony**, **Axis** или **Пользовательских (Custom)** на полосу.
  - Для камер **Axis** выберите кодек потока (`H.264`). Для **Пользовательских** камер введите путь потока RTSP/HTTP после хоста и порта.
  - **Путь вспомогательного потока с низкой пропускной способностью (необязательно)** (`lowBitrateStreamPath`): Укажите относительный путь RTSP (например, `/cam_01_low` или `/Streaming/Channels/102`), полный URL `rtsp://` либо необязательный 7-й столбец CSV `LowBitrateStreamPath0` / `SubstreamPath0`. Включает адаптивный (ABR) прямой HLS для мобильных и сотовых сетей (**Качество видео**: `Авто / Высокое / Низкое` в Viewer) за счёт штатного низкобитрейтного субпотока H.264 камеры без неактивных сокетов и серверного программного транскодирования.
- Нажмите **Apply** и **Save** на верхней панели инструментов, чтобы SensorHub создал и запустил дочерние модули RPM, обработки данных о занятии полосы и камер.

<details class="oscar-video-guide">
  <summary>Видеоинструкция (#06, 14.9s): Настройка системы полосы &amp; геопривязанной схемы объекта</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/06-admin-manual-lane-and-site-diagram.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/06-admin-manual-lane-and-site-diagram.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/06-admin-manual-lane-and-site-diagram.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/06-admin-manual-lane-and-site-diagram.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/06-admin-manual-lane-and-site-diagram.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ru/06-admin-manual-lane-and-site-diagram.vtt" srclang="ru" label="Русский" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>Видеоинструкция (#07, 11.8s): Загрузка внешнего плагина EML VM-250 &amp; включение EML для полосы</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/07-admin-eml-plugin-setup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/07-admin-eml-plugin-setup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/07-admin-eml-plugin-setup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/07-admin-eml-plugin-setup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/07-admin-eml-plugin-setup.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ru/07-admin-eml-plugin-setup.vtt" srclang="ru" label="Русский" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>Видеоинструкция (#17, 32.4s): Настройка Vehicle OCR, сравнение многократных проездов &amp; адъюдикация</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/17-vehicle-ocr-and-adjudication.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/17-vehicle-ocr-and-adjudication.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/17-vehicle-ocr-and-adjudication.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/17-vehicle-ocr-and-adjudication.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/17-vehicle-ocr-and-adjudication.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ru/17-vehicle-ocr-and-adjudication.vtt" srclang="ru" label="Русский" default>
  </video>
</details>

## Повторное распознавание с поворотом в Vehicle OCR

В модуле Vehicle OCR параметр `uprightContainerConfidence` (Порог уверенности прямого кадра до повтора с поворотом) по умолчанию равен `0.85` и принимает значения от `0.0` до `1.0`. Более высокое значение приводит к повторной попытке распознавания большего числа неуверенных прямых чтений контейнера с поворотом на 180 градусов. Этот параметр применяется ко встроенному пути DBNet в обоих разрешениях независимо для каждой полосы; он не изменяет пороги принятия кандидатов, быстрой модели или многокадровой ранней остановки. Пользовательские плагины движка могут игнорировать этот параметр. Существующие сохранённые конфигурации сохраняют значение по умолчанию, если поле отсутствует. Сохраните и примените конфигурацию полосы стандартным способом через интерфейс администрирования.
