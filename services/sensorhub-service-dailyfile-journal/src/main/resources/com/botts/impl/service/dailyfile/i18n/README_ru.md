# Служба отказоустойчивого суточного журнала OSCAR

**Служба отказоустойчивого суточного журнала OSCAR** записывает сырые сообщения радиационного портального монитора (RPM) в восстанавливаемый после сбоев двоичный журнал и публикует проверенные суточные файлы CSV (`dailyfiles/`) вместе с криптографическими манифестами целостности (`SHA-256`).

## Пояснение основных терминов

| Термин | Значение |
| --- | --- |
| **Суточный файл (Daily File)** | Стандартный CSV-журнал за одни календарные сутки, содержащий сырые строки состояния RPM, фона (`GB`, `NB`), начала/окончания занятия полосы (`GS`, `GX`), гамма-/нейтронного счёта (`GC`, `NC`) и тревог (`GA`, `NA`, `NS`) для полосы. |
| **Сегмент журнала** | Двоичный файл с записью только в конец, фиксирующий каждую входящую строку RPM с контрольной суммой `CRC32C` до публикации суточного CSV. При потере питания в течение дня OSCAR воспроизводит журнал при запуске, исключая потерю сообщений полосы. |
| **Манифест и реестр** | Проверочные файлы, записываемые при закрытии календарных суток. Они фиксируют точное число строк, размер в байтах и контрольную сумму `SHA-256` опубликованного CSV, чтобы операторы и аудиторы могли подтвердить полноту и неизменность файла. |
| **Fsync** | Принудительный сброс буферизованных записей операционной системы на физический диск, чтобы принятые сообщения RPM сохранялись при внезапной перезагрузке хоста. |

## Справочник по параметрам настройки

- **Корень хранилища**: Базовый каталог, содержащий как закрытый двоичный журнал, так и опубликованные суточные файлы CSV.
- **Каталог журнала**: Подкаталог внутри **Корня хранилища**, в котором хранятся активные и запечатанные двоичные сегменты журнала и суточные реестры.
- **Каталог публикации**: Подкаталог внутри **Корня хранилища**, куда публикуются завершённые суточные файлы CSV и их файлы целостности `.manifest.json`.
- **Часовой пояс суточных файлов**: Локальный часовой пояс IANA (например, `UTC` или `America/New_York`), используемый для определения перехода суток в полночь для суточных файлов.
- **Режим наблюдений суточных файлов**:
  - `LATEST` *(рекомендуемое значение по умолчанию в OSCAR 4.0 при `PARQUET_PRIMARY` и `liveOnlyOutputNames: ["dailyFile"]`)*: Транслирует живые сообщения `dailyFile` через ConSys MQTT, одновременно записывая их напрямую в отказоустойчивый журнал с `CRC32C` и полночный CSV/манифест без дублирования строк в PostgreSQL, WAL или Parquet; `/buckets/dailyfiles/dailyfile-slice` обслуживает как текущие незапечатанные записи активного журнала, так и CSV завершённых дней.
  - `FULL`: Публикует совместимые наблюдения `dailyFile` для унаследованных развёртываний и очищает завершённые строки базы данных после проверки суточного CSV и манифеста.
  - `NONE`: Записывает только отказоустойчивый двоичный журнал и суточные CSV-файлы без публикации живых наблюдений `dailyFile` в ConSys.
- **Интервал fsync (миллисекунды)**, **Макс. записей без сброса на диск** и **Макс. байт без сброса на диск**: Определяют частоту принудительного сброса принятых строк RPM на физический диск (по умолчанию `1000 ms`, `256 записей` или `262144 байт`).
- **Макс. размер сегмента (байты)** и **Макс. возраст сегмента (секунды)**: Определяют момент переключения активного файла журнала на новый сегмент.
- **Макс. размер записи (байты)**: Максимально допустимый размер одного сырого сообщения RPM в байтах UTF-8.
- **Хранение запечатанных журналов (дни)**: Число дней хранения запечатанных двоичных сегментов журнала после закрытия суток и успешной проверки опубликованного CSV (`0` сохраняет запечатанные сегменты бессрочно).
- **Требовать резервную копию перед удалением запечатанного журнала**: При включении OSCAR не удалит истёкший запечатанный день журнала до тех пор, пока маркер проверки внешнего резервного копирования не подтвердит архивацию этого дня за пределами хоста.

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

<details class="oscar-video-guide">
  <summary>Видеоинструкция (#03, 11.4s): Проверка холодных архивов Parquet &amp; резервное копирование единым снимком</summary>
  <video controls loading="lazy" width="720" height="405" preload="none" playsinline>
    <source src="/video-guides/videos/03-archive-and-snapshot-backup.mp4" type="video/mp4">
    <track kind="captions" src="/video-guides/captions/03-archive-and-snapshot-backup.vtt" srclang="en" label="English">
    <track kind="captions" src="/video-guides/captions/es/03-archive-and-snapshot-backup.vtt" srclang="es" label="Español">
    <track kind="captions" src="/video-guides/captions/fr/03-archive-and-snapshot-backup.vtt" srclang="fr" label="Français">
    <track kind="captions" src="/video-guides/captions/el/03-archive-and-snapshot-backup.vtt" srclang="el" label="Ελληνικά">
    <track kind="captions" src="/video-guides/captions/ru/03-archive-and-snapshot-backup.vtt" srclang="ru" label="Русский" default>
  </video>
</details>
