# Видеодрайвер FFmpeg

**Видеодрайвер FFmpeg** подключается к потоку IP-камеры (RTSP/HTTP) или видеофайлу, передаёт живое видео с малой задержкой в OSCAR Viewer и извлекает удерживаемые доказательные кадры JPEG (`frame-01.jpg` – `frame-05.jpg`) при возникновении тревоги занятия полосы.

## Пояснение основных терминов

| Термин | Значение |
| --- | --- |
| **Ключевой кадр / Интервал GOP (`1–2 s`)** | Полный опорный видеокадр (`I-frame`). Камеры следует настраивать на отправку ключевого кадра каждые `1–2 секунды` (`GOP 30–60` при `30 fps`), чтобы живые потоки запускались мгновенно, а снимки тревоги точно совпадали с прохождением транспортного средства. |
| **Удерживаемый 5-кадровый набор** | Для каждого тревожного занятия полосы OSCAR извлекает 5 равномерно распределённых кадров JPEG за время занятия. Через 30 дней (`retainedSecondaryFramesDays = 30`) второстепенные кадры (`01`, `02`, `04`, `05`) удаляются, а центральный ключевой кадр (`frame-03.jpg`) сохраняется на весь срок хранения медиаматериалов. |
| **Локальный RTSP-прокси (`mediamtx`)** | Когда параметр **Live Stream Mode** в службе OSCAR установлен в `RTSP_PROXY` или `HYBRID`, OSCAR публикует кадры H.264 на локальный loopback-сервер `mediamtx` (`127.0.0.1:8554`), чтобы несколько браузеров операторов могли смотреть живое видео без открытия дублирующих соединений к физической камере полосы. |

## Подключение

- **Строка подключения** / **Путь к файлу**: Укажите **Строку подключения** для живого потока камеры RTSP/HTTP или **Путь к файлу** для воспроизведения записанного видео.
- **URL вспомогательного потока с низкой пропускной способностью (необязательно)** (`lowBitrateConnectionString`): Необязательный вторичный RTSP-поток H.264 (обычно `480×360` или `640×360`, `10–15 fps`, `300–450 kbps`, закрытый GOP 1 с), используемый по запросу для адаптивного (ABR) HLS (`master.m3u8` → `live.m3u8` + `low.m3u8`) в мобильных или слабых сотовых сетях. Не держит неактивных сокетов, не выполняет программное транскодирование на сервере и при недоступности автоматически возвращается к основному потоку.
- **Использовать TCP**: Включите транспорт TCP для RTSP-камер в сетях с потерями пакетов или межсетевыми экранами; в противном случае используется UDP.
- **Игнорировать временные метки данных**: Включите, если внутренние часы камеры не настроены или ненадёжны, чтобы OSCAR проставлял метки времени по часам сервера.

## Выходы

- **Видеокадры**: Публикует закодированные видеокадры H.264, используемые для живого просмотра MJPEG/WebRTC/HLS и извлечения 5 удерживаемых кадров тревоги.
- **HLS**: Публикует плейлист HTTP Live Streaming, когда требуется файловый вывод HLS.
- При необходимости настройте идентификатор потока, тайм-аут подключения и интервалы автоматического переподключения.

<details class="oscar-video-guide">
  <summary>Видеоинструкция (#11, 12.0s): Просмотр живого видеопотока камеры полосы &amp; графиков гамма-/нейтронного излучения</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/11-live-lane-video-and-charts.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/11-live-lane-video-and-charts.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/11-live-lane-video-and-charts.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/11-live-lane-video-and-charts.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/11-live-lane-video-and-charts.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ru/11-live-lane-video-and-charts.vtt" srclang="ru" label="Русский" default>
  </video>
</details>

<details class="oscar-video-guide">
  <summary>Видеоинструкция (#13, 19.4s): Просмотр 5 удерживаемых кадров, данных суточного файла &amp; адъюдикация</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/13-event-details-adjudication-and-daily-file.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/13-event-details-adjudication-and-daily-file.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/13-event-details-adjudication-and-daily-file.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/13-event-details-adjudication-and-daily-file.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/13-event-details-adjudication-and-daily-file.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ru/13-event-details-adjudication-and-daily-file.vtt" srclang="ru" label="Русский" default>
  </video>
</details>
