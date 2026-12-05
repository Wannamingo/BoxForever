# BoxForever Host Preview

BoxForever Host открывает папку с образами первой Xbox для Android-эмулятора BoxForever. ПК передаёт каталог и запрошенные диапазоны XISO. Игра выполняется на Android, где BoxForever хранит сейвы, слоты и настройки игры.

## Первое подключение

1. Запустите `BoxForever Host.exe` на Windows 10 или 11 и выберите папку с играми. Host запомнит её. Если Tailscale ещё отсутствует, кнопка «Установить Tailscale» откроет официальную страницу загрузки. [Tailscale для Windows](https://tailscale.com/download/windows)
2. Войдите в Tailscale под одной учётной записью на ПК и Android. На Windows Host автоматически откроет HTTPS-адрес. При первом запуске Windows может попросить разрешение на настройку сети, а Tailscale — подтвердить включение HTTPS в браузере. [Установка на Android](https://tailscale.com/docs/install/android) · [Частный HTTPS в Tailscale Serve](https://tailscale.com/docs/features/tailscale-serve)
3. В Android-сборке **BoxForever Host Preview** выберите **Добавить сетевую папку → BoxForever Host**. Один раз вставьте адрес из окна Windows и нажмите **Подключить**. Дальше выбирайте игры в обычной библиотеке.

ПК должен оставаться включённым, а Host — открытым. Настройка роутера и дополнительный пароль не требуются. Кнопка **Закрыть доступ** отключает общую папку. Чтобы открыть другую папку с тем же адресом, выберите её в Windows и обновите библиотеку Android. Для сетевого запуска подходят XISO первой Xbox с расширениями `.iso` или `.xiso`. Изменение образа во время чтения прерывает сеанс вместо смешивания данных двух версий образа.

## Сборка

Используйте Python 3.12–3.15 для Windows с Tk. Установите PyInstaller 6.22.3 и Pillow, затем запустите в этом каталоге `./Build.ps1`. Готовый EXE появится в `dist`. Проверки Windows запускаются командой `python -m unittest -v test_host`.

Android-клиент находится в `android/` того же дерева. Для отдельной тестовой установки задайте `-PhakuxApplicationId=io.github.wannamingo.boxforever.hostpreview` и `-PhakuxAppName="BoxForever Host Preview"` при сборке `:app:assembleRelease`, затем подпишите APK. У отдельного пакета собственное хранилище. При включении функции в обычную сборку сетевой образ проходит тот же путь Title ID и ревизии, что локальный XISO.

Host слушает `127.0.0.1:8765`. Tailscale Serve публикует `/boxforever` на частном HTTPS-порту `8443` и передаёт удостоверенный логин. Каталог принимает запросы владельца ПК. Открытие файла сверяет его конечный путь и версию перед выдачей байтов. [Обработка заголовков Tailscale Serve](https://tailscale.com/docs/features/tailscale-serve#identity-headers)

Задержка чтения через интернет зависит от сети и от того, идёт ли трафик напрямую или через ретранслятор. Для этой Preview-сборки игровой прогон через внешнюю сеть ещё не подтверждён. [Типы соединений Tailscale](https://tailscale.com/docs/reference/connection-types)
