# Valet

Голосовой помощник для Android вместо системного. Зажал кнопку, сказал, готово.

> **Valet** is a voice assistant for Android that replaces the system one. Speech is recognized on the phone, simple commands run without network, everything else goes to the AI model you connect with your own key.

## Что умеет

- **Окно поверх любого экрана.** Вызывается так же, как системный помощник: кнопкой или жестом.
- **Голос не уходит с телефона.** Распознавание речи работает на самом устройстве (GigaAM), модель общая с приложением Гига Писарь.
- **Команды без интернета.** Будильник, таймер, фонарик, звук, «Не беспокоить».
- **Два языка.** Русский и английский: как в телефоне или по выбору в настройках. Короткие команды телефон понимает на обоих.
- **Команды через нейросеть.** Календарь, звонки, сообщения, маршруты, музыка, поиск по фото, открытие приложений, поиск в интернете, в YouTube и в почте Gmail, открытие чатов в мессенджерах. Нейросеть подключается своим ключом: DeepSeek, OpenAI, OpenRouter, Google Gemini, Groq, Claude, GigaChat, Яндекс или любой совместимый адрес. Можно подключить и свой сервер Hermes. Поиск в интернете делает сам сервис DeepSeek, когда подключён он; с другим мозгом телефон ищет запасным путём — по HTML-выдаче DuckDuckGo, это хрупко и может ломаться от изменений выдачи; свой сервер Hermes ищёт сам.
- **Агенты.** Переводчик, «Что это?», Гастрогид и свои: у каждого своя задача и свои правила.
- **Агенты сервисов.** Faceter (видеонаблюдение: камеры, события, снимки, клипы), Immich (свой фотоархив) и Gmail (поиск писем, краткий пересказ, черновик ответа, который отправляешь ты сам). Подключаются на странице агента; ключ или пароль приложения хранится только на телефоне.
- **Последнее слово за телефоном.** У каждой команды правило: разрешено, спрашивать или не разрешено.
- **Заблокированный экран.** Доступны только будильник, таймер, фонарик и вопросы. Всё остальное сначала просит разблокировать телефон.
- **Без слежки.** Нет аналитики, рекламы и сервисов Google. Сеть нужна для выбранной нейросети, подключённых сервисов и поиска в интернете. Раз в сутки Valet смотрит на GitHub, не вышла ли новая версия, ничего о тебе при этом не отправляя.

## Установка

Нужен Android 13 или новее и 64-битный процессор (arm64), он есть почти в любом современном телефоне.

1. Скачать APK со страницы [Releases](https://github.com/moznoazachem/valet/releases/latest) и установить. Android попросит разрешить установку из браузера. Собрать самому тоже можно (см. ниже).
2. В настройках телефона выбрать Valet цифровым помощником.
3. Открыть Valet, разрешить микрофон и уведомления.
4. На странице «Команды через нейросеть» вставить ключ.

Ключи хранятся только на телефоне.

## Свой сервер Hermes

В папке `server/` лежит всё, чтобы подключить телефоны к своему [Hermes Agent](https://github.com/NousResearch/hermes-agent):

- `server/skill/valet/`: навык Hermes, который выдаёт и отзывает приглашения для телефонов;
- `server/host/`: Caddy перед сервером Hermes, страница приглашения, приём файлов с телефона. Установка: `install.sh`, свои пути и адрес указываются в `site.env` (образец: `site.env.example`).
- [`docs/agent-protocol.md`](docs/agent-protocol.md): что Valet зовёт и чего ждёт от сервера — по этому тексту подключают и своего агента вместо Hermes.

## Сборка

Kotlin и Jetpack Compose. Сеть через `HttpURLConnection`, распознавание через onnxruntime, камера через CameraX.

```
./gradlew :app:assembleDebug          # отладочная, ставится рядом с выпускной
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleRelease        # выпускная: подпись из local.properties, ключ вне репозитория
```

Тексты интерфейса лежат в `app/src/main/res/values/strings.xml`.

## Как помочь

Правки принимаются через pull request:

1. Сделай fork репозитория и отдельную ветку в нём.
2. Внеси изменение. Одна правка на один pull request, так её проще проверить.
3. Проверь, что `./gradlew :app:assembleDebug :app:testDebugUnitTest` проходит. Ключи и `local.properties` с подписью для этого не нужны.
4. Открой pull request и напиши, что изменилось и как ты это проверил. К правкам экрана приложи снимок.

Тексты интерфейса есть на двух языках: `values/strings.xml` (английский) и `values-ru/strings.xml` (русский). Меняешь один, поправь и второй.

Не добавляй в код и снимки ключи, пароли, адреса своих серверов и чужие имена. Об ошибке или идее можно написать в Issues.

> **Contributing.** Fork the repository, make one change per branch, check that `./gradlew :app:assembleDebug :app:testDebugUnitTest` passes and open a pull request. Keep the English and Russian texts in sync, and never include keys, passwords or personal data. Bugs and ideas go to Issues.

## Спасибо

- [GigaAM](https://github.com/salute-developers/GigaAM) (MIT): распознавание речи;
- [Гига Писарь для Android](https://github.com/moznoazachem/giga-pisar-android) (MIT): запись и распознавание;
- [Hermes Agent](https://github.com/NousResearch/hermes-agent): агент на своём сервере;
- [onnxruntime](https://github.com/microsoft/onnxruntime) (MIT).

## Лицензия

[MIT](LICENSE).
