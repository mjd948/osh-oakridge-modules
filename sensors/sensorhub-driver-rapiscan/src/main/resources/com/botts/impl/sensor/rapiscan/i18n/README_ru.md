# Радиационный портальный монитор Rapiscan

Драйвер Rapiscan подключается к RPM по протоколу TCP и публикует данные гамма- и нейтронного излучения, занятий полосы и сопутствующую телеметрию.

## Настройка

- Введите уникальный серийный номер и идентификатор полосы.
- В разделе **Настройки связи** добавьте TCP-провайдер и укажите хост и порт RPM.
- Настройте тайм-ауты подключения, поведение повторных попыток и проверки доступности.
- Укажите положение датчика, если оно не наследуется от системы полосы.
- Используйте разделы **Аппаратная настройка гамма-канала RPM** и **Аппаратная настройка нейтронного канала RPM** для аппаратных параметров гамма- и нейтронных каналов; когда RPM публикует суточные сообщения настройки (`SG1`–`SG3` и `SN1`–`SN2`) в потоке суточных файлов, драйвер автоматически обновляет эти параметры в памяти и объединяет изменения в асинхронное обновление `config.json` без блокировки потока реального времени.
- Включайте **Анализ EML** только для полосы VM250 EML после загрузки внешнего архива плагина EML в **Services > OSCAR Service Module > EML Plugin Path**, затем укажите состояние коллимации и ширину полосы. Не представляющие угрозы тревоги EML (`RELEASE`) скрываются с панели мониторинга и автоматически адъюдицируются как **EML Non-Threat** (код `9999`) с доступными для поиска метаданными EML.
- Включите **Auto Start**, чтобы драйвер запускался вместе с узлом.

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
