# Java и PostgreSQL КТ4

Программа читает готовые измерения партии из PostgreSQL, проверяет их, рассчитывает частоту максимального отклика, учитывает повторные проверки и сохраняет протоколы в БД. Расчеты и классы данных взяты из КТ3. Работа с реальным стендом, EEPROM и MES/ERP пока не реализована.

## Версии и зависимости

Проверено: Azul Zulu JDK 21.0.12.1, PostgreSQL 16.0, Docker Engine 29.10.1 на macOS. Сборка — javac --release 21, без Maven. Библиотеки: Gson 2.15.0 и PostgreSQL JDBC 42.7.15. build.sh скачивает их из Maven Central и проверяет SHA-256. Нужны curl и shasum. Для тестов не нужен Python.

JAR, build/ и пароли не включаются в Git и архив. Если интернет при сборке недоступен, скачайте JAR из указанных ниже адресов и положите в src/java/lib/ с теми же именами:

- https://repo.maven.apache.org/maven2/com/google/code/gson/gson/2.15.0/gson-2.15.0.jar
- https://repo.maven.apache.org/maven2/org/postgresql/postgresql/42.7.15/postgresql-42.7.15.jar

SHA-256 Gson: `96d3dd843dc2911de01cdabcd50064cb9e860353102a0a78c96fd833d396fc7d`.
SHA-256 JDBC: `9776fca62dfc84f312d5c1aff9791f6f3cf56d518a8eca4a3a8dca7a95ef8881`.

## Подготовка БД через Docker

Команды ниже выполняются из корня проекта или распакованного архива. Создайте отдельный учебный сервер. Если такой контейнер уже существует, используйте его; повторно docker run не нужен. Если порт 55434 занят, выберите другой и измените JDBC URL.

Сначала задайте свой учебный пароль в переменной окружения. В bash или zsh:

```sh
read -s QC_DB_PASSWORD
export QC_DB_PASSWORD
export QC_DB_USER=qc
export QC_DB_URL=jdbc:postgresql://127.0.0.1:55434/haptic_qc
export POSTGRES_PASSWORD="$QC_DB_PASSWORD"
docker run -d --name haptic-qc-kt4 -e POSTGRES_PASSWORD -e POSTGRES_USER=qc -e POSTGRES_DB=haptic_qc -p 127.0.0.1:55434:5432 postgres:16.0
```

Введите пароль после команды read и нажмите Enter. Это новый пароль для создаваемого контейнера. Он не записывается в исходники. Проверяйте готовность до создания таблиц:

```sh
docker exec haptic-qc-kt4 pg_isready -U qc -d haptic_qc
```

Когда выведено accepting connections:

```sh
docker exec -i haptic-qc-kt4 psql -U qc -d haptic_qc -v ON_ERROR_STOP=1 < db/schema.sql
docker exec -i haptic-qc-kt4 psql -U qc -d haptic_qc -v ON_ERROR_STOP=1 < db/seed.sql
```

schema.sql выполняется один раз на пустой БД. seed.sql тоже выполняется один раз: повторные INSERT закончатся ошибкой ключа. Для чистого повторения используйте новую пустую БД. Скрипты не удаляют существующие таблицы.

Для уже установленного PostgreSQL можно создать отдельную БД через createdb и выполнить те же файлы через psql. Измените QC_DB_URL, QC_DB_USER и QC_DB_PASSWORD на параметры своего подключения. Реальные пароли не публикуются.

## Сборка и запуск

В той же сессии терминала, где заданы переменные подключения:

```sh
cd src/java
sh build.sh
sh db_run.sh check L1
sh db_run.sh analyze L1 result.json
sh db_run.sh show L1 saved.json
```

Если установлено несколько JDK, перед сборкой задайте JAVA_HOME. На тестовой macOS использован путь `/Library/Java/JavaVirtualMachines/zulu-21.jdk/Contents/Home`.

- check проверяет ссылки, модель изделия, роль метролога, допуск, единицу, количество точек и сетку частот. Результаты не меняет.
- analyze выполняет обе операции расчета КТ2 и сохраняет статусы, частоты и причины для всей партии одной транзакцией. Повторный запуск пересчитывает ту же партию без создания дубликатов.
- show читает сохраненные протоколы из БД и ничего не пересчитывает. Поэтому в нем нет заново рассчитанной сводки партии.

Имя партии передается параметром PreparedStatement. Это именно lot_id, в примере L1. Для номера партии DEMO-01 сначала нужно найти ее ID запросом.

После seed в БД четыре проверки NEW и 28 точек. Ожидается после analyze:

```text
T1 PASS   170 Гц
T2 FAIL   190 Гц
T3 REVIEW null
T4 PASS   170 Гц
```

summary: total=4, passed=2, failed=1, review=1, unique_products=3, repeated_checks=1, final_passed=2, final_failed=0, final_review=1. Доля PASS всех попыток — 50 %, последних проверок — 66.66666666666667 %.

started_at хранится как timestamptz и выводится в UTC: 2026-11-03T10:01:00+03:00 превращается в 2026-11-03T07:01:00Z. Это тот же момент времени. Исходная текстовая запись часового пояса не хранится. Для демонстрационных ID строки идут по run_id. Файл старой версии КТ3 доступен через sh run.sh; его результаты по числам, статусам и счетчикам те же.

Код завершения 0 — операция выполнена, 1 — неверные данные или ошибка БД, изменения транзакции отменены. Код 2 — операция в БД уже завершилась, но записать дополнительный JSON-файл не получилось. Тогда можно повторить show с доступным выходным путем. Файловый экспорт и COMMIT не являются общей транзакцией.

## Проверка результатов в БД

Из корня проекта:

```sh
docker exec -i haptic-qc-kt4 psql -U qc -d haptic_qc -v ON_ERROR_STOP=1 < db/queries.sql
```

Запросы показывают статусы, частоты, последние проверки изделий, допуски и реальные индексы. После завершения Java можно повторить show в новом терминале с теми же переменными подключения: значения останутся в БД. Контейнер можно остановить и снова запустить через docker stop и docker start, данные останутся в его хранилище. docker rm удалит контейнер и его доступность; резервное копирование в этом прототипе не настроено.

## Повторение тестов

Нужна отдельная БД haptic_qc_test. DbChecks очищает девять учебных таблиц перед каждым сценарием и снова загружает seed. Не используйте ее для своих данных. Имя БД проверяется в коде; тесты откажутся работать с haptic_qc.

Из корня проекта:

```sh
docker exec haptic-qc-kt4 createdb -U qc haptic_qc_test
docker exec -i haptic-qc-kt4 psql -U qc -d haptic_qc_test -v ON_ERROR_STOP=1 < db/schema.sql
export QC_DB_URL=jdbc:postgresql://127.0.0.1:55434/haptic_qc_test
cd src/java
sh build.sh
java -cp 'build/classes:lib/gson-2.15.0.jar' qc.Checks
java -cp 'build/classes:lib/gson-2.15.0.jar:lib/postgresql-42.7.15.jar' qc.DbChecks
```

Первый запуск дает 35 проверок КТ3. Второй выполняет 27 сценариев на реальной БД и записывает факты в tests/test_cases.md. При повторном прогоне createdb и schema.sql больше не нужны. В конце восстанавливается исходный seed. Тест T-04 запускает отдельную JVM и сверяет сохраненные протоколы. T-20 намеренно вызывает отказ последнего UPDATE и проверяет откат предыдущих. Параметры подключения используются из окружения.

Верните QC_DB_URL на haptic_qc для обычной работы. Пароль выводить или передавать в аргументах Java не требуется.

## Windows PowerShell

Нужны JDK 21, Docker Desktop и curl.exe. Из корня проекта:

```powershell
$env:QC_DB_USER = 'qc'
$env:QC_DB_URL = 'jdbc:postgresql://127.0.0.1:55434/haptic_qc'
$secret = Read-Host 'Учебный пароль' -AsSecureString
$env:QC_DB_PASSWORD = [System.Net.NetworkCredential]::new('', $secret).Password
$env:POSTGRES_PASSWORD = $env:QC_DB_PASSWORD
docker run -d --name haptic-qc-kt4 -e POSTGRES_PASSWORD -e POSTGRES_USER=qc -e POSTGRES_DB=haptic_qc -p 127.0.0.1:55434:5432 postgres:16.0
docker exec haptic-qc-kt4 pg_isready -U qc -d haptic_qc
docker cp db/schema.sql haptic-qc-kt4:/tmp/schema.sql
docker cp db/seed.sql haptic-qc-kt4:/tmp/seed.sql
docker exec haptic-qc-kt4 psql -U qc -d haptic_qc -v ON_ERROR_STOP=1 -f /tmp/schema.sql
docker exec haptic-qc-kt4 psql -U qc -d haptic_qc -v ON_ERROR_STOP=1 -f /tmp/seed.sql
cd src/java
New-Item -ItemType Directory -Force lib, build/classes | Out-Null
curl.exe -fL https://repo.maven.apache.org/maven2/com/google/code/gson/gson/2.15.0/gson-2.15.0.jar -o lib/gson-2.15.0.jar
curl.exe -fL https://repo.maven.apache.org/maven2/org/postgresql/postgresql/42.7.15/postgresql-42.7.15.jar -o lib/postgresql-42.7.15.jar
Get-FileHash lib/*.jar -Algorithm SHA256
$sources = Get-ChildItem -Recurse src, tests -Filter *.java | Select-Object -ExpandProperty FullName
javac --release 21 -encoding UTF-8 -cp lib/gson-2.15.0.jar -d build/classes $sources
java -cp 'build/classes;lib/gson-2.15.0.jar;lib/postgresql-42.7.15.jar' qc.db.DatabaseMain analyze L1 result.json
```

Сверьте обе контрольные суммы с указанными выше. Для тестов создайте haptic_qc_test и примените schema.sql через docker cp и psql -f аналогично. Измените QC_DB_URL на тестовую БД. Проверки:

```powershell
java -cp 'build/classes;lib/gson-2.15.0.jar' qc.Checks
java -cp 'build/classes;lib/gson-2.15.0.jar;lib/postgresql-42.7.15.jar' qc.DbChecks
```

Windows-команды подготовлены по синтаксису PowerShell, но в этой работе проверка проводилась на macOS.

## Структура и ограничения

qc.model и qc.analysis — сущности и алгоритмы КТ3. qc.app сохраняет старый режим JSON. qc.db.DatabaseConfig открывает подключение, JdbcRepository выполняет SQL и создает объекты, DatabaseService управляет транзакцией, DatabaseMain принимает команду и печатает результат.

schema.sql содержит 9 таблиц. RecipeLimit раскрывает M:N. Роль сотрудника хранится явно; результаты проверки добавлены в test_run. Сводка партии рассчитывается при analyze, а не хранится отдельной таблицей. Ограничения на форму сигнала, модель изделия и полномочия метролога проверяются в Java. Пароль подключения к БД не является системой разграничения прав сотрудников.

При analyze используется REPEATABLE READ и блокировка строки партии. Одновременный запуск для той же партии может получить ошибку сериализации: нужно повторить команду. Программа не редактирует исходные измерения. Прямые изменения исходных данных администратором требуют повторного расчета. Строки протокола показывают текущие границы версии методики; промышленное ведение неизменяемых версий и аудит изменений требуют отдельной реализации.

Физическая диаграмма: models/er_physical.drawio и er_physical.png. Исходник открывается в diagrams.net. На схеме указаны реальные типы, ключи, обязательность, составные UNIQUE и правила удаления. Подпись N:1 означает, что каждая дочерняя строка относится к одной родительской, а у родителя может быть 0..N дочерних.
