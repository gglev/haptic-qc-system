-- Состояние после schema.sql и seed.sql: NEW=4, точек=28.
SELECT status, count(*) FROM test_run GROUP BY status ORDER BY status;
SELECT count(*) AS measurement_count FROM measurement;
-- После analyze L1: T1 PASS 170, T2 FAIL 190, T3 REVIEW NULL, T4 PASS 170.
SELECT run_id, status, peak_frequency_hz, reason FROM test_run ORDER BY run_id;
-- Последняя проверка каждого изделия: P1 PASS, P2 PASS, P3 REVIEW.
SELECT DISTINCT ON (product_id) product_id, run_id, status
FROM test_run ORDER BY product_id, started_at DESC, run_id COLLATE "C" DESC;
-- Явно показываем M:N через таблицу допусков.
SELECT r.recipe_id, r.version, p.code, l.lower_limit, l.upper_limit
FROM recipe_limit l JOIN recipe r USING (recipe_id) JOIN parameter p USING (parameter_id)
ORDER BY r.recipe_id, p.code;
-- Схема реально созданных ограничений и индексов.
SELECT tablename, indexname, indexdef FROM pg_indexes WHERE schemaname = 'public'
ORDER BY tablename, indexname;
