# Браузер на Ladybird

Свой минималистичный браузер под Android на движке [Ladybird](https://ladybird.org).

- `app/` — наше: интерфейс, вкладки, история, загрузки, настройки движка, манифест, сборка Gradle.
- Из [порта под Android](https://github.com/kleops9/ladybird-android) (BSD-2) берутся сам движок, мост к нему
  на C++ и шесть файлов Kotlin, которые рисуют страницу и передают ввод. Всё остальное приложение порта
  `patch/apply.py` удаляет при сборке.

## Обновить репозиторий из Termux

Из папки репозитория (архив лежит в `~/browser.zip`):

```sh
git rm -rq . && unzip -oq ~/browser.zip -d $TMPDIR && cp -a $TMPDIR/browser/. . && git add -A
git commit -m "своя оболочка" && git push
```

Если репозитория ещё нет: распакуй архив и внутри `browser/` сделай
`git init -b main && git add . && git commit -m init && gh repo create my-browser --public --source=. --push`.

## Секреты подписи

```sh
base64 -w0 /путь/my-release-key.keystore | gh secret set KEYSTORE_BASE64
gh secret set KEYSTORE_PASSWORD      # спросит пароль, ввод скрыт
gh secret set KEY_PASSWORD           # только если пароль ключа отличается
```

Алиас `my-key-alias` прописан в `.github/workflows/build.yml`. Сам keystore в репозиторий не клади.

## Сборка

```sh
gh workflow run build
gh run watch
gh run download -n browser-apk
```

Первая сборка долгая (часы). Если упала по времени, запусти ещё раз: продолжит из кэша.
Только ARM64, Android 11+. Списки адблока качаются после первого запуска.
