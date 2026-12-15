# Удаление history backfill

Инструкция для агента: как убрать одноразовую миграцию «дозаполнение истории» (history backfill), когда
она отработала. Контекст — `CATEGORY_SUGGESTION.md`, решения C-13 и C-17, этап 2.1.

## Что это за код

Одноразовая миграция состояния системы: при старте приложения `HistoryBackfillStartup` под корневым
тенантом разбирает очередь `history_backfill_queue` (её заполнила миграция `V79`) и через отдельный
промпт извлекает из `operation_data.raw` структурированные факты (`merchant`, `counterparty`, `mcc` и др.)
для операций за последний год, затем пересчитывает их hint. Код намеренно изолирован, чтобы его можно было
удалить целиком, ничего не меняя в основном пайплайне.

## Когда удалять

Только когда пользователь явно попросил удалить. Перед удалением **спроси пользователя** и дождись
подтверждения, что:

1. Версия с backfill раскатана на прод и отработала: в логе есть строки `History backfill: ...` о
   завершении, а `select count(*) from history_backfill_queue;` на проде возвращает 0 или небольшое число
   записей, которые модель так и не разобрала (они остаются в очереди после каждого старта; их можно
   бросить).
2. Других окружений, где backfill ещё должен отработать, нет.

Сам в прод-базу не ходи и внешние yml-конфиги бэкенда и интеграционных тестов не читай — проверку делает
пользователь.

## Что удалить

1. Пакет целиком:
   `server/src/main/kotlin/com/evgenltd/financemanager/importexport/historybackfill/`
   (`history-backfill.kt`, `HistoryBackfillActionService.kt`, `HistoryBackfillOpenAiClient.kt`,
   `HistoryBackfillProcessService.kt`, `HistoryBackfillRepository.kt`, `HistoryBackfillStartup.kt`).
2. Промпт: `server/src/main/resources/prompts/openai/history-backfill.txt`
   (`parse.txt` рядом — **не трогать**, это основной парсер).
3. Тесты целиком:
   `server/src/test/kotlin/com/evgenltd/financemanager/importexport/historybackfill/`.
4. В двух базовых классах тестов — по три добавленные строки:
   - `server/src/test/kotlin/com/evgenltd/financemanager/AbstractIntegrationTest.kt`
   - `server/src/test/kotlin/com/evgenltd/financemanager/testsupport/AbstractRepositoryTest.kt`

   ```kotlin
   import org.springframework.test.context.TestPropertySource
   // the history backfill (CATEGORY_SUGGESTION.md, C-17) must not call OpenAI from tests; remove at stage 2.1
   @TestPropertySource(properties = ["history-backfill.enabled=false"])
   ```

   Импорт `TestPropertySource` удаляй, только если в файле он больше нигде не используется.
5. Свойства `history-backfill.enabled` и `history-backfill.batch-size`: в репозитории их нет, но они могли
   попасть во внешние конфиги, аргументы запуска или переменные окружения (`HISTORYBACKFILL_ENABLED` и т. п.).
   Сам эти конфиги не открывай — напомни пользователю убрать их.

## Что добавить

Новую миграцию, удаляющую очередь:
`server/src/main/resources/db/migration/V{n}__History-backfill-queue-drop.sql`, где `{n}` — следующий
свободный номер на момент удаления (посмотри последние файлы в каталоге).

```sql
-- History backfill is removed (CATEGORY_SUGGESTION.md, C-13, C-17, stage 2.1).
drop table if exists history_backfill_queue;
```

## Что НЕ трогать

- `V79__History-backfill-queue.sql` — существующие миграции не меняются никогда (`server/CLAUDE.md`), даже
  ради комментария; таблицу удаляет новая миграция.
- `ImportDataActionService.hintInput` — backfill им пользовался, но он часть основного пайплайна и покрыт
  своими тестами.
- Заполненные backfill-ом данные в `operation_data` и новые эмбеддинги — это результат миграции, он остаётся.
- Упоминания C-13 / C-17 в `CATEGORY_SUGGESTION.md` — это история решений; их не удалять.

## Проверка

1. Поиск по репозиторию (с учётом неотслеживаемых файлов):
   `historybackfill`, `HistoryBackfill`, `history-backfill`, `history_backfill`, `HISTORYBACKFILL`.
   Допустимые совпадения: `V79__History-backfill-queue.sql`, новая drop-миграция, `CATEGORY_SUGGESTION.md`
   и этот файл. Всё остальное — недоудалённое.
2. Модуль `server` собирается, юнит-тесты `importexport` проходят (интеграционные — по возможности; им нужна
   тестовая БД).

## После удаления

- В `CATEGORY_SUGGESTION.md` у заголовка «Этап 2.1» поставить пометку «*(сделано)*».
- Удалить этот файл (`HISTORY_BACKFILL_REMOVAL.md`).
- Коммит — только если пользователь попросит.
