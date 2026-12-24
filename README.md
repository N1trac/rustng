![RustNG · Sakura](docs/sakura.svg)

# RustNG для Android

[**Предварительный релиз 1.2.0**](https://github.com/N1trac/rustng/releases/tag/v1.2.0) · [Конфиденциальность](RUSTNG-PRIVACY.md) · [Сообщить об ошибке](https://github.com/N1trac/rustng/issues/new)

RustNG — независимый форк [v2rayNG](https://github.com/2dust/v2rayNG) с интерфейсом Material 3. За соединение отвечает Xray. Модули на Rust разбирают подписки и участвуют в проверке задержки. **Серверов и подписок в комплекте нет.**

[![RustNG checks](https://github.com/N1trac/rustng/actions/workflows/rustng-checks.yml/badge.svg?branch=feat%2Frust-core)](https://github.com/N1trac/rustng/actions/workflows/rustng-checks.yml) · [Что изменилось](CHANGELOG.md)

## Установка

| Устройство | Установочный файл |
| --- | --- |
| Большинство современных телефонов и планшетов Android | [Скачать ARM64](https://github.com/N1trac/rustng/releases/download/v1.2.0/RustNG_1.2.0_arm64-v8a.apk) |
| Эмуляторы и устройства с Android x86-64 | [Скачать x86_64](https://github.com/N1trac/rustng/releases/download/v1.2.0/RustNG_1.2.0_x86_64.apk) |

Оба APK рассчитаны на 64-битные устройства с Android 7.0 или новее. RustNG можно установить рядом с v2rayNG. У каждого приложения свои настройки и профили. Для обновления RustNG 1.0.x с той же подписью установите APK поверх текущей версии. Удалять приложение не нужно.

<details>
<summary>Проверка APK</summary>

[Контрольные суммы SHA-256](https://github.com/N1trac/rustng/releases/download/v1.2.0/SHA256SUMS.txt) · [Лицензия](https://github.com/N1trac/rustng/releases/download/v1.2.0/LICENSE.txt)

Отпечаток сертификата подписи APK (SHA-256)

```text
8b04109d6bee54b1e4afef411901b1142a87e74a5a863b4c058b526f029799c5
```

</details>

## Первое подключение

1. Откройте **Подписки** и импортируйте свой профиль или ссылку на подписку. Для QR-кода есть сканер в правом верхнем углу главного экрана.
2. Выберите сервер. В одноколоночном списке у выбранного профиля появится лапка. Звезда добавляет профиль в избранное.
3. Вернитесь на **Главную**, нажмите на кота и подтвердите запрос Android. Спящий кот `-_-` означает, что VPN выключен. При подключении он подмигивает, а когда VPN работает, открывает глаза. Доступность самого сервера можно проверить отдельно.

На главном экране видны скорость, трафик, время подключения и задержка. Для больших подписок есть поиск, сортировка и компактный список. В настройках можно выбрать AMOLED или включить динамические цвета Android 12+. Для розово-сиреневой палитры Sakura выключите «Динамические цвета».

## Проверка задержки

На **Главной** нажмите «Пинг». Задержка появится, как только ответит сервер. Данные о внешнем IP и стране могут появиться позже.

В разделе **Подписки** откройте меню ⋮ и выберите режим.

| Режим | Что проверяет |
| --- | --- |
| Быстрый | Доступность TCP-порта. Для одинаковых адресов и портов в одной сети достаточно одного подключения. Открытый порт не гарантирует работу VPN. |
| Точный | Выполняет отдельный запрос через каждый профиль по настроенному URL. Подходит для проверки спорного результата. |
| Умный | Сначала проверяет TCP там, где он применим. Если порт отвечает или TCP не подходит для профиля, выполняет реальный запрос. |

Успешные TCP-замеры хранятся в памяти до трёх минут. Метка «Кеш» указывает на повторно использованный результат. Для нового замера выберите **Повторить TCP без кеша**. В быстром режиме CUSTOM, WireGuard и другие профили без однозначного TCP-адреса попадают в «Пропущено». Проверку можно прервать кнопкой **Отмена**. Автосортировка доступна в параметрах обновления групп.

## Сборка из исходников

Понадобятся JDK, Android SDK и NDK, Rust, Cargo и `cargo-ndk`. Версии инструментов и шаги подготовки нативных библиотек приведены в [конфигурации сборки](.github/workflows/rustng-checks.yml) и [Gradle](V2rayNG/app/build.gradle.kts).

```sh
git clone --branch feat/rust-core --recurse-submodules https://github.com/N1trac/rustng.git
cd rustng
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk --locked
```

Задайте `NDK_HOME` и `ANDROID_NDK_HOME` для установленного NDK. Соберите HEV через [compile-hevtun.sh](compile-hevtun.sh) и скопируйте содержимое `libs/` в `V2rayNG/app/libs/`. Поместите туда же `libv2ray.aar` из [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite/releases) для ревизии, указанной в подмодуле. GitHub-архив исходников не включает подмодули.

```sh
cd V2rayNG
./gradlew -PenableRustCore=true -PenableRustTun=false :app:assemblePlaystoreDebug :app:testPlaystoreDebugUnitTest
cd ../rust-core
cargo test --workspace --locked
```

## Проект

Исходный клиент — [2dust/v2rayNG](https://github.com/2dust/v2rayNG). Сетевые компоненты — [Xray-core](https://github.com/XTLS/Xray-core), [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite) и [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel). Лицензия проекта — [GPLv3](LICENSE).

Перед публикацией отчёта об ошибке удалите из него ссылки на подписки, адреса серверов, QR-коды, пароли и ключи.

**English** · RustNG is an independent Android fork of v2rayNG with a Material 3 interface, Xray and Rust helpers. [Get the preview build](https://github.com/N1trac/rustng/releases/tag/v1.2.0) for 64-bit Android. Bring your own configuration.
